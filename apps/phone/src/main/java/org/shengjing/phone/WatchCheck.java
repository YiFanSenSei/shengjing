package org.shengjing.phone;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.SystemClock;
import java.util.Arrays;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy.Kind;

/** One live, handset-initiated check. No watch telemetry, device IDs or credentials. */
final class WatchCheck {
    static final long WINDOW_MS=60_000;
    enum Question { SEEN, FELT, DISTINCT }
    enum Answer { UNKNOWN, YES, NO }
    record Result(long time,String setting,Answer seen,Answer felt,Answer distinct) {
        Question next(){
            if(seen==Answer.UNKNOWN)return Question.SEEN;
            if(felt==Answer.UNKNOWN)return Question.FELT;
            return felt==Answer.YES && distinct==Answer.UNKNOWN?Question.DISTINCT:null;
        }
        String responses(){
            String text=seen==Answer.YES?"看到了通知":"没看到通知";
            if(felt==Answer.UNKNOWN)return text+"，未核对振动";
            if(felt==Answer.NO)return text+"，没有感到振动";
            return text+"，感到振动，"+switch(distinct){
                case UNKNOWN -> "未核对节奏";
                case YES -> "可以分辨节奏";
                case NO -> "分不清节奏";
            };
        }
    }
    private long id=-1,start;
    private Result current;
    private Kind selected;

    private static String channelMark(App app,Kind kind){
        String base=Alerts.channel(kind,app.policy.getScene());
        String channel=TouchSignals.resolve(app,base);
        NotificationChannel c=app.getSystemService(NotificationManager.class).getNotificationChannel(channel);
        if(c==null || !Alerts.available(app,channel))return "";
        // A changed local delivery route invalidates the comparison. Watch-side changes
        // cannot be observed by the phone, so never present this as current connectivity.
        return channel+"/"+c.getImportance()+"/"+c.shouldVibrate()+"/"+Arrays.hashCode(c.getVibrationPattern());
    }

    void invalidate(){ id=-1; current=null; selected=null; }
    private static boolean sent(EventHistory.Entry entry,Kind kind){
        return entry!=null && entry.simulated && entry.kind==kind &&
                entry.delivery==EventHistory.Delivery.REQUESTED;
    }
    void start(App app,Kind kind,long event){
        invalidate();
        EventHistory.Entry e=app.history.find(event);
        if(!sent(e,kind))return;
        String mark=channelMark(app,kind);
        if(mark.isEmpty())return;
        id=event;
        start=SystemClock.elapsedRealtime();
        selected=kind;
        current=new Result(e.time,mark,Answer.UNKNOWN,Answer.UNKNOWN,Answer.UNKNOWN);
    }

    Result pending(App app,Kind kind,long event){
        if(current==null || kind!=selected || id!=event)return null;
        long age=SystemClock.elapsedRealtime()-start;
        if(age<0 || age>=WINDOW_MS || !sent(app.history.find(id),kind) ||
                !current.setting().equals(channelMark(app,kind))){
            invalidate();
            return null;
        }
        return current;
    }

    boolean answer(App app,Kind kind,long event,Question step,boolean yes){
        Result r=pending(app,kind,event);
        if(r==null || r.next()!=step)return false;
        Answer value=yes?Answer.YES:Answer.NO;
        current=new Result(r.time(),r.setting(),step==Question.SEEN?value:r.seen(),
                step==Question.FELT?value:r.felt(),step==Question.DISTINCT?value:r.distinct());
        app.store.saveWatch(kind,current);
        return true;
    }
    static String detail(App app,Kind kind){
        Result r=app.store.watch(kind);
        if(r==null)return kind.title+"还没有手动核对记录。";
        String label=kind.title+" · "+MainActivity.date(r.time())+"\n";
        if(r.setting().isEmpty())return label+"旧版仅核对了通知，请重新测试振动。";
        return label+r.responses()+"。"+(r.setting().equals(channelMark(app,kind))?"":"通知设置有变化，请重新测试。");
    }
    static String summary(App app){
        int seen=0,felt=0,distinct=0,verified=0,stale=0,partial=0;
        for(Kind k:Kind.values()){
            Result r=app.store.watch(k);
            if(r==null)continue;
            if(r.setting().isEmpty() || !r.setting().equals(channelMark(app,k))){stale++;continue;}
            verified++;
            if(r.next()!=null)partial++;
            if(r.seen()==Answer.YES)seen++;
            if(r.felt()==Answer.YES)felt++;
            if(r.distinct()==Answer.YES)distinct++;
        }
        if(verified==0 && stale==0)return "手表同步待测试";
        return "手表上次手动核对 · "+verified+" / "+Kind.values().length+" 类"+
                (verified==0?"":"\n看到通知 "+seen+" 类，感到振动 "+felt+" 类，能分辨 "+distinct+" 类")+
                (partial==0?"":"\n其中 "+partial+" 类尚未核对完")+
                (stale==0?"":"\n另有 "+stale+" 类需要重新测试");
    }
}
