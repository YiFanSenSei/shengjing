package org.shengjing.phone;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.Button;

/** Native surfaces shared by every screen. No backdrop filters or per-frame allocation. */
final class Glass {
    static final int SHEET=0, CONTROL=1, PRIMARY=2, ROW=3, ACCENT=4, CANVAS=5, DISABLED=6, STOP=7, FIELD=8, DOCK=9;
    // Shared by the theme, controls and surface renderer. No alpha on reading surfaces.
    static final int DAY_TINT=0xff006b64, NIGHT_TINT=0xffffd16a;
    static int canvas(boolean dark){return dark?0xff08090b:0xfff2f3f7;}
    static int sheet(boolean dark){return dark?0xff1c1c1e:0xffffffff;}
    static int soft(boolean dark){return dark?0xff3b321e:0xffddf2ee;}
    static final PathInterpolator EASE=new PathInterpolator(.2f,.72f,.21f,1f);
    private Glass() {}

    static final class Surface extends GradientDrawable {
        final int kind;
        private final boolean dark;
        private final int line;
        private boolean solid,focused,disabled;
        Surface(PhoneScreen page,int kind,int radius){
            this.kind=kind;
            dark=page.night;
            line=Math.max(1,page.dp(1));
            setCornerRadius(page.dp(radius));
            setOrientation(Orientation.TOP_BOTTOM);
            material(page.solid);
        }
        void material(boolean flat) {
            solid=flat;
            int role=disabled?DISABLED:kind;
            int fill=switch(role){
                case PRIMARY -> dark?NIGHT_TINT:DAY_TINT;
                case STOP -> dark?0xff303035:0xffffffff;
                case SHEET, ROW -> sheet(dark);
                case DOCK -> solid?sheet(dark):(dark?0xf52a2a2d:0xfcffffff);
                case ACCENT -> dark?0xff28251c:0xffe6f6f2;
                case CONTROL -> soft(dark);
                case DISABLED -> dark?0xff303035:0xffe4e5ea;
                case FIELD -> dark?0xff111113:0xfff2f3f7;
                default -> canvas(dark);
            };
            // The border is reserved for fields, keyboard focus and increased contrast.
            int bottom=role==DOCK && !solid ? (dark?0xff1e1e21:0xfff9fafd) : fill;
            setColors(new int[]{fill,bottom});
            int width=role==FIELD || role==DOCK || role==STOP || (dark && role==SHEET)?Math.max(1,line/2):0;
            int border=role==FIELD?(dark?0xff96969e:0xff878990):(dark?0xff48484d:0xffdedfe4);
            if(solid && role!=CANVAS && role!=ROW && role!=PRIMARY){
                border=dark?0xffbfbfc6:0xff81838a;
                width=line;
            }
            if(focused && kind!=CANVAS){
                width=line*2;
                border=kind==PRIMARY ? (dark?0xff101110:0xffffffff)
                        :(dark?NIGHT_TINT:DAY_TINT);
            }
            setStroke(width,border);
        }
        // Each surface belongs to one view. The inherited constant state would recreate
        // a plain GradientDrawable when Android mutates the enclosing ripple for tinting,
        // dropping the enabled, focused and high-contrast behavior of this subclass.
        @Override public Drawable.ConstantState getConstantState(){return null;}
        @Override public boolean isStateful(){return true;}
        @Override protected boolean onStateChange(int[] state){
            boolean changed=super.onStateChange(state), focus=false,enabled=false;
            for(int value:state){
                if(value==android.R.attr.state_focused)focus=true;
                if(value==android.R.attr.state_enabled)enabled=true;
            }
            boolean off=!enabled&&(kind==PRIMARY||kind==STOP||kind==CONTROL);
            if(disabled!=off||focus!=focused){
                disabled=off;
                focused=focus;
                material(solid);
                return true;
            }
            return changed;
        }
    }
    static RippleDrawable control(PhoneScreen page,int kind,int radius){
        boolean filled=kind==PRIMARY;
        int ripple=filled ? (page.night?0x33191000:0x42ffffff) : (page.night?0x38ffcb62:0x26006b64);
        if(kind==ROW){
            GradientDrawable mask=new GradientDrawable();
            mask.setCornerRadius(page.dp(radius));
            mask.setColor(0xffffffff);
            return new RippleDrawable(ColorStateList.valueOf(ripple),null,mask);
        }
        return new RippleDrawable(ColorStateList.valueOf(ripple),new Surface(page,kind,radius),null);
    }
    static void applyMaterial(View v,boolean solid) {
        Drawable d=v.getBackground();
        if(d instanceof RippleDrawable ripple && ripple.getNumberOfLayers()>0)d=ripple.getDrawable(0);
        if(d instanceof Surface surface)surface.material(solid);
        if(v instanceof ViewGroup group)
            for(int i=0;i<group.getChildCount();i++)applyMaterial(group.getChildAt(i),solid);
    }
    static void settle(View v) {
        if(v instanceof Action a)a.resetPress();
        if(v instanceof SoundLens lens)lens.rest();
        if(v instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++)settle(group.getChildAt(i));
        }else v.jumpDrawablesToCurrentState();
    }

    /** The hit target never moves. Cancel the previous transform when a scroll takes over. */
    static final class Action extends Button {
        private final PhoneScreen screen;
        boolean listRow;
        Action(PhoneScreen owner){
            super(owner);
            screen=owner;
        }
        @Override public void setPressed(boolean down) {
            boolean changing=down!=isPressed();
            super.setPressed(down);
            if(!changing||screen==null)return;
            if(!screen.motionEnabled()||!isAttachedToWindow()){
                resetPress();
                jumpDrawablesToCurrentState();
                return;
            }
            float s=down?(getWidth()>screen.dp(190)?.983f:.963f):1f;
            animate().cancel();
            animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(down?80:185).start();
        }
        @Override protected void onDetachedFromWindow(){
            resetPress();
            super.onDetachedFromWindow();
        }
        private void resetPress(){
            animate().cancel();
            setScaleX(1);
            setScaleY(1);
        }
    }
    static boolean motion(boolean reduced){
        return !reduced && ValueAnimator.areAnimatorsEnabled();
    }
}
