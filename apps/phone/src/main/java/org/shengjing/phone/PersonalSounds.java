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
        private boolean interrupted, mixed;

        void accept(long elapsed, Kind kind) {
            if (elapsed <= last) return;
            // Windows end every 250 ms. Ignore the pre-start portion and tolerate two lost hops.
            if (elapsed - (last < 0 ? 975 : last) > 750) interrupted = true;
            last = elapsed;
            windows++;
            if (kind != null) {
                if (matched != null && matched != kind) mixed = true;
                matched = kind;
            }
        }

        String result(Kind target) {
            if (windows == 0) return "没有收到有效的声音数据，请检查监听后再试。";
            if (windows < 6 || interrupted || SAMPLE_MS - last > 750)
                return "声音数据不足或有中断，请再试一次。";
            if (mixed) return "这次匹配到多种声音，请只让" + target.title + "响一次。";
            if (matched == null) return "这次未匹配到已保存的声音，可靠近声源再试。";
            if (matched != target) return "这次匹配到的是" + matched.title + "，请再试一次" + target.title + "。";
            return "这次与已保存的" + target.title + "匹配。";
        }
    }

    PersonalSounds(Context context) {
        storage = context.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        for (Kind kind : Kind.values()) {
            try {
                String value = storage.getString(kind.name(), "");
                if (value == null || value.length() > 5500) continue;
                byte[] data = Base64.decode(value, Base64.NO_WRAP);
                if (data.length != HomeSounds.SIZE * Float.BYTES) continue;
                float[] vector = new float[HomeSounds.SIZE];
                ByteBuffer.wrap(data).asFloatBuffer().get(vector);
                profiles.remember(kind, vector);
            } catch (IllegalArgumentException | ClassCastException invalid) {
                // A damaged entry must not prevent other categories or monitoring from working.
                storage.edit().remove(kind.name()).apply();
            }
        }
    }

    boolean has(Kind kind) { return profiles.has(kind); }
    boolean active() { return !profiles.empty(); }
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
        check = new Check();
        message = "请让" + kind.title + "再响一次。";
        return true;
    }

    boolean begin(Kind kind, long now) {
        if (capturing() || ready() || kind == null || (selected != null && selected != kind)) return false;
        selected = kind;
        start = now;
        message = "现在请让" + kind.title + "响起一次";
        peak = .025f;
        best = null;
        return true;
    }

    void cancel() {
        check = null;
        selected = null;
        start = -1;
        best = null;
        examples = new HomeSounds.Examples();
        message = "";
    }

    long secondsLeft(long now) {
        return capturing() ? Math.max(0, (start + SAMPLE_MS - now + 999) / 1000) : 0;
    }

    void finishIfDue(long now) {
        if (!capturing() || now < start + SAMPLE_MS) return;
        start = -1;
        if (checking()) {
            message = check.result(selected);
            check = null;
            selected = null;
            return;
        }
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
        Kind matched = profiles.match(embedding, raw);
        if (capturing() && at >= start + 975 && at <= start + SAMPLE_MS) {
            if (checking()) {
                if (HomeSounds.normalized(embedding) != null && validScores(raw))
                    check.accept(at - start, matched);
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
        for (float score : raw) if (!Float.isFinite(score)) return false;
        return true;
    }

    void save() {
        if (!ready()) return;
        float[] vector = examples.centroid();
        if (!profiles.remember(selected, vector)) return;
        ByteBuffer data = ByteBuffer.allocate(HomeSounds.SIZE * Float.BYTES);
        data.asFloatBuffer().put(vector);
        storage.edit().putString(selected.name(), Base64.encodeToString(data.array(), Base64.NO_WRAP)).apply();
        String title = selected.title;
        cancel();
        message = "已保存本机的" + title + "特征。";
    }

    void forget(Kind kind) {
        cancel();
        profiles.forget(kind);
        storage.edit().remove(kind.name()).apply();
        message = "已删除" + kind.title + "特征。";
    }
}
