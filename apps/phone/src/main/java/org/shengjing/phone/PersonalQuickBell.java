package org.shengjing.phone;

import android.content.SharedPreferences;
import android.util.Base64;
import org.shengjing.core.QuickBell;
import org.shengjing.core.RingAdvisor;

/** Only a deliberate save after a second, separate ring writes to local preferences. */
final class PersonalQuickBell {
    private static final String KEY = "quick_chime_v1";
    private final SharedPreferences storage;
    private final QuickBell.Stream stream = new QuickBell.Stream();
    private QuickBell saved, pending, previous;
    private QuickBell.Capture capture;
    private boolean verified, undoable;
    private long earliestTrial;

    PersonalQuickBell(SharedPreferences storage) {
        this.storage = storage;
        if (!storage.contains(KEY)) return;
        try {
            String value=storage.getString(KEY,"");
            if (value!=null && value.length()<=1400)
                saved=QuickBell.decode(Base64.decode(value,Base64.NO_WRAP));
        } catch (ClassCastException | IllegalArgumentException invalid) {
            saved=null;
        }
        if (saved==null) storage.edit().remove(KEY).apply();
    }

    boolean has() { return saved!=null; }
    boolean busy() { return capture!=null || pending!=null; }
    boolean hasDraft() { return pending!=null; }
    boolean detected() { return capture!=null && capture.detected(); }
    boolean canSave() { return verified && hasDraft() && capture==null; }
    boolean canUndo() { return undoable && !busy(); }

    boolean begin(long now) {
        if (pending!=null && now<earliestTrial) return false;
        capture=new QuickBell.Capture(pending);
        earliestTrial=now+4000;
        verified=false;
        return true;
    }

    boolean observe(long now, long elapsed, int[] pitch, float[] embedding, float[] raw,
                    float[] scores, RingAdvisor.Advice advice, boolean blocked, boolean enabled) {
        if (capture!=null) capture.add(elapsed,pitch,embedding,raw,scores,advice,blocked);
        return stream.add(saved,now,pitch,embedding,raw,scores,advice,blocked || !enabled);
    }

    String finish() {
        QuickBell.Capture ended=capture;
        capture=null;
        if (!ended.complete()) return "音调数据不完整。请检查监听和多窗口识别后再试。";
        if (ended.conflict()) return "听到相似干扰声或其他目标声音。请只让门铃响一次。";
        if (pending==null) {
            QuickBell model=ended.candidate();
            if (model==null) return "没有听清两个稳定音调。可再试一次，或用普通门铃学习。";
            // Verify the exact representation that will be used after restarting the phone.
            pending=QuickBell.decode(model.encode());
            if (pending==null) return "未能生成示例。请重新采集。";
            return "第一次采集完成。等铃声完全停下，点击试认后再按一次门铃。";
        }
        verified=ended.verified();
        return verified ? "两次音调和音色匹配。确认两次都是自家门铃后再保存。"
                : "这次和第一次不够相似。可重新试认，或放弃后再采集。";
    }

    void resetStream() { stream.reset(); }

    void cancel() {
        pending=null;
        earliestTrial=0;
        capture=null;
        verified=false;
        resetStream();
    }

    void discardUndo() {
        undoable=false;
        previous=null;
    }

    private void install(QuickBell next) {
        cancel();
        saved=next;
        if (saved==null) storage.edit().remove(KEY).apply();
        else storage.edit().putString(KEY,Base64.encodeToString(saved.encode(),Base64.NO_WRAP)).apply();
    }

    void save() {
        if (!canSave()) return;
        previous=saved;
        undoable=true;
        install(pending);
    }

    void undo() {
        if (!canUndo()) return;
        install(previous);
        discardUndo();
    }

    void forget() {
        discardUndo();
        install(null);
    }
}
