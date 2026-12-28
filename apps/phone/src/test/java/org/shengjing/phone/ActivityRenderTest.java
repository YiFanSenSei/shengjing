package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import org.shengjing.core.HomeSounds;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.shengjing.core.Policy;

/** Android activity snapshots with synthetic state. No microphone, paired device or test recording. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, qualifiers="zh-rCN-w390dp-h844dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ActivityRenderTest {
    private static final String OUTPUT = System.getenv("SHENGJING_UI_DIR");
    private final App app = (App) RuntimeEnvironment.getApplication();

    @Test public void brandKeepsItsOwnColorsOnBothSurfaces() {
        app.store.visual("follow_system",false);
        for (boolean dark : new boolean[]{false,true}) {
            app.store.visual("high_contrast",dark);
            try (var screen=Robolectric.buildActivity(MainActivity.class).setup()) {
                var matches=new java.util.ArrayList<View>();
                screen.get().getWindow().getDecorView().findViewsWithText(matches,"知更",View.FIND_VIEWS_WITH_TEXT);
                TextView brand=matches.stream().filter(TextView.class::isInstance)
                        .map(TextView.class::cast).filter(view->"知更".contentEquals(view.getText()))
                        .findFirst().orElseThrow();
                assertNotNull(brand.getCompoundDrawablesRelative()[0]);
                assertNull(brand.getCompoundDrawableTintList());
            }
        }
    }

    /** Use the same adaptive icon resource as the launcher, with the Android test device's mask. */
    @Test public void connectedLauncherIcon() throws IOException {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && !BuildConfig.DEBUG && OUTPUT!=null);
        File folder=new File(OUTPUT);
        assertTrue(folder.isDirectory() || folder.mkdirs());
        var icon = app.getApplicationInfo().loadIcon(app.getPackageManager());
        assertNotNull(icon);
        Bitmap bitmap=Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);
        try (FileOutputStream stream=new FileOutputStream(new File(folder,"connected-icon.png"))) {
            icon.setBounds(0,0,512,512);
            icon.draw(new Canvas(bitmap));
            assertNotEquals(0,bitmap.getPixel(256,256));
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));
        } finally {
            bitmap.recycle();
        }
    }

    private static void checkText(View view, int touch, PrintWriter out) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof TextView text && text.length() > 0) {
            String label = text.getText().toString().replace('\n', ' ');
            if (text.getLayout() == null) {
                out.println("UNMEASURED " + label);
            } else {
                int height = view.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
                if (text.getLayout().getHeight() > height + 1) out.println("HEIGHT " + label);
                for (int i = 0; i < text.getLineCount(); i++) {
                    if (text.getLayout().getEllipsisCount(i) > 0) out.println("ELLIPSIS " + label);
                    if (text.getLayout().getLineMax(i) > text.getLayout().getWidth() + 1)
                        out.println("WIDTH " + label);
                }
            }
            if (text instanceof Button && (view.getHeight() < touch || view.getWidth() < touch))
                out.println("TOUCH " + label);
        }
        if (view instanceof ViewGroup group)
            for (int i=0; i<group.getChildCount(); i++) checkText(group.getChildAt(i), touch, out);
    }

    private static ScrollView findScroller(View view) {
        if (view instanceof ScrollView scroll) return scroll;
        if (view instanceof ViewGroup group) {
            for (int i=0; i<group.getChildCount(); i++) {
                ScrollView found = findScroller(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void capture(View content, File file) throws IOException {
        Bitmap image=Bitmap.createBitmap(content.getWidth(), content.getHeight(), Bitmap.Config.ARGB_8888);
        try (FileOutputStream out = new FileOutputStream(file)) {
            Canvas canvas = new Canvas(image);
            canvas.drawColor(0xffffffff);
            content.draw(canvas);
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            image.recycle();
        }
    }

    private <T extends PhoneScreen> void preview(Class<T> type, String name, int width, int height,
                                                  float scale, boolean bottom) throws IOException {
        try (var page=Robolectric.buildActivity(type).setup()) {
            T activity=page.get();
            if(activity instanceof MainActivity main){
                // Repeatable light phases for reviewing the actual Android rendering.
                int hour=switch(name){
                    case "dawn" -> 7;
                    case "daylight","day-window-live" -> 12;
                    case "sunset" -> 17;
                    case "moon" -> 21;
                    default -> -1;
                };
                if(hour>=0){
                    long instant=java.time.ZonedDateTime.now().withHour(hour).toInstant().toEpochMilli();
                    main.wallTime=()->instant;
                }
            }
            activity.refresh();
            if(name.endsWith("duration-choice")){
                HomeActivityTest.click(activity,"等家人");
                HomeActivityTest.click(activity,"10 分钟");
                assertTrue(PlanPanelTest.shows(activity.layout,"等家人 · 10 分钟"));
            }
            if(name.endsWith("device-options"))HomeActivityTest.click(activity,"设备与帮助");
            if(name.endsWith("home-visits")){
                HomeActivityTest.click(activity,"更多来访安排");
                assertTrue(PlanPanelTest.shows(activity.layout,"来访预约"));
                assertTrue(PlanPanelTest.shows(activity.layout,"等候 30 分钟"));
            }
            if (name.endsWith("direct-wait")) {
                HomeActivity home=(HomeActivity)activity;
                home.plannerExecutor=ignored->{};
                HomeActivityTest.input(home.layout).setText(org.shengjing.core.PlanReview.EXAMPLE);
                HomeActivityTest.click(home,"发送给 DeepSeek 规划");
                View panel=(View)PreferenceFlowTest.findButton(home.layout,"返回本机规划").getParent();
                assertEquals(0,((ViewGroup)panel.getParent()).indexOfChild(panel));
            }
            if(name.endsWith("drill")){
                HomeActivityTest.click(activity,"节奏辨认练习");
                HomeActivityTest.click(activity,"开始看节奏");
            }
            if(name.endsWith("family-review")){
                AccessActivityTest.draft((AccessActivity)activity);
            }
            if (name.endsWith("house-connected")) {
                HomeActivityTest.click(activity,"用示例试连电脑");
            }
            if (name.endsWith("house-options")) {
                HomeActivityTest.click(activity,"不用打字，选常用组合");
            }
            if (name.endsWith("house-consent") || name.endsWith("house-invited")) {
                HomeActivityTest.input(activity.layout).setText(org.shengjing.core.PlanReview.EXAMPLE);
                HomeActivityTest.click(activity,"试试云端规划");
            }
            if (name.endsWith("house-invited")) {
                HomeActivity home=(HomeActivity)activity;
                home.plannerExecutor=Runnable::run;
                home.wireFactory=()->new PlanWire() {
                    @Override Access access(String origin,String token) { return new Access("mock",3,3600); }
                };
                PlanPanelTest.field(home.layout,"服务地址").setText("https://example.org");
                PlanPanelTest.field(home.layout,"邀请码").setText("sj_m_"+"a".repeat(32));
                HomeActivityTest.click(home,"检查邀请码");
            }
            if (name.endsWith("house-example")) {
                HomeActivityTest.click(activity,"不接设备，先演练");
                HomeActivityTest.click(activity,"体验长句规划示例");
            }
            if (name.endsWith("house-plan")) {
                HomeActivityTest.input(activity.layout).setText("等快递20分钟，等家人半小时，留意闹钟15分钟");
                HomeActivityTest.click(activity,"生成家庭计划");
            }
            if (name.endsWith("helper-draft")) {
                HomeActivityTest.input(activity.layout).setText("等快递20分钟，等家人半小时");
                HomeActivityTest.click(activity,"生成家庭计划");
                assertTrue(PlanPanelTest.shows(activity.layout,"确认并开始"));
                assertEquals(0,app.home.count());
            }
            if (name.endsWith("helper-bell") || name.endsWith("helper-receipt")) {
                assertTrue(PlanPanelTest.shows(activity.layout,"可能听到门铃"));
                assertTrue(PlanPanelTest.shows(activity.layout,"家人到了"));
                assertTrue(PlanPanelTest.shows(activity.layout,"快递或外卖到了"));
                assertEquals(2,app.home.count());
                if (name.endsWith("helper-receipt")) {
                    var family=app.home.tasks().stream().filter(t->t.goal()==
                            org.shengjing.core.HomeRequest.Goal.FAMILY).findFirst().get();
                    long deadline=family.endsAt();
                    HomeActivityTest.click(activity,"快递或外卖到了");
                    assertTrue(PlanPanelTest.shows(activity.layout,"已确认快递或外卖到达"));
                    assertFalse(PlanPanelTest.shows(activity.layout,"是哪一项来访"));
                    assertEquals(1,app.home.count());
                    assertTrue(family.active());
                    assertEquals(deadline,family.endsAt());
                }
            }
            if (name.endsWith("appointment-draft")) HomeActivityTest.click(activity,"试一条预约");
            if (name.endsWith("review-queue") || name.endsWith("review-ring")) {
                HomeActivityTest.click(activity,"不接设备，先演练");
                HomeActivityTest.click(activity,name.endsWith("review-ring")?"模拟待确认铃声":"演练先后两次来访");
            }
            if (name.endsWith("house-practice")) {
                HomeActivityTest.click(activity,"不接设备，先演练");
                HomeActivityTest.click(activity,"模拟敲门");
                HomeActivityTest.click(activity,"模拟门铃");
            }
            if (name.endsWith("house-usual") || name.endsWith("house-adjust")) {
                HomeActivityTest.click(activity,"不接设备，先演练");
                HomeActivityTest.click(activity,"演练常用组合建议");
                assertTrue(PlanPanelTest.shows(activity.layout,"先核对常用组合"));
                if (name.endsWith("house-adjust")) {
                    HomeActivityTest.click(activity,"先核对常用组合");
                    HomeActivityTest.click(activity,"确认模拟任务");
                    HomeActivityTest.click(activity,"调整 · 等家人");
                    HomeActivityTest.click(activity,"缩短 5 分钟");
                    assertTrue(PlanPanelTest.shows(activity.layout,"调整后还剩 25 分钟"));
                }
            }
            if (name.endsWith("house-follow")) {
                HomeActivityTest.click(activity,"不接设备，先演练");
                HomeActivityTest.click(activity,"等家人");
                HomeActivityTest.click(activity,"确认模拟任务");
                HomeActivityTest.click(activity,"模拟敲门");
                HomeActivityTest.click(activity,"模拟闹钟");
                HomeActivityTest.click(activity,"再加一项任务");
                HomeActivityTest.input(activity.layout).setText("帮我继续留意刚才的动静");
                HomeActivityTest.click(activity,"生成家庭计划");
                assertTrue(PlanPanelTest.shows(activity.layout,"只需新增闹钟"));
            }
            if (name.endsWith("visit-plan") || name.endsWith("visit-practice")) {
                PreferenceFlowTest.findButton(activity.layout,"等快递或外卖").performClick();
                if (name.endsWith("visit-practice")) {
                    PreferenceFlowTest.findButton(activity.layout,"先演练一次").performClick();
                    PreferenceFlowTest.findButton(activity.layout,"模拟敲门").performClick();
                }
            }
            // Settle one-off entrance effects without trying to drain periodic refresh timers.
            shadowOf(Looper.getMainLooper()).idleFor(550, TimeUnit.MILLISECONDS);
            assertEquals(scale, activity.getResources().getConfiguration().fontScale, .01f);
            if ("listening".equals(name) || name.endsWith("window-live")) {
                assertNotNull(app.levelListener);
                if(name.endsWith("window-live")){
                    // A short deterministic amplitude history, not a recording.
                    for(double db:new double[]{-57,-52,-42,-23,-32,-49,-54,-36,-19,-15,-26,-45,-51,-27,-36,-50}){
                        app.levelListener.accept(db);
                        shadowOf(Looper.getMainLooper()).idleFor(235,TimeUnit.MILLISECONDS);
                        app.sessionReport.completedWindow(SystemClock.elapsedRealtime());
                    }
                }
                app.levelListener.accept(-20);
                shadowOf(Looper.getMainLooper()).idleFor(270, TimeUnit.MILLISECONDS);
            }
            View content=activity.findViewById(android.R.id.content);
            assertNotNull(content);
            content.measure(View.MeasureSpec.makeMeasureSpec(activity.dp(width), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(activity.dp(height), View.MeasureSpec.EXACTLY));
            content.layout(0, 0, content.getMeasuredWidth(), content.getMeasuredHeight());
            File folder=new File(OUTPUT);
            assertTrue(folder.isDirectory() || folder.mkdirs());
            File report = new File(folder, name+".txt");
            try (PrintWriter out = new PrintWriter(report, "UTF-8")) {
                out.println("viewport="+width+"x"+height+"dp  fontScale="+scale+
                            "  chineseGlyphs="+new Paint().hasGlyph("声"));
                checkText(content, activity.dp(48), out);
            }
            ScrollView scroll = findScroller(content);
            if(name.endsWith("home-visits")){
                // Check the actual viewport after expansion, including the disclosure button.
                assertNotNull(scroll);
                scroll.computeScroll();
                for(String label:new String[]{"收起来访安排","来访预约"}){
                    Button row=PreferenceFlowTest.findButton(content,label);
                    Rect r=new Rect();
                    row.getDrawingRect(r);
                    scroll.offsetDescendantRectToMyCoords(row,r);
                    r.offset(0,-scroll.getScrollY());
                    assertTrue(name+" "+label+" outside viewport: "+r+" / "+scroll.getHeight(),
                            r.top>=0 && r.bottom<=scroll.getHeight());
                }
            }else if (scroll != null) scroll.scrollTo(0,0);
            if(name.endsWith("home-paused") || name.endsWith("home-start")){
                String title=name.endsWith("home-paused")?"恢复真实提醒":"开始监听";
                Button control=PreferenceFlowTest.findButton(content,title);
                assertNotNull(control);
                Rect bounds=new Rect();
                control.getDrawingRect(bounds);
                scroll.offsetDescendantRectToMyCoords(control,bounds);
                assertTrue("Listening action must fit in first viewport "+title+bounds,
                        bounds.top>=0 && bounds.bottom<=scroll.getHeight()-scroll.getPaddingBottom());
            }
            capture(content,new File(folder, name+".png"));
            if(name.endsWith("visitor")) {
                Button ack=PreferenceFlowTest.findButton(content,"已看到");
                assertNotNull(ack);
                assertEquals(View.VISIBLE,ack.getVisibility());
                Rect bounds=new Rect();
                ack.getDrawingRect(bounds);
                scroll.offsetDescendantRectToMyCoords(ack,bounds);
                assertTrue("Acknowledgement must fit in the first viewport "+bounds,
                        bounds.top>=0 && bounds.bottom<=scroll.getHeight()-scroll.getPaddingBottom());
            }
            var lines=java.nio.file.Files.readAllLines(report.toPath());
            assertTrue("Android render check "+name+" "+lines,
                    lines.size()==1 && lines.get(0).contains("chineseGlyphs=true"));
            if (bottom && scroll != null && scroll.getChildCount()>0) {
                scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                if (scroll.getScrollY()>0) capture(content,new File(folder, name+"-bottom.png"));
            }
        }
    }

    private void listen() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        app.status="正在本机监听";
        app.featuresAvailable=true;
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.begin(now);
        app.sessionReport.completedWindow(now);
    }

    private void visit() {
        listen();
        long now=SystemClock.elapsedRealtime();
        app.beginWait();
        Alerts.show(app,app.policy.observe(Policy.Kind.DOORBELL, .96f, now).alert);
    }

    private void showCheck(String prefix, int width,int height,float scale) throws IOException {
        PersonalMelodyTest.draft(app.sounds);
        preview(MelodyLearningActivity.class,prefix+"melody",width,height,scale,true);
        app.sounds.cancel();
        // Synthetic features exercise the local recheck UI without storing a recording.
        float[] features = new float[HomeSounds.SIZE];
        features[3]=1f;
        for(int i=0;i<HomeSounds.EXAMPLES;i++){
            long at=5000L*i;
            assertTrue(app.sounds.begin(Policy.Kind.DOORBELL,at));
            app.sounds.observe(at+1500,new float[]{0,.2f,0,0,0,0},features);
            app.sounds.finishIfDue(at+4000);
        }
        preview(SoundLearningActivity.class,prefix+"lesson",width,height,scale,true);
        // Leaving the screen discards the draft. Recreate it for the saved-profile tests.
        app.sounds.cancel();
        for (int i=0; i<HomeSounds.EXAMPLES; i++) {
            long at=5000L*i;
            assertTrue(app.sounds.begin(Policy.Kind.DOORBELL,at));
            app.sounds.observe(at+1500,new float[]{0,.2f,0,0,0,0},features);
            app.sounds.finishIfDue(at+4000);
        }
        app.sounds.save();
        assertTrue(app.sounds.beginCheck(Policy.Kind.DOORBELL,SystemClock.elapsedRealtime()));
        preview(SoundLearningActivity.class,prefix+"verify",width,height,scale,false);

        // Show what the user sees on the second attempt, then the separate
        // save decision. The same synthetic profile backs both screen sizes.
        app.sounds.cancel();
        float[] raw = {0,.10f,0,0,0,0};
        float[] mistake = features.clone();
        mistake[6] = .5f;
        assertTrue(app.sounds.beginIgnore(0));
        app.sounds.observe(1500,raw,mistake);
        app.sounds.finishIgnore(4000);
        assertEquals(2,app.sounds.ignoreStep());
        assertTrue(app.sounds.beginIgnore(SystemClock.elapsedRealtime()));
        preview(SoundLearningActivity.class,prefix+"ignore",width,height,scale,true);
        app.sounds.cancel();
        for (int i=0; i<2; i++) {
            long at=5000L*i;
            assertTrue(app.sounds.beginIgnore(at));
            app.sounds.observe(at+1500,raw,mistake);
            app.sounds.finishIgnore(at+4000);
        }
        assertTrue(app.sounds.ignoreReady());
        preview(SoundLearningActivity.class,prefix+"ignore-confirm",width,height,scale,true);
        assertFalse(app.sounds.hasIgnoredBell());
    }

    private void assistantScreens(String prefix, int w, int h, float scale) throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT != null && !OUTPUT.isEmpty());
        listen();
        preview(VisitActivity.class,prefix+"assistant",w,h,scale,true);
        preview(VisitActivity.class,prefix+"visit-plan",w,h,scale,true);
        preview(VisitActivity.class,prefix+"visit-practice",w,h,scale,true);
        long now=SystemClock.elapsedRealtime();
        app.sessionReport.completedWindow(now);
        assertTrue(app.startPlan(app.assistant.draft(org.shengjing.core.VisitIntent.Goal.DELIVERY,
                30,org.shengjing.core.VisitIntent.Mode.AUTO)));
        for (var action : app.events.observe(now,new float[]{.93f,0,0},false,0).actions) Alerts.show(app,action);
        assertTrue(app.assistant.linkedId() > 0);
        preview(VisitActivity.class,prefix+"visit-check",w,h,scale,true);
        assertTrue(app.answerVisit(app.assistant.token(),app.assistant.linkedId(),true));
        preview(VisitActivity.class,prefix+"visit-done",w,h,scale,true);
        assertNull(shadowOf(app).getNextStartedService());
    }

    private void houseScreens(String prefix,int w,int h,float scale) throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        preview(HomeActivity.class,prefix+"house",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-options",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-example",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-practice",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-follow",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-usual",w,h,scale,true);
        preview(HomeActivity.class,prefix+"house-adjust",w,h,scale,true);
        listen();
        preview(HomeActivity.class,prefix+"house-plan",w,h,scale,true);
        var service=Robolectric.buildService(ListeningService.class).create();
        try {
            var req=org.shengjing.core.HomeRequest.parse("等快递20分钟，等家人半小时，留意闹钟15分钟");
            assertTrue(app.startHome(app.home.draft(req.items)));
            preview(MainActivity.class,prefix+"home-tasks",w,h,scale,true);
            HomeActivityTest.frame(service.get(),500,Policy.Kind.KNOCK);
            assertEquals(2,app.home.candidates(app.latestId));
            preview(HomeActivity.class,prefix+"house-door",w,h,scale,true);
            HomeActivityTest.frame(service.get(),8000,Policy.Kind.ALARM);
            assertNotNull(app.home.pending(true));
            preview(HomeActivity.class,prefix+"house-both",w,h,scale,true);
            preview(MainActivity.class,prefix+"inbox-visitor",w,h,scale,false);
            var clock=app.home.pending(true);
            assertTrue(app.answerHome(clock.id,clock.event(),true));
            assertTrue(app.home.remember(clock.id,false));
            preview(HomeActivity.class,prefix+"house-after",w,h,scale,true);
        } finally { service.destroy(); }
    }

    @Test public void assistedConsentPaired() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG && OUTPUT!=null && !OUTPUT.isEmpty());
        PhoneLinkTest.install(app);
        try {
            preview(HomeActivity.class,"house-paired",390,844,1f,true);
            preview(HomeActivity.class,"house-connected",390,844,1f,true);
        } finally { PhonePair.forget(app); }
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void assistedConsentPairedLarge() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && BuildConfig.DEBUG && OUTPUT!=null && !OUTPUT.isEmpty());
        PhoneLinkTest.install(app);
        RuntimeEnvironment.setFontScale(2f);
        try {
            preview(HomeActivity.class,"large-house-paired",320,600,2f,true);
            preview(HomeActivity.class,"large-house-connected",320,600,2f,true);
        } finally {
            PhonePair.forget(app);
            RuntimeEnvironment.setFontScale(1f);
        }
    }

    @Test public void assistedConsent() throws Exception {
        AppFilingTest.preset(false);
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && OUTPUT!=null && !OUTPUT.isEmpty());
        preview(HomeActivity.class,"house-consent",390,844,1f,true);
        preview(HomeActivity.class,"house-invited",390,844,1f,true);
    }
    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void assistedConsentLarge() throws Exception {
        AppFilingTest.preset(false);
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && OUTPUT!=null && !OUTPUT.isEmpty());
        RuntimeEnvironment.setFontScale(2f);
        try {
            preview(HomeActivity.class,"large-house-consent",320,600,2f,true);
            preview(HomeActivity.class,"large-house-invited",320,600,2f,true);
        }
        finally { RuntimeEnvironment.setFontScale(1f); }
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void installedServiceLarge() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.CLOUD_PLANS && OUTPUT!=null && !OUTPUT.isEmpty());
        AppFilingTest.preset(true);
        RuntimeEnvironment.setFontScale(2f);
        try {
            preview(HomeActivity.class,"large-direct-form",320,600,2f,true);
            preview(HomeActivity.class,"large-direct-wait",320,600,2f,true);
        } finally { RuntimeEnvironment.setFontScale(1f); }
    }

    @Test public void familyDashboard() throws Exception { houseScreens("",390,844,1f); }

    private void helperFlow(String prefix,int width,int height,float scale) throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        listen();
        preview(HomeActivity.class,prefix+"helper-draft",width,height,scale,true);
        var service=Robolectric.buildService(ListeningService.class).create();
        try {
            var request=org.shengjing.core.HomeRequest.parse("等快递20分钟，等家人半小时");
            assertTrue(app.startHome(app.home.draft(request.items)));
            HomeActivityTest.frame(service.get(),500,Policy.Kind.DOORBELL);
            assertEquals(2,app.home.candidates(app.latestId));
            preview(HomeActivity.class,prefix+"helper-bell",width,height,scale,true);
            preview(HomeActivity.class,prefix+"helper-receipt",width,height,scale,true);
        } finally { service.destroy(); }
    }

    @Test public void doorbellConfirmation() throws Exception {
        helperFlow("",390,844,1f);
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void largeDoorbellConfirmation() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        try { helperFlow("large-",320,600,2f); }
        finally { RuntimeEnvironment.setFontScale(1f); }
    }

    @Test public void highContrastDoorbellConfirmation() throws Exception {
        app.store.visual("high_contrast",true);
        try { helperFlow("night-",390,844,1f); }
        finally { app.store.visual("high_contrast",false); }
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void compactFamilyDashboard() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        try { houseScreens("large-",320,600,2f); }
        finally { RuntimeEnvironment.setFontScale(1f); }
    }

    @Test public void ordinaryAssistant() throws Exception {
        assistantScreens("",390,844,1f);
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void compactAssistant() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        try { assistantScreens("large-",320,600,2f); }
        finally { RuntimeEnvironment.setFontScale(1f); }
    }

    private void dailyTools(String prefix,int w,int h,float scale) throws IOException {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        preview(PersonalActivity.class,prefix+"personal",w,h,scale,true);
        preview(AccessActivity.class,prefix+"access",w,h,scale,true);
        preview(AccessActivity.class,prefix+"drill",w,h,scale,true);
        preview(AccessActivity.class,prefix+"family-review",w,h,scale,true);
        preview(AppointmentActivity.class,prefix+"appointment-draft",w,h,scale,true);
        preview(HomeActivity.class,prefix+"review-queue",w,h,scale,true);
        preview(HomeActivity.class,prefix+"review-ring",w,h,scale,true);
        app.store.profile("elder");
        preview(MainActivity.class,prefix+"elder",w,h,scale,true);
        listen();
        app.clues.observe(SystemClock.elapsedRealtime(),new float[]{.24f,0,0},
                new String[]{"below_threshold","below_threshold","below_threshold"},-42,32);
        preview(MissedActivity.class,prefix+"missed",w,h,scale,true);
        app.store.profile("hearing");
        visit();
        preview(MainActivity.class,prefix+"hearing-visitor",w,h,scale,true);
        preview(WeeklyActivity.class,prefix+"week",w,h,scale,true);
        app.store.profile("combined");
        preview(MainActivity.class,prefix+"combined",w,h,scale,true);
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test @Config(sdk=35,qualifiers="zh-rCN-w360dp-h735dp-port-xxhdpi")
    public void mutedPhoneWithLargerSystemFont() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        RuntimeEnvironment.setFontScale(1.15f);
        try{
            listen();
            app.getSystemService(android.media.AudioManager.class)
                .setRingerMode(android.media.AudioManager.RINGER_MODE_SILENT);
            for(boolean dark:new boolean[]{false,true}){
                app.store.visual("high_contrast",dark);
                preview(MainActivity.class,(dark?"night":"sunny")+"-silent-window-live",360,735,1.15f,false);
            }
        }finally{RuntimeEnvironment.setFontScale(1f);}
    }

    @Test @Config(sdk=35,qualifiers="zh-rCN-w360dp-h735dp-port-xxhdpi")
    public void narrowDurationOptions() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        RuntimeEnvironment.setFontScale(1.1f);
        try{
            listen();
            preview(HomeActivity.class,"narrow-duration-choice",360,735,1.1f,true);
        }finally{RuntimeEnvironment.setFontScale(1f);}
    }

    @Test public void bothHomeThemesWithActiveTasks() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        listen();
        var request=org.shengjing.core.HomeRequest.parse("等快递20分钟，等家人半小时");
        assertTrue(app.startHome(app.home.draft(request.items)));
        for(boolean contrast:new boolean[]{false,true}){
            app.store.visual("high_contrast",contrast);
            String prefix=contrast?"contrast-":"day-";
            preview(MainActivity.class,prefix+"window-live",390,844,1f,true);
            preview(OptionsActivity.class,prefix+"settings",390,844,1f,true);
            preview(SoundLearningActivity.class,prefix+"sounds",390,844,1f,true);
            assertEquals(2,app.home.count());
        }
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test public void dailyAssistance() throws Exception {dailyTools("",390,844,1f);}

    @Test @Config(sdk=35,qualifiers="zh-rCN-w390dp-h844dp-port-night-xhdpi")
    public void darkAssistance() throws Exception {
        app.store.visual("follow_system",true);
        dailyTools("night-",390,844,1f);
        app.store.profile("standard");
        preview(HomeActivity.class,"night-house",390,844,1f,true);
    }

    @Test @Config(sdk=35,qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void largeAssistance() throws Exception {
        RuntimeEnvironment.setFontScale(2f);
        try{dailyTools("large-",320,600,2f);}
        finally{RuntimeEnvironment.setFontScale(1f);}
    }

    @Test public void windowLightPhases() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        listen();
        for(String phase:new String[]{"dawn","daylight","sunset","moon"})
            preview(MainActivity.class,phase,390,844,1f,false);
        assertTrue(app.listening);
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test public void choiceAndDisclosure() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT!=null && !OUTPUT.isEmpty());
        preview(MainActivity.class,"device-options",390,844,1f,true);
        listen();
        preview(HomeActivity.class,"duration-choice",390,844,1f,false);
        app.store.visual("high_contrast",true);
        try {preview(HomeActivity.class,"night-duration-choice",390,844,1f,false);}
        finally {app.store.visual("high_contrast",false);}
    }

    @Test public void ordinaryPhone() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT != null && !OUTPUT.isEmpty());
        preview(MainActivity.class, "home", 390,844,1f, true);
        preview(MainActivity.class,"home-visits",390,844,1f,true);
        preview(SetupActivity.class, "setup", 390,844,1f, false);
        app.store.visual("opaque",true);
        app.store.visual("reduce_motion",true);
        preview(MainActivity.class,"plain",390,844,1f,false);
        app.store.visual("opaque",false);
        app.store.visual("reduce_motion",false);
        listen();
        preview(MainActivity.class, "listening", 390,844,1f,true);
        app.policy.setQuiet(true);
        preview(MainActivity.class, "quiet", 390,844,1f,true);
        app.policy.setQuiet(false);
        visit();
        preview(MainActivity.class, "visitor", 390,844,1f, true);
        preview(HistoryActivity.class, "history", 390,844,1f, true);
        preview(OptionsActivity.class, "preferences", 390,844,1f, true);
        preview(SoundLearningActivity.class, "learning", 390,844,1f, true);
        preview(CompanionActivity.class, "companion", 390,844,1f, false);
        showCheck("",390,844,1f);
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test @Config(sdk=35, qualifiers="zh-rCN-w320dp-h600dp-port-xhdpi")
    public void compactPhoneDoubleFont() throws Exception {
        org.junit.Assume.assumeTrue(OUTPUT != null && !OUTPUT.isEmpty());
        RuntimeEnvironment.setFontScale(2f);
        try {
            preview(MainActivity.class,"large-home-start",320,600,2f,true);
            preview(HomeActivity.class,"large-duration-choice",320,600,2f,true);
            preview(MainActivity.class,"large-home-visits",320,600,2f,true);
            listen();
            app.policy.setQuiet(true);
            preview(MainActivity.class,"large-home-paused",320,600,2f,true);
            app.policy.setQuiet(false);
            visit();
            preview(MainActivity.class, "large-visitor", 320,600,2f,true);
            app.store.visual("readable",true);
            preview(MainActivity.class,"large-readable-visitor",320,600,2f,false);
            app.store.visual("readable",false);
            preview(HistoryActivity.class, "large-history", 320,600,2f,true);
            preview(OptionsActivity.class, "large-preferences", 320,600,2f,true);
            preview(SoundLearningActivity.class, "large-learning", 320,600,2f,true);
            showCheck("large-",320,600,2f);
        } finally {
            RuntimeEnvironment.setFontScale(1f);
        }
    }
}
