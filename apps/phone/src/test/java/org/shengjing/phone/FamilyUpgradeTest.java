package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.app.NotificationManager;
import android.os.SystemClock;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class FamilyUpgradeTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    @Test public void timerCannotStartAStoppedSessionOrLeaveItPermanentlyQuiet() {
        assertFalse(app.pauseFor(10));
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        assertFalse(app.pauseFor(7));
        assertTrue(app.pauseFor(10));
        assertFalse(app.pauseFor(30));
        assertFalse(app.pauseLabel().isEmpty());
        var recovered=new Policy();
        new LocalStore(app).restoreSettings(recovered);
        assertFalse(recovered.isQuiet());
        app.checkPause(now+599_999);
        assertTrue(app.policy.isQuiet());
        app.checkPause(SystemClock.elapsedRealtime()+600_001);
        assertFalse(app.policy.isQuiet());
        assertTrue(app.pauseFor(30));
        app.listening=false;
        app.endSessionPause();
        assertFalse(app.policy.isQuiet());
        app.setQuiet(true);
        app.checkPause(now+2_000_000);
        assertTrue(app.policy.isQuiet());
        assertFalse(app.listening);
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test public void interruptionNoticeIsSingleAndManualStopIsSilent(){
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        var manager=app.getSystemService(NotificationManager.class);
        int initial=manager.getActiveNotifications().length;
        Alerts.interruption(app,ListeningSession.State.STOPPED);
        assertEquals(initial,manager.getActiveNotifications().length);
        Alerts.interruption(app,ListeningSession.State.INPUT);
        Alerts.interruption(app,ListeningSession.State.INFERENCE);
        assertEquals(initial+1,manager.getActiveNotifications().length);
        Alerts.clearInterruption(app);
        assertEquals(initial,manager.getActiveNotifications().length);
    }

    private void add(long now,Policy.Kind kind,long tick){
        var alert=app.policy.observe(kind,.99f,tick).alert;
        assertNotNull(alert);
        app.latestId=app.history.add(alert,now,EventHistory.Delivery.REQUESTED).id;
        app.saveHistory();
    }

    @Test public void pinnedReminderExpiresWithoutAnyHistoryWriteAndWaitsForRelease(){
        long now=System.currentTimeMillis();
        add(now,Policy.Kind.DOORBELL,10_000);
        try(var controller=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=controller.get();
            var confirm=findButton(page.layout,"已看到");
            assertNotNull(confirm);
            page.wallTime=()->now+299_000;
            page.refresh();
            assertEquals(View.VISIBLE,confirm.getVisibility());
            confirm.setPressed(true);
            page.wallTime=()->now+301_000;
            page.refresh();
            assertEquals(View.VISIBLE,confirm.getVisibility());
            confirm.setPressed(false);
            page.refresh();
            assertEquals(View.GONE,confirm.getVisibility());
            assertEquals(1,app.history.snapshot().size());
        }
    }

    @Test public void combinedDisplayAndRollingWeekAreReversible(){
        app.store.profile("combined");
        var read=new LocalStore(app);
        assertTrue(read.visual("elder"));
        assertTrue(read.visual("hearing"));
        app.store.profile("standard");
        assertFalse(read.visual("elder"));
        assertFalse(read.visual("hearing"));
        long now=System.currentTimeMillis();
        add(now-WeeklyActivity.WEEK-10_000,Policy.Kind.DOORBELL,10_000);
        add(now-5_000,Policy.Kind.KNOCK,100_000);
        try(var controller=Robolectric.buildActivity(WeeklyActivity.class).setup()){
            var page=controller.get();
            page.refresh();
            assertTrue(shows(page.layout,"共 1 条提醒记录"));
            assertTrue(shows(page.layout,"敲门 1"));
            assertTrue(shows(page.layout,"门铃 0"));
            app.clearHistory();
            page.refresh();
            assertTrue(shows(page.layout,"近七天没有真实提醒"));
        }
    }
}
