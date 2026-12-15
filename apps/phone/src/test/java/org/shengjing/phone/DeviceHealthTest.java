package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent;

/** All inputs are synthetic. A simulated notification request is not proof of hand or wrist delivery. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class DeviceHealthTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final NotificationManager manager=app.getSystemService(NotificationManager.class);
    private static long now(){return SystemClock.elapsedRealtime();}
    private static void idle(long ms){shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}
    private void permissions(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
    }
    private void start(){
        permissions();
        app.listening=true;
        app.status="正在本机监听";
        app.sessionReport.begin(now());
        app.sessionReport.completedWindow(now());
    }
    private Notification notification(int id){
        for(var n:manager.getActiveNotifications())if(n.getId()==id)return n.getNotification();
        return null;
    }
    private String title(){
        return notification(Alerts.SERVICE_ID).extras.getString(Notification.EXTRA_TITLE);
    }
    private void arrange(){
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
    }
    private void frame(ListeningService service,double db){
        idle(250);
        var f=new SoundDetector.Result();
        service.handleFrame(f,now(),new AudioDiagnostics(),db,10);
    }

    @Test public void homePausePreservesTasksAndClearsOnlyTheAcousticTrack(){
        start();
        arrange();
        long token=app.events.waitId(),deadline=app.events.waitingUntil();
        var controller=Robolectric.buildService(ListeningService.class).create();
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            var s=activity.get();
            HomeActivityTest.frame(controller.get(),250,Kind.KNOCK);
            long first=app.latestId;
            assertTrue(app.home.linked(first));
            click(s,"暂停真实提醒");
            assertTrue(app.policy.isQuiet());
            assertEquals(2,app.home.count());
            assertTrue(shows(s.layout,"仍在收音"));
            assertTrue(title().contains("暂停"));
            HomeActivityTest.frame(controller.get(),8100,Kind.DOORBELL);
            assertEquals(1,app.history.snapshot().size());
            assertTrue(app.home.linked(first));
            click(s,"恢复真实提醒");
            assertEquals(2,app.home.count());
            assertEquals(token,app.events.waitId());
            assertEquals(deadline,app.events.waitingUntil());
            assertEquals(1,app.history.snapshot().size());
            HomeActivityTest.frame(controller.get(),250,Kind.KNOCK);
            assertNotEquals(first,app.latestId);
            assertNotEquals(EventHistory.Basis.REPEATED,app.history.find(app.latestId).basis);
            assertEquals(EventHistory.Feedback.PENDING,app.history.find(first).feedback);
        } finally{controller.destroy();}
    }

    @Test public void pauseDoesNotPostponeExpiryAndCannotReviveAnExpiredTask(){
        start();arrange();
        long t=now();
        assertTrue(app.pauseFor(30));
        app.tickAgents(t+20*60_000+2);
        assertTrue(app.policy.isQuiet());
        assertEquals(1,app.home.count());
        assertTrue(app.home.has(HomeRequest.Goal.FAMILY));
        app.checkPause(t+30*60_000+2);
        assertFalse(app.policy.isQuiet());
        assertEquals(0,app.home.count());
        assertFalse(app.events.isWaiting(t+30*60_000+2));
        assertTrue(app.history.snapshot().isEmpty());
    }

    @Test public void noCombinedPulseFromBeforeThePause(){
        start();
        assertTrue(TouchSignals.save(app,java.util.EnumSet.of(TouchSignals.Signal.BOTH)));
        Alerts.show(app,app.policy.observe(Kind.KNOCK,.9f,100).alert);
        long first=app.latestId;
        app.setQuiet(true);
        app.setQuiet(false);
        Alerts.show(app,app.policy.observe(Kind.ALARM,.9f,101).alert);
        assertNotEquals(first,app.latestId);
        int found=0;
        for(var n:manager.getActiveNotifications())if(("event:"+app.latestId).equals(n.getTag())){
            found++;
            assertEquals(Kind.ALARM.name(),n.getNotification().getChannelId());
            assertNull(n.getNotification().extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }
        assertEquals(1,found);
    }

    @Test public void firstRunHasAnUnprivilegedPathToElderMode(){
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=activity.get();
            click(page,"大字、听障模式与家人协助");
            assertEquals(AccessActivity.class.getName(),shadowOf(page).getNextStartedActivity().getComponent().getClassName());
            assertNull(shadowOf(app).getNextStartedService());
            activity.pause();
            try(var access=Robolectric.buildActivity(AccessActivity.class).setup()){
                click(access.get(),"长辈模式");
            }
            activity.resume();
            assertTrue(page.elder);
            assertFalse(shows(page.layout,"大字、听障模式与家人协助"));
            assertTrue(shows(page.layout,"场景与提醒设置"));
            assertTrue(findButton(page.layout,"开始监听").getMinHeight()>=page.dp(60));
            assertFalse(app.listening);
        }
    }

    @Test public void frameFinishingTimerCannotProduceAnAlertFromTheQuietPeriod(){
        start();arrange();
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            long deadline=app.events.waitingUntil();
            assertTrue(app.pauseFor(10));
            // Advance elapsed time without executing the pending Handler callback.
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(600_100));
            var frame=new SoundDetector.Result();
            frame.raw[0]=.94f;
            controller.get().handleFrame(frame,now(),new AudioDiagnostics(),-32,12);
            assertFalse(app.policy.isQuiet());
            assertEquals(deadline,app.events.waitingUntil());
            assertEquals(2,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
            HomeActivityTest.frame(controller.get(),250,Kind.KNOCK);
            assertEquals(1,app.history.snapshot().size());
        } finally{controller.destroy();}
    }

    @Test public void notificationPauseIsBoundToSessionAndStopStillEndsAllTasks(){
        permissions();
        var controller=Robolectric.buildService(ListeningService.class).create();
        var s=controller.get();
        // Test the service actions without starting the actual recorder.
        org.robolectric.util.ReflectionHelpers.setField(s,"running",true);
        org.robolectric.util.ReflectionHelpers.setField(s,"session",app.audioSession);
        start();arrange();
        long end=app.events.waitingUntil();
        Intent pause=shadowOf(Alerts.listening(app).actions[0].actionIntent).getSavedIntent();
        s.onStartCommand(pause,0,1);
        assertTrue(app.policy.isQuiet());
        assertEquals(2,app.home.count());
        Intent resume=shadowOf(Alerts.listening(app).actions[0].actionIntent).getSavedIntent();
        s.onStartCommand(new Intent(resume).putExtra("session",app.audioSession-1),0,2);
        assertTrue(app.policy.isQuiet());
        s.onStartCommand(resume,0,3);
        assertFalse(app.policy.isQuiet());
        assertEquals(end,app.events.waitingUntil());
        assertTrue(app.pauseFor(10));
        s.onStartCommand(Alerts.listeningAction(app,"STOP"),0,4);
        controller.destroy();
        assertFalse(app.listening);
        assertEquals(0,app.home.count());
        assertFalse(app.policy.isQuiet());
        assertEquals(0,app.waitRemainingMs());
    }

    @Test public void legacyVisitSurvivesPauseUntilOriginalDeadline(){
        start();
        assertTrue(app.startPlan(app.assistant.draft(VisitIntent.Goal.FAMILY,30,VisitIntent.Mode.AUTO)));
        long token=app.assistant.token(),end=app.events.waitingUntil();
        assertTrue(app.pauseFor(10));
        app.checkPause(now()+600_010);
        assertTrue(app.assistant.active());
        assertEquals(token,app.assistant.token());
        assertEquals(end,app.events.waitingUntil());
        app.tickAgents(end);
        assertFalse(app.assistant.active());
    }

    @Test public void digitalZeroBlocksNewPlansAndPostsOneFaultUntilRealInput(){
        start();
        var controller=Robolectric.buildService(ListeningService.class).create();
        var notice=new ListeningNotice(app);
        app.refreshOngoing=notice::refresh;
        try{
            for(int i=0;i<24;i++)frame(controller.get(),-105);
            assertFalse(app.blankInput);
            for(int i=0;i<20;i++)frame(controller.get(),Double.NEGATIVE_INFINITY);
            assertFalse(app.blankInput);
            frame(controller.get(),Double.NEGATIVE_INFINITY);
            assertTrue(app.blankInput);
            assertTrue(title().contains("收不到声音"));
            assertNotNull(notification(ListeningNotice.INPUT_ID));
            assertTrue(app.waitIssue().contains("空白音频"));
            assertFalse(app.startHome(app.home.draft(HomeRequest.parse("等家人和快递").items)));
            app.beginWait();
            assertEquals(0,app.waitRemainingMs());
            manager.cancel(ListeningNotice.INPUT_ID);
            for(int i=0;i<10;i++)frame(controller.get(),Double.NEGATIVE_INFINITY);
            notice.refresh();
            assertNull(notification(ListeningNotice.INPUT_ID));
            try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
                var page=activity.get();
                assertTrue(shows(page.layout,"空白音频"));
                assertFalse(shows(page.layout,"正在监听"));
                assertFalse(findButton(page.layout,"等候 30 分钟").isEnabled());
                app.saveSettings();
                idle(1700);
                assertTrue(app.blankInput);
                frame(controller.get(),-98);
                page.refresh();
                assertFalse(app.blankInput);
                assertTrue(shows(page.layout,"正在监听"));
                assertTrue(title().contains("正在本机监听"));
                arrange();
            }
        } finally{controller.destroy();}
    }

    @Test public void blankInputCannotOverridePauseOrBlockedInterruptionChannel(){
        start();
        var notice=new ListeningNotice(app);
        app.refreshOngoing=notice::refresh;
        app.setQuiet(true);
        for(int i=0;i<22;i++){idle(250);app.observeInput(now(),Double.NEGATIVE_INFINITY);}
        assertTrue(app.blankInput);
        assertNull(notification(ListeningNotice.INPUT_ID));
        manager.deleteNotificationChannel(Alerts.INTERRUPTED);
        app.setQuiet(false);
        assertTrue(title().contains("收不到声音") || title().contains("中断"));
        assertNull(notification(ListeningNotice.INPUT_ID));
    }

    @Test public void channelsCanBecomeBlockedAndRecoverWithoutLosingTheWait(){
        start();arrange();
        long end=app.events.waitingUntil();
        var notice=new ListeningNotice(app);
        app.refreshOngoing=notice::refresh;
        for(Kind k:Kind.values())manager.deleteNotificationChannel(k.name());
        notice.refresh();
        assertTrue(title().contains("被阻止"));
        assertFalse(app.activeIssue().isEmpty());
        assertEquals(2,app.home.count());
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            assertTrue(shows(activity.get().layout,"声音通知被阻止"));
            Alerts.channels(app);
            activity.get().refresh();
            notice.refresh();
            assertTrue(title().contains("正在本机监听"));
            assertEquals("",app.activeIssue());
            assertEquals(end,app.events.waitingUntil());
            manager.deleteNotificationChannel(Alerts.UNCERTAIN);
            manager.deleteNotificationChannel(Alerts.INTERRUPTED);
            activity.get().refresh();
            assertTrue(shows(activity.get().layout,"待确认铃声通知已关闭"));
            assertTrue(shows(activity.get().layout,"监听中断通知已关闭"));
            assertEquals(View.VISIBLE,findButton(activity.get().layout,"开启待确认铃声通知").getVisibility());
        }
    }

    @Test public void learningOnlyRequiresConfirmationAndLossOfPermissionCancelsTheStart(){
        permissions();
        for(Kind k:Kind.values())app.policy.setEnabled(k,false);
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=activity.get();
            click(page,"开始监听");
            assertNull(shadowOf(app).getNextStartedService());
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(shows(dialog.getWindow().getDecorView(),"没有可用的声音提醒"));
            shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(shadowOf(app).getNextStartedService());
            permissions();
            click(page,"开始监听");
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(ListeningService.class.getName(),shadowOf(app).getNextStartedService().getComponent().getClassName());
            start();
            page.refresh();
            assertTrue(shows(page.layout,"仅供声音学习"));
            assertFalse(app.startHome(app.home.draft(HomeRequest.parse("等家人").items)));
        }
    }

    @Test public void soundChannelsLoseAndRegainAccessWithoutErasingPlans(){
        start();arrange();
        long end=app.events.waitingUntil();
        for(Kind k:Kind.values())app.policy.setEnabled(k,false);
        app.saveSettings();
        assertEquals(2,app.home.count());
        assertTrue(app.activeIssue().contains("未选择关注声音"));
        try(var activity=Robolectric.buildActivity(FieldDemoActivity.class).setup()){
            var page=activity.get();
            assertFalse(findButton(page.layout,"开始新一轮").isEnabled());
            for(Kind k:Kind.values())app.policy.setEnabled(k,true);
            app.saveSettings();
            page.refresh();
            assertEquals(end,app.events.waitingUntil());
            assertEquals("",app.activeIssue());
            assertTrue(findButton(page.layout,"开始新一轮").isEnabled());
            for(int i=0;i<22;i++){idle(250);app.sessionReport.completedWindow(now());app.observeInput(now(),Double.NEGATIVE_INFINITY);}
            page.refresh();
            assertTrue(app.activeIssue().contains("空白音频"));
            assertFalse(findButton(page.layout,"开始新一轮").isEnabled());
            assertTrue(shows(page.layout,"收不到声音"));
        }
    }

    @Test public void silentModeAndBlockedStatusAreWarningsNotAssertionsOfDelivery(){
        start();
        var audio=app.getSystemService(android.media.AudioManager.class);
        audio.setRingerMode(android.media.AudioManager.RINGER_MODE_SILENT);
        var state=new ListeningHealth(app);
        assertTrue(state.detail.contains("静音"));
        assertEquals("",state.taskBlock(true,true));
        manager.deleteNotificationChannel(Alerts.STATUS);
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            assertTrue(shows(activity.get().layout,"监听状态通知已关闭"));
            click(activity.get(),"开启监听状态通知");
            assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                    shadowOf(activity.get()).getNextStartedActivity().getAction());
        }
    }

    @Test public void quickWaitRechecksPermissionAndStaleAudioAtTapTime(){
        start();
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        app.beginWait();
        assertEquals(0,app.waitRemainingMs());
        permissions();
        idle(5100);
        app.beginWait();
        assertEquals(0,app.waitRemainingMs());
        assertTrue(app.waitIssue().contains("声音处理已中断"));
        var notice=new ListeningNotice(app);
        notice.refresh();
        assertTrue(title().contains("声音处理已中断"));
        app.sessionReport.completedWindow(now());
        notice.refresh();
        assertTrue(title().contains("正在本机监听"));
        app.beginWait();
        assertTrue(app.waitRemainingMs()>0);
    }
}
