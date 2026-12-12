package org.shengjing.phone;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.view.View;
import android.widget.LinearLayout;

/**
 * A single optical surface on top of a refracted ribbon. Draws in logical coordinates.
 * The only live input is a scalar from a completed inference window. No PCM is supplied.
 */
final class SoundLens extends View {
    private static final int[] HEIGHTS={9,20,40,25,60,82,47,66,36,21,9};
    private static final Shader.TileMode CLAMP=Shader.TileMode.CLAMP;
    private final PhoneScreen screen;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Path band=new Path(), line=new Path(), aperture=new Path();
    private final Path mutedBell=new Path();
    private final Rect visibleArea=new Rect();
    private final RectF edge=new RectF(-70,-70,70,70);
    private final Shader haze=new RadialGradient(-53,-8,84,0x96ffffff,0x00ffffff,CLAMP);
    private final Shader shadow=new RadialGradient(0,10,81,
        new int[]{0x3a4384cf,0x4c4b93da,0x00407bbe},new float[]{0,.7f,1},CLAMP);
    private final Shader water=new LinearGradient(-162,0,165,18,
        new int[]{0x0063d6ff,0xb64ccff1,0xb565aaff,0xb97c8bff,0x009f6cec},null,CLAMP);
    private final Shader light=new LinearGradient(-166,0,166,0,
        new int[]{0x00ffffff,0x98ffffff,0xeeffffff,0x8cffffff,0x00ffffff},null,CLAMP);
    private final Shader glass=new RadialGradient(-12,-20,98,
        new int[]{0xc8ffffff,0xabf5fbff,0x7ae2f3ff,0xc68fc3ff,0xefffffff},
        new float[]{0,.43f,.71f,.91f,1},CLAMP);
    private final Shader rim=new SweepGradient(0,0,
        new int[]{0x96ffffff,0xfffafaff,0x866397ee,0xf8ffffff,0x99ffffff,
                0xffffffff,0x96acdfff,0xe5ffffff,0x96ffffff},null);
    private final Shader shine=new LinearGradient(-20,-68,3,-9,0xf8ffffff,0x00ffffff,CLAMP);
    private final Shader signal=new LinearGradient(-48,-30,45,33,
        new int[]{0xff007894,0xff1556d9,0xff4d49c8},null,CLAMP);
    private final Shader arc=new SweepGradient(0,0,
        new int[]{0xff348bdc,0xff6f7bf2,0xff2374cd,0xff02a7bb,0xff348bdc},null);
    private final ValueAnimator pulse=ValueAnimator.ofFloat(0,1);
    private float gain=.12f,phase,fromPhase;
    private boolean listening,quiet;
    SoundLens(PhoneScreen owner,LinearLayout parent) {
        super(owner);
        screen=owner;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        aperture.addCircle(0,0,70,Path.Direction.CW);
        // A crossed bell means reminders are muted. The meter can still be live.
        mutedBell.moveTo(-8,-6);
        mutedBell.cubicTo(-8,-17,8,-17,8,-6);
        mutedBell.lineTo(8,0);mutedBell.lineTo(11,5);
        mutedBell.lineTo(-11,5);mutedBell.lineTo(-8,0);mutedBell.close();
        mutedBell.moveTo(-3,9);mutedBell.quadTo(0,13,3,9);
        pulse.setDuration(226);
        pulse.setInterpolator(Glass.EASE);
        pulse.addUpdateListener(anim->{
            gain=(float)anim.getAnimatedValue();
            phase=fromPhase+.73f*anim.getAnimatedFraction();
            invalidate();
        });
        int h=getResources().getConfiguration().screenHeightDp;
        int height=owner.largeType()?104:h<680?132:h>880?205:184;
        parent.addView(this,new LinearLayout.LayoutParams(-1,owner.dp(height)));
    }

    void state(boolean running,boolean paused) {
        if(listening==running && quiet==paused)return;
        listening=running;quiet=paused;
        pulse.cancel();
        gain=running?.24f:.12f;
        if(!running)phase=0;
        invalidate();
    }
    void level(double dbfs) {
        if(!listening || !screen.motionEnabled() || !isShown() || getWindowVisibility()!=VISIBLE ||
                !getLocalVisibleRect(visibleArea))return;
        float input=Double.isFinite(dbfs)?(float)Math.max(0,Math.min(1,(dbfs+60)/46)):0;
        float target=input*.82f+.08f;
        if(Math.abs(gain-target)<.02f)return;
        pulse.cancel();
        fromPhase=phase%(2f*(float)Math.PI);
        pulse.setFloatValues(gain,target);
        pulse.start();
    }
    void rest() {
        pulse.cancel();
        phase=0;gain=listening?.24f:.12f;
        invalidate();
    }
    @Override protected void onDetachedFromWindow(){rest();super.onDetachedFromWindow();}

    private void color(int color){
        paint.setStyle(Paint.Style.FILL);paint.setShader(null);paint.setColor(color);
    }
    private void fill(Shader shader) {
        paint.setStyle(Paint.Style.FILL);paint.setColor(Color.WHITE);paint.setShader(shader);
    }
    private void stroke(Shader shader,float width){
        fill(shader);paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(width);
    }
    private void ribbons(Canvas c) {
        band.rewind();
        band.moveTo(-265,5);
        band.cubicTo(-137,-85,-69,68,55,7);
        band.cubicTo(143,-36,195,-12,265,13);
        band.lineTo(265,28);
        band.cubicTo(146,-8,112,41,32,40);
        band.cubicTo(-94,38,-141,-49,-265,18);
        band.close();
        fill(water);paint.setAlpha(165);c.drawPath(band,paint);
        for(int i=0;i<19;i++){
            float y=i*2.4f;
            line.rewind();line.moveTo(-265,y-5);
            line.cubicTo(-139,-93+y*1.5f,-64,63-y*.42f,49,5+y*.56f);
            line.cubicTo(153,-48+y*1.74f,176,-8+y*.7f,265,-21+y);
            stroke(i%4==0 ? light:water,i%4==0?1.15f:.7f);
            paint.setAlpha(i%4==0?210:130);
            c.drawPath(line,paint);
        }
        line.rewind();line.moveTo(-265,15);line.cubicTo(-149,88,-89,-39,12,-17);
        line.cubicTo(110,6,138,74,265,4);
        stroke(light,1.9f);c.drawPath(line,paint);
    }
    private void muted(Canvas c) {
        c.save();c.translate(50,49);
        color(0xff823407);c.drawCircle(0,0,20,paint);
        color(Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);paint.setStrokeWidth(2.5f);
        c.drawCircle(0,0,20,paint);
        c.drawPath(mutedBell,paint);
        paint.setColor(0xff823407);paint.setStrokeWidth(6.5f);c.drawLine(-11,-11,11,11,paint);
        paint.setColor(Color.WHITE);paint.setStrokeWidth(2.8f);c.drawLine(-11,-11,11,11,paint);
        c.restore();
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float scale=Math.min(getHeight(),getWidth())/184f;
        if(scale<=0)return;
        c.save();c.translate(getWidth()/2f,getHeight()/2f);c.scale(scale,scale);
        if(!screen.solid){
            fill(haze);c.drawCircle(-53,-8,106,paint);
            c.save();c.scale(getWidth()/(340f*scale),1);ribbons(c);c.restore();
            fill(shadow);c.drawCircle(0,12,86,paint);
            c.save();c.clipPath(aperture);c.scale(1.35f,1.3f);c.rotate(-11);ribbons(c);c.restore();
            fill(glass);c.drawCircle(0,0,70,paint);
            stroke(rim,3.8f);c.drawCircle(0,0,70,paint);
            stroke(light,1.1f);paint.setAlpha(180);c.drawCircle(0,0,65,paint);
            stroke(shine,5);c.drawArc(edge,211,111,false,paint);
            fill(shine);c.drawOval(-49,-65,45,-12,paint);
            stroke(light,1.9f);c.drawArc(edge,32,84,false,paint);
            if(listening && !quiet){
                float wave=75+gain*9;
                stroke(arc,1.65f);paint.setAlpha(142);c.drawCircle(0,0,wave,paint);
                stroke(arc,3f);paint.setAlpha(185);
                c.drawArc(-wave,-wave,wave,wave,202,40+gain*62,false,paint);
                c.drawArc(-wave,-wave,wave,wave,22,40+gain*62,false,paint);
            }
        } else {
            color(0xffffffff);c.drawCircle(0,0,68,paint);
            color(0xff53779c);paint.setStrokeWidth(1.5f);paint.setStyle(Paint.Style.STROKE);c.drawCircle(0,0,68,paint);
            if(listening && !quiet){
                paint.setColor(0xff174b9d);paint.setStrokeWidth(3);
                c.drawCircle(0,0,76+gain*7,paint);
            }
        }
        if(quiet)color(0xff94500a);else if(screen.solid)color(0xff174b9d);else fill(signal);
        paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeWidth(6);
        for(int i=0;i<HEIGHTS.length;i++) {
            float h=HEIGHTS[i]*(.41f+gain*(.18f+.11f*(float)Math.sin(i*1.1+phase)));
            float x=(i-5)*9;
            c.drawLine(x,-h,x,h,paint);
        }
        if(quiet)muted(c);
        c.restore();
    }
}
