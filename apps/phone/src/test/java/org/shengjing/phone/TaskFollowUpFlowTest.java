package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class TaskFollowUpFlowTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    private void seed(String text) {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse(text).items)));
    }

    private static void enter(HomeActivity s,String text) {
        s.plannerExecutor=job->{throw new AssertionError("unexpected network call");};
        input(s.layout).setText(text);
        click(s,"生成家庭计划");
    }

    @Test public void walkthroughKeepsTheOriginalWaitAndOnlyCompletesTheChosenVisitor() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            enter(s,"等家人和快递20分钟");
            click(s,"只给「等快递或外卖」");
            click(s,"确认模拟任务");
            click(s,"再加一项任务");
            enter(s,"再等她二十分钟");
            click(s,"选择 · 等家人");
            click(s,"确认调整");
            click(s,"再加一项任务");
            enter(s,"等家人，留意闹钟十五分钟");
            assertTrue(shows(s.layout,"继续原计划 · 等家人"));
            click(s,"确认模拟任务");
            click(s,"用一句话调整");
            enter(s,"再等她一会儿");
            click(s,"选择 · 等快递或外卖");
            click(s,"延长 5 分钟");
            click(s,"确认调整");
            assertTrue(shows(s.layout,"等家人 · 余 50 分钟"));
            assertTrue(shows(s.layout,"等快递或外卖 · 余 25 分钟"));
            assertTrue(shows(s.layout,"留意闹钟或计时器 · 余 15 分钟"));
            click(s,"模拟敲门");
            assertTrue(shows(s.layout,"模拟声音 · 1 次提醒"));
            click(s,"家人到了");
            assertTrue(shows(s.layout,"等家人 · 已确认"));
            assertTrue(shows(s.layout,"等快递或外卖 · 余 25 分钟"));
            click(s,"退出演练");
            assertEquals(0,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void activeWaitIsReferencedNotReplaced() {
        seed("等家人10分钟");
        var original=app.home.tasks().get(0);
        long end=original.endsAt();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"再加一项任务");
            enter(s,"等家人半小时，等快递");
            assertTrue(shows(s.layout,"请先单独调整"));
            assertNull(findButton(s.layout,"确认并开始"));
            enter(s,"等家人和快递");
            assertTrue(shows(s.layout,"继续原计划 · 等家人"));
            assertNull(findButton(s.layout,"修改 · 等家人"));
            assertNotNull(findButton(s.layout,"修改 · 等快递或外卖"));
            assertEquals(1,app.home.count());
            click(s,"确认并开始");
            assertSame(original,app.home.tasks().get(0));
            assertEquals(end,original.endsAt());
            assertTrue(app.home.has(Goal.DELIVERY));
            assertEquals(2,app.home.count());
        }
    }

    @Test public void pronounRequiresSelectionEvenAtCapacityAndSeparateConfirmation() {
        seed("等家人，等快递，留意闹钟");
        var family=app.home.tasks().get(0);
        var courier=app.home.tasks().get(1);
        var clock=app.home.tasks().get(2);
        long end=family.endsAt();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"用一句话调整");
            assertNull(findButton(s.layout,"试试云端规划"));
            enter(s,"再等她二十分钟");
            assertNull(findButton(s.layout,"确认调整"));
            assertNull(findButton(s.layout,"选择 · 留意闹钟或计时器"));
            assertTrue(shows(s.layout,"要调整哪一项"));
            Button stale=findButton(s.layout,"选择 · 等家人");
            assertNotNull(stale);
            input(s.layout).setText("再等她十分钟");
            stale.performClick();
            assertNull(findButton(s.layout,"确认调整"));
            enter(s,"再等她二十分钟");
            click(s,"选择 · 等家人");
            assertTrue(shows(s.layout,"从原结束时间延长 20 分钟"));
            assertTrue(shows(s.layout,"调整 · 等家人"));
            assertEquals(end,family.endsAt());
            Button apply=findButton(s.layout,"确认调整");
            click(s,"确认调整");
            apply.performClick();
            assertEquals(end+1_200_000,family.endsAt());
            assertEquals(end,courier.endsAt());
            assertEquals(end,clock.endsAt());
            assertEquals(3,app.home.count());
        }
    }

    @Test public void vagueTimeNeedsAnAnswerAfterTheTaskIsChosen() {
        seed("等家人115分钟，等快递");
        var family=app.home.tasks().get(0);
        var courier=app.home.tasks().get(1);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"再加一项任务");
            enter(s,"再等她一会儿");
            Button other=findButton(s.layout,"选择 · 等快递或外卖");
            assertNotNull(other);
            click(s,"选择 · 等家人");
            assertTrue(shows(s.layout,"你选择延长几分钟"));
            assertNull(findButton(s.layout,"延长 10 分钟"));
            assertNull(findButton(s.layout,"确认调整"));
            other.performClick();
            click(s,"延长 5 分钟");
            assertTrue(shows(s.layout,"调整 · 等家人"));
            assertEquals(115,family.totalMinutes());
            click(s,"确认调整");
            assertEquals(120,family.totalMinutes());
            assertEquals(30,courier.totalMinutes());
        }
    }

    @Test public void singleVisitorExcludesClockAndCanDecline() {
        seed("等家人，留意闹钟");
        var family=app.home.tasks().get(0);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"再加一项任务");
            enter(s,"再等她二十分钟");
            assertTrue(shows(s.layout,"调整 · 等家人"));
            assertTrue(shows(s.layout,"从原结束时间延长 20 分钟"));
            click(s,"保持原样");
            assertEquals(30,family.totalMinutes());
            click(s,"再加一项任务");
            enter(s,"把家人的提醒改为只提醒一次");
            click(s,"确认调整");
            assertEquals(Mode.ONCE,family.mode());
            assertEquals(Mode.AUTO,app.home.tasks().get(1).mode());
        }
    }

    @Test public void changesDuringClarificationRequireReviewAndNeverReachTheRelay() {
        seed("等家人和快递");
        var courier=app.home.tasks().get(1);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"再加一项任务");
            enter(s,"再等她二十分钟");
            Button choose=findButton(s.layout,"选择 · 等快递或外卖");
            assertNotNull(choose);
            if (s.assisted) {
                s.plannerExecutor=job->{throw new AssertionError("local edit must stay local");};
                click(s,AppFiling.read(s).direct()?"发送给 DeepSeek 规划":"试试云端规划");
                assertTrue(shows(s.layout,"调整等候只在本机处理"));
                assertNull(findButton(s.layout,"同意并发送这一次"));
            }
            app.stopHome(app.home.tasks().get(0).id);
            choose.performClick();
            assertTrue(shows(s.layout,"已有变化"));
            assertNull(findButton(s.layout,"确认调整"));
            assertEquals(30,courier.totalMinutes());
        }
    }

    @Test public void choosingAutomaticInEditorOverridesButDoesNotEraseHabit() {
        for (int i=0;i<3;i++) app.routines.learn(Goal.DELIVERY,15,false);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            enter(s,"等快递");
            assertTrue(shows(s.layout,"同一次来访只提醒一次"));
            click(s,"修改 · 等快递或外卖");
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            var list=dialog.getListView();
            assertEquals("自动安排",list.getItemAtPosition(1));
            list.performItemClick(null,1,1);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"根据声音强弱和间隔决定是否补一次"));
            assertFalse(shows(s.layout,"只提醒一次"));
            assertTrue(shows(s.layout,"等快递或外卖 · 15 分钟"));
            assertEquals(Mode.ONCE,app.routines.mode(Goal.DELIVERY));
            assertEquals(0,app.home.count());
        }
    }

    @Test public void oneTimeForTwoGoalsRequiresAPersonToBindIt() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            enter(s,"等家人和快递20分钟");
            assertTrue(shows(s.layout,"20 分钟是给哪一项"));
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,"只给「等快递或外卖」");
            assertTrue(shows(s.layout,"等家人 · 30 分钟"));
            assertTrue(shows(s.layout,"等快递或外卖 · 20 分钟"));
            click(s,"取消这份计划");
            enter(s,"等家人和快递二十分钟");
            click(s,"两项都是 20 分钟");
            assertTrue(shows(s.layout,"等家人 · 20 分钟"));
            assertTrue(shows(s.layout,"等快递或外卖 · 20 分钟"));
            assertEquals(0,app.home.count());
        }
    }
}
