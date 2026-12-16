package org.shengjing.core;

import java.util.ArrayList;
import java.util.List;

/** Bounded local metadata. IDs survive process restarts and clearing history. No audio or text transcripts. */
public final class EventHistory {
    public static final int LIMIT=100;
    public enum Feedback { PENDING, ACK, FALSE_ALARM, TOO_FREQUENT, ACK_TOO_FREQUENT }
    public enum Delivery { REQUESTED, BLOCKED, FAILED }
    /** User statement, separate from every machine label, score and evidence field. */
    public enum RingReview {
        NONE(""), DOORBELL("门铃"), ALARM("闹钟"), OTHER("其他声音"), UNSURE("还不确定");
        public final String title;
        RingReview(String title) { this.title=title; }
        public static RingReview restore(String saved) {
            if (saved!=null) for (RingReview value:values()) if (value.name().equals(saved)) return value;
            return NONE;
        }
    }
    public enum Basis {
        UNKNOWN(""), LOCAL("本机听到了与它相似的声音。"),
        ACROSS_WINDOWS("相邻一段时间里，几次识别结果相互印证。"),
        TWO_IMPACTS("短时间内听到了两次相似的敲击。"),
        TWO_NOTES("连续听到了两段铃音，与门铃的音调变化相符。"),
        LONG_CHIME("持续的铃音和多次识别结果都指向门铃。"),
        MECHANICAL("短促的金属铃音和连续的识别结果都指向门铃。"),
        TRANSFER("本机的居家声音模型识别到了这类声音。"),
        PERSONAL("这次声音与您保存的示例相似。"),
        AUXILIARY("两台设备在相近时间都听到了相似的声音。"),
        REPEATED("等候期间再次听到来访声，上次还未确认，因此补提醒一次。"),
        REVISED("先前的铃声难以区分，后续声音让判断更明确。"),
        AMBIGUOUS("听到了相似的铃声，可能是门铃或闹钟。"),
        SPECIALIST("连续几次听到微弱的铃声，门铃模型也判断它像门铃。"),
        SPECTRUM("几次听到微弱的门铃声，音调和响度的变化也与门铃相似。"),
        ROOM_BELL("短促的铃声和随后一段声音都像门铃，可能有人来访。"),
        ROOM_CLOCK("比较了前后几段声音，听起来像闹钟。"),
        MELODY("铃音的变化和节奏与您保存的门铃旋律相似。"),
        VISIT_BELL("等候时听到一段像门铃的声音，请先核对是否有人来访。");

        public final String explanation;
        Basis(String explanation) { this.explanation = explanation; }

        public static Basis restore(String saved) {
            try { return valueOf(saved); }
            catch (IllegalArgumentException unknown) { return UNKNOWN; }
        }
    }
    public static final class Entry {
        public final long id, time;
        public final Policy.Kind kind;
        public final Policy.Scene scene;
        public final float score;
        public final boolean simulated, uncertainRing;
        public String title() { return uncertainRing ? Policy.UNCERTAIN_TITLE : kind.title; }
        public final Delivery delivery;
        public final Feedback feedback;
        public final Basis basis;
        public final RingReview review;
        public boolean canReviewRing() {
            return uncertainRing && delivery==Delivery.REQUESTED &&
                    (feedback==Feedback.PENDING || feedback==Feedback.ACK) &&
                    (review==RingReview.NONE || review==RingReview.UNSURE);
        }
        public Entry(long id,long time,Policy.Kind kind,Policy.Scene scene,float score,boolean simulated,Delivery delivery,Feedback feedback) {
            this(id,time,kind,scene,score,simulated,delivery,feedback,false);
        }
        public Entry(long id,long time,Policy.Kind kind,Policy.Scene scene,float score,boolean simulated,Delivery delivery,Feedback feedback,boolean uncertainRing) {
            this(id, time, kind, scene, score, simulated, delivery, feedback, uncertainRing, Basis.UNKNOWN);
        }
        public Entry(long id, long time, Policy.Kind kind, Policy.Scene scene, float score,
                     boolean simulated, Delivery delivery, Feedback feedback, boolean uncertainRing, Basis basis) {
            this(id,time,kind,scene,score,simulated,delivery,feedback,uncertainRing,basis,RingReview.NONE);
        }
        public Entry(long id, long time, Policy.Kind kind, Policy.Scene scene, float score,
                     boolean simulated, Delivery delivery, Feedback feedback, boolean uncertainRing, Basis basis,
                     RingReview review) {
            this.basis = basis;
            this.review = uncertainRing && review!=null && delivery==Delivery.REQUESTED &&
                    (feedback==Feedback.ACK || feedback==Feedback.ACK_TOO_FREQUENT) ? review : RingReview.NONE;
            if (uncertainRing && (kind!=Policy.Kind.ALARM || simulated)) throw new IllegalArgumentException("Invalid ring");
            this.uncertainRing=uncertainRing;
            if(id<=0 || time<0 || kind==null || scene==null || delivery==null || feedback==null || !Float.isFinite(score) || score<0 || score>1)
                throw new IllegalArgumentException("Invalid history entry");
            this.id=id;this.time=time;this.kind=kind;this.scene=scene;this.score=score;
            this.simulated=simulated;this.delivery=delivery;this.feedback=feedback;
        }
        Entry withFeedback(Feedback value) { return new Entry(id,time,kind,scene,score,simulated,delivery,value,uncertainRing,basis,review); }
        Entry withDelivery(Delivery value) { return new Entry(id,time,kind,scene,score,simulated,value,feedback,uncertainRing,basis,review); }
    }
    private final List<Entry> entries=new ArrayList<>();
    private long sequence;
    public EventHistory(long sequence,List<Entry> restored) {
        this.sequence=Math.max(0,sequence);
        for(Entry entry:restored) {
            if(find(entry.id)!=null) continue;
            entries.add(entry);this.sequence=Math.max(this.sequence,entry.id);
        }
        trim();
    }
    public EventHistory() { this(0,new ArrayList<>()); }
    public synchronized Entry add(Policy.Alert alert,long wallTime,Delivery delivery) {
        return add(alert, wallTime, delivery, Basis.UNKNOWN);
    }
    synchronized Entry add(Policy.Alert alert, long wallTime, Delivery delivery, Basis basis) {
        long id=Math.max(Math.addExact(sequence,1),wallTime);
        Entry entry=new Entry(id,wallTime,alert.kind,alert.scene,alert.score,alert.simulated,delivery,Feedback.PENDING,alert.uncertainRing,basis);
        sequence=id;entries.add(entry);trim();return entry;
    }

    /** An updated notification keeps the original time, scene and ID. Never revive dismissed records. */
    synchronized Entry revise(long id, Policy.Alert alert, Delivery delivery, Basis basis) {
        for (int i = 0; i < entries.size(); i++) {
            Entry previous = entries.get(i);
            if (previous.id != id) continue;
            if (previous.simulated || previous.feedback != Feedback.PENDING ||
                    previous.delivery != Delivery.REQUESTED) return null;
            Entry updated = new Entry(id, previous.time, alert.kind, previous.scene, alert.score,
                    false, delivery, previous.feedback, alert.uncertainRing, basis);
            entries.set(i, updated);
            return updated;
        }
        return null;
    }
    private void trim() { while(entries.size()>LIMIT) entries.remove(0); }
    public synchronized Entry find(long id) {
        for(Entry e:entries) if(e.id==id) return e;
        return null;
    }
    /** Reject an old dialog after silent reclassification, eviction or a second answer. */
    synchronized boolean reviewRing(Entry expected,RingReview value) {
        if (expected==null || !expected.canReviewRing() || value==null || value==RingReview.NONE ||
                expected.review==value) return false;
        int index=entries.indexOf(expected);
        if (index<0) return false;
        Entry e=expected;
        entries.set(index,new Entry(e.id,e.time,e.kind,e.scene,e.score,false,e.delivery,Feedback.ACK,true,e.basis,value));
        return true;
    }
    public synchronized Entry feedback(long id,Feedback value) {
        if(value==null || value==Feedback.PENDING || value==Feedback.ACK_TOO_FREQUENT) return null;
        for(int i=0;i<entries.size();i++) {
            Entry e=entries.get(i);
            if (e.id == id && value == Feedback.TOO_FREQUENT) {
                if (e.simulated || e.delivery != Delivery.REQUESTED ||
                    (e.feedback != Feedback.PENDING && e.feedback != Feedback.ACK)) return null;
                Entry updated = e.withFeedback(e.feedback == Feedback.ACK ? Feedback.ACK_TOO_FREQUENT : value);
                entries.set(i, updated);
                return updated;
            }
            if(e.id==id && e.feedback==Feedback.PENDING) {
                Entry updated=e.withFeedback(value);entries.set(i,updated);return updated;
            }
        }
        return null;
    }
    public synchronized int frequentReports(Policy.Scene scene, Policy.Kind kind, long afterId) {
        int count = 0;
        for (Entry entry : entries) {
            if (entry.scene == scene && entry.kind == kind && entry.id > afterId &&
                !entry.simulated && entry.delivery == Delivery.REQUESTED &&
                (entry.feedback == Feedback.TOO_FREQUENT || entry.feedback == Feedback.ACK_TOO_FREQUENT)) count++;
        }
        return count;
    }
    public synchronized void delivery(long id,Delivery value) {
        for(int i=0;i<entries.size();i++) if(entries.get(i).id==id) { entries.set(i,entries.get(i).withDelivery(value));return; }
    }
    public synchronized List<Entry> snapshot() { return new ArrayList<>(entries); }
    public synchronized long sequence() { return sequence; }
    public synchronized void clear() { entries.clear(); }
}
