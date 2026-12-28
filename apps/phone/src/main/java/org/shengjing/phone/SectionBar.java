package org.shengjing.phone;

import android.graphics.drawable.Drawable;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

/** Only the four destinations own a dock. Setup and consent screens remain focused. */
final class SectionBar extends LinearLayout {
    private record Item(String shortTitle,String title,int icon,int selectedIcon,Class<? extends PhoneScreen> screen){}
    private static final Item[] ITEMS={
        new Item("首页","首页",R.drawable.ic_home,R.drawable.tab_home,MainActivity.class),
        new Item("助手","家庭助手",R.drawable.ic_assist,R.drawable.tab_assist,HomeActivity.class),
        new Item("声音","家庭声音",R.drawable.ic_sound,R.drawable.tab_sound,SoundLearningActivity.class),
        new Item("我的","我的",R.drawable.ic_person,R.drawable.tab_person,PersonalActivity.class)
    };
    private final PhoneScreen page;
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
        int gap=page.dp(5);
        setBackground(new Glass.Surface(page,Glass.DOCK,36));
        setPadding(gap,gap,gap,gap);
        setElevation(page.dp(3));
        for(Item item:ITEMS){
            boolean here=item.screen==page.getClass();
            Button tab=new Glass.Action(page);
            tab.setBackgroundTintList(null);
            tab.setBackground(Glass.control(page,here?Glass.CONTROL:Glass.ROW,30));
            tab.setLetterSpacing(0);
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
            tab.setPadding(0,page.dp(4),0,page.dp(4));
            tab.setOnClickListener(v->{
                if(!here)page.go(item.screen);
                else if(page.motionEnabled())page.scroller.smoothScrollTo(0,0);
                else page.scroller.scrollTo(0,0);
            });
            addView(tab,new LayoutParams(0,LayoutParams.MATCH_PARENT,1f));
        }
        resize();
    }
    void resize(){
        var config=getResources().getConfiguration();
        boolean compact=page.largeType() || config.screenHeightDp<500;
        int size=page.elder || page.app.store.visual("readable")?20:14;
        boolean wide=config.screenWidthDp>=500 && !compact;
        for(int i=0;i<ITEMS.length;i++){
            Item item=ITEMS[i];
            Button tab=(Button)getChildAt(i);
            tab.setText(wide?item.title:item.shortTitle);
            tab.setTextSize(compact && config.screenWidthDp<360?16:size);
            tab.setMinHeight(page.dp(size==20?60:compact?48:54));
            Drawable glyph=compact?null:page.getDrawable(tab.isSelected()?item.selectedIcon:item.icon).mutate();
            if(glyph!=null){
                glyph.setTint(tab.getCurrentTextColor());
                glyph.setBounds(0,0,page.dp(25),page.dp(25));
            }
            tab.setCompoundDrawablesRelative(wide?glyph:null,wide?null:glyph,null,null);
            tab.setCompoundDrawablePadding(page.dp(wide?5:1));
        }
    }
}
