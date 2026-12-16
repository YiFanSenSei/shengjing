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
    private BellMelody saved, candidate, previous;
    // Worker checks only whether a lesson needs frames, never the track content.
    private volatile BellMelody.Track current;
    private int count, windows;
    private long start, last, allowAfter;
    private boolean testing, hit, interrupted, failed, checkingAlarm, heardAlarm;
    private boolean verified, alarmVerified, alarmFailed, collision;
    private final ToneEvidence tones = new ToneEvidence();
    private boolean visuallyConfirmed;
    private String message = "";

    PersonalMelody(SharedPreferences prefs) {
        this.prefs = prefs;
        try { saved = BellMelody.decode(prefs.getString(KEY,"")); }
        catch (ClassCastException invalid) { saved = null; }
        // A previous experimental build may have persisted a two-tone preview.
        // Never let this weaker pattern silently re-enable notifications.
        if (saved != null && saved.needsRoomCheck()) saved = null;
        if (saved == null && prefs.contains(KEY)) prefs.edit().remove(KEY).apply();
    }

    boolean has() { return saved != null; }
    boolean busy() { return count != 0 || capturing(); }
    boolean capturing() { return current != null; }
    boolean testing() { return testing; }
    boolean ready() { return candidate != null; }
    boolean needsRoomCheck() { return ready() && candidate.needsRoomCheck(); }
    boolean previewChecksPassed() {
        return needsRoomCheck() && !capturing() && !failed && !alarmFailed && verified && alarmVerified;
    }
    boolean canSave() {
        return ready() && !needsRoomCheck() && !capturing() && !failed && !alarmFailed;
    }
    boolean checkingAlarm() { return checkingAlarm; }
    boolean confirmable() { return ready() && !capturing() && tones.pending(); }
    boolean confirmClockOnScreen(long now) {
        if (!confirmable()) return false;
        finishIfDue(now);
        if (!confirmable()) return false;
        tones.reset();
        visuallyConfirmed = alarmVerified = true;
        alarmFailed = false;
        message = "你已核对另一台设备的闹钟。这次没有匹配门铃旋律。";
        return true;
    }
    boolean canUndo() { return previous != null && !busy(); }
    String review() {
        if (!ready()) return "";
        String room = failed ? "需重试" : verified ? "已认出" : "未核对";
        String alarm = confirmable() ? "请核对另一台设备" : alarmFailed ? "需重试"
                : visuallyConfirmed ? "本人已核对" : alarmVerified ? "未混淆" : "未核对";
        return "常用位置试认 · " + room + "\n单独试放闹钟 · " + alarm
                + (needsRoomCheck() ? "\n这组伴音较弱，容易与其他声音混淆。仅供试认，不保存，也不会改变提醒。"
                + (previewChecksPassed() ? "\n两项已核对。建议把手机靠近门铃重新采集，或试试普通门铃学习。" : "")
                : "\n建议保存前做两项核对。");
    }
    int count() { return count; }
    String message() { return message; }

    String shape() {
        BellMelody m = ready() ? candidate : saved;
        if (m == null) return "";
        if (m.needsRoomCheck()) return m.fading() ? "两个音一起响，一个音先消退" : "先响一个音，再叠上另一个音";
        if (m.shortNotes()) return "几个短音按相同顺序响起";
        if (m.pulsing()) return "两个音反复交织";
        if (m.layered()) return "前一个音还在响，另一个音加入";
        StringBuilder s = new StringBuilder("共 ").append(m.size()).append(" 个音");
        for (int i=1; i<m.size(); i++) s.append(m.pitch(i) > m.pitch(i-1) ? " · 升高" : " · 降低");
        return s.toString();
    }

    boolean begin(long now, boolean verify) {
        return begin(now,verify,false);
    }

    boolean beginAlarm(long now) {
        return begin(now,true,true);
    }

    private boolean begin(long now, boolean verify, boolean alarm) {
        if (now < 0 || capturing() || (verify ? !ready() && (count > 0 || !has()) : count >= 3)) return false;
        if (!verify) previous = null;
        tones.reset();
        if (alarm) visuallyConfirmed = false;
        checkingAlarm = alarm;
        testing = verify;
        current = new BellMelody.Track();
        start = now;
        last = -1;
        windows = 0;
        collision = heardAlarm = hit = interrupted = false;
        message = alarm ? "请只让另一台设备的闹钟响起。门铃保持安静。" :
                verify ? "请在平常放手机的位置再按一次门铃。这次只核对，不加入学习。" : "现在请按一次门铃。";
        return true;
    }

    private long duration() { return checkingAlarm ? 8000 : 4000; }
    long secondsLeft(long now) { return Math.max(0,(start+duration()-now+999)/1000); }

    boolean observe(long at, int[] pitch, float[] scores, RingAdvisor.Advice advice, boolean blocked,
                    boolean alarm) {
        boolean eligible = !blocked && BellMelody.eligible(scores,advice);
        if (capturing() && at >= start+975 && at <= start+duration() && at > last) {
            if (pitch == null || pitch.length != 19 || (last >= 0 && (at-last < 125 || at-last > 375))
                    || (last < 0 && at-start > 1350)) interrupted = true;
            windows++;
            last = at;
            BellMelody target = testing ? (ready() ? candidate : saved) : null;
            heardAlarm |= alarm;
            if (checkingAlarm) tones.observe(at-start,pitch,blocked);
            boolean matches = current.add(at,pitch,target);
            // Check the sound itself even when a strong clock score blocks a real-world alert.
            collision |= matches;
            hit |= matches && eligible;
        }
        finishIfDue(at);
        if (!has() || at < allowAfter) return false;
        return live.add(at,pitch,saved) && eligible;
    }

    void finishIfDue(long now) {
        if (tones.expire(now)) {
            message = "核对已过期，请单独再放一次闹钟。";
        }
        if (!capturing() || now < start+duration()) return;
        boolean complete = !interrupted && windows >= (checkingAlarm ? 27 : 11)
                && last >= start+duration()-375;
        if (checkingAlarm) {
            boolean pass = complete && heardAlarm && !collision;
            if (ready()) {
                alarmFailed = !pass;
                alarmVerified = pass;
                if (complete && !heardAlarm && !collision) tones.offer(start+duration(),now);
            }
            message = !complete ? "声音中断，请重新试放闹钟。"
                    : collision ? "这次声音也匹配了门铃旋律。" + (ready() ?
                            "先保留原设置，请分开试放或重录。" : "建议暂停个人门铃并重新学习。")
                    : tones.pending() ? "检测到音调，没能认出闹钟。请核对另一台设备刚才的闹钟画面。不确定就重新试放。"
                    : !heardAlarm ? "未确认闹钟响起，这次无法判断。请重试。"
                    : "确认听到了闹钟，这次没有匹配门铃旋律。";
        } else if (testing) {
            verified = ready() && complete && hit && !heardAlarm;
            failed = ready() && !verified;
            message = !complete ? "声音中断，请重新核对。" : hit ? "这次匹配到了门铃旋律。"
                    : "这次没有匹配。请单独再按一次门铃，或重录示例。";
            if (complete && heardAlarm) message = "同时出现闹钟特征，请只按门铃再试。";
        } else if (!complete) {
            message = "声音中断，没有采用。请检查监听后重试。";
        } else if (heardAlarm) {
            message = "检测到闹钟特征，未采用。请让其他设备保持安静再试。";
        } else if (!current.audible()) {
            message = "没听清稳定的铃音，请靠近门铃再试。";
        } else {
            samples[count++] = current;
            if (count == 3) candidate = BellMelody.learn(samples[0],samples[1],samples[2]);
            message = count < 3 ? "已收好一次。等铃声完全停止后，再开始下一次。"
                    : needsRoomCheck() ? "伴音较弱，可以换个位置试认，再单独试放闹钟。也可以直接重录。"
                    : ready() ? "三次旋律一致。建议换到平常放手机的位置再试一次。"
                    : "没找到三次都重复的旋律。可重录一次，单音或机械铃建议用普通门铃学习。";
        }
        checkingAlarm = testing = false;
        current = null;
    }

    void redo(int index) {
        if (capturing() || index < 0 || index >= count) return;
        for (int i=index+1; i<count; i++) samples[i-1] = samples[i];
        samples[--count] = null;
        candidate = null;
        tones.reset();
        visuallyConfirmed = false;
        alarmVerified = alarmFailed = verified = failed = false;
        message = "已移除第 " + (index+1) + " 次，请补录一次。";
    }

    void cancel() {
        Arrays.fill(samples,null);
        count = 0;
        current = null;
        candidate = null;
        previous = null;
        tones.reset();
        visuallyConfirmed = false;
        checkingAlarm = alarmFailed = verified = alarmVerified = false;
        testing = failed = hit = false;
        message = "";
    }

    void restart(long now) {
        live.reset();
        allowAfter = now+975;
    }

    void save(long now) {
        if (!canSave()) return;
        BellMelody original = saved;
        saved = candidate;
        prefs.edit().putString(KEY,saved.encode()).apply();
        restart(now);
        cancel();
        previous = original;
        message = "门铃旋律已保存在这台手机上。";
    }

    boolean undo(long now) {
        if (!canUndo()) return false;
        saved = previous;
        previous = null;
        prefs.edit().putString(KEY,saved.encode()).apply();
        restart(now);
        message = "已恢复替换前的门铃旋律。";
        return true;
    }

    void forget() {
        cancel();
        saved = null;
        live.reset();
        prefs.edit().remove(KEY).apply();
        message = "已删除门铃旋律。";
    }
}
