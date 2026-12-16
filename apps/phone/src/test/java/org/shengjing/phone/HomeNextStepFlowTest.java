package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HomeNextStepFlowTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    private static void confirm() {
        var dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        var button=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        assertEquals("确认这次调整",button.getText().toString());
        assertTrue(button.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static void simulate(HomeActivity page) {
        click(page,"不接设备，先演练");
        click(page,"演练提醒快到期");
        assertTrue(shows(page.layout,"多留 8 分钟核对"));
        assertTrue(shows(page.layout,"等家人 · 余 1 分钟"));
        assertTrue(shows(page.layout,"等快递或外卖 · 余 19 分钟"));
    }

    @Test public void practiceExplainsBothChoicesAndUndoWithoutChangingLiveHousehold() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            simulate(s);
            click(s,"核对延长时间");
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            confirm();
            assertTrue(shows(s.layout,"等家人 · 余 9 分钟"));
            assertTrue(shows(s.layout,"等快递或外卖 · 余 19 分钟"));
            assertTrue(shows(s.layout,"模拟声音 · 1 次提醒"));
            click(s,"撤销这次调整");
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            assertFalse(shows(s.layout,"核对延长时间"));
            click(s,"家人到了");
            assertTrue(shows(s.layout,"剩下的来访也只提醒一次"));
            assertTrue(shows(s.layout,"未确认又响时，允许补一次"));
            click(s,"核对提醒方式");
            confirm();
            assertTrue(shows(s.layout,"同一次来访只提醒一次"));
            click(s,"撤销这次调整");
            assertTrue(shows(s.layout,"未确认又响时，允许补一次"));
            assertFalse(shows(s.layout,"核对提醒方式"));
            click(s,"退出演练");
            assertTrue(app.history.snapshot().isEmpty());
            assertFalse(app.routines.hasMemory());
            assertEquals(0,app.home.count());
        }
    }

    @Test public void declineKeepsTheOriginalDecisionAndDoesNotResurface() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            simulate(s);
            var old=findButton(s.layout,"核对延长时间");
            click(s,"这轮不再建议延长");
            old.performClick();
            s.refresh();
            assertFalse(shows(s.layout,"核对延长时间"));
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            click(s,"家人到了");
            click(s,"这轮保留原提醒方式");
            s.refresh();
            assertFalse(shows(s.layout,"核对提醒方式"));
            assertTrue(shows(s.layout,"未确认又响时，允许补一次"));
            assertTrue(shows(s.layout,"等快递或外卖 · 余 19 分钟"));
        }
    }

    @Test public void cancellationDoesNotImmediatelyOfferTheSameCombination() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,"不接设备，先演练");
            click(s,"演练常用组合建议");
            click(s,"先核对常用组合");
            click(s,"取消这份计划");
            s.refresh();
            assertFalse(shows(s.layout,"先核对常用组合"));
            assertTrue(shows(s.layout,"停止 · 等家人"));
            assertFalse(shows(s.layout,"停止 · 留意闹钟"));
        }
    }

    @Test public void refusingInThePreviewLeavesTheOriginalReminderForReview() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            simulate(s);
            click(s,"核对延长时间");
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick());
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(shows(s.layout,"核对延长时间"));
            assertTrue(shows(s.layout,"等家人 · 余 1 分钟"));
            assertTrue(shows(s.layout,"家人到了"));
            assertTrue(shows(s.layout,"快递或外卖到了"));
            click(s,"已看到，稍后确认");
            assertFalse(shows(s.layout,"核对延长时间"));
            assertTrue(shows(s.layout,"家人到了"));
        }
    }

    @Test public void cancellingASceneDraftDoesNotBringItBackOnTheNextFrame() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            click(s,"不接设备，先演练");
            click(s,"模拟敲门");
            click(s,"模拟门铃");
            click(s,"看看建议的计划");
            click(s,"取消这份计划");
            assertFalse(shows(s.layout,"看看建议的计划"));
            click(s,"快进一分钟");
            click(s,"模拟敲门");
            click(s,"模拟门铃");
            assertFalse(shows(s.layout,"看看建议的计划"));
            assertTrue(shows(s.layout,"模拟声音 · 2 次提醒"));
            assertTrue(app.history.snapshot().isEmpty());
        }
    }

    @Test public void newComposeIntentOpensInputAfterTheLastTaskEnded() {
        var start=new Item(Goal.GUEST,10,true,Mode.ONCE);
        assertTrue(app.home.start(app.home.draft(Arrays.asList(start)),SystemClock.elapsedRealtime()));
        assertTrue(app.home.stop(app.home.tasks().get(0).id,SystemClock.elapsedRealtime()));
        Intent intent=new Intent(app,HomeActivity.class).putExtra("composeHome",true);
        try (var page=Robolectric.buildActivity(HomeActivity.class,intent).setup()) {
            HomeActivity s=page.get();
            assertNotNull(input(s.layout));
            assertTrue(shows(s.layout,"返回任务"));
            click(s,"返回任务");
            assertNotNull(findButton(s.layout,"安排新的家庭任务"));
        }
    }

    @Test public void reopeningFromHomeSkipsFinishedRoundButPreservesPracticeOrDraft() {
        var request=new Item(Goal.FAMILY,2,true,Mode.ONCE);
        assertTrue(app.home.start(app.home.draft(Arrays.asList(request)),SystemClock.elapsedRealtime()));
        assertTrue(app.home.stop(app.home.tasks().get(0).id,SystemClock.elapsedRealtime()));
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            assertNotNull(findButton(s.layout,"安排新的家庭任务"));
            s.onNewIntent(new Intent(app,HomeActivity.class).putExtra("composeHome",true));
            s.refresh();
            input(s.layout).setText("等家人半小时");
            click(s,"生成家庭计划");
            s.onNewIntent(new Intent(app,HomeActivity.class).putExtra("composeHome",true));
            s.refresh();
            assertNotNull(findButton(s.layout,"取消这份计划"));
            click(s,"取消这份计划");
            simulate(s);
            s.onNewIntent(new Intent(app,HomeActivity.class).putExtra("composeHome",true));
            s.refresh();
            assertTrue(shows(s.layout,"核对延长时间"));
        }
    }

    private void listen() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
    }

    @Test public void noAdditionalQuietOfferWhenTheUserAlreadyReducedBothKinds() {
        listen();
        app.policy.setLessFrequent(app.policy.getScene(),Kind.KNOCK,true);
        app.policy.setLessFrequent(app.policy.getScene(),Kind.DOORBELL,true);
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            assertTrue(app.startHome(app.home.draft(Arrays.asList(new Item(Goal.FAMILY,2,true,Mode.ONCE),
                    new Item(Goal.DELIVERY,20,true,Mode.RECHECK)))));
            s.refresh();
            HomeActivityTest.frame(service.get(),500,Kind.KNOCK);
            s.refresh();
            click(s,"家人到了");
            assertTrue(app.home.has(Goal.DELIVERY));
            assertFalse(shows(s.layout,"核对提醒方式"));
        } finally { service.destroy(); }
    }

    @Test public void liveBoardUsesAudioPathAndRechecksBeforeCommitting() {
        listen();
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            assertTrue(app.startHome(app.home.draft(Arrays.asList(new Item(Goal.FAMILY,2,true,Mode.ONCE),
                    new Item(Goal.DELIVERY,20,true,Mode.RECHECK)))));
            s.refresh();
            HomeActivityTest.frame(service.get(),500,Kind.KNOCK);
            s.refresh();
            click(s,"家人到了");
            click(s,"核对提醒方式");
            assertEquals(Mode.RECHECK,app.home.shared());
            // An intervening change from another screen invalidates the still-visible dialog.
            var parcel=app.home.tasks().get(1);
            assertTrue(app.home.apply(app.home.adjust(parcel,5,Mode.RECHECK,SystemClock.elapsedRealtime()),
                    SystemClock.elapsedRealtime()));
            confirm();
            assertEquals(Mode.RECHECK,app.home.shared());
            assertEquals(25,parcel.totalMinutes());
            assertTrue(shows(s.layout,"情况已变化"));
        } finally { service.destroy(); }
    }
}
