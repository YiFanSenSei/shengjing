package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.app.NotificationManager;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.VisitAgent.Phase;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class VisitActivityTest {
    private final App app = (App) RuntimeEnvironment.getApplication();
    private final NotificationManager manager = app.getSystemService(NotificationManager.class);

    private void listen() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS,Manifest.permission.RECORD_AUDIO);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
    }

    private void frame(int ms, float knock, float bell) {
        shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.completedWindow(now);
        for (var action : app.events.observe(now,new float[]{knock,bell,0},false,bell).actions)
            Alerts.show(app,action);
    }

    private static TextView findText(View v, String part) {
        if (v instanceof TextView t && (part==null ? t instanceof EditText : t.getText().toString().contains(part))) return t;
        if (v instanceof ViewGroup g) for (int i=0;i<g.getChildCount();i++) {
            TextView found = findText(g.getChildAt(i),part);
            if (found!=null) return found;
        }
        return null;
    }

    private static void click(VisitActivity screen,String label) {
        Button button = findButton(screen.layout,label);
        assertNotNull(label,button);
        assertTrue(label,button.isEnabled());
        assertTrue(label,button.performClick());
    }

    @Test public void privateDraftThenPracticeWithNoPermissionsProducesNoSideEffects() {
        try (var page=Robolectric.buildActivity(VisitActivity.class).setup()) {
            var screen=page.get();
            TextView input=findText(screen.layout,null);
            assertFalse(input.isSaveEnabled());
            input.setText("帮忙开门");
            click(screen,"帮我安排");
            assertNull(findButton(screen.layout,"确认并开始等候"));
            input.setText("半小时内等快递，别反复提醒");
            click(screen,"帮我安排");
            assertEquals(0,input.length());
            assertFalse(findButton(screen.layout,"确认并开始等候").isEnabled());
            assertNotNull(findText(screen.layout,"只提醒一次"));
            click(screen,"先演练一次");
            click(screen,"模拟敲门");
            click(screen,"模拟已看到");
            click(screen,"4 秒后再敲门");
            click(screen,"再过 4 秒按门铃");
            click(screen,"模拟闹钟响起");
            assertNotNull(findText(screen.layout,"闹钟会独立提醒"));
            click(screen,"返回计划");
            assertFalse(app.assistant.active());
            assertFalse(app.assistant.hasMemory());
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(0,manager.getActiveNotifications().length);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void acknowledgementIsNotArrivalAndOnlyAnExplicitVotePersists() {
        listen();
        try (var page=Robolectric.buildActivity(VisitActivity.class).setup()) {
            VisitActivity screen=page.get();
            findText(screen.layout,null).setText("半小时内等快递，别反复提醒");
            click(screen,"帮我安排");
            assertFalse(app.assistant.active());
            click(screen,"确认并开始等候");
            assertEquals(Mode.ONCE,app.assistant.plan().effective);
            frame(500,.95f,0);
            screen.refresh();
            assertEquals(Phase.CHECK,app.assistant.phase());
            var notification=manager.getActiveNotifications()[0].getNotification();
            assertEquals("查看等候",notification.actions[2].title.toString());
            assertFalse(notification.extras.toString().contains("快递"));
            new FeedbackReceiver().onReceive(app,new Intent().setAction("ACK").putExtra("id",app.latestId));
            screen.refresh();
            assertTrue(app.assistant.seen());
            assertTrue(app.assistant.active());
            click(screen,"到了，结束等候");
            assertEquals(Phase.ARRIVED,app.assistant.phase());
            assertEquals(0,app.store.visitPreferences().count(Goal.DELIVERY));
            click(screen,"下次少打扰");
            assertEquals(1,app.store.visitPreferences().count(Goal.DELIVERY));
            assertNull(findButton(screen.layout,"下次少打扰"));
            app.clearHistory();
            screen.refresh();
            assertEquals(0,app.store.visitPreferences().count(Goal.DELIVERY));
            assertNotNull(findText(screen.layout,null));
        }
    }

    @Test public void openPageFollowsNewEvidenceAndRejectsStaleAnswers() {
        listen();
        try (var page=Robolectric.buildActivity(VisitActivity.class).setup()) {
            VisitActivity screen=page.get();
            click(screen,"等家人");
            click(screen,"确认并开始等候");
            frame(500,.9f,0);
            screen.refresh();
            Button old=findButton(screen.layout,"到了，结束等候");
            assertNotNull(old);
            long id=app.latestId;
            frame(4500,0,.93f);
            screen.refresh();
            assertEquals(id,app.latestId);
            assertNotNull(findText(screen.layout,"又听到门铃"));
            click(screen,"是其他来访，继续等");
            assertEquals(Phase.LISTENING,app.assistant.phase());
            old.performClick();
            assertEquals(Phase.LISTENING,app.assistant.phase());
            app.endWait();
            screen.refresh();
            assertEquals(Phase.STOPPED,app.assistant.phase());
            assertFalse(app.assistant.hasMemory());
        }
    }

    @Test public void blockedFollowUpStillAllowsAnAnswer() {
        listen();
        try (var page=Robolectric.buildActivity(VisitActivity.class).setup()) {
            VisitActivity screen=page.get();
            click(screen,"等客人");
            click(screen,"确认并开始等候");
            frame(500,.9f,0);
            manager.deleteNotificationChannel("DOORBELL");
            frame(4500,0,.93f);
            screen.refresh();
            assertNotNull(findText(screen.layout,"补提醒未发出"));
            click(screen,"到了，结束等候");
            assertEquals(Phase.ARRIVED,app.assistant.phase());
            assertEquals(0,manager.getActiveNotifications().length);
        }
    }

    @Test public void pressedEndCannotStartAnotherSessionOnExpiry() {
        listen();
        assertTrue(app.startPlan(app.assistant.draft(Goal.FAMILY,1,Mode.AUTO)));
        try (var page=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity screen=page.get();
            Button end=findButton(screen.layout,"结束等候");
            end.setPressed(true);
            app.assistant.tick(SystemClock.elapsedRealtime()+61_000);
            screen.refresh();
            end.setPressed(false);
            end.performClick();
            assertEquals(0,app.waitRemainingMs());
            assertEquals(Phase.EXPIRED,app.assistant.phase());
        }
    }
}
