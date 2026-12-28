package org.shengjing.phone;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/** Perched on the sill. All paths are local to the bird and reused across audio frames. */
final class WindowRobin {
    private static final int RIM=0xffffe3ac, INK=0xff123939;
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tail=new Path(), body=new Path(), bib=new Path(), belly=new Path(),
            wing=new Path(), feathers=new Path(), head=new Path(), beak=new Path(), legs=new Path();
    private final Shader plumage=new LinearGradient(-23,-52,12,-9,0xff368179,0xff103c40,Shader.TileMode.CLAMP);
    private final Shader orange=new LinearGradient(35,-61,6,-15,0xffffa13e,0xffe34218,Shader.TileMode.CLAMP);
    private final Shader blue=new LinearGradient(0,-15,-32,18,0xff38786c,0xff06383b,Shader.TileMode.CLAMP);

    WindowRobin(){
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        // The origin is the perch. The wing pivots at the shoulder, the head at the neck.
        legs.moveTo(-7,-17);legs.lineTo(-9,-2);legs.lineTo(-2,-2);
        legs.moveTo(4,-16);legs.lineTo(7,-2);legs.lineTo(13,-2);
        tail.moveTo(-17,-34);tail.lineTo(-61,-20);tail.quadTo(-66,-18,-60,-17);
        tail.lineTo(-53,-16);tail.lineTo(-55,-14);tail.quadTo(-26,-12,-13,-22);tail.close();

        body.moveTo(-34,-25);
        body.cubicTo(-23,-36,-24,-56,5,-59);
        body.cubicTo(39,-63,44,-15,8,-11);
        body.cubicTo(-14,-8,-19,-18,-34,-25);body.close();
        bib.moveTo(0,-46);bib.cubicTo(8,-63,27,-62,31,-45);
        bib.cubicTo(37,-23,18,-13,-5,-16);bib.quadTo(3,-32,0,-46);bib.close();
        belly.moveTo(-28,-23);belly.cubicTo(-7,-18,2,-30,14,-24);
        belly.quadTo(22,-20,29,-27);belly.cubicTo(20,-6,-11,-4,-28,-23);belly.close();

        head.moveTo(-18,6);
        head.cubicTo(-21,-8,-12,-20,2,-20);
        head.cubicTo(15,-20,22,-7,17,5);head.quadTo(15,14,4,15);
        head.quadTo(-7,15,-18,6);head.close();
        beak.moveTo(16,-8);beak.lineTo(29,-5);beak.lineTo(16,-1);beak.close();
        wing.moveTo(3,-3);wing.cubicTo(-3,-14,-18,-11,-26,1);
        wing.quadTo(-36,15,-47,18);wing.quadTo(-35,23,-18,17);
        wing.cubicTo(-3,12,5,5,3,-3);wing.close();
        feathers.moveTo(-32,13);feathers.quadTo(-21,2,-9,4);
        feathers.moveTo(-27,14);feathers.quadTo(-20,9,-14,9);
    }

    private void fill(Canvas c,Path path,int color,Shader shader){
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(color);
        ink.setShader(shader);
        c.drawPath(path,ink);
        ink.setShader(null);
    }

    private void stroke(Canvas c,Path path,int color,float width){
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(width);
        ink.setColor(color);
        c.drawPath(path,ink);
        ink.setStyle(Paint.Style.FILL);
    }

    void draw(Canvas c,float x,float y,float lift,boolean evening){
        c.save();
        c.translate(x,y);
        int rim=evening?0xffb4d7f8:RIM;
        ink.setColor(0x5c452718);
        c.drawOval(-36,-2,27,2,ink);
        stroke(c,legs,evening?rim:0xff563e2a,2);
        c.translate(0,-3*lift);
        c.rotate(-3*lift,0,-12);
        fill(c,tail,INK,null);
        stroke(c,tail,rim,1);
        fill(c,body,0xffffffff,plumage);
        stroke(c,body,rim,1.3f);
        fill(c,bib,0xffffffff,orange);
        fill(c,belly,0xffffedcb,null);
        c.save();
        c.translate(12,-55);
        c.rotate(-10*lift);
        fill(c,beak,0xff352418,null);
        fill(c,head,0xff145654,null);
        ink.setColor(0xfff96922);
        c.drawOval(-7,-14,18,16,ink);
        ink.setColor(0xffffd780);
        c.drawCircle(7,-6,4.4f,ink);
        ink.setColor(0xff111c20);
        c.drawCircle(7,-6,3.65f,ink);
        ink.setColor(0xffffffff);
        c.drawCircle(8,-7,1.3f,ink);
        c.restore();
        c.translate(-1,-40);
        c.rotate(lift*78);
        fill(c,wing,0xffffffff,blue);
        stroke(c,wing,rim,1.25f);
        stroke(c,feathers,0xffb6d7bb,1.6f);
        c.restore();
    }
}
