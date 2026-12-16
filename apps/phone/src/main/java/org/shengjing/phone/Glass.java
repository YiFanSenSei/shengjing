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
    static final int SHEET=0, CONTROL=1, PRIMARY=2, ROW=3, ACCENT=4, CANVAS=5, DISABLED=6, STOP=7, FIELD=8;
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
                case PRIMARY, STOP -> dark?0xffffca55:0xff15543f;
                case SHEET -> dark?0xff1c1e1b:0xffffffff;
                case ROW -> dark?0xff1c1e1b:0xffffffff;
                case ACCENT -> dark?0xff292519:0xffeff4e9;
                case CONTROL -> dark?0xff353022:0xffe4eee3;
                case DISABLED -> dark?0xff2b2c29:0xffeaece6;
                case FIELD -> dark?0xff101110:0xfffffdf9;
                default -> dark?0xff101110:0xfffffcf6;
            };
            int end=role==ACCENT && !solid ? (dark?0xff24221b:0xfff7f7ec) : fill;
            setColors(new int[]{fill,end});
            int width=role==CANVAS||role==ROW?0:line;
            int border=switch(role){
                case FIELD -> dark?0xffb9b9ae:0xff828e82;
                case CONTROL, DISABLED, PRIMARY, STOP -> fill;
                default -> dark?0xff4d4b42:0xffe7e6dc;
            };
            if(solid && width>0 && role!=PRIMARY && role!=STOP)
                border=dark?0xffbfbfb6:0xff79887f;
            if(focused && kind!=CANVAS){
                width=line*2;
                border=kind==PRIMARY || kind==STOP ? (dark?0xff101110:0xffffffff)
                        :(dark?0xffffd274:0xff15543f);
            }
            setStroke(width,border);
        }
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
        boolean filled=kind==PRIMARY||kind==STOP;
        int ripple=filled ? (page.night?0x33191000:0x42ffffff) : (page.night?0x38ffcb62:0x3015543f);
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
