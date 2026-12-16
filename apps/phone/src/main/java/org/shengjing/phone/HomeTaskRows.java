package org.shengjing.phone;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.HomeAgent;

/** Read-only. Use the agent's real deadlines, including adjustments and timed pauses. */
final class HomeTaskRows {
    private final MainActivity page;
    private final TextView[] labels=new TextView[HomeAgent.LIMIT];
    private final Track[] tracks=new Track[HomeAgent.LIMIT];
    private long revision=-1, nextMinute;

    HomeTaskRows(MainActivity page,LinearLayout parent){
        this.page=page;
        for(int i=0;i<labels.length;i++){
            labels[i]=page.text(parent,"",18);
            labels[i].setVisibility(View.GONE);
            tracks[i]=new Track(page);
            var params=new LinearLayout.LayoutParams(-1,page.dp(5));
            params.bottomMargin=page.dp(10);
            parent.addView(tracks[i],params);
            tracks[i].setVisibility(View.GONE);
        }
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
            page.show(labels[n],HomeAgent.title(task.goal())+" · 剩 "+left+" 分钟");
            tracks[n].setRemaining(left/(float)task.totalMinutes());
            n++;
        }
        for(int i=0;i<labels.length;i++){
            int state=i<n?View.VISIBLE:View.GONE;
            labels[i].setVisibility(state);
            tracks[i].setVisibility(state);
        }
    }

    // The label contains the full remaining time. This rounded rail is decorative only.
    private static final class Track extends View {
        private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int ink;
        private float fraction;
        Track(MainActivity page){
            super(page);
            ink=page.BLUE;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void setRemaining(float value){
            if(fraction==value)return;
            fraction=value;
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas){
            float r=getHeight()*.5f;
            brush.setColor(ink);
            brush.setAlpha(34);
            canvas.drawRoundRect(0,0,getWidth(),getHeight(),r,r,brush);
            brush.setAlpha(255);
            float w=Math.max(getHeight(),getWidth()*fraction);
            float start=getLayoutDirection()==LAYOUT_DIRECTION_RTL?getWidth()-w:0;
            canvas.drawRoundRect(start,0,start+w,getHeight(),r,r,brush);
        }
    }
}
