package org.shengjing.phone;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/** Original 晴窗 illustration in a 390 × 342 design space. The static layer is
 * rasterised once, never regenerated when the microphone supplies a level. */
final class WindowScene {
    static final int SUN_Y=152;
    static float sunX(float width){return width*.727f;}
    private static final Shader.TileMode CLAMP=Shader.TileMode.CLAMP;
    private final Canvas c;
    private final float width,stretch;
    private final Path path=new Path();
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private int seed=110;

    private WindowScene(Canvas canvas,int width) {
        c=canvas;
        this.width=width;
        stretch=width/390f;
    }

    static Bitmap create(int width) {
        // Draw more houses on wide displays, without stretching the sun or cat.
        // The 2× backing image is capped at 3.4 MiB even in tablet windows.
        Bitmap result=Bitmap.createBitmap(width*2,684,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(result);
        canvas.scale(2,2);
        WindowScene scene=new WindowScene(canvas,width);
        scene.sky();
        canvas.save();
        canvas.scale(scene.stretch,1);
        scene.hills();
        canvas.restore();
        scene.village();
        scene.foreground();
        scene.cat();
        scene.paper();
        result.setHasAlpha(false);
        result.prepareToDraw();
        return result;
    }

    // Keep the skyline stationary across rotations and changes of font size.
    private float random() {
        seed=seed*1664525+1013904223;
        return (seed>>>8)/16777216f;
    }

    private void fill(int color) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setColor(color);
    }
    private void gradient(Shader shader) {
        fill(0xffffffff);
        p.setShader(shader);
    }
    private void draw(int color) {
        fill(color);
        c.drawPath(path,p);
    }
    private void stroke(int color,float width) {
        fill(color);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStyle(Paint.Style.STROKE);
        c.drawPath(path,p);
    }
    private void start(float x,float y) {
        path.rewind();
        path.moveTo(x,y);
    }

    private void sky() {
        gradient(new LinearGradient(0,0,0,342,
                new int[]{0xfffff9ea,0xfffff3cf,0xffffda91,0xfff79a54},
                new float[]{0,.32f,.56f,.8f},CLAMP));
        c.drawRect(0,0,width,342,p);
        c.save();
        c.translate(76,144);
        c.scale(1,176f/211);
        gradient(new RadialGradient(0,0,211,0xf7fffef1,0x00fff8e9,CLAMP));
        c.drawCircle(0,0,211,p);
        c.restore();
        float sun=sunX(width);
        gradient(new RadialGradient(sun,SUN_Y,64,0xccfffef1,0x00fff8e9,CLAMP));
        c.drawCircle(sun,SUN_Y,64,p);
        fill(0xfffffcea);
        c.drawCircle(sun,SUN_Y,35,p);

        c.save();
        c.scale(stretch,1);
        start(303,170);
        path.quadTo(311,166,321,166);
        path.quadTo(328,159,340,162);
        path.quadTo(349,147,370,154);
        path.quadTo(383,150,401,147);
        path.lineTo(401,157);
        path.quadTo(360,168,303,170);
        path.moveTo(175,193);
        path.quadTo(181,189,193,189);
        path.quadTo(203,183,214,188);
        path.quadTo(230,186,238,188);
        draw(0xfffff4cf);
        c.restore();

        c.save();
        c.translate(width-248,-24);
        start(205,155);
        path.rQuadTo(5,-1,8,3);
        path.rQuadTo(1,-6,8,-7);
        path.moveTo(226,141);
        path.rQuadTo(3,-1,5,1);
        path.rQuadTo(1,-3,6,-4);
        path.moveTo(226,171);
        path.rQuadTo(4,-1,6,1);
        path.rQuadTo(1,-4,6,-5);
        stroke(0xff354f43,1.35f);
        c.restore();
    }

    private void hills() {
        start(-10,246);
        path.quadTo(53,207,118,230);
        path.quadTo(183,253,235,218);
        path.quadTo(286,192,339,199);
        path.quadTo(392,206,407,185);
        base(281,0xffed9a5c);
        start(-10,232);
        path.quadTo(12,208,64,231);
        path.quadTo(116,254,172,232);
        path.quadTo(230,218,269,218);
        path.quadTo(308,218,330,199);
        path.quadTo(367,172,399,175);
        base(264,0xffb19568);
        start(330,199);
        path.rQuadTo(42,-32,65,-25);
        path.rQuadTo(-19,-1,-46,20);
        path.rQuadTo(-13,6,-19,5);
        path.moveTo(219,222);
        path.rQuadTo(67,-12,81,-10);
        path.rQuadTo(-21,10,-81,10);
        draw(0xffecae5f);
        start(0,242);
        path.quadTo(19,228,73,241);
        path.quadTo(129,258,197,238);
        path.quadTo(265,218,267,238);
        path.quadTo(295,218,337,214);
        path.quadTo(363,190,399,192);
        base(269,0xff78947a);
        start(0,224);
        path.quadTo(17,219,83,250);
        path.quadTo(132,267,192,261);
        path.quadTo(252,255,287,247);
        path.quadTo(325,216,397,210);
        path.lineTo(397,298);
        path.lineTo(0,298);
        gradient(new LinearGradient(0,210,0,298,0xff316c65,0xffa7bbb0,CLAMP));
        c.drawPath(path,p);
        start(0,265);
        path.quadTo(59,250,100,262);
        path.quadTo(141,274,232,257);
        path.quadTo(290,243,327,246);
        path.quadTo(364,249,399,226);
        base(304,0xff96a266);
    }

    private void base(float y,int color) {
        path.lineTo(399,y);
        path.lineTo(0,y);
        draw(color);
    }

    private void village() {
        for(int i=0;i<58*stretch;i++){
            float x=random()*(width+5),y=262+(float)Math.sin(x*.046)*4+random()*7;
            house(x,y,5+random()*8,4+random()*8,0xffc78959,0xfff9e6b9,0xffd8a47d);
            if(i%2!=0)cypress(x-3,y+1,9+random()*17,0xff658576);
        }
        c.save();
        c.scale(stretch,1);
        start(0,255);
        path.quadTo(30,252,74,268);
        path.quadTo(118,284,182,270);
        path.quadTo(242,254,281,265);
        path.quadTo(320,276,395,252);
        base(315,0xff65895b);
        start(266,257);
        path.rQuadTo(-75,17,-97,48);
        path.rLineTo(59,20);
        path.rQuadTo(-27,-18,-14,-33);
        path.rQuadTo(13,-15,52,-35);
        draw(0xffffc66a);
        c.restore();
        int[] roof={0xffbc5426,0xffe57937,0xffa5472b};
        for(int i=0;i<29*stretch;i++){
            float x=random()*(width+10),y=290+(float)Math.sin(x*.057)*5+random()*6;
            house(x,y,12+random()*13,10+random()*12,roof[i%3],0xffffecbc,0xffd49964);
            if(i%2!=0)cypress(x-1,y,18+random()*26,0xff236255);
        }
        house(219*stretch,300,42,29,0xffb7492b,0xffffe4a9,0xffbd794a);
        cypress(219*stretch-6,303,54,0xff155e4e);
        cypress(219*stretch+51,302,49,0xff1b5747);
        house(85*stretch,302,37,25,0xffb84c27,0xffffe8ad,0xffda9557);
        cypress(85*stretch+42,310,57,0xff285949);
        cypress(85*stretch+58,306,38,0xff40795b);
    }

    private void house(float x,float y,float w,float h,int roof,int wall,int shade) {
        float l=w*.64f,t=h*.32f;
        c.save();
        c.translate(x,y);
        fill(wall);
        c.drawRect(0,-h,w,0,p);
        start(l,0);
        path.lineTo(l,-h);
        path.lineTo(.82f*w,-h-t);
        path.lineTo(w,-h);
        path.lineTo(w,0);
        draw(shade);
        start(-1,-h);
        path.lineTo(.18f*w-1,-h-t);
        path.lineTo(.82f*w,-h-t);
        path.lineTo(l,-h);
        draw(roof);
        start(l-1,-h+.5f);
        path.lineTo(.82f*w,-h-t);
        path.lineTo(w+1,-h+.5f);
        stroke(roof,1);
        start(w*.13f,-h*.43f);
        path.rLineTo(0,-h*.28f);
        path.moveTo(w*.38f,-h*.43f);
        path.rLineTo(0,-h*.28f);
        path.moveTo(w*.81f,0);
        path.rLineTo(0,-h*.62f);
        stroke(0xa6694238,.07f*w);
        c.restore();
    }
    private void cypress(float x,float y,float h,int color) {
        c.save();
        c.translate(x,y);
        c.scale(h/50,h/50);
        start(-.6f,0);
        path.lineTo(-1,-5);
        path.quadTo(-8,-13,-1,-49);
        path.quadTo(0,-54,1,-49);
        path.quadTo(7,-19,4,-12);
        path.quadTo(4,-7,1,-5);
        path.lineTo(1,0);
        draw(color);
        c.restore();
    }

    private void foreground() {
        int[] shrubs={0xff226954,0xff54915e,0xff488058,0xff367456,0xff7d9e58};
        int[] grass={0xff195147,0xff2e644c,0xff215d49,0xff123f38};
        int count=Math.round(160*stretch);
        float[] front=new float[count*3];
        for(int i=0;i<count;i++) {
            float x=random()*(width+16);
            float y=316+9*(float)Math.sin(x/40)+random()*8-20*(float)Math.pow(Math.abs(x/stretch-198)/200,3);
            fill(shrubs[i%5]);
            c.drawCircle(x,y,6+random()*10,p);
            front[i*3]=x;
            front[i*3+1]=y+7;
            front[i*3+2]=3+random()*11;
        }
        for(int i=0;i<count;i++){
            fill(grass[i%4]);
            c.drawCircle(front[i*3],front[i*3+1],front[i*3+2],p);
        }
        start(46,331);
        path.quadTo(55,282,0,238);
        path.moveTo(0,299);
        path.quadTo(31,292,53,318);
        path.moveTo(width-21,337);
        path.quadTo(width-27,294,width+2,215);
        path.moveTo(width-7,256);
        path.lineTo(width-18,241);
        stroke(0xff253e2c,2);
        int[] leaves={7,245,29,37,17, 23,262,65,28,12, 14,252,-22,38,16, 40,277,34,31,15,
                2,281,24,36,16, 51,294,59,35,16, 27,301,-24,30,14, 40,314,92,31,13,
                9,317,4,43,20, 66,323,53,28,15, 384,223,-35,32,13, 374,243,-65,23,10,
                381,267,-42,39,17, 367,284,-63,30,13, 391,285,-8,39,16, 376,311,-92,25,13,
                369,300,-8,43,18, 356,318,-23,25,10, 392,322,-8,44,19};
        int[] tones={0xff0f4538,0xff1a5c43,0xff29704c,0xff528148};
        for(int i=0;i<leaves.length;i+=5) {
            c.save();
            c.translate(leaves[i]+(leaves[i]>195?width-390:0),leaves[i+1]);
            c.rotate(leaves[i+2]);
            float len=leaves[i+3],w=leaves[i+4];
            start(0,0);
            path.quadTo(-w,-.37f*len,0,-len);
            path.quadTo(w*1.05f,-.42f*len,0,0);
            draw(tones[(int)(random()*4)]);
            start(0,0);
            path.quadTo(2,-.25f*len,0,-.81f*len);
            stroke(0xb3a9bf72,.55f);
            c.restore();
        }
        c.save();
        c.scale(stretch,1);
        gradient(new LinearGradient(0,322,0,342,
                new int[]{0xfff9c887,0xffe9a05d,0xffb96031,0xff803e24},
                new float[]{0,.54f,.57f,1},CLAMP));
        c.drawRect(0,322,390,342,p);
        start(0,324);
        path.lineTo(58,324);
        path.lineTo(16,326);
        path.lineTo(0,326);
        path.moveTo(365,323);
        path.lineTo(390,323);
        path.lineTo(390,329);
        path.lineTo(329,325);
        draw(0xff97502d);
        c.restore();
    }

    private void cat() {
        c.save();
        c.translate(width-390,0);
        start(254,327);
        path.rQuadTo(35,-7,106,-3);
        path.rLineTo(30,4);
        path.rQuadTo(-70,4,-136,-1);
        draw(0x809c4824);
        c.translate(4,1);
        start(281,323);
        path.rQuadTo(4,-4,13,-4);
        path.rQuadTo(-4,-13,4,-26);
        path.rQuadTo(0,-21,11,-36);
        path.rLineTo(-4,-13);
        path.rLineTo(18,-2);
        path.rQuadTo(3,16,12,33);
        path.rQuadTo(15,17,9,41);
        path.rQuadTo(-5,12,-49,10);
        path.close();
        int[] colors={0xff613c24,0xff293332,0xff142c2d};
        float[] stops={0,.23f,.83f};
        gradient(new LinearGradient(281,242,343,250,colors,stops,CLAMP));
        c.drawPath(path,p);
        stroke(0xffffe1a0,1.4f);
        start(300,253);
        path.rQuadTo(-4,-4,-6,-12);
        path.rLineTo(-6,-3);
        path.rQuadTo(-1,-2,2,-4);
        path.rQuadTo(4,-2,5,-6);
        path.rLineTo(-1,-17);
        path.rQuadTo(6,2,12,11);
        path.rLineTo(7,-1);
        path.rLineTo(11,-13);
        path.rQuadTo(2,9,-1,18);
        path.rQuadTo(6,9,3,18);
        path.rLineTo(-5,9);
        path.rQuadTo(-9,9,-21,0);
        gradient(new LinearGradient(287,208,326,213,colors,stops,CLAMP));
        c.drawPath(path,p);
        start(298,225);
        path.rLineTo(-2,-10);
        path.rLineTo(7,8);
        draw(0xfff9ac64);
        start(298,254);
        path.rQuadTo(15,5,25,-4);
        path.rLineTo(2,4);
        path.rQuadTo(-9,8,-24,4);
        draw(0xffef5629);
        fill(0xffffeabc);
        c.drawCircle(302,260,2.3f,p);
        start(324,322);
        path.quadTo(344,325,351,315);
        path.quadTo(357,307,353,289);
        path.quadTo(352,280,361,282);
        stroke(0xff182e2c,7);
        start(294,243);
        path.rLineTo(-11,2);
        path.rMoveTo(11,-5);
        path.rLineTo(-12,-1);
        path.rMoveTo(13,-2);
        path.rLineTo(-9,-3);
        stroke(0xff513d28,.6f);
        start(296,232);
        path.rQuadTo(2,2,5,-1);
        stroke(0xffffebbc,1.1f);
        c.restore();
    }

    private void paper(){
        int[] specks=new int[96*96];
        for(int i=0;i<specks.length;i++)specks[i]=(int)(random()*16)<<24;
        Bitmap grain=Bitmap.createBitmap(specks,96,96,Bitmap.Config.ARGB_8888);
        gradient(new BitmapShader(grain,Shader.TileMode.REPEAT,Shader.TileMode.REPEAT));
        c.save();
        c.scale(.5f,.5f);
        c.drawRect(0,0,width*2,684,p);
        c.restore();
    }
}
