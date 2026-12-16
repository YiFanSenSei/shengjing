package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.PlanReview;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class PlanPanelTest {
    @org.junit.Before public void legacySetup() { AppFilingTest.preset(false); }
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String CLOUD="试试云端规划", SEND="同意并发送这一次";
    private static final String CHECK="检查邀请码";
    private static final String MOCK="sj_m_"+"a".repeat(32), LIVE="sj_l_"+"b".repeat(32);
    private static final String CAMPUS="sj_w_"+"c".repeat(32);
    private static final List<Item> EXAMPLE=Arrays.asList(
            new Item(Goal.FAMILY,30,false,Mode.AUTO),new Item(Goal.DELIVERY,30,false,Mode.AUTO));
    private static final class Fake extends PlanWire {
        int calls,checks;
        int remaining=3,expires=3600;
        boolean unavailable, follow;
        String expectedText=PlanReview.EXAMPLE;
        Failure reason=Failure.UNKNOWN;
        @Override Failure failure() { return reason; }
        boolean cancelled;
        Reply reply=new Reply("deepseek","PLAN",EXAMPLE);
        @Override Access access(String endpoint,String token) throws IOException {
            assertEquals("https://example.org",endpoint);
            assertTrue(LIVE.equals(token)||MOCK.equals(token)||CAMPUS.equals(token));
            checks++;
            if (unavailable) throw new IOException("sensitive-detail");
            return new Access(invitationMode(token),remaining,expires);
        }
        @Override Reply request(String endpoint,String token,String text,List<Goal> active,String scene) throws IOException {
            calls++;
            assertEquals(follow ? PlanReview.FOLLOW : expectedText,text);
            assertEquals(follow ? "BOTH" : "NONE",scene);
            assertEquals(follow ? Collections.singletonList(Goal.FAMILY) : Collections.emptyList(),active);
            if (reply==null) throw new IOException("sensitive-detail");
            return reply;
        }
        @Override void cancel() { cancelled=true; }
    }
    private final Fake fake=new Fake();

    static EditText field(View v,String hint) {
        if (v instanceof EditText edit && hint.contentEquals(edit.getHint())) return edit;
        if (v instanceof ViewGroup group) for (int i=0; i<group.getChildCount(); i++) {
            EditText edit=field(group.getChildAt(i),hint);
            if (edit!=null) return edit;
        }
        return null;
    }
    static boolean shows(View v,String value) {
        if (v.getVisibility()!=View.VISIBLE) return false;
        if (v instanceof TextView t && t.getText().toString().contains(value)) return true;
        if (v instanceof ViewGroup group) for (int i=0; i<group.getChildCount(); i++)
            if (shows(group.getChildAt(i),value)) return true;
        return false;
    }

    private void form(HomeActivity s) {
        assertEquals(BuildConfig.CLOUD_PLANS,findButton(s.layout,CLOUD)!=null);
        if (!s.assisted) {
            // The offline variant has no network permission. Exercise UI with a fake wire.
            s.assisted=true;
            click(s,"不接设备，先演练");
            assertNull(findButton(s.layout,CLOUD));
            click(s,"退出演练");
        }
        s.wireFactory=()->fake;
        s.plannerExecutor=Runnable::run;
        input(s.layout).setText(fake.expectedText);
        click(s,CLOUD);
        assertTrue(shows(s.layout,fake.expectedText));
        assertFalse(findButton(s.layout,SEND).isEnabled());
        click(s,CHECK);
        assertEquals(0,fake.calls);
        field(s.layout,"服务地址").setText("https://example.org");
        EditText code=field(s.layout,"邀请码");
        assertFalse(code.isSaveEnabled());
        code.setText(fake.reply==null ? LIVE : switch (fake.reply.source) {
            case "mock" -> MOCK;
            case "whu" -> CAMPUS;
            default -> LIVE;
        });
        assertEquals(0,fake.calls);
    }
    private void open(HomeActivity s) {
        form(s);
        click(s,CHECK);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(shows(s.layout,"今日可用 3 次"));
        assertTrue(shows(s.layout,"任务尚未发送"));
        assertEquals(0,field(s.layout,"邀请码").length());
        assertEquals(0,fake.calls);
    }
    private void send(HomeActivity s) {
        Button b=findButton(s.layout,SEND);
        click(s,SEND);
        assertFalse(b.isEnabled());
        b.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,fake.calls);
        assertEquals(0,app.home.count());
    }

    @Test public void teamConsentDoesNotUseComputerTools() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            assertEquals(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG,
                    findButton(s.layout,"检查电脑配对")!=null);
            open(s);
            assertTrue(shows(s.layout,"团队服务"));
            assertTrue(shows(s.layout,"DeepSeek"));
            assertTrue(shows(s.layout,"无法撤回"));
            EditText code=field(s.layout,"邀请码");
            EditText server=field(s.layout,"服务地址");
            click(s,"返回本机规划");
            assertEquals(0,code.length());
            assertEquals(0,server.length());
            assertEquals(0,fake.calls);
            click(s,CLOUD);
            assertEquals(0,field(s.layout,"邀请码").length());
            assertEquals(AppFiling.read(s).teamOrigin(),field(s.layout,"服务地址").getText().toString());
            field(s.layout,"服务地址").setText("https://example.org");
            field(s.layout,"邀请码").setText(MOCK);
            fake.reply=new PlanWire.Reply("mock","CLARIFY",Collections.emptyList());
            click(s,CHECK);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"模拟演练"));
            send(s);
            assertTrue(shows(s.layout,"已连接模拟服务"));
            assertFalse(shows(s.layout,"电脑演练"));
        }
    }

    @Test public void campusNamesTheServiceBeforeSendingAndOffersOnlyADraft() {
        fake.reply=new PlanWire.Reply("whu","PLAN",EXAMPLE);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            assertTrue(shows(s.layout,"校内模型服务"));
            assertFalse(shows(s.layout,"DeepSeek"));
            assertFalse(shows(s.layout,"按量计费"));
            send(s);
            assertTrue(shows(s.layout,"校内模型服务"));
            assertTrue(shows(s.layout,"云端建议"));
            assertFalse(shows(s.layout,"DeepSeek"));
            assertNotNull(findButton(s.layout,"确认并开始"));
        }
    }

    @Test public void campusConsentCannotBeReusedByOtherLiveProvider() {
        fake.reply=new PlanWire.Reply("whu","PLAN",EXAMPLE);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            fake.reply=new PlanWire.Reply("deepseek","PLAN",EXAMPLE);
            send(s);
            assertTrue(shows(s.layout,"服务模式已变化"));
            assertNull(findButton(s.layout,"确认并开始"));
        }
    }

    @Test public void exactConsentThenIndependentLocalConfirmation() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            send(s);
            assertTrue(shows(s.layout,"云端建议"));
            click(s,"确认并开始");
            assertEquals(2,app.home.count());
            assertTrue(app.home.has(Goal.DELIVERY));
            assertTrue(app.home.has(Goal.FAMILY));
        }
    }

    @Test public void unavailableDoesNotRetryAndUserCanStillSelectLocalPlan() {
        fake.reply=null;
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s); send(s);
            assertTrue(shows(s.layout,"未取得可用的计划"));
            assertFalse(shows(s.layout,"改用本机核对"));
            assertFalse(shows(s.layout,"sensitive-detail"));
            click(s,"返回本机规划");
            assertNull(field(s.layout,"邀请码"));
            assertEquals(PlanReview.EXAMPLE,input(s.layout).getText().toString());
            input(s.layout).setText("等家人半小时");
            click(s,"生成家庭计划");
            assertNotNull(findButton(s.layout,"确认并开始"));
            assertEquals(1,fake.calls);
        }
    }

    @Test public void followAfterServiceFailureNeedsSeparateLocalChoiceAndConfirmation() {
        fake.follow=true;
        fake.reply=null;
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
        var service=Robolectric.buildService(ListeningService.class).create();
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            s.assisted=true;
            s.wireFactory=()->fake;
            s.plannerExecutor=Runnable::run;
            click(s,"等家人");
            click(s,"确认并开始");
            var original=app.home.tasks().get(0);
            HomeActivityTest.frame(service.get(),500,Kind.KNOCK);
            HomeActivityTest.frame(service.get(),8000,Kind.ALARM);
            s.refresh();
            click(s,"再加一项任务");
            input(s.layout).setText(PlanReview.FOLLOW);
            click(s,CLOUD);
            field(s.layout,"服务地址").setText("https://example.org");
            field(s.layout,"邀请码").setText(LIVE);
            click(s,CHECK);
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(shows(s.layout,"改用本机核对"));
            click(s,SEND);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"改用本机核对"));
            assertFalse(shows(s.layout,"确认并开始"));
            assertEquals(1,app.home.count());
            click(s,"改用本机核对");
            assertNull(field(s.layout,"邀请码"));
            assertTrue(shows(s.layout,"只需新增闹钟"));
            assertEquals(1,app.home.count());
            click(s,"确认并开始");
            assertSame(original,app.home.tasks().get(0));
            assertTrue(app.home.has(Goal.CLOCK));
            assertEquals(2,app.home.count());
            assertEquals(1,fake.calls);
        } finally { service.destroy(); }
    }

    @Test public void mockedRelayCannotStartRealTasks() {
        fake.reply=new PlanWire.Reply("mock","PLAN",EXAMPLE);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s); send(s);
            assertTrue(shows(s.layout,"模拟服务"));
            assertNull(findButton(s.layout,"确认并开始"));
        }
    }

    @Test public void rateLimitGivesPreciseAdviceAndAnOptInLocalDraft() {
        fake.reply=null;
        fake.reason=PlanWire.Failure.LIMIT;
        fake.expectedText="帮我等快递二十分钟，只提醒一次";
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            assertFalse(shows(s.layout,"用本机生成草稿"));
            send(s);
            assertTrue(shows(s.layout,"请求过于频繁"));
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,"用本机生成草稿");
            assertTrue(shows(s.layout,"等快递或外卖 · 20 分钟"));
            assertTrue(shows(s.layout,"同一次来访只提醒一次"));
            assertFalse(shows(s.layout,"云端建议"));
            assertEquals(1,fake.calls);
            assertEquals(0,app.home.count());
        }
    }

    @Test public void cloudClarificationLetsUserChooseDurationLocallyWithoutAnotherSend() {
        fake.reply=new PlanWire.Reply("whu","CLARIFY",Collections.emptyList());
        fake.expectedText="等家人和快递二十分钟";
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);send(s);
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,"在本机选择时长");
            assertNull(findButton(s.layout,"确认并开始"));
            click(s,"只给「等家人」");
            assertTrue(shows(s.layout,"等家人 · 20 分钟"));
            assertTrue(shows(s.layout,"等快递或外卖 · 30 分钟"));
            assertEquals(1,fake.calls);
            assertEquals(0,app.home.count());
        }
    }

    @Test public void shortLocalPlanCanBeChosenAfterZeroQuotaWithoutAnySend() {
        fake.remaining=0;
        fake.expectedText="等家人半小时";
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            form(s);click(s,CHECK);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"今日可用次数为 0"));
            click(s,"用本机生成草稿");
            assertTrue(shows(s.layout,"等家人 · 30 分钟"));
            assertNull(field(s.layout,"邀请码"));
            assertEquals(0,fake.calls);
            assertEquals(0,app.home.count());
        }
    }

    @Test public void pairedFailuresDistinguishInvitationErrorsFromServiceLimits() {
        for (PlanWire.Failure f:PlanWire.Failure.values()) {
            String message=PlanPanel.problem(f,true,"未知");
            assertFalse(message.contains("邀请"));
            if (f==PlanWire.Failure.LIMIT || f==PlanWire.Failure.TIMEOUT || f==PlanWire.Failure.BUSY) {
                assertEquals(PlanPanel.problem(f,false,"未知"),message);
                assertFalse(message.contains("配对"));
            }
        }
    }

    @Test public void slowReaderCanRecheckTheStructuredDraftWithoutSendingAgain() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);send(s);
            Button stale=findButton(s.layout,"确认并开始");
            assertNotNull(stale);
            shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
            s.refresh();
            assertTrue(shows(s.layout,"草稿还在"));
            assertFalse(shows(s.layout,PlanReview.EXAMPLE));
            assertNull(findButton(s.layout,"确认并开始"));
            stale.performClick();
            assertEquals(0,app.home.count());
            click(s,"重新核对草稿");
            assertTrue(shows(s.layout,"等快递或外卖 · 30 分钟"));
            assertNotNull(findButton(s.layout,"确认并开始"));
            assertNull(findButton(s.layout,SEND));
            assertEquals(1,fake.calls);
            assertEquals(0,app.home.count());
        }
    }

    @Test public void cannotRefreshAPlanWhoseContextChangedWhileReading() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);send(s);
            shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
            s.refresh();
            Button stale=findButton(s.layout,"重新核对草稿");
            assertNotNull(stale);
            long now=SystemClock.elapsedRealtime();
            var other=app.home.draft(Collections.singletonList(new Item(Goal.GUEST,30,false,Mode.AUTO)));
            assertTrue(app.home.start(other,now));
            stale.performClick();
            assertNull(findButton(s.layout,"确认并开始"));
            assertNull(findButton(s.layout,"重新核对草稿"));
            assertTrue(shows(s.layout,"建议已失效"));
            assertTrue(app.home.has(Goal.GUEST));
            assertEquals(1,app.home.count());
            assertEquals(1,fake.calls);
        }
    }

    @Test public void rejectSubstitutionOnDevice() {
        fake.reply=new PlanWire.Reply("deepseek","PLAN",Collections.singletonList(
                new Item(Goal.CLOCK,30,false,Mode.AUTO)));
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s); send(s);
            assertTrue(shows(s.layout,"已拦下"));
            assertNull(findButton(s.layout,"确认并开始"));
        }
    }

    @Test public void stopAndClearOnPauseBeforeLateResult() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            EditText code=field(s.layout,"邀请码");
            click(s,SEND);
            page.pause();
            assertTrue(fake.cancelled);
            assertEquals(0,code.length());
            page.resume();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(findButton(s.layout,"确认并开始"));
            assertEquals(0,input(s.layout).length());
            assertEquals(0,app.home.count());
        }
    }

    @Test public void cancelAndTimeoutInvalidateLateResponses() {
        for (boolean timeout:new boolean[]{true,false}) {
            try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
                HomeActivity s=page.get();
                open(s);
                Runnable[] delayed=new Runnable[1];
                s.plannerExecutor=job->delayed[0]=job;
                fake.cancelled=false;
                click(s,SEND);
                if (timeout) shadowOf(Looper.getMainLooper()).idleFor(15,TimeUnit.SECONDS);
                else click(s,"返回本机规划");
                assertTrue(fake.cancelled);
                delayed[0].run();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(0,fake.calls);
                assertNull(findButton(s.layout,"确认并开始"));
                assertEquals(0,app.home.count());
                fake.calls=0;
            }
        }
    }

    @Test public void noAutomaticFallbackOrDisclosureOnFailureAndZeroBudget() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            form(s);
            Button send=findButton(s.layout,SEND);
            send.performClick();
            assertEquals(0,fake.calls);
            field(s.layout,"邀请码").setText("EXAMPLE_LEGACY_CODE");
            click(s,CHECK);
            assertEquals(0,fake.checks);
            field(s.layout,"邀请码").setText(MOCK);
            fake.unavailable=true;
            click(s,CHECK);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"未发送任务"));
            assertFalse(shows(s.layout,"sensitive-detail"));
            fake.unavailable=false;
            fake.remaining=0;
            click(s,CHECK);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(s.layout,"今日可用次数为 0"));
            assertFalse(send.isEnabled());
            send.performClick();
            assertEquals(2,fake.checks);
            assertEquals(0,fake.calls);
        }
    }

    @Test public void checkTimeoutOrPauseNeverGrantsConsent() {
        for (boolean pause:new boolean[]{true,false}) {
            try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
                HomeActivity s=page.get();
                form(s);
                EditText invite=field(s.layout,"邀请码");
                Runnable[] work=new Runnable[1];
                s.plannerExecutor=job->work[0]=job;
                click(s,CHECK);
                if (pause) { page.pause(); assertEquals(0,invite.length()); page.resume(); }
                else shadowOf(Looper.getMainLooper()).idleFor(9,TimeUnit.SECONDS);
                assertTrue(fake.cancelled);
                work[0].run();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(0,fake.checks);
                assertEquals(0,fake.calls);
                assertFalse(shows(s.layout,"任务尚未发送"));
                fake.cancelled=false;
            }
        }
    }

    @Test public void staleOrChangedServiceNeverReceivesPlan() {
        for (boolean expired:new boolean[]{true,false}) {
            try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
                HomeActivity s=page.get();
                fake.expires=2;
                open(s);
                if (expired) shadowOf(Looper.getMainLooper()).idleFor(3,TimeUnit.SECONDS);
                else field(s.layout,"服务地址").setText("https://other.example.org");
                click(s,SEND);
                assertNull(findButton(s.layout,SEND));
                assertEquals(0,fake.calls);
            }
        }
    }

    @Test public void noModeSwitchBetweenCheckAndPlan() {
        fake.reply=new PlanWire.Reply("mock","PLAN",EXAMPLE);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity s=page.get();
            open(s);
            fake.reply=new PlanWire.Reply("deepseek","PLAN",EXAMPLE);
            send(s);
            assertTrue(shows(s.layout,"服务模式已变化"));
            assertNull(findButton(s.layout,"确认并开始"));
        }
    }

    @Test public void offlineDemoAndNormalParserNeverInvokeWire() {
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            var s=page.get();
            s.wireFactory=()->{throw new AssertionError("unexpected cloud");};
            input(s.layout).setText(PlanReview.EXAMPLE);
            click(s,"生成家庭计划");
            click(s,"不接设备，先演练");
            click(s,"体验长句规划示例");
            assertTrue(shows(s.layout,"本机固定示例"));
            click(s,"确认模拟任务");
            assertEquals(0,app.home.count());
            assertFalse(app.listening);
        }
    }
}
