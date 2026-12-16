package org.shengjing.phone;

import android.graphics.drawable.Drawable;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

/** Only the four destinations own a dock. Setup and consent screens remain focused. */
final class SectionBar extends LinearLayout {
    private record Item(String shortTitle,String title,int icon,Class<? extends PhoneScreen> screen){}
    private static final Item[] ITEMS={
        new Item("首页","首页",R.drawable.ic_home,MainActivity.class),
        new Item("助手","智能助手",R.drawable.ic_assist,HomeActivity.class),
        new Item("声音","家庭声音",R.drawable.ic_sound,SoundLearningActivity.class),
        new Item("我的","我的",R.drawable.ic_person,PersonalActivity.class)
    };
    private final PhoneScreen page;
    private final Paint stripe=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int active;
    static boolean contains(PhoneScreen page){return contains(page.getClass());}
    static boolean contains(Class<?> screen){
        for(Item item:ITEMS)if(item.screen==screen)return true;
        return false;
    }
    SectionBar(PhoneScreen page){
        super(page);
        this.page=page;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER);
        setBackgroundColor(page.paper());
        stripe.setColor(page.BLUE);
        int gap=page.dp(5);
        int side=Math.max(page.dp(8),(getResources().getDisplayMetrics().widthPixels-page.dp(600))/2);
        setPadding(side,gap,side,gap);
        for(Item item:ITEMS){
            boolean here=item.screen==page.getClass();
            Button tab=new Glass.Action(page);
            tab.setBackgroundTintList(null);
            if(here)active=getChildCount();
            tab.setBackground(Glass.control(page,Glass.ROW,18));
            tab.setStateListAnimator(null);
            tab.setAllCaps(false);
            tab.setSingleLine(false);
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setSelected(here);
            tab.setContentDescription(item.title);
            tab.setTextColor(here?page.BLUE:page.muted);
            tab.setTypeface(Typeface.DEFAULT,here?Typeface.BOLD:Typeface.NORMAL);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0,page.dp(3),0,page.dp(3));
            tab.setCompoundDrawablePadding(page.dp(3));
            tab.setOnClickListener(v->{
                if(!here)page.go(item.screen);
                else if(page.motionEnabled())page.scroller.smoothScrollTo(0,0);
                else page.scroller.scrollTo(0,0);
            });
            addView(tab,new LayoutParams(0,-2,1f));
        }
        resize();
    }
    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        stripe.setColor(page.divider());
        canvas.drawRect(0,0,getWidth(),Math.max(1,page.dp(1)),stripe);
        var here=getChildAt(active);
        float center=(here.getLeft()+here.getRight())*.5f;
        stripe.setColor(page.BLUE);
        canvas.drawRoundRect(center-page.dp(18),0,center+page.dp(18),page.dp(3),
                page.dp(2),page.dp(2),stripe);
    }
    void resize(){
        var config=getResources().getConfiguration();
        boolean compact=page.largeType() || config.screenHeightDp<500;
        int size=page.elder || page.app.store.visual("readable")?20:16;
        boolean wide=config.screenWidthDp>=500 && !compact;
        for(int i=0;i<ITEMS.length;i++){
            Item item=ITEMS[i];
            Button tab=(Button)getChildAt(i);
            tab.setText(wide?item.title:item.shortTitle);
            tab.setTextSize(compact && config.screenWidthDp<360?16:size);
            tab.setMinHeight(page.dp(size==20?60:52));
            Drawable glyph=compact?null:page.getDrawable(item.icon).mutate();
            if(glyph!=null){
                glyph.setTint(tab.getCurrentTextColor());
                glyph.setBounds(0,0,page.dp(24),page.dp(24));
            }
            tab.setCompoundDrawablesRelative(null,glyph,null,null);
        }
    }
}
