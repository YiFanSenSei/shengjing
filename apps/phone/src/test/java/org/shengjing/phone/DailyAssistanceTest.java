package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.Policy;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class DailyAssistanceTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    @Test public void fourDestinationsAndLocalProfileDoNotStartAService(){
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity page=activity.get();
            View root=page.findViewById(android.R.id.content);
            assertTrue(findButton(root,"首页").isSelected());
            findButton(root,"我的").performClick();
            assertEquals(PersonalActivity.class.getName(),shadowOf(page).getNextStartedActivity().getComponent().getClassName());
            activity.pause();
            app.store.profile("elder");
            activity.resume();
            assertTrue(page.solid);
            assertFalse(page.motionEnabled());
            assertTrue(shows(page.layout,"刚才没提醒？"));
            assertFalse(shows(page.layout,"等候 30 分钟"));
            activity.pause();
            app.store.profile("standard");
            activity.resume();
            assertFalse(page.solid);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void explanationFollowsSettingsAndExpiresWithHistory(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening=true;
        app.policy.setEnabled(Policy.Kind.KNOCK,true);
        try(var activity=Robolectric.buildActivity(MissedActivity.class).setup()){
            MissedActivity page=activity.get();
            app.clues.observe(SystemClock.elapsedRealtime(),new float[]{.23f,0,0},
                    new String[]{"below_threshold","below_threshold","below_threshold"},-30,22);
            page.refresh();
            assertTrue(shows(page.layout,"有相似线索"));
            app.clearHistory();
            page.refresh();
            assertTrue(shows(page.layout,"还没有近期线索"));
            app.setQuiet(true);
            page.refresh();
            assertTrue(shows(page.layout,"真实提醒已暂停"));
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test @Config(sdk=35,qualifiers="night")
    public void nightProfileUsesReadableInkOnItsActualGlass(){
        app.store.visual("follow_system",true);
        try(var activity=Robolectric.buildActivity(PersonalActivity.class).setup()){
            PersonalActivity page=activity.get();
            assertTrue(page.night);
            assertTrue(shows(page.layout,"深色"));
            Button control=findButton(page.layout,"诊断与测试工具");
            for(int background:new Glass.Surface(page,Glass.CONTROL,22).getColors()){
                float contrast=(Color.luminance(control.getCurrentTextColor())+.05f)/(Color.luminance(background)+.05f);
                assertTrue("control contrast "+contrast,contrast>=4.5f);
            }
        }
    }
}
