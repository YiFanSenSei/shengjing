package org.shengjing.core;

import java.util.Arrays;
import org.shengjing.core.Policy.Kind;

/** Short, volatile explanation of a decision. No samples, per-window log, scores or wall times. */
public final class MissedCues {
    public enum Cause {
        EMPTY, INTERRUPTED, NO_INPUT, INCONCLUSIVE, WEAK, GROUPED, INTERVAL,
        BLOCKED, FAILED, REQUESTED, AMBIGUOUS, OTHER_RING
    }
    public record Finding(Cause cause, long ageSeconds, boolean delayed) {}
    private static final long SPAN=30_000;
    private static final Kind[] KINDS=Kind.values();
    private final long[] weak=new long[KINDS.length], grouped=weak.clone(), interval=weak.clone(),
            sent=weak.clone();
    private final Cause[] outcome=new Cause[KINDS.length];
    private long last, silentSince, delayed;

    public MissedCues(){clear();}

    public synchronized void clear(){
        last=silentSince=delayed=-1;
        Arrays.fill(weak,-1);
        Arrays.fill(grouped,-1);
        Arrays.fill(interval,-1);
        Arrays.fill(sent,-1);
        Arrays.fill(outcome,null);
    }

    public synchronized void delivery(long at,EventHistory.Entry entry){
        if(at<0 || entry==null || entry.simulated)return;
        Cause value=switch(entry.delivery){
            case BLOCKED -> Cause.BLOCKED;
            case FAILED -> Cause.FAILED;
            case REQUESTED -> entry.uncertainRing ? Cause.AMBIGUOUS : Cause.REQUESTED;
        };
        for(Kind kind:KINDS){
            if(kind!=entry.kind && !(entry.uncertainRing && kind==Kind.DOORBELL))continue;
            int i=kind.ordinal();
            if(at>=sent[i]){sent[i]=at;outcome[i]=value;}
        }
    }

    public synchronized void expired(long now){
        if(now>=0 && now>delayed)delayed=now;
    }

    public synchronized void observe(long at,float[] scores,String[] reasons,double dbfs,long lag){
        if(at<0 || at<=last || lag<0 || scores==null || reasons==null ||
                scores.length!=KINDS.length || reasons.length!=KINDS.length ||
                Double.isNaN(dbfs) || dbfs>0)return;
        if(last>=0 && at-last>650)silentSince=-1;
        last=at;
        if(lag>=1000)expired(at);
        if(dbfs!=Double.NEGATIVE_INFINITY)silentSince=-1;
        else if(silentSince<0)silentSince=at;
        for(int i=0;i<KINDS.length;i++){
            if(!Float.isFinite(scores[i]) || scores[i]<0 || scores[i]>1)continue;
            if("cooldown".equals(reasons[i]))interval[i]=at;
            else if("same_event".equals(reasons[i]))grouped[i]=at;
            // A hint for explaining a miss only. Never feeds back into detection.
            else if("below_threshold".equals(reasons[i]) && scores[i]>=.18f)weak[i]=at;
        }
    }

    private static boolean fresh(long now,long when){
        return when>=0 && now>=when && now-when<=SPAN;
    }
    private Finding found(Cause cause,long now,long when){
        return new Finding(cause,when<0?-1:(now-when)/1000,fresh(now,delayed));
    }
    /** A past delivery is context, not proof that a later weak cue was delivered. */
    public synchronized Finding lastDelivery(long now,Kind kind){
        int i=kind.ordinal();
        return fresh(now,sent[i])?found(outcome[i],now,sent[i]):found(Cause.EMPTY,now,-1);
    }
    public synchronized Finding inspect(long now,Kind kind){
        int i=kind.ordinal();
        long known=Math.max(Math.max(interval[i],sent[i]),grouped[i]);
        long competing=kind==Kind.KNOCK?-1:sent[(kind==Kind.DOORBELL?Kind.ALARM:Kind.DOORBELL).ordinal()];
        // Keep trailing fragments of the same ring together. Distinct weak evidence
        // can explain a later query even when the earlier sound received a notice.
        if(fresh(now,weak[i]) && now-last<=2000 && (silentSince<0 || last-silentSince<5000)
                && weak[i]-Math.max(known,competing)>Policy.SILENCE_GAP_MS)
            return found(Cause.WEAK,now,weak[i]);
        if(fresh(now,interval[i]) && interval[i]>sent[i])
            return found(Cause.INTERVAL,now,interval[i]);
        if(fresh(now,sent[i]))return found(outcome[i],now,sent[i]);
        if(fresh(now,grouped[i]))return found(Cause.GROUPED,now,grouped[i]);
        if(!fresh(now,last))return found(Cause.EMPTY,now,-1);
        if(now-last>2000)return found(Cause.INTERRUPTED,now,last);
        if(silentSince>=0 && last-silentSince>=5000)return found(Cause.NO_INPUT,now,last);
        if(kind!=Kind.KNOCK){
            int other=(kind==Kind.ALARM?Kind.DOORBELL:Kind.ALARM).ordinal();
            if(fresh(now,sent[other]))return found(Cause.OTHER_RING,now,sent[other]);
        }
        if(fresh(now,weak[i]))return found(Cause.WEAK,now,weak[i]);
        return found(Cause.INCONCLUSIVE,now,last);
    }
}
