package org.shengjing.phone;

import android.content.SharedPreferences;
import java.util.Arrays;
import org.shengjing.core.BellMelody;
import org.shengjing.core.RingAdvisor;

/** Main thread only. Drafts are volatile, one confirmed motif is kept on this phone. */
final class PersonalMelody {
    private static final String KEY = "bell_sequence_v1";
    private final SharedPreferences prefs;
    private final BellMelody.Track live = new BellMelody.Track();
    private final BellMelody.Track[] samples = new BellMelody.Track[3];
    private BellMelody saved, candidate;
    private BellMelody.Track current;
    private int count, windows;
    private long start, last, allowAfter;
    private boolean testing, hit, interrupted, failed;
    private String message = "";

    PersonalMelody(SharedPreferences prefs) {
        this.prefs = prefs;
        try { saved = BellMelody.decode(prefs.getString(KEY,"")); }
        catch (ClassCastException invalid) { saved = null; }
        if (saved == null && prefs.contains(KEY)) prefs.edit().remove(KEY).apply();
    }

    boolean has() { return saved != null; }
    boolean busy() { return count != 0 || capturing(); }
    boolean capturing() { return current != null; }
    boolean testing() { return testing; }
    boolean ready() { return candidate != null; }
    boolean canSave() { return ready() && !capturing() && !failed; }
    int count() { return count; }
    String message() { return message; }

    String shape() {
        BellMelody m = ready() ? candidate : saved;
        if (m == null) return "";
        if (m.shortNotes()) return "几个短音按相同顺序响起";
        if (m.pulsing()) return "两个音反复交织";
        if (m.layered()) return "前一个音还在响，另一个音加入";
        StringBuilder s = new StringBuilder("共 ").append(m.size()).append(" 个音");
        for (int i=1; i<m.size(); i++) s.append(m.pitch(i) > m.pitch(i-1) ? " · 升高" : " · 降低");
        return s.toString();
    }

    boolean begin(long now, boolean verify) {
        if (now < 0 || capturing() || (verify ? !ready() && (count > 0 || !has()) : count >= 3)) return false;
        testing = verify;
        current = new BellMelody.Track();
        start = now;
        last = -1;
        windows = 0;
        hit = interrupted = false;
        message = verify ? "请再按一次门铃。这次只核对，不加入学习。" : "现在请按一次门铃。";
        return true;
    }

    long secondsLeft(long now) { return Math.max(0,(start+4000-now+999)/1000); }

    boolean observe(long at, int[] pitch, float[] scores, RingAdvisor.Advice advice, boolean blocked) {
        boolean eligible = !blocked && BellMelody.eligible(scores,advice);
        if (capturing() && at >= start+975 && at <= start+4000 && at > last) {
            if (pitch == null || pitch.length != 19 || (last >= 0 && (at-last < 125 || at-last > 375))
                    || (last < 0 && at-start > 1350)) interrupted = true;
            windows++;
            last = at;
            BellMelody target = testing ? (ready() ? candidate : saved) : null;
            hit |= current.add(at,pitch,target) && eligible;
        }
        finishIfDue(at);
        if (!has() || at < allowAfter) return false;
        return live.add(at,pitch,saved) && eligible;
    }

    void finishIfDue(long now) {
        if (!capturing() || now < start+4000) return;
        boolean complete = !interrupted && windows >= 11 && last >= start+3625;
        if (testing) {
            failed = ready() && (!complete || !hit);
            message = !complete ? "声音中断，请重新核对。" : hit ? "这次匹配到了门铃旋律。"
                    : "这次没有匹配。请单独再按一次门铃，或重录示例。";
        } else if (!complete) {
            message = "声音中断，没有采用。请检查监听后重试。";
        } else if (!current.audible()) {
            message = "没听清稳定的铃音，请靠近门铃再试。";
        } else {
            samples[count++] = current;
            if (count == 3) candidate = BellMelody.learn(samples[0],samples[1],samples[2]);
            message = count < 3 ? "已收好一次。等铃声完全停止后，再开始下一次。"
                    : ready() ? "三次旋律一致。建议换到平常放手机的位置再试一次。"
                    : "没找到三次都重复的旋律。可重录一次，单音或机械铃建议用普通门铃学习。";
        }
        testing = false;
        current = null;
    }

    void redo(int index) {
        if (capturing() || index < 0 || index >= count) return;
        for (int i=index+1; i<count; i++) samples[i-1] = samples[i];
        samples[--count] = null;
        candidate = null;
        failed = false;
        message = "已移除第 " + (index+1) + " 次，请补录一次。";
    }

    void cancel() {
        Arrays.fill(samples,null);
        count = 0;
        current = null;
        candidate = null;
        testing = failed = hit = false;
        message = "";
    }

    void restart(long now) {
        live.reset();
        allowAfter = now+975;
    }

    void save(long now) {
        if (!canSave()) return;
        saved = candidate;
        prefs.edit().putString(KEY,saved.encode()).apply();
        restart(now);
        cancel();
        message = "门铃旋律已保存在这台手机上。";
    }

    void forget() {
        cancel();
        saved = null;
        live.reset();
        prefs.edit().remove(KEY).apply();
        message = "已删除门铃旋律。";
    }
}
