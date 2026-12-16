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
    private QuickBell saved, chosen, previous;
    private QuickBell.Draft pending;
    private QuickBell.Capture capture;
    private boolean verified, rechecked, undoable;
    private int revision;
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
    boolean busy() { return capture!=null || hasDraft(); }
    boolean hasDraft() { return pending!=null || chosen!=null; }
    boolean detected() { return capture!=null && capture.detected(); }
    boolean canSave() { return verified && chosen!=null && capture==null; }
    boolean canRecheck() { return canSave() && !rechecked; }
    boolean locked() { return chosen!=null; }
    boolean canUndo() { return undoable && !busy(); }
    boolean restoresProfile() { return canUndo() && previous!=null; }
    int revision() { return revision; }

    boolean begin(long now) {
        if (now<0 || capture!=null || rechecked || hasDraft() && now<earliestTrial) return false;
        // Optional extra checks test the selected template exactly as it will run.
        // A failed check must not silently switch to a different pair or allow saving.
        capture=pending!=null ? pending.trial() : new QuickBell.Capture(chosen);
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
        if (!ended.complete()) return "采集时声音数据有中断。请保持监听，等倒计时结束再操作。";
        if (ended.conflict()) return "听到相似干扰声或其他目标声音。请等周围安静后再按一次门铃。";
        if (!hasDraft()) {
            pending=ended.draft();
            if (pending==null) return "没有听清两个稳定音调。可移近手机再试一次，或用普通门铃学习。";
            return "第一次采集完成。等铃声停下，把手机放在平常使用的位置。点试认后再按同一个门铃。";
        }
        QuickBell match=ended.selected();
        if (match==null) {
            String tip=switch (ended.closest()) {
                case NO_PAIR -> "没听清相同的两个音调。请将手机稍微移近门铃。";
                case TIMING -> "音调相似，响起的节奏不同。等铃声停下后只按一次。";
                case TIMBRE -> "音调相似，音色差别较大。请先关小电视或音乐。";
                case FRAME -> "匹配的时间太短。点试认后尽快按铃，让铃声完整响完。";
            };
            return tip+"\n请重新试认，通过后才能保存。";
        }
        rechecked=chosen!=null;
        chosen=match;
        pending=null; // Drop all unselected features, even while waiting for confirmation.
        verified=true;
        return rechecked ? "同一个示例再次匹配。请确认这几次都是自家门铃，再保存。"
                : "试认通过。确认两次都是自家门铃后可直接保存。\n也可换个位置再核对。选择核对后，需要再次通过才能保存。";
    }

    void resetStream() { stream.reset(); }

    void cancel() {
        pending=null;
        chosen=null;
        rechecked=false;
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
        revision++;
        saved=next;
        if (saved==null) storage.edit().remove(KEY).apply();
        else storage.edit().putString(KEY,Base64.encodeToString(saved.encode(),Base64.NO_WRAP)).apply();
    }

    void save() {
        if (!canSave()) return;
        previous=saved;
        undoable=true;
        install(chosen);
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
