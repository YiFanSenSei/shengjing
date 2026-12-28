package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.graphics.Color;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Switch;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class AppearanceTest {
    private final App app=(App)RuntimeEnvironment.getApplication();

    @Test @Config(qualifiers="night")
    public void sunnyIsDefaultAndSystemModeCanBeOverridden(){
        try(var activity=Robolectric.buildActivity(OptionsActivity.class).setup()){
            OptionsActivity day=activity.get();
            assertFalse(day.night);
            findButton(day.layout,"跟随系统深浅色").performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(activity.get().night);
            assertTrue(app.store.visual("follow_system"));
        }
        try(var activity=Robolectric.buildActivity(OptionsActivity.class).setup()){
            OptionsActivity dark=activity.get();
            assertTrue(dark.night);
            Switch control=(Switch)findButton(dark.layout,"夜航 · 高对比度");
            assertTrue(control.isChecked());
            control.performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(activity.get().night);
            assertFalse(app.store.visual("follow_system"));
            assertFalse(app.store.visual("high_contrast"));
        }
        try(var activity=Robolectric.buildActivity(MainActivity.class).setup()){
            assertFalse(activity.get().night);
        }
    }

    @Test public void personalSwitchDoesNotChangeOtherPreferencesOrStartServices(){
        app.store.visual("readable",true);
        app.store.visual("reduce_motion",true);
        app.store.profile("hearing");
        try(var card=Robolectric.buildActivity(PersonalActivity.class).setup()){
            var page=card.get();
            assertFalse(page.night);
            findButton(page.layout,"夜航 · 高对比度").performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(card.get().night);
            assertTrue(app.store.visual("high_contrast"));
        }
        try(var page=Robolectric.buildActivity(MainActivity.class).setup()){
            assertTrue(page.get().night);
            assertTrue(app.store.visual("readable"));
            assertTrue(page.get().hearing);
            assertFalse(page.get().motionEnabled());
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void controlsAndDockHaveReadableForegroundsInBothPalettes(){
        for(boolean dark:new boolean[]{false,true}){
            app.store.visual("high_contrast",dark);
            try(var active=Robolectric.buildActivity(PersonalActivity.class).setup()){
                var page=active.get();
                var dock=new SectionBar(page);
                assertEquals(4,dock.getChildCount());
                for(int i=0;i<4;i++){
                    Button tab=(Button)dock.getChildAt(i);
                    assertEquals(i==3,tab.isSelected());
                    contrast(tab.getCurrentTextColor(),page.paper());
                }
                for(int kind:new int[]{Glass.PRIMARY,Glass.STOP,Glass.CONTROL,Glass.ACCENT,Glass.SHEET,Glass.FIELD}){
                    var bg=new Glass.Surface(page,kind,16);
                    for(boolean flat:new boolean[]{false,true}){
                        bg.material(flat);
                        bg.setState(new int[]{android.R.attr.state_enabled});
                        for(int color:bg.getColors()){
                            contrast(kind==Glass.PRIMARY?page.onAccent():kind==Glass.STOP?page.INK:page.BLUE,color);
                            if(kind==Glass.SHEET || kind==Glass.FIELD || kind==Glass.ACCENT)contrast(page.muted,color);
                        }
                        if(kind==Glass.PRIMARY || kind==Glass.STOP || kind==Glass.CONTROL){
                            bg.setState(new int[0]);
                            for(int color:bg.getColors())contrast(page.muted,color);
                        }
                    }
                }
            }
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void unreadyConfirmationHasReadableDisabledAndEnabledStates(){
        for(boolean dark:new boolean[]{false,true}){
            app.store.visual("high_contrast",dark);
            try(var active=Robolectric.buildActivity(HomeActivity.class).setup()){
                var page=active.get();
                HomeActivityTest.click(page,"等家人");
                HomeActivityTest.click(page,"10 分钟");
                Button confirm=findButton(page.layout,"确认并开始");
                assertFalse(confirm.isEnabled());
                var background=(android.graphics.drawable.RippleDrawable)confirm.getBackground();
                var image=android.graphics.Bitmap.createBitmap(400,120,android.graphics.Bitmap.Config.ARGB_8888);
                var canvas=new android.graphics.Canvas(image);
                background.setBounds(0,0,400,120);
                for(boolean enabled:new boolean[]{false,true,false}){
                    confirm.setEnabled(enabled);
                    confirm.jumpDrawablesToCurrentState();
                    background.draw(canvas);
                    assertTrue(background.getDrawable(0) instanceof Glass.Surface);
                    contrast(confirm.getCurrentTextColor(),image.getPixel(200,60));
                }
                image.recycle();
            }
        }
    }

    @Test public void tabRootsUseLargeHeadingsAndDetailsKeepBackNavigation(){
        for(Class<? extends PhoneScreen> screen:java.util.List.of(
                PersonalActivity.class,HomeActivity.class,SoundLearningActivity.class)){
            try(var activity=Robolectric.buildActivity(screen).setup()){
                PhoneScreen page=activity.get();
                assertNull(findButton(page.layout,"返回"));
                TextView title=(TextView)page.layout.getChildAt(0);
                assertTrue(title.isAccessibilityHeading());
                assertTrue(title.getTextSize()>page.text(page.layout,"正文",17).getTextSize());
            }
        }
        try(var activity=Robolectric.buildActivity(OptionsActivity.class).setup()){
            assertNotNull(findButton(activity.get().layout,"返回"));
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void settingsKeepIconContrastAndSelectedTabHasASecondCue(){
        for(boolean dark:new boolean[]{false,true}){
            app.store.visual("high_contrast",dark);
            try(var activity=Robolectric.buildActivity(PersonalActivity.class).setup()){
                var page=activity.get();
                var row=findButton(page.layout,"检查权限与手表");
                var badge=(android.graphics.drawable.LayerDrawable)row.getCompoundDrawablesRelative()[0];
                assertNotNull(badge.getDrawable(1).getColorFilter());
                var tab=(Button)new SectionBar(page).getChildAt(3);
                assertTrue(tab.isSelected());
                assertTrue(tab.getTypeface().isBold() || tab.getPaint().isFakeBoldText());
                contrast(tab.getCurrentTextColor(),page.soft());
            }
        }
    }

    @Test public void reducedMotionAndScrollCancellationLeaveNoStuckButton(){
        app.store.visual("reduce_motion",true);
        try(var screen=Robolectric.buildActivity(MainActivity.class).setup()){
            Button control=findButton(screen.get().layout,"开始监听");
            for(int i=0;i<6;i++){
                control.setPressed(true);
                assertEquals(1f,control.getScaleY(),0f);
                control.setPressed(false);
                assertEquals(1f,control.getScaleX(),0f);
            }
            assertFalse(app.listening);
            assertNull(shadowOf(app).getNextStartedService());
        }
    }

    @Test public void longHistoryAppendsInsteadOfReconstructingExistingRows(){
        for(int i=0;i<25;i++){
            app.history.add(app.policy.simulate(org.shengjing.core.Policy.Kind.KNOCK,i),i,
                    org.shengjing.core.EventHistory.Delivery.REQUESTED);
        }
        app.saveHistory();
        try(var screen=Robolectric.buildActivity(HistoryActivity.class).setup()){
            var page=screen.get();
            Button load=findButton(page.layout,"查看更多提醒");
            assertNotNull(load);
            android.view.ViewGroup list=(android.view.ViewGroup)load.getParent();
            android.view.View first=list.getChildAt(0);
            assertEquals(13,list.getChildCount());
            load.performClick();
            assertSame(first,list.getChildAt(0));
            assertEquals(25,list.getChildCount());
            findButton(page.layout,"查看更多提醒").performClick();
            assertSame(first,list.getChildAt(0));
            assertNull(findButton(page.layout,"查看更多提醒"));
            assertEquals(25,list.getChildCount());
            findButton(page.layout,"只看待反馈的真实提醒").performClick();
            assertNull(findButton(page.layout,"查看更多提醒"));
            assertTrue(PlanPanelTest.shows(page.layout,"当前没有待反馈"));
            findButton(page.layout,"只看待反馈的真实提醒").performClick();
            load=findButton(page.layout,"查看更多提醒");
            app.clearHistory();
            load.performClick();
            assertNull(findButton(page.layout,"查看更多提醒"));
            assertTrue(PlanPanelTest.shows(page.layout,"暂无记录"));
        }
    }

    private static void contrast(int foreground,int background){
        float a=Color.luminance(foreground),b=Color.luminance(background);
        assertTrue((Math.max(a,b)+.05f)/(Math.min(a,b)+.05f)>=4.5f);
    }
}
