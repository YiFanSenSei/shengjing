package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.EventHistory;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HomeReviewFlowTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    private static void confirm() {
        var dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        var save=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        assertEquals("保存核对",save.getText().toString());
        assertTrue(save.performClick());
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void eitherVisitCanBeAnsweredFirstAndNoTaskIsDoubleCompleted() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            click(s,"演练先后两次来访");
            assertTrue(shows(s.layout,"第 2 条，共 2 条"));
            var detached=findButton(s.layout,"家人到了");
            click(s,"较早的门口提醒");
            assertTrue(shows(s.layout,"第 1 条，共 2 条"));
            detached.performClick();
            assertNotNull(findButton(s.layout,"较新的门口提醒"));
            click(s,"快递或外卖到了");
            assertNull(findButton(s.layout,"快递或外卖到了"));
            assertNull(findButton(s.layout,"较新的门口提醒"));
            click(s,"家人到了");
            assertFalse(shows(s.layout,"是哪一项来访？"));
            assertTrue(shows(s.layout,"停止 · 留意闹钟"));
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(0,app.home.count());
        }
    }

    @Test public void identifyingTheRingStillRequiresAnArrivalDecision() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"不接设备，先演练");
            click(s,"模拟待确认铃声");
            assertNull(findButton(s.layout,"是的，已处理"));
            click(s,"是门铃");
            confirm();
            assertTrue(shows(s.layout,"本人核对为门铃"));
            assertNotNull(findButton(s.layout,"快递或外卖到了"));
            click(s,"家人到了");
            assertTrue(shows(s.layout,"停止 · 等快递或外卖"));
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(0,app.home.count());
        }
    }

    @Test public void previouslySeenRingCanBeClassifiedFromHistoryWithoutChangingPrediction() {
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        long now=SystemClock.elapsedRealtime();
        var f=app.events.observe(now,new float[]{0,.21f,.62f},false,.21f,true,null);
        var original=app.events.record(f.actions.get(0),System.currentTimeMillis(),EventHistory.Delivery.REQUESTED);
        assertTrue(original.uncertainRing);
        new FeedbackReceiver().onReceive(app,new Intent().setAction("ACK").putExtra("id",original.id));
        Intent detail=new Intent(app,HistoryActivity.class).putExtra("eventId",original.id);
        try (var page=Robolectric.buildActivity(HistoryActivity.class,detail).setup()) {
            var s=page.get();
            click(s,"还不确定");
            confirm();
            assertTrue(shows(s.layout,"本人核对 · 还不确定"));
            click(s,"是门铃");
            confirm();
            assertTrue(shows(s.layout,"本人核对 · 门铃"));
            assertNull(findButton(s.layout,"是闹钟"));
            assertNull(findButton(s.layout,"核对家庭任务"));
        }
        var saved=app.store.loadHistory().find(original.id);
        assertTrue(saved.uncertainRing);
        assertEquals(original.kind,saved.kind);
        assertEquals(original.score,saved.score,0f);
        assertEquals(original.basis,saved.basis);
        assertEquals(EventHistory.RingReview.DOORBELL,saved.review);
        app.clearHistory();
        assertNull(app.store.loadHistory().find(original.id));
    }
}
