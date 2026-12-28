package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.graphics.Color;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.Switch;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ReadabilityTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    private static void checkSp(TextView view,int sp){
        float expected=TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,sp,
                view.getResources().getDisplayMetrics());
        assertEquals(expected,view.getTextSize(),.1f);
    }

    @Test public void readingSizeIsLiveReversibleAndIndependentOfOtherSettings(){
        try(var page=Robolectric.buildActivity(OptionsActivity.class).setup()){
            OptionsActivity settings=page.get();
            Switch large=(Switch)findButton(settings.layout,"加大正文和按钮");
            Button back=findButton(settings.layout,"返回");
            TextView body=settings.text(settings.layout,"显示示例",16);
            TextView title=settings.heading(settings.layout,"标题",28);
            checkSp(body,16);
            large.performClick();
            assertTrue(app.store.visual("readable"));
            checkSp(body,20);
            checkSp(title,28);
            checkSp(back,20);
            assertEquals(settings.dp(60),back.getMinHeight());
            assertFalse(app.store.visual("opaque"));
            assertFalse(app.store.visual("reduce_motion"));
            assertFalse(app.policy.isQuiet());
            TextView later=settings.text(settings.layout,"新内容",17);
            checkSp(later,20);
            large.performClick();
            checkSp(later,17);
            checkSp(body,16);
            checkSp(back,18);
            assertEquals(settings.dp(48),back.getMinHeight());
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void returningHomeKeepsLargerTitlesAndCancelsPressTransforms(){
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity home=page.get();
            Button listen=findButton(home.layout,"开始监听");
            TextView dynamic=home.text(home.layout,"提醒",17);
            page.pause();
            app.store.visual("readable",true);
            app.store.visual("reduce_motion",true);
            app.store.visual("opaque",true);
            listen.setScaleX(.976f);
            page.resume();
            assertTrue(home.solid);
            assertFalse(home.motionEnabled());
            assertEquals(1f,listen.getScaleX(),0f);
            checkSp(listen,21);
            checkSp(dynamic,20);
            home.type(dynamic,27);
            checkSp(dynamic,27);
            home.type(dynamic,17);
            checkSp(dynamic,20);
            assertFalse(app.listening);
        }
    }

    @Test public void primaryAndDisabledLabelContrastAtAllGradientStops(){
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            for(int kind:new int[]{Glass.PRIMARY,Glass.STOP}){
                Glass.Surface surface=new Glass.Surface(page.get(),kind,30);
                for(boolean flat:new boolean[]{false,true}){
                    surface.material(flat);
                    for(boolean enabled:new boolean[]{true,false}){
                        surface.setState(enabled?new int[]{android.R.attr.state_enabled}:new int[0]);
                        float label=Color.luminance(!enabled?PhoneScreen.MUTED:
                                kind==Glass.STOP?page.get().INK:PhoneScreen.WHITE);
                        int[] stops=surface.getColors();
                        for(int color:stops){
                            if(flat)assertEquals(stops[0],color);
                            float fill=Color.luminance(color);
                            assertTrue((Math.max(label,fill)+.05f)/(Math.min(label,fill)+.05f)>=4.5f);
                        }
                    }
                }
            }
        }
    }
}
