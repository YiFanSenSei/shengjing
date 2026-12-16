package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.field;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.PlanReview;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class AppFilingTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String SUBJECT="京ICP备00000000号", APP=SUBJECT+"-12A";
    private static final String ORIGIN="https://api.example.org", QUERY="工信部备案查询";
    private static final String SEND="发送给 DeepSeek 规划";

    private static Bundle values(String number,String origin) {
        Bundle data=new Bundle();
        data.putString("shengjing.appFiling",number);
        data.putString("shengjing.teamOrigin",origin);
        return data;
    }

    private static void metadata(Bundle data) {
        App app=(App)RuntimeEnvironment.getApplication();
        shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName())
                .applicationInfo.metaData=data;
    }

    static void preset(boolean enabled) {
        metadata(values(APP,enabled ? ORIGIN : ""));
    }

    private static void noSetup(View root) {
        assertNull(field(root,"服务地址"));
        assertNull(field(root,"邀请码"));
        for (String text:new String[]{"邀请码","配对","服务地址","试试云端规划",ORIGIN})
            assertFalse(text,shows(root,text));
    }

    @Test public void requiresAnAppNumberAndOnlyOffersABareHttpsDomain() {
        assertTrue(AppFiling.parse(null).number().isEmpty());
        for (String invalid:new String[]{"",SUBJECT,SUBJECT+"-1",SUBJECT+"-1X",APP+"\n"}) {
            AppFiling result=AppFiling.parse(values(invalid,ORIGIN));
            assertTrue(result.number().isEmpty());
            assertTrue(result.teamOrigin().isEmpty());
        }
        for (String invalid:new String[]{"",ORIGIN+"/v1","http://example.org","https://127.0.0.1",
                "https://localhost",ORIGIN+":8443",ORIGIN+"?data=x","https://user@example.org"}) {
            AppFiling result=AppFiling.parse(values(APP,invalid));
            assertEquals(APP,result.number());
            assertTrue(result.teamOrigin().isEmpty());
        }
        assertEquals(ORIGIN,AppFiling.parse(values(APP,ORIGIN)).teamOrigin());
    }

    @Test public void subjectAloneNeverShowsAnAppBadge() {
        metadata(values(SUBJECT,ORIGIN));
        try (var screen=Robolectric.buildActivity(PersonalActivity.class).setup()) {
            assertFalse(shows(screen.get().layout,SUBJECT));
            assertNull(findButton(screen.get().layout,QUERY));
        }
    }

    @Test public void onlyExplicitOnlineTapOpensTheOfficialRegistryWithoutParameters() {
        metadata(values(APP,ORIGIN));
        try (var screen=Robolectric.buildActivity(PersonalActivity.class).setup()) {
            var page=screen.get();
            assertEquals(BuildConfig.CLOUD_PLANS,shows(page.layout,APP));
            assertEquals(BuildConfig.CLOUD_PLANS,findButton(page.layout,QUERY)!=null);
            assertNull(shadowOf(page).getNextStartedActivity());
            if (!BuildConfig.CLOUD_PLANS) return;
            click(page,QUERY);
            Intent intent=shadowOf(page).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW,intent.getAction());
            assertEquals("https://beian.miit.gov.cn/",intent.getDataString());
            assertNull(intent.getExtras());
            shadowOf(app).checkActivities(true);
            try {
                click(page,QUERY);
                assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            } finally { shadowOf(app).checkActivities(false); }
        }
    }

    @Test public void installedServiceIsOptInAndNeverOffersConnectionControls() {
        preset(true);
        try (var screen=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity page=screen.get();
            page.wireFactory=()->{throw new AssertionError("unexpected request");};
            noSetup(page.layout);
            if (!BuildConfig.CLOUD_PLANS) {
                assertTrue(AppFiling.read(page).teamOrigin().isEmpty());
                assertNull(findButton(page.layout,SEND));
                return;
            }
            assertTrue(shows(page.layout,"不发录音"));
            input(page.layout).setText("等家人，住址不能公开");
            click(page,SEND);
            assertTrue(shows(page.layout,"删去隐私"));
            input(page.layout).setText("等家人半小时");
            click(page,"仅用本机规划");
            assertTrue(shows(page.layout,"确认这次安排"));
            assertEquals(0,app.home.count());
        }
        try (var screen=Robolectric.buildActivity(MainActivity.class).setup()) {
            screen.get().privacy();
            View body=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            noSetup(body);
            assertTrue(shows(body,"DeepSeek"));
            assertTrue(shows(body,"无法撤回"));
        }
    }

    @Test public void oneTapRequestsOneDraftAndNeverStartsATaskAutomatically() {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS);
        preset(true);
        int[] calls={0};
        try (var screen=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity page=screen.get();
            page.plannerExecutor=Runnable::run;
            page.wireFactory=()->new PlanWire(){
                @Override Reply direct(AppFiling service,String text,List<Goal> active,String scene) {
                    calls[0]++;
                    assertEquals(ORIGIN,service.teamOrigin());
                    assertEquals(PlanReview.EXAMPLE,text);
                    assertTrue(active.isEmpty());
                    assertEquals("NONE",scene);
                    return new Reply("deepseek","PLAN",java.util.Arrays.asList(
                        new Item(Goal.FAMILY,30,false,Mode.AUTO),new Item(Goal.DELIVERY,30,false,Mode.AUTO)));
                }
            };
            input(page.layout).setText(PlanReview.EXAMPLE);
            assertEquals(0,calls[0]);
            Button send=findButton(page.layout,SEND);
            send.performClick();
            send.performClick();
            noSetup(page.layout);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1,calls[0]);
            assertTrue(shows(page.layout,"云端建议"));
            assertTrue(shows(page.layout,"DeepSeek"));
            assertNotNull(findButton(page.layout,"确认并开始"));
            assertEquals(0,app.home.count());
            shadowOf(Looper.getMainLooper()).idleFor(61,TimeUnit.SECONDS);
            click(page,"重新核对草稿");
            assertEquals(1,calls[0]);
            assertEquals(0,app.home.count());
        }
    }

    @Test public void temporaryServiceFailureOffersTheSameSentenceForLocalPlanning() {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS);
        preset(true);
        for (PlanWire.Failure reason:PlanWire.Failure.values()) {
            try (var screen=Robolectric.buildActivity(HomeActivity.class).setup()) {
                HomeActivity page=screen.get();
                page.plannerExecutor=Runnable::run;
                page.wireFactory=()->new PlanWire(){
                    @Override Reply direct(AppFiling service,String text,List<Goal> active,String scene) throws IOException {
                        throw new IOException("not for display");
                    }
                    @Override Failure failure() { return reason; }
                };
                input(page.layout).setText("等家人半小时");
                click(page,SEND);
                shadowOf(Looper.getMainLooper()).idle();
                noSetup(page.layout);
                assertFalse(shows(page.layout,"not for display"));
                click(page,"改用本机规划");
                assertTrue(shows(page.layout,"确认这次安排"));
                assertFalse(shows(page.layout,"云端建议"));
                assertEquals(0,app.home.count());
            }
        }
    }

    @Test public void leavingStopsAQueuedDirectCallAndNeverRestoresConsent() {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS);
        preset(true);
        try (var screen=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity page=screen.get();
            Runnable[] queued={null};
            page.plannerExecutor=job->queued[0]=job;
            page.wireFactory=()->new PlanWire(){
                @Override Reply direct(AppFiling service,String text,List<Goal> active,String scene) {
                    throw new AssertionError("stale request");
                }
            };
            input(page.layout).setText(PlanReview.EXAMPLE);
            click(page,SEND);
            click(page,"返回本机规划");
            queued[0].run();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(PlanReview.EXAMPLE,input(page.layout).getText().toString());
            assertEquals(0,app.home.count());
            click(page,SEND);
            screen.pause();
            queued[0].run();
            screen.resume();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0,input(page.layout).length());
            assertFalse(shows(page.layout,"云端建议"));
            noSetup(page.layout);
        }
    }
}
