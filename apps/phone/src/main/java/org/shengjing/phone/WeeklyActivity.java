package org.shengjing.phone;

import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.EventHistory;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy;

/** A view over existing records only. No background work or new database. */
public final class WeeklyActivity extends PhoneScreen {
    static final long WEEK=7*24*60*60_000L;
    private TextView heading,delivery,breakdown,votes,action;
    private long revision=-1,expires;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        heading(layout,"近七天提醒回顾",28);
        text(layout,"只看本机保留的真实提醒。这里没有收录未识别的声音，不能据此计算漏报率。",17);
        LinearLayout total=card();
        total.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        heading=heading(total,"",24);
        delivery=text(total,"",18);
        breakdown=text(total,"",18);
        LinearLayout feedback=card();
        heading(feedback,"你的反馈",22);
        votes=text(feedback,"",18);
        action=text(feedback,"",18);
        action.setTextColor(BLUE);
        navigation(feedback,"核对提醒记录",R.drawable.ic_history,HistoryActivity.class);
        navigation(feedback,"学习家里的声音",R.drawable.ic_sound,SoundLearningActivity.class);
        navigation(feedback,"检查权限与手表",R.drawable.ic_watch,SetupActivity.class);
        text(layout,"按最近 168 小时统计，最多使用本机的 100 条记录。模拟提醒不计入。已请求通知不代表已振动或手表已收到。清空提醒记录也会清除此回顾。",16);
    }
    @Override void refresh(){
        long now=System.currentTimeMillis();
        if(revision==app.historyRevision && now<expires)return;
        revision=app.historyRevision;
        expires=now+60_000;
        int[] types=new int[Policy.Kind.values().length];
        int count=0,requested=0,ambiguous=0,resolved=0,incorrect=0,frequent=0,seen=0;
        for(Entry e:app.history.snapshot()){
            if(e.simulated || e.time>now || now-e.time>=WEEK)continue;
            expires=Math.min(expires,e.time+WEEK);
            count++;
            if(e.delivery==EventHistory.Delivery.REQUESTED)requested++;
            if(e.uncertainRing){
                ambiguous++;
                if(e.review!=EventHistory.RingReview.NONE && e.review!=EventHistory.RingReview.UNSURE)resolved++;
            }else types[e.kind.ordinal()]++;
            if(e.feedback==Feedback.FALSE_ALARM)incorrect++;
            if(e.feedback==Feedback.ACK || e.feedback==Feedback.ACK_TOO_FREQUENT)seen++;
            if(e.feedback==Feedback.TOO_FREQUENT || e.feedback==Feedback.ACK_TOO_FREQUENT)frequent++;
        }
        show(heading,count==0?"近七天没有真实提醒":"共 "+count+" 条提醒记录");
        show(delivery,"已请求通知 "+requested+" 条 · 受阻或失败 "+(count-requested)+" 条");
        show(breakdown,"系统记录的类别\n敲门 "+types[0]+"　门铃 "+types[1]+"　闹钟 "+types[2]+
                "\n铃声待确认 "+ambiguous+" 条，已补充类别 "+resolved+" 条");
        show(votes,"已看到 "+seen+" 条，认错 "+incorrect+" 条，太频繁 "+frequent+" 条。部分反馈可同时存在。");
        show(action,count==0?"可先检查手表同步，再试一次真实门铃。":
                count>requested?"有提醒未能发出，建议先检查通知权限和类别。":
                ambiguous>resolved?"还有铃声未分清，记得当时情况可到记录里核对。":
                incorrect>0?"可在常放手机的位置核对家里声音，再决定是否重新学习。":
                frequent>0?"可在记录中查看是否有减少打扰的建议。":"回顾只用于查看，不自动改变提醒设置。");
    }
}
