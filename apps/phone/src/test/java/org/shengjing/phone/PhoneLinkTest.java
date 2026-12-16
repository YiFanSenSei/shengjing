package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Real HTTPS via evaluation.phone_link, USB provisioning simulated by app-private test storage. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class PhoneLinkTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    static void install(App app) throws Exception {
        install(app,"SHENGJING_TEST_PAIR","mock");
    }

    private static void install(App app,String variable,String mode) throws Exception {
        AppFilingTest.preset(false);
        String path=System.getenv(variable);
        Assume.assumeTrue(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG && path!=null);
        byte[] bytes=Files.readAllBytes(Path.of(path));
        PhonePair pair=PhonePair.parse(bytes,System.currentTimeMillis()/1000L);
        assertEquals(mode,pair.mode);
        assertTrue(pair.origin.startsWith("https://127.0.0.1:"));
        Files.write(app.getFilesDir().toPath().resolve("phone-session.json"),bytes);
        assertNotNull(PhonePair.read(app));
    }

    private boolean shows(View v,String value) {
        if (v.getVisibility()!=View.VISIBLE) return false;
        if (v instanceof TextView t && t.getText().toString().contains(value)) return true;
        if (v instanceof ViewGroup g) for (int i=0;i<g.getChildCount();i++)
            if (shows(g.getChildAt(i),value)) return true;
        return false;
    }

    @Test public void exactlyOneRealRequestAfterConsentAndNoExecution() throws Exception {
        install(app);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity screen=page.get();
            FutureTask<?>[] work=new FutureTask<?>[1];
            screen.plannerExecutor=job->{
                assertNull(work[0]);
                work[0]=new FutureTask<Void>(job,null);
                new Thread(work[0],"paired-https-test").start();
            };
            click(screen,"用示例试连电脑");
            assertTrue(shows(screen.layout,"电脑演练"));
            assertNull(work[0]);
            click(screen,"同意并发送这一次");
            work[0].get(18,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(shows(screen.layout,"模拟服务返回了示例"));
            assertTrue(shows(screen.layout,"等家人"));
            assertTrue(shows(screen.layout,"等快递或外卖"));
            assertNull(findButton(screen.layout,"确认并开始"));
            assertEquals(0,app.home.count());
            assertFalse(app.listening);
            click(screen,"返回本机规划");
            click(screen,"忘记电脑配对");
            assertNull(PhonePair.read(app));
            assertNull(findButton(screen.layout,"用示例试连电脑"));
        } finally { PhonePair.forget(app); }
    }

    @Test public void pairedCampusReturnsDraftOnlyAfterConsent() throws Exception {
        campus(false);
    }

    @Test public void pairedCampusRateLimitOffersLocalDraftWithoutRetry() throws Exception {
        campus(true);
    }

    private void campus(boolean limited) throws Exception {
        install(app,"SHENGJING_TEST_CAMPUS","whu");
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity screen=page.get();
            FutureTask<?>[] work=new FutureTask<?>[1];
            screen.plannerExecutor=job->{
                assertNull(work[0]);
                work[0]=new FutureTask<Void>(job,null);
                new Thread(work[0],"campus-https-test").start();
            };
            HomeActivityTest.input(screen.layout).setText(limited ?
                    "帮我等快递二十分钟，只提醒一次" : "等家人半小时，快递来了只提醒一次");
            click(screen,"试试云端规划");
            assertTrue(shows(screen.layout,"电脑转交校内模型服务"));
            assertNull(work[0]);
            click(screen,"同意并发送这一次");
            work[0].get(18,TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            if (limited) {
                assertTrue(shows(screen.layout,"请求过于频繁"));
                assertFalse(shows(screen.layout,"重新配对"));
                assertNull(findButton(screen.layout,"确认并开始"));
                click(screen,"用本机生成草稿");
                assertTrue(shows(screen.layout,"等快递或外卖 · 20 分钟"));
                assertTrue(shows(screen.layout,"同一次来访只提醒一次"));
                assertFalse(shows(screen.layout,"云端建议"));
            } else {
                assertTrue(shows(screen.layout,"校内模型服务"));
                assertTrue(shows(screen.layout,"等家人"));
                assertTrue(shows(screen.layout,"等快递或外卖"));
            }
            assertNotNull(findButton(screen.layout,"确认并开始"));
            assertEquals(0,app.home.count());
            assertFalse(app.listening);
        } finally { PhonePair.forget(app); }
    }

    @Test public void withdrawnSessionNeverFallsBackToOtherService() throws Exception {
        install(app);
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity screen=page.get();
            screen.plannerExecutor=job->{throw new AssertionError("stale pairing used");};
            click(screen,"用示例试连电脑");
            PhonePair.forget(app);
            click(screen,"同意并发送这一次");
            assertNull(findButton(screen.layout,"同意并发送这一次"));
            assertNotNull(findButton(screen.layout,"检查电脑配对"));
            assertEquals(0,app.home.count());
        } finally { PhonePair.forget(app); }
    }

    @Test public void damagedPairCanAlwaysBeForgotten() throws Exception {
        Assume.assumeTrue(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG);
        AppFilingTest.preset(false);
        Path path=app.getFilesDir().toPath().resolve("phone-session.json");
        Files.write(path,new byte[]{1,2,3});
        try (var page=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity screen=page.get();
            click(screen,"忘记电脑配对");
            assertFalse(Files.exists(path));
            assertNull(findButton(screen.layout,"用示例试连电脑"));
        } finally { PhonePair.forget(app); }
    }
}
