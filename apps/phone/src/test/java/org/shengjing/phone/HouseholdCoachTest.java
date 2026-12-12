package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;
import android.Manifest;
import android.content.DialogInterface;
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
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HouseholdCoachTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String PAIR="等家人半小时，留意闹钟15分钟";
    private static final String SUGGEST="先核对常用组合", ADJUST="调整 · 等家人";

    private void listen() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
    }
    private void seed() {
        app.habits.setEnabled(true);
        for (int i=0;i<3;i++) assertTrue(app.habits.record(app.home.draft(HomeRequest.parse(PAIR).items)));
        app.store.saveHabits(app.habits);
    }
    private void acceptDialog() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void optInOnlyAfterConsentAndUndoWithoutStopping() {
        listen();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,"了解并开启组合学习");
            assertFalse(app.habits.enabled());
            acceptDialog();
            assertTrue(app.store.habits().enabled());
            input(s.layout).setText(PAIR);
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"确认开始后，本机会记住"));
            assertEquals(0,app.habits.count());
            click(s,"确认并开始");
            assertEquals(1,app.store.habits().count());
            click(s,"撤回上一次组合");
            assertEquals(0,app.store.habits().count());
            click(s,"关闭并清空组合学习");
            assertTrue(app.store.habits().enabled());
            acceptDialog();
            assertFalse(app.store.habits().enabled());
            assertEquals(2,app.home.count());
        }
    }

    @Test public void liveSuggestionDoesNotReinforceItselfOrEraseTyping() {
        listen();seed();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            Button old=findButton(s.layout,SUGGEST);
            input(s.layout).setText("等快递");
            old.performClick();
            assertEquals("等快递",input(s.layout).getText().toString());
            input(s.layout).setText("");
            click(s,"组合建议暂停 30 分钟");
            assertFalse(shows(s.layout,SUGGEST));
            click(s,"恢复组合建议");
            click(s,SUGGEST);
            assertEquals(0,app.home.count());
            assertTrue(shows(s.layout,"常用组合 · 请核对"));
            click(s,"确认并开始");
            assertEquals(2,app.home.count());
            assertEquals(3,app.store.habits().count());
            click(s,"停止 · 等家人");
            assertFalse(shows(s.layout,SUGGEST));
            assertTrue(app.home.has(Goal.CLOCK));
            click(s,"停止 · 留意闹钟或计时器");
            assertFalse(shows(s.layout,SUGGEST));
            click(s,"安排新的家庭任务");
            assertTrue(shows(s.layout,SUGGEST));
        }
    }

    @Test public void partialSuggestionIsInvalidatedByNewEventBeforeConfirming() {
        listen();seed();
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人10分钟").items)));
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,SUGGEST);
            assertFalse(shows(s.layout,"修改 · 等家人"));
            Button stale=findButton(s.layout,"确认并开始");
            HomeActivityTest.frame(service.get(),500,Kind.KNOCK);
            stale.performClick();
            assertFalse(app.home.has(Goal.CLOCK));
            assertNotNull(app.home.pending(false));
            assertFalse(shows(s.layout,SUGGEST));
            assertTrue(shows(s.layout,"是哪一项来访"));
        } finally { service.destroy(); }
    }

    @Test public void realAdjustmentHasPreviewCancelAndOneUseCommit() {
        listen();
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse(PAIR).items)));
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            var first=app.home.tasks().get(0);
            var last=app.home.tasks().get(1);
            long retained=last.endsAt();
            click(s,ADJUST);
            assertFalse(findButton(s.layout,"确认调整").isEnabled());
            click(s,"缩短 5 分钟");
            assertTrue(shows(s.layout,"调整后还剩 25 分钟"));
            click(s,"保持原样");
            assertEquals(30,first.totalMinutes());
            click(s,ADJUST);
            click(s,"延长 10 分钟");
            click(s,"延长 5 分钟");
            click(s,"同一次来访只提醒一次");
            Button apply=findButton(s.layout,"确认调整");
            click(s,"确认调整");
            apply.performClick();
            assertEquals(35,first.totalMinutes());
            assertEquals(Mode.ONCE,first.mode());
            assertEquals(retained,last.endsAt());
        }
    }

    @Test public void pendingSoundRejectsOldAdjustmentButCanBeReviewedAfterEditing() {
        listen();
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse(PAIR).items)));
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,ADJUST);
            click(s,"缩短 10 分钟");
            Button stale=findButton(s.layout,"确认调整");
            HomeActivityTest.frame(service.get(),500,Kind.KNOCK);
            stale.performClick();
            var pending=app.home.pending(false);
            assertEquals(30,pending.totalMinutes());
            long event=pending.event();
            click(s,ADJUST);
            click(s,"缩短 5 分钟");
            assertTrue(shows(s.layout,"待核对的提醒会保留"));
            click(s,"确认调整");
            assertEquals(25,pending.totalMinutes());
            assertEquals(event,app.home.pending(false).event());
            click(s,"家人到了");
            assertTrue(app.home.has(Goal.CLOCK));
        } finally { service.destroy(); }
    }

    @Test public void practiceSuggestsOnlyUncoveredItemAndHasSeparateState() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,"不接设备，先演练");
            click(s,"演练常用组合建议");
            assertTrue(shows(s.layout,"3 次选了相同"));
            click(s,SUGGEST);
            assertTrue(shows(s.layout,"留意闹钟或计时器 · 15 分钟"));
            assertFalse(shows(s.layout,"修改 · 等家人"));
            click(s,"确认模拟任务");
            assertTrue(shows(s.layout,"等家人 · 余 30 分钟"));
            click(s,"退出演练");
            assertFalse(app.store.habits().enabled());
            assertEquals(0,app.home.count());
            assertTrue(app.history.snapshot().isEmpty());
        }
    }
}
