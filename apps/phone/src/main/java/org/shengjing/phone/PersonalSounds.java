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
    boolean ready() { return examples.count() == HomeSounds.EXAMPLES; }
    int count() { return examples.count(); }
    String message() { return message; }
    Kind selected() { return selected; }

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
        if (best == null) message = "声音不够清楚。请把手机靠近声源后再试。";
        else if (!examples.add(best)) message = "这次与之前的声音差异较大，请再试一次。";
        else message = ready() ? "三次示例已收齐，请确认保存。" : "已学到一次。等声音停下后再继续。";
        best = null;
    }

    Kind observe(long at, float[] raw, float[] embedding) {
        if (embedding == null) return null;
        if (capturing() && at >= start + 975 && at <= start + SAMPLE_MS) {
            float evidence = HomeSounds.support(selected, raw);
            if (evidence > peak) {
                peak = evidence;
                best = embedding.clone();
            }
        }
        finishIfDue(at);
        return profiles.match(embedding, raw);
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
