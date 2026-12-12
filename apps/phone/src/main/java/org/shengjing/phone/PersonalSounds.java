package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.nio.ByteBuffer;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;

/** Enrollment and inference run on the main thread. No audio leaves the capture worker. */
final class PersonalSounds {
    private static final long SAMPLE_MS = 4000;
    private static final long ALARM_CHECK_MS = 40_000;
    private static final String PAUSED = "pause_doorbell";
    private static final String IGNORED = "ignored_bell";
    private boolean bellPaused, teachingIgnore;
    private float[] firstIgnore, pendingIgnore;
    private final SharedPreferences storage;
    private final HomeSounds profiles = new HomeSounds();
    private HomeSounds.Examples examples = new HomeSounds.Examples();
    private Kind selected;
    private long start = -1;
    private float[] best;
    private float peak;
    private String message = "";
    private Check check;

    /** Only count the normal matcher's decisions. Keep no vectors from verification. */
    private static final class Check {
        private int windows;
        private long last = -1;
        private Kind matched;
        private boolean interrupted, mixed, bellMatch, alarmEvidence, ignored;
        private final boolean alarmCheck;

        Check(boolean alarmCheck) { this.alarmCheck = alarmCheck; }

        void accept(long elapsed, Kind kind, float alarm, boolean corrected) {
            if (elapsed <= last) return;
            // Windows end every 250 ms. Ignore the pre-start portion and tolerate two lost hops.
            if (elapsed - (last < 0 ? 975 : last) > 750) interrupted = true;
            last = elapsed;
            windows++;
            ignored |= corrected;
            bellMatch |= kind == Kind.DOORBELL;
            alarmEvidence |= alarm >= .40f || kind == Kind.ALARM;
            if (kind != null) {
                if (matched != null && matched != kind) mixed = true;
                matched = kind;
            }
        }

        String result(Kind target, long elapsed, boolean paused) {
            if (windows == 0) return "没有收到有效的声音数据，请检查监听后再试。";
            if (alarmCheck) {
                if (bellMatch) return "这次声音匹配到了个人门铃。如果只响了闹钟，"
                        + (paused ? "可保持暂停或重新学习。" : "建议暂停个人门铃或重新学习。");
                if (windows < elapsed/400 || interrupted || elapsed - last > 750)
                    return "声音数据不足或有中断，请再试一次。";
                if (!alarmEvidence) return "没有辨认出闹钟，无法判断。请把另一台设备靠近手机再试。";
                if (ignored) return "这次听到了闹钟，干扰声示例拦住了个人门铃匹配。通用识别仍可能提醒。";
                return "这次听到了闹钟，没有匹配到个人门铃。其他铃声和环境下仍可能误认。";
            }
            if (windows < 6 || interrupted || SAMPLE_MS - last > 750)
                return "声音数据不足或有中断，请再试一次。";
            if (mixed) return "这次匹配到多种声音，请只让" + target.title + "响一次。";
            if (ignored && matched == null) return "这次更像已保存的干扰声。如果按了真门铃，请删除干扰声后重试。";
            if (matched == null) return "这次未匹配到已保存的声音，可靠近声源再试。";
            if (matched != target) return "这次匹配到的是" + matched.title + "，请再试一次" + target.title + "。";
            return "这次与已保存的" + target.title + "匹配。";
        }
    }

    PersonalSounds(Context context) {
        storage = context.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        try { bellPaused = storage.getBoolean(PAUSED, false); }
        catch (ClassCastException invalid) { storage.edit().remove(PAUSED).apply(); }
        for (Kind kind : Kind.values()) {
            try {
                profiles.remember(kind, decode(storage.getString(kind.name(), "")));
            } catch (IllegalArgumentException | ClassCastException invalid) {
                // A damaged entry must not prevent other categories or monitoring from working.
                removeProfile(kind);
            }
        }
        if (bellPaused && !has(Kind.DOORBELL)) removeProfile(Kind.DOORBELL);
        if (storage.contains(IGNORED)) {
            try {
                if (profiles.rememberIgnoredBell(decode(storage.getString(IGNORED, "")))) return;
            } catch (IllegalArgumentException | ClassCastException invalid) {
                // A damaged correction must never remove a genuine bell.
            }
            storage.edit().remove(IGNORED).apply();
        }
    }

    private static float[] decode(String value) {
        if (value == null || value.length() > 5500) return null;
        byte[] data = Base64.decode(value, Base64.NO_WRAP);
        if (data.length != HomeSounds.SIZE * Float.BYTES) return null;
        float[] vector = new float[HomeSounds.SIZE];
        ByteBuffer.wrap(data).asFloatBuffer().get(vector);
        return vector;
    }

    private static String encode(float[] vector) {
        ByteBuffer data = ByteBuffer.allocate(HomeSounds.SIZE * Float.BYTES);
        data.asFloatBuffer().put(vector);
        return Base64.encodeToString(data.array(), Base64.NO_WRAP);
    }

    boolean hasIgnoredBell() { return profiles.hasIgnoredBell(); }
    boolean teachingIgnore() { return teachingIgnore; }
    boolean ignoreReady() { return pendingIgnore != null; }
    int ignoreStep() { return firstIgnore == null ? 1 : 2; }

    boolean beginIgnore(long now) {
        if (now < 0 || !has(Kind.DOORBELL) || capturing() || ignoreReady()
                || (selected != null && !teachingIgnore)) return false;
        teachingIgnore = true;
        selected = Kind.DOORBELL;
        start = now;
        best = null;
        peak = 0;
        message = "只让误认的声音响起，保持门铃安静。";
        return true;
    }

    boolean mayFinishIgnore(long now) {
        return teachingIgnore && capturing() && now - start >= SAMPLE_MS;
    }

    void finishIgnore(long now) {
        if (!mayFinishIgnore(now)) return;
        start = -1;
        if (best == null) {
            message = "这次没有匹配到个人门铃。请确认是否由通用识别发出提醒。";
        } else if (!profiles.distinctBellExample(best)) {
            message = "和真门铃太像，无法可靠区分。这次不采用，请再试一次。";
        } else if (firstIgnore == null) {
            firstIgnore = best;
            message = "已收集一次。等声音完全停止，再让同一个声音响一次。";
        } else {
            pendingIgnore = profiles.ignoredBellCentroid(firstIgnore, best);
            message = ignoreReady() ? "已收集两次。确认这两次都没有按门铃后再保存。"
                    : "两次声音差异较大，或与门铃太像。请重试第二次。";
        }
        best = null;
    }

    void saveIgnore() {
        if (!ignoreReady() || !profiles.rememberIgnoredBell(pendingIgnore)) return;
        storage.edit().putString(IGNORED, encode(pendingIgnore)).apply();
        cancel();
        message = "已保存干扰声。请再按一次真门铃核对。通用识别仍可能发出提醒。";
    }

    void forgetIgnore() {
        if (selected != null) return;
        profiles.clearIgnoredBell();
        storage.edit().remove(IGNORED).apply();
        message = "已删除干扰声，个人门铃仍保留。";
    }

    boolean has(Kind kind) { return profiles.has(kind); }
    boolean active() { return has(Kind.ALARM) || has(Kind.KNOCK) || (has(Kind.DOORBELL) && !bellPaused); }
    boolean bellPaused() { return has(Kind.DOORBELL) && bellPaused; }
    void setBellPaused(boolean pause) {
        if (selected != null || !has(Kind.DOORBELL)) return;
        bellPaused = pause;
        storage.edit().putBoolean(PAUSED, pause).apply();
        message = pause ? "已暂停个人门铃，示例已保留。通用识别和其他声音设置不变。" : "已恢复个人门铃。";
    }
    boolean testingAlarm() { return check != null && check.alarmCheck; }
    private long duration() { return testingAlarm() || teachingIgnore ? ALARM_CHECK_MS : SAMPLE_MS; }
    boolean capturing() { return start >= 0; }
    boolean checking() { return check != null; }
    boolean ready() { return examples.count() == HomeSounds.EXAMPLES; }
    int count() { return examples.count(); }
    String message() { return message; }
    Kind selected() { return selected; }

    boolean beginCheck(Kind kind, long now) {
        if (kind == null || now < 0 || selected != null || !has(kind)) return false;
        selected = kind;
        start = now;
        check = new Check(false);
        message = "请让" + kind.title + "再响一次。";
        return true;
    }

    boolean beginAlarmCheck(long now) {
        if (now < 0 || selected != null || !has(Kind.DOORBELL)) return false;
        selected = Kind.DOORBELL;
        start = now;
        check = new Check(true);
        message = "只让另一台设备的闹钟响起。";
        return true;
    }

    boolean begin(Kind kind, long now) {
        if (teachingIgnore || capturing() || ready() || kind == null || (selected != null && selected != kind)) return false;
        selected = kind;
        start = now;
        message = "现在请让" + kind.title + "响起一次";
        peak = .025f;
        best = null;
        return true;
    }

    void cancel() {
        teachingIgnore = false;
        firstIgnore = pendingIgnore = null;
        check = null;
        selected = null;
        start = -1;
        best = null;
        examples = new HomeSounds.Examples();
        message = "";
    }

    long secondsLeft(long now) {
        return capturing() ? Math.max(0, (start + duration() - now + 999) / 1000) : 0;
    }

    boolean mayFinishAlarmCheck(long now) {
        return testingAlarm() && now - start >= 8000;
    }

    void finishAlarmCheck(long now) {
        if (mayFinishAlarmCheck(now)) finishCheck(now);
    }

    private void finishCheck(long now) {
        message = check.result(selected, Math.min(duration(), now - start), bellPaused());
        start = -1;
        check = null;
        selected = null;
    }

    void finishIfDue(long now) {
        if (!capturing() || now < start + duration()) return;
        if (teachingIgnore) {
            finishIgnore(now);
            return;
        }
        if (checking()) {
            finishCheck(now);
            return;
        }
        start = -1;
        if (best == null) message = "声音不够清楚。请把手机靠近声源后再试。";
        else if (!examples.add(best)) message = "这次与之前的声音差异较大，请再试一次。";
        else message = ready() ? "三次示例已收齐，请确认保存。" : "已学到一次。等声音停下后再继续。";
        best = null;
    }

    Kind observe(long at, float[] raw, float[] embedding) {
        if (embedding == null || raw == null || raw.length < 6) {
            finishIfDue(at);
            return null;
        }
        Kind matched = profiles.match(embedding, raw, bellPaused);
        if (capturing() && at >= start + 975 && at <= start + duration()) {
            if (teachingIgnore) {
                double score = profiles.bellCandidate(embedding, raw);
                if (score > peak) {
                    peak = (float) score;
                    best = embedding.clone();
                    message = profiles.distinctBellExample(best)
                            ? "听到了相似的声音。等声音停下后结束采集。"
                            : "声音太像真门铃，请保持门铃安静后重试。";
                }
            } else if (checking()) {
                if (HomeSounds.normalized(embedding) != null && validScores(raw)) {
                    // Inspect the saved bell even while paused, without changing live decisions.
                    Kind compared = bellPaused && selected == Kind.DOORBELL
                            ? profiles.match(embedding, raw) : matched;
                    boolean corrected = selected == Kind.DOORBELL && compared == null
                            && profiles.hasIgnoredBell() && profiles.bellCandidate(embedding,raw) > 0;
                    check.accept(at - start, compared, raw[2], corrected);
                }
            } else {
                float evidence = HomeSounds.support(selected, raw);
                if (evidence > peak) {
                    peak = evidence;
                    best = embedding.clone();
                }
            }
        }
        finishIfDue(at);
        return matched;
    }

    private static boolean validScores(float[] raw) {
        for (float score : raw) if (!(score >= 0 && score <= 1)) return false;
        return true;
    }

    void save() {
        if (!ready()) return;
        float[] vector = examples.centroid();
        if (!profiles.remember(selected, vector)) return;
        SharedPreferences.Editor edit = storage.edit().putString(selected.name(), encode(vector));
        if (selected == Kind.DOORBELL) edit.remove(IGNORED);
        edit.apply();
        Kind saved = selected;
        cancel();
        message = "已保存本机的" + saved.title + "特征。"
                + (bellPaused() && saved == Kind.DOORBELL ? "个人门铃仍暂停，可手动恢复。" : "");
    }

    private void removeProfile(Kind kind) {
        profiles.forget(kind);
        SharedPreferences.Editor edit = storage.edit().remove(kind.name());
        if (kind == Kind.DOORBELL) {
            bellPaused = false;
            edit.remove(PAUSED).remove(IGNORED);
        }
        edit.apply();
    }

    void forget(Kind kind) {
        cancel();
        removeProfile(kind);
        message = "已删除" + kind.title + "特征。";
    }
}
