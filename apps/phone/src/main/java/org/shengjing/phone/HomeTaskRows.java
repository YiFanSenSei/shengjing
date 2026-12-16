package org.shengjing.phone;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeRequest.Goal;

/** Show the agent's deadlines. Opening the assistant never changes or confirms a task. */
final class HomeTaskRows {
    private final MainActivity page;
    private final Button[] labels=new Button[HomeAgent.LIMIT];
    private final Track[] tracks=new Track[HomeAgent.LIMIT];
    private final Goal[] goals=new Goal[HomeAgent.LIMIT];
    private long revision=-1, nextMinute;

    HomeTaskRows(MainActivity page,LinearLayout parent){
        this.page=page;
        for(int i=0;i<labels.length;i++){
            labels[i]=page.button(parent,"",()->page.go(HomeActivity.class));
            labels[i].setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
            labels[i].setVisibility(View.GONE);
            tracks[i]=new Track(page);
            var params=new LinearLayout.LayoutParams(-1,page.dp(5));
            if(!page.largeType()){
                params.setMarginStart(page.dp(54));
                params.setMarginEnd(page.dp(32));
            }
            params.bottomMargin=page.dp(12);
            parent.addView(tracks[i],params);
            tracks[i].setVisibility(View.GONE);
        }
    }

    boolean pressed(){
        for(Button row:labels)if(row.isPressed())return true;
        return false;
    }

    void update(HomeAgent agent,long now){
        if(revision==agent.revision() && now<nextMinute)return;
        revision=agent.revision();
        nextMinute=Long.MAX_VALUE;
        int n=0;
        for(var task:agent.tasks()){
            if(!task.active())continue;
            int left=task.remaining(now);
            if(left==0)continue;
            nextMinute=Math.min(nextMinute,task.endsAt()-(left-1)*60_000L);
            Goal goal=task.goal();
            boolean changed=goal!=goals[n];
            if(changed){
                AssistantUi.row(page,labels[n],AssistantUi.icon(goal),false);
                page.type(labels[n],page.night?20:18,60);
                goals[n]=goal;
            }
            String title=HomeAgent.title(goal);
            String text=title+" · 剩 "+left+" 分钟";
            if(!text.contentEquals(labels[n].getText())){
                var caption=new SpannableString(text);
                caption.setSpan(new StyleSpan(Typeface.BOLD),0,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                caption.setSpan(new ForegroundColorSpan(page.night?page.BLUE:page.muted),
                        title.length(),text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                labels[n].setText(caption);
            }
            int color=page.night?page.BLUE:goal==Goal.DELIVERY?0xffbc5b21:page.BLUE;
            tracks[n].setRemaining(left/(float)task.totalMinutes(),color,changed);
            n++;
        }
        for(int i=0;i<labels.length;i++){
            int state=i<n?View.VISIBLE:View.GONE;
            labels[i].setVisibility(state);
            tracks[i].setVisibility(state);
            if(i>=n)goals[i]=null;
        }
    }

    // The label contains the full remaining time. This rounded rail is decorative only.
    private static final class Track extends View {
        private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final MainActivity page;
        private int ink;
        private float fraction,from;
        private long since;
        Track(MainActivity page){
            super(page);
            this.page=page;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void setRemaining(float value,int color,boolean changed){
            if(!changed && fraction==value)return;
            ink=color;
            from=fraction;
            fraction=Math.max(0f,Math.min(1f,value));
            since=!changed && page.motionEnabled() && isShown()?SystemClock.uptimeMillis():0L;
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas){
            float r=getHeight()*.5f;
            brush.setColor(ink);
            brush.setAlpha(34);
            canvas.drawRoundRect(0,0,getWidth(),getHeight(),r,r,brush);
            brush.setAlpha(255);
            float displayed=fraction;
            if(since!=0L){
                float t=(SystemClock.uptimeMillis()-since)/220f;
                if(t<1f && page.motionEnabled()){
                    displayed=from+(fraction-from)*Glass.EASE.getInterpolation(t);
                    postInvalidateOnAnimation();
                }else since=0L;
            }
            float w=Math.max(getHeight(),getWidth()*displayed);
            float start=getLayoutDirection()==LAYOUT_DIRECTION_RTL?getWidth()-w:0;
            canvas.drawRoundRect(start,0,start+w,getHeight(),r,r,brush);
        }
    }
}
