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
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class PlanPanelTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String CLOUD="试试云端规划", SEND="同意并发送这一次";
    private static final List<Item> EXAMPLE=Arrays.asList(
            new Item(Goal.FAMILY,30,false,Mode.AUTO),new Item(Goal.DELIVERY,30,false,Mode.AUTO));
    private static final class Fake extends PlanWire {
        int calls;
        boolean cancelled;
        Reply reply=new Reply("deepseek","PLAN",EXAMPLE);
        @Override Reply request(String endpoint,String token,String text,List<Goal> active,String scene) throws IOException {
            calls++;
            assertEquals(PlanReview.EXAMPLE,text);
            assertEquals("NONE",scene);
            assertTrue(active.isEmpty());
            if (reply==null) throw new IOException("sensitive-detail");
            return reply;
        }
        @Override void cancel() { cancelled=true; }
    }
    private final Fake fake=new Fake();

    private static EditText field(View v,String hint) {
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

    private void open(HomeActivity s) {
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
        input(s.layout).setText(PlanReview.EXAMPLE);
        click(s,CLOUD);
        assertTrue(shows(s.layout,PlanReview.EXAMPLE));
        click(s,SEND);
        assertEquals(0,fake.calls);
        field(s.layout,"服务地址").setText("https://example.org");
        EditText code=field(s.layout,"配对码");
        assertFalse(code.isSaveEnabled());
        code.setText("EXAMPLE_PAIRING_1234");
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
            EditText code=field(s.layout,"配对码");
            EditText server=field(s.layout,"服务地址");
            click(s,"返回本机规划");
            assertEquals(0,code.length());
            assertEquals(0,server.length());
            assertEquals(0,fake.calls);
            click(s,CLOUD);
            assertEquals(0,field(s.layout,"配对码").length());
            assertEquals(0,field(s.layout,"服务地址").length());
            field(s.layout,"服务地址").setText("https://example.org");
            field(s.layout,"配对码").setText("EXAMPLE_PAIRING_1234");
            fake.reply=new PlanWire.Reply("mock","CLARIFY",Collections.emptyList());
            send(s);
            assertTrue(shows(s.layout,"已连接模拟服务"));
            assertFalse(shows(s.layout,"电脑演练"));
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
            assertFalse(shows(s.layout,"sensitive-detail"));
            click(s,"返回本机规划");
            assertNull(field(s.layout,"配对码"));
            assertEquals(PlanReview.EXAMPLE,input(s.layout).getText().toString());
            input(s.layout).setText("等家人半小时");
            click(s,"生成家庭计划");
            assertNotNull(findButton(s.layout,"确认并开始"));
            assertEquals(1,fake.calls);
        }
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
            EditText code=field(s.layout,"配对码");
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
