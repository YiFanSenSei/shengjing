package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.AudioManager;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Button;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class MainDashboardTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    private void listen(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        app.sessionReport.begin(SystemClock.elapsedRealtime());
        app.sessionReport.completedWindow(SystemClock.elapsedRealtime());
    }

    private static SoundLens artwork(View view){
        if(view instanceof SoundLens lens)return lens;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            SoundLens child=artwork(group.getChildAt(i));
            if(child!=null)return child;
        }
        return null;
    }

    @Test @Config(qualifiers="zh-rCN-w392dp-h815dp-port-xxhdpi")
    public void silentAndPartialNotificationWarningsKeepTheListeningHeader(){
        listen();
        AudioManager audio=app.getSystemService(AudioManager.class);
        for(boolean dark:new boolean[]{false,true}){
            audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            app.store.visual("high_contrast",dark);
            app.store.visual("opaque",true);
            try(var controller=Robolectric.buildActivity(MainActivity.class).setup()){
                var page=controller.get();
                var lens=artwork(page.layout);
                assertNotNull(lens);
                var host=lens.getParent();
                assertEquals(!dark,host instanceof FrameLayout);
                audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
                page.refresh();
                assertTrue(shows(page.layout,"正在监听"));
                assertTrue(shows(page.layout,"系统可能限制振动"));
                assertSame(host,lens.getParent());
                audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                app.getSystemService(android.app.NotificationManager.class).deleteNotificationChannel(Alerts.STATUS);
                page.refresh();
                assertTrue(shows(page.layout,"监听状态通知已关闭"));
                assertTrue(shows(page.layout,"正在监听"));
                assertSame(host,lens.getParent());
                Alerts.channels(app);
                page.refresh();
                assertFalse(shows(page.layout,"监听状态通知已关闭"));
                assertSame(host,lens.getParent());
            }
        }
    }

    // Paused vsync dispatches a frame only when the test clock advances.
    private static void advanceWing(){
        for(int i=0;i<16;i++)shadowOf(Looper.getMainLooper()).idleFor(16,TimeUnit.MILLISECONDS);
    }

    // Capture only the perch, away from the animated sun and the controls.
    private static Bitmap perch(SoundLens lens){
        int height=lens.getHeight()/3;
        var image=Bitmap.createBitmap(lens.getWidth()/2,height,
                Bitmap.Config.ARGB_8888);
        var canvas=new Canvas(image);
        canvas.translate(0,height-lens.getHeight());
        lens.draw(canvas);
        return image;
    }

    @Test @Config(qualifiers="zh-rCN-w390dp-h844dp-port-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void robinRespondsOnceToRisingLevelAndRespectsReducedMotion(){
        listen();
        var queue=shadowOf(Looper.getMainLooper());
        boolean paused=ShadowChoreographer.isPaused();
        ShadowChoreographer.setPaused(true);
        try(var ctrl=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=ctrl.get();
            queue.idleFor(500,TimeUnit.MILLISECONDS);
            var lens=artwork(page.layout);
            assertNotNull(lens);
            assertTrue(lens.getParent() instanceof FrameLayout);
            assertTrue(page.motionEnabled());
            assertTrue(lens.getLocalVisibleRect(new android.graphics.Rect()));
            app.levelListener.accept(-58);
            var resting=perch(lens);
            app.levelListener.accept(-18);
            advanceWing();
            assertFalse(resting.sameAs(perch(lens)));
            queue.idleFor(650,TimeUnit.MILLISECONDS);
            assertTrue(resting.sameAs(perch(lens)));
            // A repeated pulse during the cooldown should leave the bird at rest.
            app.levelListener.accept(-58);
            app.levelListener.accept(-18);
            advanceWing();
            assertTrue(resting.sameAs(perch(lens)));
            app.store.visual("reduce_motion",true);
            ctrl.pause().resume();
            for(int i=0;i<3;i++){
                app.sessionReport.completedWindow(SystemClock.elapsedRealtime());
                queue.idleFor(1000,TimeUnit.MILLISECONDS);
            }
            assertFalse(page.motionEnabled());
            app.levelListener.accept(-58);
            app.levelListener.accept(-18);
            advanceWing();
            assertTrue(resting.sameAs(perch(lens)));
            assertTrue(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }finally{
            ShadowChoreographer.setPaused(paused);
        }
    }

    @Test public void windowScheduleUsesLocalHoursAndLeavesNightModeIndependent(){
        for(int hour=0;hour<24;hour++){
            var expected=hour<5 || hour>=19?WindowScene.Light.MOON:
                    hour<10?WindowScene.Light.DAWN:hour<16?WindowScene.Light.DAY:WindowScene.Light.SUNSET;
            assertEquals(expected,WindowScene.Light.at(hour));
        }
        listen();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            var lens=artwork(home.layout);
            for(int hour:new int[]{9,12,18,19,5}){
                home.wallTime=()->java.time.ZonedDateTime.now().withHour(hour).toInstant().toEpochMilli();
                home.refresh();
                assertSame(lens,artwork(home.layout));
                assertFalse(home.night);
                assertTrue(app.listening);
                assertEquals("停止监听",findButton(home.layout,"停止监听").getText().toString());
            }
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void optionalHomeToolsDoNotStartTheMicrophone(){
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            assertFalse(shows(home.layout,"诊断与测试工具"));
            click(home,"设备与帮助");
            assertTrue(shows(home.layout,"检查权限与手表") || shows(home.layout,"设置权限与手表"));
            assertTrue(shows(home.layout,"连接辅助设备"));
            assertTrue(shows(home.layout,"诊断与测试工具"));
            home.refresh();
            assertTrue(shows(home.layout,"收起设备与帮助"));
            click(home,"收起设备与帮助");
            assertFalse(shows(home.layout,"连接辅助设备"));
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void staleButtonNeverReversesTheNewSession(){
        try(var controller=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=controller.get();
            Button action=findButton(page.layout,"开始监听");
            action.setPressed(true);
            listen();
            ++app.audioSession;
            page.refresh();
            assertEquals("开始监听",action.getText().toString());
            action.setPressed(false);
            action.performClick();
            assertNull(shadowOf(app).getNextStartedService());
            assertEquals("停止监听",action.getText().toString());
            ++app.audioSession;
            action.performClick();
            assertNull(shadowOf(app).getNextStartedService());
            app.listening=false;
            action.performClick();
            assertNull(shadowOf(app).getNextStartedService());
            assertEquals("开始监听",action.getText().toString());
        }
    }

    @Test public void repeatedTapsSendOneRequestAndRecoverEvenWhenServiceDoesNotRespond(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        try(var controller=Robolectric.buildActivity(MainActivity.class).setup()){
            var page=controller.get();
            Button action=findButton(page.layout,"开始监听");
            action.performClick();
            assertFalse(action.isEnabled());
            assertNull(shadowOf(app).getNextStartedService().getAction());
            action.performClick();
            listen();
            ++app.audioSession;
            shadowOf(Looper.getMainLooper()).idleFor(150,TimeUnit.MILLISECONDS);
            assertEquals("停止监听",action.getText().toString());
            action.performClick();
            assertNull(shadowOf(app).getNextStartedService());
            shadowOf(Looper.getMainLooper()).idleFor(450,TimeUnit.MILLISECONDS);
            action.performClick();
            assertEquals("STOP",shadowOf(app).getNextStartedService().getAction());
            assertFalse(action.isEnabled());
            shadowOf(Looper.getMainLooper()).idleFor(3200,TimeUnit.MILLISECONDS);
            assertTrue(action.isEnabled());
            assertEquals("停止监听",action.getText().toString());
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void setupAndComposeDoNotStartOrAuthorizeAnything(){
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            assertTrue(shows(home.layout,"一句话安排"));
            assertFalse(shows(home.layout,"等候 30 分钟"));
            assertFalse(shows(home.layout,"来访助手 · 帮我安排"));
            Button watch=findButton(home.layout,"手表");
            assertTrue(watch.getContentDescription().toString().contains("手表核对"));
            click(home,"手表");
            assertEquals(SetupActivity.class.getName(),
                    shadowOf(home).getNextStartedActivity().getComponent().getClassName());
            click(home,"一句话安排");
            Intent plan=shadowOf(home).getNextStartedActivity();
            assertEquals(HomeActivity.class.getName(),plan.getComponent().getClassName());
            assertTrue(plan.getBooleanExtra("composeHome",false));
            assertEquals(1,plan.getExtras().size());
            assertNull(plan.getData());
            assertEquals(0,app.home.count());
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void expandedToolsStayOpenUntilDismissedAndRejectStaleWaitTap(){
        listen();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            click(home,"更多来访安排");
            Button more=findButton(home.layout,"收起来访安排");
            assertEquals("已展开",more.getStateDescription());
            Button wait=findButton(home.layout,"等候 30 分钟");
            home.refresh();
            assertTrue(wait.isShown());
            assertTrue(shows(home.layout,"来访预约"));
            assertTrue(shows(home.layout,"来访助手 · 帮我安排"));
            click(home,"来访预约");
            assertEquals(AppointmentActivity.class.getName(),
                    shadowOf(home).getNextStartedActivity().getComponent().getClassName());
            click(home,"收起来访安排");
            assertEquals("已收起",more.getStateDescription());
            assertFalse(wait.isShown());
            wait.performClick();
            assertEquals(0,app.waitRemainingMs());
            assertTrue(app.listening);
        }
    }

    @Test public void aRunningWaitAlwaysProvidesAnExitAcrossProfileChanges(){
        listen();
        app.beginWait();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            assertTrue(shows(home.layout,"结束等候"));
            assertFalse(shows(home.layout,"更多来访安排"));
            page.pause();
            app.store.profile("elder");
            page.resume();
            assertTrue(shows(home.layout,"结束等候"));
            click(home,"结束等候");
            assertEquals(0,app.waitRemainingMs());
            assertFalse(shows(home.layout,"等候 30 分钟"));
            assertTrue(shows(home.layout,"来访预约"));
            assertTrue(shows(home.layout,"一句话安排"));
        }
    }

    @Test public void taskClocksFollowIndependentDeadlinesAcrossPauseEditAndFinish(){
        listen();
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
        var family=app.home.tasks().get(0);
        var clock=app.home.tasks().get(1);
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            assertTrue(shows(home.layout,"等家人 · 剩 30 分钟"));
            assertTrue(shows(home.layout,"留意闹钟或计时器 · 剩 20 分钟"));
            assertFalse(shows(home.layout,"结束等候"));
            click(home,"查看家庭任务");
            assertFalse(shadowOf(home).getNextStartedActivity().hasExtra("composeHome"));
            click(home,"暂停真实提醒");
            page.pause();
            shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
            app.sessionReport.completedWindow(SystemClock.elapsedRealtime());
            page.resume();
            assertTrue(shows(home.layout,"等家人 · 剩 29 分钟"));
            assertTrue(shows(home.layout,"留意闹钟或计时器 · 剩 19 分钟"));
            click(home,"恢复真实提醒");
            long now=SystemClock.elapsedRealtime();
            assertTrue(app.home.apply(app.home.adjust(family,-5,Mode.AUTO,now),now));
            home.refresh();
            assertTrue(shows(home.layout,"等家人 · 剩 24 分钟"));
            assertTrue(shows(home.layout,"留意闹钟或计时器 · 剩 19 分钟"));
            app.stopHome(family.id);
            home.refresh();
            assertFalse(shows(home.layout,"等家人 · 剩"));
            assertTrue(shows(home.layout,"留意闹钟或计时器 · 剩 19 分钟"));
            app.stopHome(clock.id);
            home.refresh();
            assertFalse(shows(home.layout,"· 剩 "));
            click(home,"一句话安排");
            var plan=shadowOf(home).getNextStartedActivity();
            try(var activity=Robolectric.buildActivity(HomeActivity.class,plan).setup()){
                assertNotNull(HomeActivityTest.input(activity.get().layout));
                assertEquals(0,app.home.count());
            }
        }
    }

    @Test public void pressedPauseStaysStillUntilReleasedDuringANewReminder(){
        listen();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            var pause=findButton(home.layout,"暂停真实提醒");
            pause.setPressed(true);
            Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert);
            home.refresh();
            assertFalse(shows(home.layout,"已看到"));
            pause.setPressed(false);
            home.refresh();
            assertTrue(shows(home.layout,"已看到"));
            assertTrue(shows(home.layout,"今天 "));
            assertTrue(shows(home.layout,"已请求通知"));
            assertEquals(1,app.history.snapshot().size());
        }
    }

    @Test public void reminderKeepsItsTimeAcrossMidnightAndLeavesTheTopAfterFiveMinutes(){
        long midnight=java.time.LocalDate.of(2026,1,2).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            app.latestId=app.history.add(app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert,
                    midnight-60_000,org.shengjing.core.EventHistory.Delivery.REQUESTED).id;
            app.saveHistory();
            home.wallTime=()->midnight-5_000;
            home.refresh();
            assertTrue(shows(home.layout,"今天 23:59"));
            home.wallTime=()->midnight+1;
            home.refresh();
            assertTrue(shows(home.layout,"昨天 23:59"));
            assertTrue(shows(home.layout,"已看到"));
            home.wallTime=()->midnight+240_001;
            home.refresh();
            assertFalse(shows(home.layout,"已看到"));
            assertTrue(shows(home.layout,"待反馈的真实提醒（1 条）"));
        }
    }

    @Test public void reviewComesBeforeHandoffAndOnlyTheAssistantCanChangeTheReminder(){
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        String suggestion="剩下的来访也只提醒一次？";
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            var home=page.get();
            assertTrue(app.startHome(app.home.draft(java.util.Arrays.asList(
                    new Item(Goal.FAMILY,2,true,Mode.ONCE),new Item(Goal.DELIVERY,20,true,Mode.RECHECK)))));
            var family=app.home.tasks().get(0);
            HomeActivityTest.frame(service.get(),500,Policy.Kind.KNOCK);
            home.refresh();
            assertTrue(shows(home.layout,"核对家庭任务"));
            assertFalse(shows(home.layout,suggestion));
            assertTrue(app.answerHome(family.id,app.latestId,true));
            home.refresh();
            assertTrue(shows(home.layout,suggestion));
            assertFalse(shows(home.layout,"核对提醒方式"));
            click(home,"查看本轮建议");
            Intent view=shadowOf(home).getNextStartedActivity();
            assertFalse(view.hasExtra("composeHome"));
            try(var board=Robolectric.buildActivity(HomeActivity.class,view).setup()){
                assertTrue(shows(board.get().layout,"核对提醒方式"));
                assertEquals(Mode.RECHECK,app.home.shared());
            }
            app.policy.setLessFrequent(app.policy.getScene(),Policy.Kind.KNOCK,true);
            app.policy.setLessFrequent(app.policy.getScene(),Policy.Kind.DOORBELL,true);
            home.refresh();
            assertFalse(shows(home.layout,suggestion));
            assertEquals(Mode.RECHECK,app.home.shared());
        } finally { service.destroy(); }
    }
}
