package org.shengjing.phone;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import java.util.Arrays;

/**
 * 晴窗 / 夜航. Only a level from an already completed analysis window reaches
 * this view. Contours respond to loudness, not a frequency or identity estimate.
 */
final class SoundLens extends View {
    private static final int COLUMNS=65, HISTORY=17;
    private static final float TURN=(float)(2*Math.PI);
    private final PhoneScreen screen;
    private final Rect visibleArea=new Rect();
    private final Rect source=new Rect();
    private final RectF bounds=new RectF();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint picture=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final ColorMatrixColorFilter idle;
    private final Path mutedBell=new Path();
    private final Path windowMask=new Path();
    private final ValueAnimator pulse=ValueAnimator.ofFloat(0,1);
    private final ValueAnimator flutter=ValueAnimator.ofFloat(0,.94f,.33f,.54f,0);
    private final WindowRobin robin=new WindowRobin();
    private WindowScene.Light light=WindowScene.Light.DAY;
    private float lift;
    private boolean armed=true;
    private long nextFlutter;
    private final float[] history=new float[HISTORY];
    private final float[] previous=new float[HISTORY];
    private final float[] dots=new float[COLUMNS*21*2];
    private final float[] ticks=new float[COLUMNS*8];
    private final Shader sunrise=new LinearGradient(-37,-48,37,48,
            new int[]{0xffa65325,0xffd67b32,0xffcb6434,0xff917b41},null,Shader.TileMode.CLAMP);
    private final Shader moonlight=new LinearGradient(-37,-48,37,48,
            new int[]{0xffa7ebff,0xff669bde,0xffaed5ff,0xffeee8ff},null,Shader.TileMode.CLAMP);
    private Bitmap scene;
    private float gain,start,end,phase,fromPhase,progress;
    private boolean listening,quiet,compact;

    SoundLens(PhoneScreen owner) {
        super(owner);
        screen=owner;
        // The adjacent native title carries the state. This layer must not
        // consume a tap or announce every analysis window through TalkBack.
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ColorMatrix desaturate=new ColorMatrix();
        desaturate.setSaturation(.42f);
        idle=new ColorMatrixColorFilter(desaturate);
        picture.setColorFilter(idle);
        mutedBell.moveTo(-8,-6);
        mutedBell.cubicTo(-8,-17,8,-17,8,-6);
        mutedBell.lineTo(8,0);mutedBell.lineTo(11,5);
        mutedBell.lineTo(-11,5);mutedBell.lineTo(-8,0);mutedBell.close();
        mutedBell.moveTo(-3,9);mutedBell.quadTo(0,13,3,9);
        for(int i=0;i<COLUMNS;i++){
            float x=i*5.25f+3, length=i%8==0?7:3;
            int k=i*8;
            ticks[k]=ticks[k+2]=ticks[k+4]=ticks[k+6]=x;
            ticks[k+1]=0;ticks[k+3]=length;
            ticks[k+5]=120-length;ticks[k+7]=120;
        }
        flutter.setDuration(780);
        flutter.addUpdateListener(animation->{
            lift=(float)animation.getAnimatedValue();
            invalidate();
        });
        pulse.setDuration(218);
        pulse.setInterpolator(Glass.EASE);
        pulse.addUpdateListener(animation->{
            progress=animation.getAnimatedFraction();
            gain=start+(end-start)*progress;
            phase=fromPhase+(.09f+.17f*end)*progress;
            invalidate();
        });
    }

    void daylight(WindowScene.Light value){
        if(light==value)return;
        light=value;
        // Regenerate only on a phase boundary or a real size change, never on audio ticks.
        scene=null;
        invalidate();
    }

    void compact(boolean value) {
        if(value==compact)return;
        compact=value;
        rest();
    }

    void state(boolean running,boolean paused) {
        if(listening==running && quiet==paused)return;
        listening=running;
        quiet=paused;
        picture.setColorFilter(listening?null:idle);
        rest();
    }

    void level(double dbfs) {
        if(!listening || !isShown() || getWindowVisibility()!=VISIBLE ||
                !getLocalVisibleRect(visibleArea) || !screen.motionEnabled())return;
        float input=Double.isFinite(dbfs)?(float)Math.max(0,Math.min(1,(dbfs+60)/46)):0;
        if(!compact && !screen.night && !quiet){
            // A distinct rise from quiet, not a sound classification. No looping in a noisy room.
            if(input<.24f)armed=true;
            if(armed && input>.55f){
                armed=false;
                long now=android.os.SystemClock.uptimeMillis();
                if(now>=nextFlutter){
                    nextFlutter=now+3500;
                    flutter.start();
                }
            }
        }
        if(compact || screen.night) {
            // Interpolate from what's actually on screen even when two
            // callbacks arrive closer together than the usual 250 ms.
            boolean changed=false;
            for(int i=0;i<HISTORY;i++)previous[i]+=progress*(history[i]-previous[i]);
            for(int i=0;i<HISTORY;i++){
                history[i]=i==HISTORY-1 ? input : history[i+1];
                changed|=Math.abs(previous[i]-history[i])>.012f;
            }
            if(!changed)return;
        } else if(Math.abs(gain-input)<.018f)return;
        pulse.cancel();
        start=gain;
        end=input;
        fromPhase=phase%TURN;
        progress=0;
        pulse.start();
    }

    void rest() {
        pulse.cancel();
        flutter.cancel();
        lift=0;
        armed=true;
        phase=gain=progress=0;
        Arrays.fill(history,0);
        Arrays.fill(previous,0);
        invalidate();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if(!visible)rest();
    }

    @Override protected void onDetachedFromWindow() {
        rest();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w,int h,int oldWidth,int oldHeight) {
        super.onSizeChanged(w,h,oldWidth,oldHeight);
        windowMask.rewind();
        windowMask.addRoundRect(0,0,w,h,screen.dp(24),screen.dp(24),Path.Direction.CW);
        if(!compact && !screen.night && w>0 && h>0)prepareWindow();
    }

    private void prepareWindow(){
        int width=Math.max(390,Math.min(650,Math.round(getWidth()*310f/getHeight())));
        if(scene==null || scene.getWidth()!=width*2)scene=WindowScene.create(width,light);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if(getWidth()<=0 || getHeight()<=0)return;
        if(compact || screen.night)drawMeter(c);
        else {
            c.save();
            c.clipPath(windowMask);
            drawWindow(c);
            c.restore();
        }
        if(quiet)drawMuted(c);
    }

    private void drawWindow(Canvas c){
        if(scene==null)prepareWindow();
        // Extend the sky above the horizon when a translated label adds height.
        // Keep the sill against the lower edge and clear the controls at left.
        float width=scene.getWidth()*.5f;
        float sx=getWidth()/width, sy=Math.min(sx,getHeight()/310f);
        float top=getHeight()-342*sy;
        // Extend the textured sky behind the header when a bigger font needs a second line.
        // A flat fill here leaves a hard seam through the watch and settings buttons.
        if(top>0){
            source.set(0,0,scene.getWidth(),48);
            bounds.set(0,0,getWidth(),top+24*sy);
            c.drawBitmap(scene,source,bounds,picture);
            source.set(0,48,scene.getWidth(),scene.getHeight());
            bounds.set(0,top+24*sy,getWidth(),getHeight());
            c.drawBitmap(scene,source,bounds,picture);
        }else{
            bounds.set(0,top,getWidth(),getHeight());
            c.drawBitmap(scene,null,bounds,picture);
        }
        c.save();
        c.translate(0,top);
        c.scale(sx,sy);
        robin.draw(c,width*.30f,325,lift,light==WindowScene.Light.MOON);
        c.restore();
        if(!listening)return;
        c.save();
        c.translate(WindowScene.sunX(width)*sx,top+light.y*sy);
        c.scale(sx,sy);
        c.rotate(phase*57.29578f);
        float scale=1+gain*.115f;
        c.scale(scale,scale);
        paint.setShader(light==WindowScene.Light.MOON?moonlight:sunrise);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.72f);
        paint.setAlpha(Math.round(64+gain*63));
        for(Path contour:SolarRing.LINES)c.drawPath(contour,paint);
        paint.setShader(null);
        c.restore();
    }

    /** Precompute a family of closed harmonic curves once. Per frame only
     * the phase and radius change, with no tessellation loop on the UI thread. */
    private static final class SolarRing {
        static final Path[] LINES=new Path[15];
        static {
            for(int j=0;j<LINES.length;j++) {
                double a=2*Math.PI*j/LINES.length;
                Path line=LINES[j]=new Path();
                for(int i=0;i<96;i++){
                    double t=2*Math.PI*i/96;
                    double r=40+3.8*Math.sin(a+2*t)+2.9*Math.cos(3*t-a)
                            +1.9*Math.cos(5*t+2*a)+1.65*Math.sin(t-2*a);
                    float x=(float)(Math.cos(t)*r),y=(float)(Math.sin(t)*r);
                    if(i==0)line.moveTo(x,y);
                    else line.lineTo(x,y);
                }
                line.close();
            }
        }
    }

    private void drawMeter(Canvas c) {
        c.save();
        c.scale(getWidth()/342f,getHeight()/120f);
        paint.setColor(screen.BLUE);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        paint.setAlpha(103);
        c.drawLines(ticks,paint);
        // 17 real observations span four seconds of nominal capture. Four
        // sub-columns per window smooth the travel without inventing peaks.
        int count=0;
        for(int i=0;i<COLUMNS;i++) {
            int left=i/4,right=Math.min(left+1,HISTORY-1);
            float t=(i%4)/4f;
            float a=previous[left]+(history[left]-previous[left])*progress;
            float b=previous[right]+(history[right]-previous[right])*progress;
            int rows=Math.round(10*(a+(b-a)*t));
            for(int y=-rows;y<=rows;y++){
                dots[count++]=i*5.25f+3;
                dots[count++]=60+y*5;
            }
        }
        paint.setAlpha(listening?255:120);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3.65f);
        c.drawPoints(dots,0,count,paint);
        c.restore();
    }

    private void drawMuted(Canvas c) {
        c.save();
        float scale=Math.min(getResources().getDisplayMetrics().density,getHeight()/48f);
        c.translate(getWidth()-24*scale,getHeight()-24*scale);
        c.scale(scale,scale);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff80411b);
        c.drawCircle(0,0,18,paint);
        paint.setColor(0xffffffff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);paint.setStrokeWidth(2.5f);
        c.drawCircle(0,0,18,paint);
        c.drawPath(mutedBell,paint);
        paint.setColor(0xff80411b);paint.setStrokeWidth(6.5f);c.drawLine(-11,-11,11,11,paint);
        paint.setColor(0xffffffff);paint.setStrokeWidth(2.8f);c.drawLine(-11,-11,11,11,paint);
        c.restore();
    }
}
