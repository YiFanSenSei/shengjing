package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;
import android.Manifest;
import android.content.DialogInterface;
import android.os.Looper;
import android.view.View;
import java.util.EnumSet;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.Policy.Kind;
import org.shengjing.phone.WatchCheck.Answer;
import org.shengjing.phone.WatchCheck.Question;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class WatchCheckTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String SEND="发送手表测试提醒", SEEN="我在手表上看到了";
    @Before public void grant(){shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);}
    private void click(SetupActivity s,String name){
        var button=findButton(s.layout,name);
        assertEquals(name,View.VISIBLE,button.getVisibility());
        button.performClick();
    }
    private void advance(long ms){shadowOf(Looper.getMainLooper()).idleFor(ms,TimeUnit.MILLISECONDS);}

    @Test public void neverInfersVibrationOrRhythmFromSeeingANotification(){
        try(var page=Robolectric.buildActivity(SetupActivity.class).setup()){
            var s=page.get();
            click(s,SEND);
            long sentAt=app.history.find(app.latestId).time;
            advance(2000);
            click(s,SEEN);
            var answer=app.store.watch(Kind.KNOCK);
            assertEquals(sentAt,answer.time());
            assertEquals(Answer.YES,answer.seen());
            assertEquals(Answer.UNKNOWN,answer.felt());
            assertEquals(Answer.UNKNOWN,answer.distinct());
            click(s,"没有感到手表振动");
            assertEquals(View.GONE,findButton(s.layout,"能分辨节奏").getVisibility());
            assertEquals(Answer.NO,app.store.watch(Kind.KNOCK).felt());
            assertNull(app.store.watch(Kind.ALARM));
            assertTrue(WatchCheck.summary(app).contains("1 / 3"));
            assertTrue(WatchCheck.summary(app).contains("感到振动 0 类"));
            click(s,"门铃");click(s,SEND);click(s,"手表没有显示通知");click(s,"手表有振动");
            click(s,"分不清节奏");
            var stored=new LocalStore(app).watch(Kind.DOORBELL);
            assertEquals(Answer.NO,stored.seen());
            assertEquals(Answer.YES,stored.felt());
            assertEquals(Answer.NO,stored.distinct());
            assertEquals(0,app.store.watchConfirmedAt(Kind.DOORBELL));
            click(s,"闹钟");click(s,SEND);click(s,SEEN);click(s,"手表有振动");click(s,"能分辨节奏");
            String text=WatchCheck.summary(app);
            assertTrue(text.contains("看到通知 2 类"));
            assertTrue(text.contains("感到振动 2 类"));
            assertTrue(text.contains("能分辨 1 类"));
            assertEquals(3,app.history.snapshot().size());
        }
    }

    @Test public void delayedWatchTestStartsWindowAtActualSendAndRejectsStaleTap(){
        try(var page=Robolectric.buildActivity(SetupActivity.class).setup()){
            var s=page.get();
            click(s,"10 秒后发送，可先锁屏");
            advance(7000);
            assertTrue(app.history.snapshot().isEmpty());
            // Leave a margin for Android's own animated button frames. At 64 seconds
            // the check would have expired if it started when the button was tapped.
            advance(WatchCheck.WINDOW_MS-3000);
            s.refresh();
            click(s,SEEN);
            assertEquals(Answer.YES,app.store.watch(Kind.KNOCK).seen());
            long id=app.latestId;
            advance(9000);
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,id,Question.FELT,true));
            s.refresh();
            assertEquals(Answer.UNKNOWN,app.store.watch(Kind.KNOCK).felt());
            assertEquals(View.GONE,findButton(s.layout,"手表有振动").getVisibility());
            assertTrue(shows(s.layout,"已过期"));
        }
    }

    @Test public void changingTheTestOrChannelInvalidatesOutstandingAnswers(){
        try(var page=Robolectric.buildActivity(SetupActivity.class).setup()){
            var s=page.get();
            click(s,SEND);
            long first=app.latestId;
            click(s,SEND);
            long second=app.latestId;
            assertNotEquals(first,second);
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,first,Question.SEEN,true));
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,second,Question.DISTINCT,true));
            assertFalse(app.watchCheck.answer(app,Kind.ALARM,second,Question.SEEN,true));
            click(s,SEEN);
            assertTrue(TouchSignals.save(app,EnumSet.of(TouchSignals.Signal.KNOCK)));
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,second,Question.FELT,true));
            assertTrue(WatchCheck.summary(app).contains("重新测试"));
            assertTrue(WatchCheck.detail(app,Kind.KNOCK).contains("有变化"));
            click(s,SEND);
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,app.latestId,Question.SEEN,true));
        }
    }

    @Test public void clearTestDataIsSeparateFromHistoryAndPendingChecks(){
        try(var page=Robolectric.buildActivity(SetupActivity.class).setup()){
            var s=page.get();
            click(s,SEND);click(s,SEEN);
            click(s,"10 秒后发送，可先锁屏");
            click(s,"清除手表核对结果");
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(app.store.watch(Kind.KNOCK));
            assertEquals(0,app.store.watchConfirmedAt());
            assertFalse(app.delayedTest.isPending());
            assertEquals(1,app.history.snapshot().size());
            click(s,SEND);
            app.clearHistory();
            assertFalse(app.watchCheck.answer(app,Kind.KNOCK,app.latestId,Question.SEEN,true));
            assertTrue(app.history.snapshot().isEmpty());
        }
    }

    @Test public void aLaterNegativeAnswerReplacesThePreviousSuccess(){
        try(var page=Robolectric.buildActivity(SetupActivity.class).setup()){
            var s=page.get();
            click(s,SEND);click(s,SEEN);
            assertTrue(WatchCheck.summary(app).contains("尚未核对完"));
            assertTrue(app.store.watchConfirmedAt()>0);
            click(s,SEND);click(s,"手表没有显示通知");click(s,"没有感到手表振动");
            assertEquals(0,app.store.watchConfirmedAt());
            assertEquals(0,new LocalStore(app).watchConfirmedAt(Kind.KNOCK));
            assertTrue(shows(s.layout,"已记录本次敲门"));
            assertEquals(Answer.NO,app.store.watch(Kind.KNOCK).seen());
        }
    }
}
