package org.shengjing.phone;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.Button;

/** A light, bounded material. Backgrounds never sample other apps or the camera. */
final class Glass {
    static final int SHEET=0, CONTROL=1, PRIMARY=2, ROW=3, ACCENT=4, CANVAS=5, DISABLED=6, STOP=7;
    static final PathInterpolator EASE = new PathInterpolator(.2f,.7f,.18f,1f);
    private Glass() {}

    static final class Surface extends GradientDrawable {
        final int kind;
        private final float density,radius;
        private final boolean night;
        private final Paint edge=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.DITHER_FLAG);
        private boolean solid,focused,disabled;
        private Shader glint,sky,water;
        Surface(PhoneScreen screen,int kind,int radius) {
            this.kind=kind;
            this.night=screen.night;
            density=screen.getResources().getDisplayMetrics().density;
            this.radius=screen.dp(radius);
            setCornerRadius(this.radius);
            setOrientation(Orientation.TL_BR);
            setDither(true);
            material(screen.solid);
        }
        void material(boolean solid) {
            this.solid=solid;
            int role=disabled ? DISABLED : kind;
            int[] colors=switch(role) {
                case PRIMARY -> new int[]{0xff1667ce,0xff1557c4,0xff2546a7};
                case STOP -> new int[]{0xff355a78,0xff143c64,0xff213963};
                case SHEET -> new int[]{0xf7ffffff,0xc8f9fdff,0xddffffff};
                case ROW -> new int[]{0x32ffffff,0x04ffffff};
                case ACCENT -> new int[]{0xfaffffff,0xdee1f9ff,0xe0e2ebff};
                case DISABLED -> new int[]{0xffedf1f7,0xffe9eff7};
                case CANVAS -> new int[]{0xffeff9ff,0xffd9ebff,0xffe6eaff,0xfff2f8ff};
                default -> new int[]{0xf2e9f6ff,0xe1d2e7ff,0xebe1ecff};
            };
            if(night)colors=switch(role){
                case PRIMARY -> new int[]{0xff1662bd,0xff2352ac,0xff423ea0};
                case STOP -> new int[]{0xff304f6f,0xff283f62};
                case CANVAS -> new int[]{0xff081326,0xff0b1f33,0xff141c36,0xff091427};
                case SHEET -> new int[]{0xf01e344d,0xe011263d,0xf11b2744};
                case ACCENT -> new int[]{0xff154264,0xff172f50,0xff202e58};
                case ROW -> new int[]{0x08ffffff,0x00ffffff};
                case DISABLED -> new int[]{0xff24354a,0xff1b2a41};
                default -> new int[]{0xff233f61,0xff1b3455,0xff203557};
            };
            if(solid && night) {
                int flat=role==ROW?0xff1e344d:colors[0];
                colors=new int[]{flat,flat};
            } else if(solid) {
                int flat=switch(role) {
                    case PRIMARY -> 0xff104eab;
                    case STOP -> 0xff16334f;
                    case CANVAS -> 0xfff2f6fb;
                    case CONTROL -> 0xffe3efff;
                    case DISABLED -> 0xffe9edf4;
                    default -> 0xffffffff;
                };
                colors=new int[]{flat,flat};
            }
            setColors(colors);
            int stroke=role==ROW || role==CANVAS ? 0:Math.max(1,Math.round(density*(solid?1.2f:1f)));
            int border=solid ? 0xff627b99 : (role==ACCENT ? 0x70548bc9 : 0x263d679b);
            if(night)border=solid?0xff91acca:role==ACCENT?0xa687c9ff:0x4c91bff4;
            setStroke(stroke,border);
            finish(getBounds());
        }
        @Override protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            finish(bounds);
        }
        // Compute the optical edge only when size or material changes, never on a
        // sound sample. The bright and dark portions stay out of the label area.
        private void finish(Rect b){
            sky=water=glint=null;
            if(solid || disabled || b.isEmpty() || kind==ROW || kind==DISABLED)return;
            if(kind==CANVAS){
                float size=Math.min(b.width(),b.height());
                sky=new RadialGradient(b.right-size*.03f,b.top+size*.72f,size*.76f,
                        night?0x333758af:0x468589ff,0x008589ff,Shader.TileMode.CLAMP);
                water=new RadialGradient(b.left+size*.06f,b.top+size*.45f,size*.59f,
                        night?0x3221a3b6:0x6147deeb,0x0047deeb,Shader.TileMode.CLAMP);
            } else {
                boolean dark=kind==PRIMARY || kind==STOP;
                glint=new LinearGradient(b.left,b.top,b.left+b.width()*.38f,b.bottom,
                        night?new int[]{0x70b8dcff,0x167ec6fa,0x00ffffff,0x38adebff}:
                            new int[]{dark?0x90ffffff:0xffffffff,0x40ffffff,0x00ffffff,0x80ffffff},
                        new float[]{0,.38f,.74f,1},Shader.TileMode.CLAMP);
            }
        }
        @Override public boolean isStateful(){return true;}
        @Override protected boolean onStateChange(int[] state){
            boolean changed=super.onStateChange(state);
            boolean focus=false,enabled=false;
            for(int value:state) {
                if(value==android.R.attr.state_focused)focus=true;
                if(value==android.R.attr.state_enabled)enabled=true;
            }
            boolean off=!enabled && (kind==PRIMARY || kind==STOP || kind==CONTROL);
            if(disabled!=off){
                disabled=off;
                material(solid);
                changed=true;
            }
            if(focus!=focused){focused=focus;changed=true;}
            return changed;
        }
        @Override public void draw(Canvas c){
            super.draw(c);
            Rect b=getBounds();
            if(b.isEmpty())return;
            edge.setAlpha(getAlpha());
            if(sky!=null){
                edge.setStyle(Paint.Style.FILL);
                edge.setShader(sky);c.drawRect(b,edge);
                edge.setShader(water);c.drawRect(b,edge);
            }
            if(glint!=null){
                edge.setShader(glint);
                outline(c,b,1.4f,1.6f);
            }
            if(focused){
                edge.setShader(null);
                edge.setColor(night || kind==PRIMARY || kind==STOP?0xffffffff:0xff073d81);
                edge.setAlpha(getAlpha());
                outline(c,b,2.4f,3f);
            }
        }
        private void outline(Canvas c,Rect b,float width,float inset){
            float i=inset*density,r=Math.max(0,radius-i);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(width*density);
            c.drawRoundRect(b.left+i,b.top+i,b.right-i,b.bottom-i,r,r,edge);
        }
    }

    static RippleDrawable control(PhoneScreen screen,int kind,int radius) {
        return new RippleDrawable(ColorStateList.valueOf(kind==PRIMARY || kind==STOP ?
                0x44ffffff : 0x301e67be),new Surface(screen,kind,radius),null);
    }

    static void applyMaterial(View v,boolean solid) {
        Drawable d=v.getBackground();
        if(d instanceof RippleDrawable ripple && ripple.getNumberOfLayers()>0)d=ripple.getDrawable(0);
        if(d instanceof Surface surface)surface.material(solid);
        if(v instanceof ViewGroup group) {
            for(int i=0;i<group.getChildCount();i++)applyMaterial(group.getChildAt(i),solid);
        }
    }

    static void settle(View v) {
        if(v instanceof Action a)a.resetPress();
        if(v instanceof SoundLens lens)lens.rest();
        if(v instanceof ViewGroup group) {
            for(int i=0;i<group.getChildCount();i++)settle(group.getChildAt(i));
        } else v.jumpDrawablesToCurrentState();
    }

    /** Pressing changes the layer transform only. Large-text line wrapping and hit bounds stay fixed. */
    static final class Action extends Button {
        private final PhoneScreen screen;
        Action(PhoneScreen owner) {
            super(owner);
            screen=owner;
        }
        @Override public void setPressed(boolean down) {
            boolean changing=down!=isPressed();
            super.setPressed(down);
            if(!changing || screen==null)return;
            if(!screen.motionEnabled() || !isAttachedToWindow()) {
                resetPress();
                return;
            }
            float s=down?.976f:1f;
            animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(down?95:200).start();
        }
        private void resetPress(){
            animate().cancel();setScaleX(1);setScaleY(1);
        }
    }

    static boolean motion(boolean reduced) {
        return !reduced && ValueAnimator.areAnimatorsEnabled();
    }
}
