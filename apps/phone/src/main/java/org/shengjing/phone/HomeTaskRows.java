package org.shengjing.phone;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.TransformationMethod;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TabStopSpan;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeRequest.Goal;

/** Show the agent's deadlines. Opening the assistant never changes or confirms a task. */
final class HomeTaskRows {
    private final Row[] rows=new Row[HomeAgent.LIMIT];
    private long revision=-1, nextMinute;

    HomeTaskRows(MainActivity page,LinearLayout parent){
        for(int i=0;i<rows.length;i++){
            rows[i]=new Row(page);
            rows[i].setVisibility(View.GONE);
            parent.addView(rows[i],new LinearLayout.LayoutParams(-1,-2));
        }
    }

    boolean pressed(){
        for(Row row:rows)if(row.label.isPressed())return true;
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
            rows[n++].bind(task.goal(),left,task.totalMinutes());
        }
        for(int i=n;i<rows.length;i++){
            rows[i].setVisibility(View.GONE);
            rows[i].goal=null;
        }
    }

    /** Keep one native button and its full spoken caption. Only the displayed separator
     * changes: a tab aligns the timer, a line break gives long titles their own line. */
    private static final class Row extends LinearLayout implements TransformationMethod {
        final MainActivity page;
        final Button label;
        final Track track;
        Goal goal;
        int available;
        float size;

        Row(MainActivity page){
            super(page);
            this.page=page;
            setOrientation(VERTICAL);
            label=page.button(this,"",()->page.go(HomeActivity.class));
            label.setLayoutParams(new LayoutParams(-1,-2));
            label.setTransformationMethod(this);
            track=new Track(page);
            var rail=new LayoutParams(-1,page.dp(4));
            rail.topMargin=-page.dp(12);
            rail.bottomMargin=page.dp(13);
            addView(track,rail);
        }

        void bind(Goal current,int left,int total){
            boolean changed=current!=goal;
            if(changed){
                goal=current;
                AssistantUi.row(page,label,AssistantUi.icon(goal),false);
                page.type(label,page.night?20:18,60);
                label.setPadding(page.dp(4),page.dp(8),page.dp(4),page.dp(16));
            }
            String text=HomeAgent.title(goal)+" · 剩 "+left+" 分钟";
            if(!text.contentEquals(label.getText()))label.setText(text);
            int color=page.night?page.BLUE:goal==Goal.DELIVERY?0xffbc5b21:page.BLUE;
            track.setRemaining(left/(float)total,color,changed);
            setVisibility(View.VISIBLE);
        }

        @Override protected void onMeasure(int w,int h){
            // Relative icons resolve after attachment. Align the rail with the actual text area.
            var rail=(LayoutParams)track.getLayoutParams();
            rail.leftMargin=label.getCompoundPaddingLeft();
            rail.rightMargin=label.getCompoundPaddingRight();
            int width=MeasureSpec.getSize(w)-rail.leftMargin-rail.rightMargin;
            if(width!=available || size!=label.getTextSize()){
                available=width;
                size=label.getTextSize();
                label.setText(label.getText());
            }
            super.onMeasure(w,h);
        }

        @Override public CharSequence getTransformation(CharSequence source,View view){
            String text=source.toString();
            int end=text.indexOf(" · ");
            if(end<0)return source;
            var paint=label.getPaint();
            var title=new SpannableString(text.substring(0,end));
            title.setSpan(new StyleSpan(Typeface.BOLD),0,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            int stop=available-(int)Math.ceil(paint.measureText(text,end+2,text.length()))-page.dp(2);
            boolean inline=!page.largeType() && Layout.getDesiredWidth(title,paint)+page.dp(12)<=stop;
            var caption=new SpannableString(text.replace(" · ",inline?" \t ":"  \n"));
            caption.setSpan(new StyleSpan(Typeface.BOLD),0,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            caption.setSpan(new ForegroundColorSpan(page.night?page.BLUE:page.muted),
                    end+3,text.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if(inline)caption.setSpan(new TabStopSpan.Standard(stop),0,text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return caption;
        }
        @Override public void onFocusChanged(View v,CharSequence text,boolean focused,int direction,Rect rect){}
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
