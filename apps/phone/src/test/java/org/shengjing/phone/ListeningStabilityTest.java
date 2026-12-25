package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.ListeningSession.State.*;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.HomeRequest;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ListeningStabilityTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final ListeningSession session=app.sessionReport;
    private static long now(){return SystemClock.elapsedRealtime();}
    private void permissions(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
    }
    private void start(ListeningService service){
        permissions();
        app.listening=true;
        ReflectionHelpers.setField(service,"session",app.audioSession);
        ReflectionHelpers.setField(service,"running",true);
        var notice=new ListeningNotice(app);
        ReflectionHelpers.setField(service,"notice",notice);
        app.refreshOngoing=notice::refresh;
        session.begin(now());
        session.completedWindow(now());
        session.inputReady(now());
    }
    private Notification notification(){
        for(var status:app.getSystemService(NotificationManager.class).getActiveNotifications())
            if(status.getId()==Alerts.SERVICE_ID)return status.getNotification();
        throw new AssertionError("Missing foreground notice");
    }
    private String title(){return notification().extras.getString(Notification.EXTRA_TITLE);}
    private Notification warning(){
        for(var item:app.getSystemService(NotificationManager.class).getActiveNotifications())
            if(item.getId()==ListeningNotice.INPUT_ID)return item.getNotification();
        return null;
    }
    private void frame(ListeningService s,long lag,double db,SoundDetector.Skip skip){
        SystemClock.sleep(250);
        SoundDetector.Result frame=new SoundDetector.Result();
        frame.skip=skip;
        s.handleFrame(frame,now()-lag,new AudioDiagnostics(),db,8);
    }

    @Test public void recoveryBlocksNewTasksButKeepsExistingDeadlinesAndRequiresFreshAudio(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        var service=controller.get();
        try{
            start(service);
            assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
            long end=app.events.waitingUntil(), waitId=app.events.waitId();
            service.recovering(INPUT,1,now());
            assertEquals("知更 · 正在恢复收音",title());
            assertTrue(notification().extras.getString(Notification.EXTRA_TEXT).contains("第 1 次重试"));
            assertTrue(app.waitIssue().contains("正在恢复收音"));
            assertTrue(new ListeningHealth(app).stalled);
            assertTrue(app.activeIssue().contains("任务仍按原时间到期"));
            assertFalse(app.startHome(app.home.draft(HomeRequest.parse("等快递20分钟").items)));
            try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
                assertTrue(PlanPanelTest.shows(page.get().layout,"正在恢复收音"));
            }
            frame(service,1100,-48,SoundDetector.Skip.NONE);
            frame(service,0,Double.NEGATIVE_INFINITY,SoundDetector.Skip.ZERO);
            assertTrue(session.recovering());
            assertEquals(0,session.meter.recovered);
            service.recovering(MICROPHONE,2,now());
            assertTrue(notification().extras.getString(Notification.EXTRA_TEXT).contains("第 2 次重试"));
            frame(service,0,-100,SoundDetector.Skip.NONE);
            assertFalse(session.recovering());
            assertFalse(title().contains("恢复收音"));
            assertFalse(new ListeningHealth(app).stalled);
            assertEquals(2,app.home.count());
            assertEquals(waitId,app.events.waitId());
            assertEquals(end,app.events.waitingUntil());
            assertEquals(2,session.meter.retries);
            assertEquals(1,session.meter.recovered);
            assertTrue(session.meter.recoveryMs>=750);
            assertTrue(app.history.snapshot().isEmpty());
        } finally {controller.destroy();}
    }

    @Test public void recoveringWhilePausedDoesNotResumeAlertsOrPostponeTheWait(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        var service=controller.get();
        try{
            start(service);
            app.beginWait();
            long end=app.events.waitingUntil();
            assertTrue(end>now());
            assertTrue(app.pauseFor(10));
            service.recovering(INPUT,1,now());
            assertTrue(title().contains("提醒已暂停"));
            assertTrue(notification().extras.getString(Notification.EXTRA_TEXT).contains("正在恢复收音"));
            frame(service,0,-46,SoundDetector.Skip.PAUSED);
            assertFalse(session.recovering());
            assertTrue(app.policy.isQuiet());
            assertEquals(end,app.events.waitingUntil());
            assertEquals(1,session.meter.paused);
            assertEquals(0,session.meter.frames);
            assertTrue(app.history.snapshot().isEmpty());
        } finally {controller.destroy();}
    }

    @Test public void userStopDuringRecoveryLeavesOnlyAggregateCountsAndNoPendingRestart(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        var service=controller.get();
        start(service);
        long token=app.audioSession;
        service.recovering(INPUT,1,now());
        service.onStartCommand(Alerts.listeningAction(app,"STOP").putExtra("session",token-1),0,2);
        assertTrue((Boolean)ReflectionHelpers.getField(service,"running"));
        service.onStartCommand(Alerts.listeningAction(app,"STOP"),0,3);
        assertFalse((Boolean)ReflectionHelpers.getField(service,"running"));
        service.onStartCommand(new Intent(),0,4);
        assertEquals(token,app.audioSession);
        controller.destroy();
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.HOURS);
        assertFalse(app.listening);
        assertNull(shadowOf(app).getNextStartedService());
        var restored=new ListeningSession(app);
        assertEquals(STOPPED,restored.state);
        assertFalse(restored.recovering());
        assertTrue(restored.performance().contains("收音重试 1 次，恢复输入 0 次"));
        var saved=app.getSharedPreferences("listening_session",0).getAll();
        assertEquals(java.util.Set.of("windows","elapsedMs","state","lastWindowMs","largestGapMs","metrics"),
                saved.keySet());
        restored.begin(now());
        assertFalse(restored.performance().contains("收音重试"));
    }

    @Test public void systemMuteEndsTheRunAndUnmutingCannotReopenIt() throws Exception {
        permissions();
        AudioManager audio=app.getSystemService(AudioManager.class);
        audio.setMicrophoneMute(true);
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            controller.get().onStartCommand(new Intent(),0,1);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
            while(session.state==RUNNING && System.nanoTime()<deadline){
                Thread.sleep(10);
                shadowOf(Looper.getMainLooper()).idle();
            }
            assertEquals(SILENCED,session.state);
            assertEquals(0,session.meter.retries);
        } finally {
            controller.destroy();
            audio.setMicrophoneMute(false);
        }
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.MINUTES);
        assertFalse(app.listening);
        assertNull(shadowOf(app).getNextStartedService());
        assertEquals(SILENCED,new ListeningSession(app).state);
    }

    @Test public void nullReplayedAndUnknownCommandsNeverStartAnInput(){
        permissions();
        long prior=app.audioSession;
        for(int i=0;i<4;i++){
            var controller=Robolectric.buildService(ListeningService.class).create();
            try{
                Intent intent=i==0?null:i==1?new Intent("UNEXPECTED"):new Intent();
                int flags=i==2?Service.START_FLAG_RETRY:i==3?Service.START_FLAG_REDELIVERY:0;
                assertEquals(Service.START_NOT_STICKY,controller.get().onStartCommand(intent,flags,i+1));
                assertEquals(prior,app.audioSession);
                assertFalse(app.listening);
                assertEquals(NONE,session.state);
                assertTrue(shadowOf(controller.get()).isStoppedBySelf());
            } finally {controller.destroy();}
        }
    }

    @Test public void onlyHealthyIdleListeningUsesTheLongerNoticeInterval(){
        permissions();
        app.listening=true;
        session.begin(now());
        var notice=new ListeningNotice(app);
        assertEquals(2000,notice.nextCheckMs(now()));
        session.completedWindow(now());
        assertEquals(5000,notice.nextCheckMs(now()));
        assertEquals(2000,notice.nextCheckMs(now()+1001));
        app.setQuiet(true);
        assertEquals(2000,notice.nextCheckMs(now()));
        app.setQuiet(false);
        assertEquals(5000,notice.nextCheckMs(now()));
        app.beginWait();
        assertEquals(2000,notice.nextCheckMs(now()));
        app.endWait();
        assertEquals(5000,notice.nextCheckMs(now()));
        session.retry(INPUT,1,now());
        assertEquals(2000,notice.nextCheckMs(now()));
    }

    @Test public void blankStartupCannotArmAWaitBeforeTheFirstRealInput(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            start(controller.get());
            session.begin(now());
            frame(controller.get(),0,Double.NEGATIVE_INFINITY,SoundDetector.Skip.ZERO);
            assertEquals(1,session.windows);
            assertTrue(session.awaitingSignal());
            assertTrue(session.summary(now()).startsWith("正在等待声音输入"));
            assertTrue(title().contains("正在等待声音输入"));
            assertTrue(app.waitIssue().contains("空白音频"));
            app.beginWait();
            assertEquals(0,app.waitRemainingMs());
            assertNull(warning());
            frame(controller.get(),1100,-58,SoundDetector.Skip.NONE);
            assertTrue(session.awaitingSignal());
            frame(controller.get(),0,-90,SoundDetector.Skip.NONE);
            assertFalse(session.awaitingSignal());
            assertEquals("",app.waitIssue());
            assertFalse(title().contains("等待声音输入"));
            assertNull(warning());
        }finally{controller.destroy();}
    }

    @Test public void sustainedStallWarnsOnLockScreenAndOnlyRealInputClearsTheWarning(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            start(controller.get());
            app.beginWait();
            long end=app.events.waitingUntil(), waitId=app.events.waitId();
            Runnable monitor=ReflectionHelpers.getField(controller.get(),"healthCheck");
            SystemClock.sleep(ListeningNotice.OUTAGE_MS-1);
            monitor.run();
            assertTrue(title().contains("声音处理已中断"));
            assertTrue(session.summary(now()).startsWith("声音处理已中断"));
            assertNull(warning());
            SystemClock.sleep(1);
            monitor.run();
            assertNotNull(warning());
            assertEquals(Alerts.INTERRUPTED,warning().getChannelId());
            assertEquals(Notification.VISIBILITY_PRIVATE,warning().visibility);
            assertTrue(warning().extras.getString(Notification.EXTRA_TEXT).contains("回到首页"));
            assertEquals(MainActivity.class.getName(),
                    shadowOf(warning().contentIntent).getSavedIntent().getComponent().getClassName());
            frame(controller.get(),1300,-32,SoundDetector.Skip.NONE);
            frame(controller.get(),0,Double.NEGATIVE_INFINITY,SoundDetector.Skip.ZERO);
            app.refreshOngoing.run();
            assertNotNull(warning());
            assertTrue(new ListeningHealth(app).stalled);
            assertTrue(app.waitIssue().contains("等待声音输入"));
            frame(controller.get(),0,-99,SoundDetector.Skip.NONE);
            assertNull(warning());
            assertFalse(new ListeningHealth(app).stalled);
            assertEquals(waitId,app.events.waitId());
            assertEquals(end,app.events.waitingUntil());
            assertEquals(0,session.meter.retries);
            assertTrue(app.history.snapshot().isEmpty());
            assertNull(shadowOf(app).getNextStartedService());
        }finally{controller.destroy();}
    }

    @Test public void pauseAndChannelChangesDoNotRepeatOneContinuousOutage(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            start(controller.get());
            assertTrue(app.pauseFor(10));
            SystemClock.sleep(ListeningNotice.OUTAGE_MS);
            app.refreshOngoing.run();
            assertNull(warning());
            assertTrue(title().contains("提醒已暂停"));
            String detail=notification().extras.getString(Notification.EXTRA_TEXT);
            assertTrue(detail.contains("声音处理已中断"));
            assertFalse(detail.contains("仍在收音"));
            NotificationManager manager=app.getSystemService(NotificationManager.class);
            manager.deleteNotificationChannel(Alerts.INTERRUPTED);
            app.setQuiet(false);
            assertNull(warning());
            Alerts.channels(app);
            app.refreshOngoing.run();
            assertNotNull(warning());
            app.setQuiet(true);
            assertNull(warning());
            SystemClock.sleep(61_000);
            app.setQuiet(false);
            assertNull(warning());
            frame(controller.get(),0,-65,SoundDetector.Skip.NONE);
            SystemClock.sleep(ListeningNotice.OUTAGE_MS);
            app.refreshOngoing.run();
            assertNotNull(warning());
            manager.cancel(ListeningNotice.INPUT_ID);
            SystemClock.sleep(61_000);
            app.refreshOngoing.run();
            assertNull(warning());
        }finally{controller.destroy();}
    }

    @Test public void lockedScreenOutageDoesNotExtendOrReviveAHouseholdPlan(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            start(controller.get());
            assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
            Runnable monitor=ReflectionHelpers.getField(controller.get(),"healthCheck");
            SystemClock.sleep(20*60_000+1);
            monitor.run();
            assertNotNull(warning());
            assertEquals(1,app.home.count());
            assertTrue(app.home.has(HomeRequest.Goal.FAMILY));
            SystemClock.sleep(10*60_000);
            monitor.run();
            assertEquals(0,app.home.count());
            assertFalse(app.events.isWaiting(now()));
            frame(controller.get(),0,-35,SoundDetector.Skip.NONE);
            assertEquals(0,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
            assertNull(warning());
        }finally{controller.destroy();}
    }

    @Test public void separateOutagesRespectTheMinuteLimitAndStopWithdrawsTheNotice(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        try{
            start(controller.get());
            SystemClock.sleep(ListeningNotice.OUTAGE_MS);
            app.refreshOngoing.run();
            assertNotNull(warning());
            long first=now();
            frame(controller.get(),0,-78,SoundDetector.Skip.NONE);
            assertNull(warning());
            SystemClock.sleep(first+59_999-now());
            app.refreshOngoing.run();
            assertNull(warning());
            SystemClock.sleep(1);
            app.refreshOngoing.run();
            assertNotNull(warning());
            controller.get().onStartCommand(Alerts.listeningAction(app,"STOP"),0,1);
        }finally{controller.destroy();}
        assertNull(warning());
        assertFalse(app.listening);
        assertEquals(STOPPED,session.state);
    }

    @Test public void oldPauseButtonsCannotUndoANewerTimedPauseButStopAlwaysWorks(){
        var controller=Robolectric.buildService(ListeningService.class).create();
        ListeningService service=controller.get();
        try{
            start(service);
            app.refreshOngoing.run();
            var oldPause=notification().actions[0].actionIntent;
            var originalStop=notification().actions[1].actionIntent;
            service.onStartCommand(shadowOf(oldPause).getSavedIntent(),0,1);
            assertTrue(app.policy.isQuiet());
            var oldResume=notification().actions[0].actionIntent;
            app.setQuiet(false);
            assertNotEquals(oldPause,notification().actions[0].actionIntent);
            service.onStartCommand(shadowOf(oldPause).getSavedIntent(),0,2);
            assertFalse(app.policy.isQuiet());
            assertTrue(app.pauseFor(10));
            assertNotEquals(oldResume,notification().actions[0].actionIntent);
            service.onStartCommand(shadowOf(oldResume).getSavedIntent(),0,3);
            assertTrue(app.policy.isQuiet());
            assertFalse(app.pauseLabel().isEmpty());
            service.onStartCommand(shadowOf(originalStop).getSavedIntent(),0,4);
            assertFalse((Boolean)ReflectionHelpers.getField(service,"running"));
        }finally{controller.destroy();}
        assertEquals(STOPPED,session.state);
        assertFalse(app.policy.isQuiet());
    }

    @Test public void setupSeparatesPermissionFromSystemMuteAndDoesNotStartOnUnmute(){
        permissions();
        AudioManager audio=app.getSystemService(AudioManager.class);
        audio.setMicrophoneMute(true);
        var intent=new Intent(app,SetupActivity.class).putExtra(SetupActivity.START_REQUEST,true);
        try(var screen=Robolectric.buildActivity(SetupActivity.class,intent).setup()){
            SetupActivity page=screen.get();
            android.widget.TextView status=ReflectionHelpers.getField(page,"permissionStatus");
            assertEquals(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE,status.getAccessibilityLiveRegion());
            assertTrue(status.getText().toString().contains("麦克风权限：已允许"));
            assertTrue(status.getText().toString().contains("系统已将麦克风静音"));
            var button=PreferenceFlowTest.findButton(page.layout,"权限就绪，开始监听");
            assertFalse(button.isShown());
            audio.setMicrophoneMute(false);
            page.refresh();
            assertFalse(status.getText().toString().contains("静音"));
            assertTrue(button.isShown());
            assertNull(shadowOf(app).getNextStartedService());
        }finally{audio.setMicrophoneMute(false);}
    }
}
