package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class HomeCombinationsTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String OPEN="不用打字，选常用组合", CLOSE="收起常用组合",
            DOOR="留意门口半小时，听已有的闹钟15分钟",
            FOOD="等外卖20分钟，没确认请再提醒一次，留意厨房计时器10分钟",
            GUEST="等快递15分钟，等维修师傅半小时",
            ONCE="等家人半小时，别反复提醒，留意闹钟20分钟",
            THREE="等快递20分钟，等家人半小时，留意闹钟15分钟";

    @Test public void durationRepliesReviseOnlyTheCurrentDraftUntilConfirmation(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        try(var controller=Robolectric.buildActivity(HomeActivity.class).setup()){
            var page=controller.get();
            click(page,"等家人");
            Button outdated=findButton(page.layout,"60 分钟");
            click(page,"10 分钟");
            assertTrue(findButton(page.layout,"10 分钟").isSelected());
            outdated.performClick();
            assertTrue(shows(page.layout,"等家人 · 10 分钟"));
            assertEquals(0,app.home.count());
            click(page,"取消这份计划");
            assertEquals(0,app.home.count());
            click(page,"等家人");
            click(page,"60 分钟");
            click(page,"确认并开始");
            assertEquals(1,app.home.count());
            assertEquals(60,app.home.tasks().get(0).totalMinutes());
        }
    }

    @Test public void localChoicesOpenRealReviewWithoutListeningOrSending() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            s.wireFactory=()->{throw new AssertionError("unexpected connection");};
            for (String phrase:new String[]{DOOR,FOOD,GUEST,ONCE,THREE}) {
                assertFalse(shows(s.layout,phrase));
                click(s,OPEN);
                assertTrue(shows(s.layout,phrase));
                click(s,phrase);
                assertTrue(shows(s.layout,"确认这次安排"));
                assertTrue(shows(s.layout,phrase));
                assertFalse(findButton(s.layout,"确认并开始").isEnabled());
                if (phrase.equals(DOOR)) assertTrue(shows(s.layout,"留意门口 · 30 分钟"));
                if (phrase.equals(FOOD)) assertTrue(shows(s.layout,"允许补一次"));
                if (phrase.equals(GUEST)) assertTrue(shows(s.layout,"等客人 · 30 分钟"));
                if (phrase.equals(ONCE)) assertTrue(shows(s.layout,"同一次来访只提醒一次"));
                if (phrase.equals(THREE)) {
                    assertTrue(shows(s.layout,"等快递或外卖 · 20 分钟"));
                    assertTrue(shows(s.layout,"等家人 · 30 分钟"));
                    assertTrue(shows(s.layout,"留意闹钟或计时器 · 15 分钟"));
                }
                click(s,"取消这份计划");
            }
            assertEquals(0,app.home.count());
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void rewriteAndTypedRequestsCannotBeReplacedByShortcuts() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,OPEN);
            Button old=findButton(s.layout,THREE);
            click(s,CLOSE);
            old.performClick();
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,OPEN);
            click(s,DOOR);
            click(s,"改写这句话");
            assertEquals(DOOR,input(s.layout).getText().toString());
            assertFalse(shows(s.layout,OPEN));
            input(s.layout).setText("等客人10分钟");
            old.performClick();
            click(s,"等家人 ＋ 等快递");
            click(s,"等家人");
            assertEquals("等客人10分钟",input(s.layout).getText().toString());
            click(s,"生成家庭计划");
            assertTrue(shows(s.layout,"等客人 · 10 分钟"));
            assertFalse(shows(s.layout,DOOR));
            assertNull(findButton(s.layout,"改写这句话"));
            assertEquals(0,app.home.count());
        }
    }

    @Test public void existingTasksAreFilteredAndRetainTheirOriginalDeadline() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人10分钟").items)));
        var original=app.home.tasks().get(0);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,"再加一项任务");
            click(s,OPEN);
            assertFalse(shows(s.layout,DOOR));
            assertFalse(shows(s.layout,ONCE));
            assertFalse(shows(s.layout,THREE));
            assertTrue(shows(s.layout,FOOD));
            click(s,GUEST);
            assertEquals(1,app.home.count());
            click(s,"确认并开始");
            assertEquals(3,app.home.count());
            assertSame(original,app.home.tasks().get(0));
            assertTrue(app.home.has(Goal.FAMILY));
            assertTrue(app.home.has(Goal.GUEST));
            assertTrue(app.home.has(Goal.DELIVERY));
        }
    }

    @Test public void hiddenInPracticeAndDuringConsentEvenWithStaleClick() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            s.assisted=true;
            click(s,"不接设备，先演练");
            assertNull(findButton(s.layout,OPEN));
            click(s,"退出演练");
            click(s,OPEN);
            Button old=findButton(s.layout,GUEST);
            input(s.layout).setText("等快递30分钟");
            s.plannerExecutor=ignored->{};
            click(s,AppFiling.read(s).direct()?"发送给 DeepSeek 规划":"试试云端规划");
            old.performClick();
            assertFalse(shows(s.layout,GUEST));
            assertFalse(shows(s.layout,OPEN));
            click(s,"返回本机规划");
            assertEquals("等快递30分钟",input(s.layout).getText().toString());
            assertEquals(0,app.home.count());
        }
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void largeTypeChoicesKeepTheirFullLabelsAndTouchArea() {
        RuntimeEnvironment.setFontScale(2f);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            click(s,OPEN);
            View root=s.findViewById(android.R.id.content);
            root.measure(View.MeasureSpec.makeMeasureSpec(s.dp(320),View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(s.dp(600),View.MeasureSpec.EXACTLY));
            root.layout(0,0,root.getMeasuredWidth(),root.getMeasuredHeight());
            for (String label:new String[]{CLOSE,DOOR,FOOD,GUEST,ONCE,THREE}) {
                Button b=findButton(s.layout,label);
                assertTrue(label,b.getHeight()>=s.dp(48) && b.getWidth()>=s.dp(48));
                assertFalse(b.isSingleLine());
                for (int i=0;i<b.getLineCount();i++) assertEquals(0,b.getLayout().getEllipsisCount(i));
            }
        } finally { RuntimeEnvironment.setFontScale(1f); }
    }
}
