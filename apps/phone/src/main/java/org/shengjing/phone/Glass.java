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

/** A light, bounded material. Backgrounds never sample other apps or the camera. */
final class Glass {
    static final int SHEET=0, CONTROL=1, PRIMARY=2, ROW=3, ACCENT=4, CANVAS=5, DISABLED=6, STOP=7;
    static final PathInterpolator EASE = new PathInterpolator(.2f,.7f,.18f,1f);
    private Glass() {}

    static final class Surface extends GradientDrawable {
        final int kind;
        final float density;
        Surface(PhoneScreen screen,int kind,int radius) {
            this.kind=kind;
            density=screen.getResources().getDisplayMetrics().density;
            setCornerRadius(screen.dp(radius));
            setOrientation(Orientation.TL_BR);
            setDither(true);
            material(screen.solid);
        }
        void material(boolean solid) {
            int[] colors=switch(kind) {
                case PRIMARY -> new int[]{0xff2267da,0xff1557c4,0xff154ba7};
                case STOP -> new int[]{0xff365373,0xff1a395d};
                case SHEET -> new int[]{0xedffffff,0xcaffffff,0xccf8fbff};
                case ROW -> new int[]{0x32ffffff,0x04ffffff};
                case ACCENT -> new int[]{0xf3ffffff,0xd5e1f6ff,0xd0eeeaff};
                case DISABLED -> new int[]{0xffedf1f7,0xffe9eff7};
                case CANVAS -> new int[]{0xffe3f2ff,0xffd6eaff,0xffe5e5fd,0xfff0f6ff};
                default -> new int[]{0xe5e8f3ff,0xcecee5ff};
            };
            if(solid) {
                int flat=switch(kind) {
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
            int stroke=kind==ROW || kind==CANVAS ? 0:Math.max(1,Math.round(density*.85f));
            int border=solid ? 0xff627b99 : (kind==SHEET || kind==ACCENT ? 0xf5ffffff : 0x66ffffff);
            setStroke(stroke,border);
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
                animate().cancel();setScaleX(1);setScaleY(1);
                return;
            }
            float s=down?.976f:1f;
            animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(down?95:200).start();
        }
    }

    static boolean motion(boolean reduced) {
        return !reduced && ValueAnimator.areAnimatorsEnabled();
    }
}
