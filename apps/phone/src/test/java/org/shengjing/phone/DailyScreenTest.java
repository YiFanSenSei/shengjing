package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.content.res.Configuration;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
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
public class DailyScreenTest {
    private final App app=(App) RuntimeEnvironment.getApplication();

    @Test public void privacyControlsDescribeRealDataAndOpenSettings() {
        try (var page=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity home=page.get();
            findButton(home.layout,"隐私与数据管理").performClick();
            var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            View body=dialog.getWindow().getDecorView();
            assertTrue(PlanPanelTest.shows(body,"停止监听"));
            assertTrue(PlanPanelTest.shows(body,"最近 100 条"));
            assertTrue(PlanPanelTest.shows(body,"单独删除"));
            assertEquals(BuildConfig.CLOUD_PLANS,PlanPanelTest.shows(body,"无法撤回"));
            assertEquals(BuildConfig.CLOUD_PLANS,PlanPanelTest.shows(body,"DeepSeek"));
            boolean manual=BuildConfig.CLOUD_PLANS && !AppFiling.read(home).direct();
            assertEquals(manual,PlanPanelTest.shows(body,"校内模型服务"));
            assertEquals(manual && BuildConfig.DEBUG,PlanPanelTest.shows(body,"忘记电脑配对"));
            assertNotNull(findButton(body,"管理提醒记录"));
            assertNotNull(findButton(body,"管理声音特征"));
            assertNotNull(findButton(body,"查看家庭助手与习惯"));
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
            findButton(body,"管理系统权限").performClick();
            var intent=shadowOf(home).getNextStartedActivity();
            assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,intent.getAction());
            assertEquals("package:"+home.getPackageName(),intent.getDataString());
            dialog.dismiss();
        }
    }

    @Test public void meterIsForegroundOnlyAndAppearanceDoesNotChangeListening() {
        assertNull(app.levelListener);
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()) {
            assertNotNull(app.levelListener);
            page.pause();
            assertNull(app.levelListener);
            app.store.visual("reduce_motion",true);
            app.store.visual("opaque",true);
            page.resume();
            assertNotNull(app.levelListener);
            assertTrue(page.get().solid);
            assertFalse(page.get().motionEnabled());
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }
        assertNull(app.levelListener);
    }

    @Test public void waitingRequiresAnActiveVisitChannelAndCanBeCancelled() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            Button wait=findButton(home.layout,"等候 30 分钟");
            assertFalse(wait.isShown());
            HomeActivityTest.click(home,"更多来访安排");
            assertTrue(wait.isShown());
            assertFalse(wait.isEnabled());
            app.listening=true;
            app.sessionReport.begin(SystemClock.elapsedRealtime());
            app.policy.setEnabled(Policy.Kind.KNOCK,false);
            app.policy.setEnabled(Policy.Kind.DOORBELL,false);
            home.refresh();
            assertFalse(wait.isEnabled());
            app.policy.setEnabled(Policy.Kind.DOORBELL,true);
            app.policy.setQuiet(true);
            home.refresh();
            assertFalse(wait.isEnabled());
            app.policy.setQuiet(false);
            home.refresh();
            assertTrue(wait.isEnabled());
            wait.performClick();
            assertTrue(app.waitRemainingMs()>29*60_000L);
            assertTrue(app.waitRemainingMs()<=30*60_000L);
            assertTrue(findButton(home.layout,"结束等候").isShown());
            findButton(home.layout,"结束等候").performClick();
            assertEquals(0,app.waitRemainingMs());
            assertTrue(app.listening);
            assertFalse(app.policy.isEnabled(Policy.Kind.KNOCK));
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void rapidSecondTapOnClosingReminderDoesNotStopListening(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert);
        long id=app.latestId;
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            findButton(home.layout,"已看到").performClick();
            var looper=shadowOf(Looper.getMainLooper());
            looper.idle();
            home.refresh();
            assertEquals(EventHistory.Feedback.ACK,app.history.find(id).feedback);
            Button stop=findButton(home.layout,"停止监听");
            stop.performClick();
            assertNull(shadowOf(app).getNextStartedService());
            looper.idleFor(android.view.ViewConfiguration.getDoubleTapTimeout()+1,
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            stop.performClick();
            assertEquals("STOP",shadowOf(app).getNextStartedService().getAction());
        }
    }

    @Test public void oneTapConfirmsDisplayedReminderEvenWhenNextEventHasArrived() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert);
        long first=app.latestId;
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            Button ack=findButton(home.layout,"已看到");
            assertEquals(View.VISIBLE,ack.getVisibility());
            ack.setPressed(true);
            Alerts.show(app,app.policy.observe(Policy.Kind.ALARM,.9f,2000).alert);
            home.refresh();
            ack.setPressed(false);
            long second=app.latestId;
            ack.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(EventHistory.Feedback.ACK,app.history.find(first).feedback);
            assertEquals(EventHistory.Feedback.PENDING,app.history.find(second).feedback);
            home.refresh();
            assertEquals(View.VISIBLE,ack.getVisibility());
            ack.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            home.refresh();
            assertEquals(View.GONE,ack.getVisibility());
        }
    }

    @Test public void twoRealRemindersSurviveATestAndCanBeReadIndividually() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert);
        long door=app.latestId;
        Alerts.show(app,app.policy.observe(Policy.Kind.ALARM,.9f,2000).alert);
        long alarm=app.latestId;
        Alerts.show(app,app.policy.simulate(Policy.Kind.DOORBELL,3000));
        long test=app.latestId;
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            Button list=findButton(home.layout,"待反馈的真实提醒（2 条）");
            assertEquals(View.VISIBLE,list.getVisibility());
            list.performClick();
            var intent=shadowOf(home).getNextStartedActivity();
            assertTrue(intent.getBooleanExtra(HistoryActivity.PENDING_ONLY,false));
            try(var screen=Robolectric.buildActivity(HistoryActivity.class,intent).setup()){
                var pageBody=screen.get().layout;
                assertTrue(((android.widget.CheckBox)findButton(pageBody,"只看待反馈的真实提醒")).isChecked());
                assertEquals(View.GONE,findButton(pageBody,"清空全部提醒记录").getVisibility());
                assertFalse(PlanPanelTest.shows(pageBody,"测试提醒 · "));
                assertNotNull(findButton(pageBody,"已看到"));
            }
            Button ack=findButton(home.layout,"已看到");
            ack.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            home.refresh();
            assertEquals(EventHistory.Feedback.ACK,app.history.find(alarm).feedback);
            assertEquals(EventHistory.Feedback.PENDING,app.history.find(door).feedback);
            assertEquals(View.VISIBLE,ack.getVisibility());
            findButton(home.layout,"查看这条提醒").performClick();
            assertEquals(door,shadowOf(home).getNextStartedActivity().getLongExtra("eventId",-1));
            ack.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            home.refresh();
            assertEquals(EventHistory.Feedback.ACK,app.history.find(door).feedback);
            assertEquals(EventHistory.Feedback.PENDING,app.history.find(test).feedback);
            assertEquals(View.GONE,ack.getVisibility());
            assertEquals(View.GONE,list.getVisibility());
        }
    }

    @Test public void oldPendingEntriesStayInHistoryWithoutCoveringTheMonitor() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        // Stored events use wall time. Advancing the main looper only changes uptime.
        long sixMinutesAgo=System.currentTimeMillis()-6*60_000L;
        app.latestId=app.history.add(app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert,
                sixMinutesAgo,EventHistory.Delivery.REQUESTED).id;
        app.saveHistory();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            assertEquals(View.GONE,findButton(page.get().layout,"已看到").getVisibility());
            assertEquals(View.VISIBLE,findButton(page.get().layout,"待反馈的真实提醒（1 条）").getVisibility());
            assertEquals(EventHistory.Feedback.PENDING,app.history.find(app.latestId).feedback);
            Alerts.show(app,app.policy.observe(Policy.Kind.ALARM,.9f,2000).alert);
            page.get().refresh();
            assertEquals(View.VISIBLE,findButton(page.get().layout,"已看到").getVisibility());
            assertEquals(View.VISIBLE,findButton(page.get().layout,"待反馈的真实提醒（2 条）").getVisibility());
        }
    }

    @Test public void placementAdviceIsLocalAndDoesNotStartOrFinishAWait() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        app.status="正在本机监听";
        long start=SystemClock.elapsedRealtime();
        app.sessionReport.begin(start);
        app.beginWait();
        long token=app.events.waitId();
        for(int i=0;i<=48;i++){
            if(i>0)shadowOf(Looper.getMainLooper()).idleFor(250,java.util.concurrent.TimeUnit.MILLISECONDS);
            long now=SystemClock.elapsedRealtime();
            app.sessionReport.completedWindow(now);
            app.conditions.observe(now,-22);
        }
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            Button hide=findButton(home.layout,"收起这次建议");
            assertTrue(hide.isShown());
            assertTrue(PlanPanelTest.shows(home.layout,"手机放近门口"));
            hide.performClick();
            assertFalse(hide.isShown());
            assertEquals(token,app.events.waitId());
            assertTrue(app.waitRemainingMs()>0);
            assertTrue(app.history.snapshot().isEmpty());
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void recheckSurfacesThePromptAndNeverStartsAnotherService() {
        app.listening=true;
        app.featuresAvailable=true;
        float[] vector=new float[org.shengjing.core.HomeSounds.SIZE];
        vector[0]=1;
        for(int i=0;i<3;i++) {
            long at=5000L*i;
            assertTrue(app.sounds.begin(Policy.Kind.DOORBELL,at));
            app.sounds.observe(at+1100,new float[]{0,.4f,0,0,0,0},vector);
            app.sounds.finishIfDue(at+4000);
        }
        app.sounds.save();
        try (var page=Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var screen=page.get();
            Button check=findButton(screen.layout,"核对门铃 · 4 秒");
            assertEquals(View.VISIBLE,check.getVisibility());
            check.performClick();
            assertTrue(app.sounds.checking());
            assertEquals(View.GONE,findButton(screen.layout,"保存这三次示例").getVisibility());
            findButton(screen.layout,"取消核对").performClick();
            assertTrue(app.sounds.has(Policy.Kind.DOORBELL));
            assertFalse(app.sounds.checking());
            check.performClick();
            page.pause();
            assertFalse(app.sounds.checking());
            assertTrue(app.listening);
            assertTrue(app.history.snapshot().isEmpty());
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void dailyControlsLeadToToolsWithoutOpeningTheMicrophone(){
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            assertNull(findButton(home.layout,"现场演示与锁屏核对"));
            findButton(home.layout,"学习家里的声音").performClick();
            assertEquals(SoundLearningActivity.class.getName(),shadowOf(home).getNextStartedActivity().getComponent().getClassName());
            findButton(home.layout,"连接辅助设备").performClick();
            assertEquals(CompanionActivity.class.getName(),shadowOf(home).getNextStartedActivity().getComponent().getClassName());
            assertNull(shadowOf(app).getNextStartedService());
        }
        try(var page=Robolectric.buildActivity(DiagnosticsActivity.class).setup()){
            DiagnosticsActivity diagnostics=page.get();
            findButton(diagnostics.layout,"现场演示与锁屏核对").performClick();
            assertEquals(FieldDemoActivity.class.getName(),shadowOf(diagnostics).getNextStartedActivity().getComponent().getClassName());
        }
    }

    @Test public void vibrationDescriptionShowsPulsesButNeverCountsPauses() {
        assertEquals("短振、短振",SetupActivity.vibrationDescription(new long[]{0,180,100,180}));
        assertEquals("长振、短振",SetupActivity.vibrationDescription(new long[]{0,400,150,200}));
        assertEquals("系统设定的振动",SetupActivity.vibrationDescription(null));
    }

    @Test public void firstStartDirectsToSetupBeforeStartingTheMicrophone() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        try (var screen=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity home=screen.get();
            findButton(home.layout,"开始监听").performClick();
            var intent=shadowOf(home).getNextStartedActivity();
            assertEquals(SetupActivity.class.getName(),intent.getComponent().getClassName());
            assertTrue(intent.getBooleanExtra(SetupActivity.START_REQUEST,false));
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void permissionsReturnToPendingStartWithoutOpeningTheMicAutomatically() {
        var intent=new android.content.Intent(app,SetupActivity.class).putExtra(SetupActivity.START_REQUEST,true);
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        try(var screen=Robolectric.buildActivity(SetupActivity.class,intent).setup()){
            SetupActivity setup=screen.get();
            Button start=findButton(setup.layout,"权限就绪，开始监听");
            assertEquals(View.GONE,start.getVisibility());
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
            setup.refresh();
            assertEquals(View.VISIBLE,start.getVisibility());
            assertNull(shadowOf(app).getNextStartedService());
            start.performClick();
            assertEquals(ListeningService.class.getName(),shadowOf(app).getNextStartedService().getComponent().getClassName());
            assertTrue(setup.isFinishing());
        }
        try(var screen=Robolectric.buildActivity(SetupActivity.class).setup()){
            assertNull(findButton(screen.get().layout,"权限就绪，开始监听"));
        }
    }

    @Test public void channelHelpTracksSelectedSceneAndEnabledSounds() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        var manager=app.getSystemService(android.app.NotificationManager.class);
        manager.deleteNotificationChannel("study_knock");
        app.policy.setScene(org.shengjing.core.Policy.Scene.STUDY);
        try(var screen=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=screen.get();
            Button fix=findButton(home.layout,"敲门通知已关闭，去设置");
            assertEquals(View.VISIBLE,fix.getVisibility());
            fix.performClick();
            assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                shadowOf(home).getNextStartedActivity().getAction());
            app.policy.setEnabled(org.shengjing.core.Policy.Kind.KNOCK,false);
            home.refresh();
            assertEquals(View.GONE,fix.getVisibility());
            app.policy.setEnabled(org.shengjing.core.Policy.Kind.KNOCK,true);
            app.policy.setScene(org.shengjing.core.Policy.Scene.HOME);
            home.refresh();
            assertEquals(View.GONE,fix.getVisibility());
        }
    }

    @Test public void confirmingAWatchTestRequiresAnAvailableRecordAndExplicitTap() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        try (var screen=Robolectric.buildActivity(SetupActivity.class).setup()) {
            SetupActivity setup=screen.get();
            Button confirm=findButton(setup.layout,"我在手表上看到了");
            Button send=findButton(setup.layout,"发送手表测试提醒");
            assertEquals(View.GONE,confirm.getVisibility());
            send.performClick();
            assertEquals(View.VISIBLE,confirm.getVisibility());
            assertEquals(0,app.store.watchConfirmedAt());
            app.clearHistory();
            confirm.performClick();
            assertEquals(0,app.store.watchConfirmedAt());
            send.performClick();
            confirm.performClick();
            assertTrue(new LocalStore(app).watchConfirmedAt()>0);
            assertEquals(View.GONE,confirm.getVisibility());
        }
    }

    @Test public void deniedNotificationsCannotCreateAConfirmableWatchTest() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        try (var screen=Robolectric.buildActivity(SetupActivity.class).setup()) {
            SetupActivity setup=screen.get();
            findButton(setup.layout,"发送手表测试提醒").performClick();
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(View.GONE,findButton(setup.layout,"我在手表上看到了").getVisibility());
        }
    }

    @Test public void smallScreenWithDoubleFontCanScrollToTheLastControl() {
        try (var screen=Robolectric.buildActivity(MainActivity.class).setup()) {
            Configuration large=new Configuration(screen.get().getResources().getConfiguration());
            large.fontScale=2f;
            screen.configurationChange(large);
            MainActivity home=screen.get();
            ScrollView scroll=(ScrollView) home.layout.getParent();
            int width=home.dp(320), height=home.dp(600);
            scroll.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            scroll.layout(0,0,width,height);
            assertEquals(2f,home.getResources().getConfiguration().fontScale,0.01f);
            assertTrue(home.layout.getHeight()>height);
            Button last=findButton(home.layout,"诊断与测试工具");
            assertTrue(last.getHeight()>=home.dp(48));
            assertTrue(last.getLayout().getHeight()<=last.getHeight()-last.getCompoundPaddingTop()-last.getCompoundPaddingBottom());
            scroll.scrollTo(0,last.getBottom()-height+scroll.getPaddingBottom());
            assertTrue(scroll.getScrollY()>0);
            assertTrue(last.getBottom()<=scroll.getScrollY()+height-scroll.getPaddingBottom());
        }
    }
}
