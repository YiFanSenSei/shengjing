package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;
import static org.shengjing.phone.PlanPanelTest.shows;
import android.Manifest;
import android.app.NotificationManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.Policy.Kind;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HomeActivityTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final NotificationManager manager=app.getSystemService(NotificationManager.class);

    private void listen() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
    }

    static void frame(ListeningService service,int delay,Kind kind) {
        shadowOf(Looper.getMainLooper()).idleFor(delay,TimeUnit.MILLISECONDS);
        SoundDetector.Result f=new SoundDetector.Result();
        f.raw[kind.ordinal()]=.95f;
        f.topLabel=kind.title;
        f.topScore=.95f;
        service.handleFrame(f,SystemClock.elapsedRealtime(),new AudioDiagnostics(),-20,12);
    }

    static EditText input(View v) {
        if (v instanceof EditText e) return e;
        if (v instanceof ViewGroup group) for (int i=0;i<group.getChildCount();i++) {
            EditText found=input(group.getChildAt(i));
            if (found!=null) return found;
        }
        return null;
    }

    static void click(PhoneScreen page,String title) {
        // The same local-only action has a more explicit label next to the installed service.
        if ("生成家庭计划".equals(title) && findButton(page.layout,"仅用本机规划")!=null)
            title="仅用本机规划";
        Button button=findButton(page.layout,title);
        assertNotNull(title,button);
        assertTrue(title,button.isEnabled());
        assertTrue(title,button.performClick());
    }

    @Test public void threeGoalsTwoNotificationsIndependentAnswersAndLocalVote() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            EditText edit=input(s.layout);
            assertFalse(edit.isSaveEnabled());
            edit.setText("等快递20分钟，等家人半小时，留意闹钟15分钟");
            click(s,"生成家庭计划");
            assertEquals(0,edit.length());
            assertEquals(0,app.home.count());
            click(s,"确认并开始");
            assertEquals(3,app.home.count());
            frame(service.get(),500,Kind.KNOCK);
            long first=app.latestId;
            s.refresh();
            assertEquals(2,app.home.candidates(first));
            assertEquals(1,manager.getActiveNotifications().length);
            var notification=manager.getActiveNotifications()[0].getNotification();
            assertEquals("核对任务",notification.actions[2].title.toString());
            assertFalse(notification.extras.toString().contains("快递"));
            frame(service.get(),8000,Kind.ALARM);
            s.refresh();
            assertEquals(2,manager.getActiveNotifications().length);
            assertTrue(app.home.linked(first));
            long clock=app.latestId;
            assertNotEquals(first,clock);
            Button old=findButton(s.layout,"家人到了");
            click(s,"快递或外卖到了");
            old.performClick();
            assertEquals(2,app.home.count());
            assertTrue(app.home.has(Goal.FAMILY));
            assertFalse(app.home.has(Goal.DELIVERY));
            assertTrue(app.home.linked(clock));
            assertFalse(app.routines.hasMemory());
            click(s,"记住时长 · 只提醒一次");
            assertEquals(1,app.store.routines().count(Goal.DELIVERY));
            click(s,"已看到，稍后确认");
            assertEquals(0,manager.getActiveNotifications().length);
            assertTrue(app.home.has(Goal.CLOCK));
            click(s,"是的，已处理");
            assertTrue(app.home.has(Goal.FAMILY));
            assertEquals(1,app.home.count());
            app.clearHistory();
            s.refresh();
            assertFalse(app.store.routines().hasMemory());
            assertEquals(0,app.home.count());
            assertEquals(0,app.waitRemainingMs());
        } finally { service.destroy(); }
    }

    @Test public void doubleEvidenceIsOneDoorAlertAndOneOptInSuggestion() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            frame(service.get(),500,Kind.KNOCK);
            frame(service.get(),4000,Kind.DOORBELL);
            s.refresh();
            assertEquals(1,manager.getActiveNotifications().length);
            assertEquals(1,app.history.snapshot().size());
            assertEquals(0,app.home.count());
            click(s,"看看建议的计划");
            assertEquals(0,app.home.count());
            click(s,"确认并开始");
            assertTrue(app.home.has(Goal.VISIT));
            assertNull(app.home.pending(false));
            assertNull(app.tip(SystemClock.elapsedRealtime()));
        } finally { service.destroy(); }
    }

    @Test public void staleSuggestionAndMutedChannelCannotStart() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            frame(service.get(),500,Kind.KNOCK);
            frame(service.get(),4000,Kind.DOORBELL);
            s.refresh();
            click(s,"看看建议的计划");
            Button old=findButton(s.layout,"确认并开始");
            app.history.feedback(app.latestId,org.shengjing.core.EventHistory.Feedback.ACK);
            old.performClick();
            assertEquals(0,app.home.count());
            assertNull(app.tip(SystemClock.elapsedRealtime()));
            click(s,"等家人 ＋ 留意闹钟");
            manager.deleteNotificationChannel("ALARM");
            s.refresh();
            assertFalse(findButton(s.layout,"确认并开始").isEnabled());
            assertEquals(0,app.home.count());
        } finally { service.destroy(); }
    }

    @Test public void practiceUsesIsolatedTaskHistoryAndMemory() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            click(s,"等家人 ＋ 等快递");
            click(s,"确认模拟任务");
            click(s,"模拟敲门");
            click(s,"家人到了");
            click(s,"记住时长 · 允许补一次");
            click(s,"退出演练");
            assertNull(shadowOf(app).getNextStartedService());
            assertEquals(0,app.home.count());
            assertEquals(0,manager.getActiveNotifications().length);
            assertTrue(app.history.snapshot().isEmpty());
            assertFalse(app.store.routines().hasMemory());
            assertNotNull(input(s.layout));
        }
    }

    @Test public void acknowledgingClockMovesUnseenDoorFirstWithoutCompletingEither() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"等家人 ＋ 留意闹钟");
            click(s,"确认并开始");
            frame(service.get(),500,Kind.KNOCK);
            frame(service.get(),8000,Kind.ALARM);
            s.refresh();
            assertTrue(shows(s.layout,"先核对闹钟"));
            click(s,"已看到，稍后确认");
            assertTrue(shows(s.layout,"先核对门口"));
            assertTrue(app.home.pending(true).seen());
            assertFalse(app.home.pending(false).seen());
            assertEquals(2,app.home.count());
            click(s,"声音认错了");
            assertNull(app.home.pending(false));
            assertNotNull(app.home.pending(true));
            assertEquals(2,app.home.count());
        } finally { service.destroy(); }
    }

    @Test public void practiceExtensionNeedsConfirmationAndOnlyChangesOneTask() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            input(s.layout).setText("等家人2分钟，留意闹钟5分钟");
            click(s,"生成家庭计划");
            click(s,"确认模拟任务");
            click(s,"快进一分钟");
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            click(s,"再等 10 分钟");
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                    .getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"等家人 · 余 11 分钟"));
            assertTrue(shows(s.layout,"留意闹钟或计时器 · 余 4 分钟"));
            assertNull(findButton(s.layout,"再等 10 分钟"));
            click(s,"退出演练");
            assertEquals(0,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
        }
    }

    @Test public void exerciseCallbacksCannotReachRealTasksWithMatchingIds() {
        listen();
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时").items)));
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            click(s,"等家人");
            click(s,"确认模拟任务");
            Button stop=findButton(s.layout,"停止 · 等家人");
            Button knock=findButton(s.layout,"模拟敲门");
            click(s,"退出演练");
            stop.performClick();
            knock.performClick();
            assertTrue(app.home.has(Goal.FAMILY));
            assertTrue(app.history.snapshot().isEmpty());
        }
    }

    @Test public void recentSoundsAddOnlyClockAndKeepFamilyPendingUntilAnswered() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            s.assisted=true;
            s.plannerExecutor=job->fail("local follow-up must not contact a service");
            click(s,"等家人");
            click(s,"确认并开始");
            var original=app.home.tasks().get(0);
            frame(service.get(),500,Kind.KNOCK);
            frame(service.get(),8000,Kind.ALARM);
            s.refresh();
            assertTrue(shows(s.layout,"要再留意闹钟吗"));
            click(s,"再加一项任务");
            input(s.layout).setText("帮我继续留意刚才的动静");
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"只需新增闹钟"));
            assertTrue(shows(s.layout,"本机建议"));
            assertEquals(1,app.home.count());
            assertNotNull(app.home.pending(false));
            click(s,"确认并开始");
            assertSame(original,app.home.tasks().get(0));
            assertEquals(2,app.home.count());
            assertTrue(app.home.has(Goal.CLOCK));
            assertNull(app.home.pending(true));
            assertNotNull(app.home.pending(false));
        } finally { service.destroy(); }
    }

    @Test public void practiceFollowUpFillsOnlyMissingDoor() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            input(s.layout).setText("继续留意刚才的动静");
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"没有可用的近期线索"));
            input(s.layout).setText("");
            click(s,"留意闹钟或计时器");
            click(s,"确认模拟任务");
            click(s,"模拟敲门");
            click(s,"模拟闹钟");
            click(s,"再加一项任务");
            input(s.layout).setText("继续留意刚才的动静");
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"只需新增门口"));
            assertTrue(shows(s.layout,"留意门口 · 30 分钟"));
            click(s,"确认模拟任务");
            assertTrue(shows(s.layout,"留意门口 · 余"));
            assertTrue(shows(s.layout,"留意闹钟或计时器 · 余"));
            assertEquals(0,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
        }
    }

    @Test public void practiceKeepsTypedTextWhenTimeAdvancesAndExplainsCoveredSounds() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            click(s,"模拟敲门");
            click(s,"模拟门铃");
            input(s.layout).setText("继续留意刚才的动静");
            click(s,"快进一分钟");
            assertEquals("继续留意刚才的动静",input(s.layout).getText().toString());
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"输入期间"));
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"没有可用的近期线索"));
            input(s.layout).setText("");
            click(s,"等家人 ＋ 留意闹钟");
            click(s,"确认模拟任务");
            click(s,"模拟敲门");
            click(s,"模拟闹钟");
            assertFalse(shows(s.layout,"看看建议的计划"));
            click(s,"再加一项任务");
            input(s.layout).setText("继续留意刚才的动静");
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"已在留意中"));
            assertNull(findButton(s.layout,"确认模拟任务"));
            assertEquals(0,app.home.count());
        }
    }

    @Test public void cueChangedWhileTypingAndFeedbackAfterPreviewRequireRecheck() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            frame(service.get(),500,Kind.KNOCK);
            frame(service.get(),4000,Kind.DOORBELL);
            s.refresh();
            Button old=findButton(s.layout,"看看建议的计划");
            input(s.layout).setText("继续留意刚才的动静");
            old.performClick();
            assertEquals("继续留意刚才的动静",input(s.layout).getText().toString());
            frame(service.get(),8000,Kind.ALARM);
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"输入期间"));
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"留意门口 · 30 分钟"));
            assertTrue(shows(s.layout,"留意闹钟或计时器 · 30 分钟"));
            Button stale=findButton(s.layout,"确认并开始");
            app.history.feedback(app.latestId,org.shengjing.core.EventHistory.Feedback.ACK);
            stale.performClick();
            assertEquals(0,app.home.count());
            assertTrue(shows(s.layout,"刚才的建议已失效"));
        } finally { service.destroy(); }
    }

    @Test public void legacyVisitCanCoexistWithClockButCannotBeReplaced() {
        listen();
        app.beginWait();
        long original=app.events.waitId();
        assertFalse(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("留意闹钟20分钟").items)));
        assertEquals(original,app.events.waitId());
        app.endWait();
        assertTrue(app.home.has(Goal.CLOCK));
        app.setQuiet(true);
        assertEquals(1,app.home.count());
        app.setQuiet(false);
        assertTrue(app.home.has(Goal.CLOCK));
    }
}
