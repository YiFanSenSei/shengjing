import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.StringJoiner;

import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.SoundLesson;

/** One paired knock enrollment per trial. Compare profile matches, never notifications. */
public final class KnockLessonReplay {
    private final HomeSounds legacy = new HomeSounds();
    private final HomeSounds current = new HomeSounds();
    private final HomeSounds.Examples examples = new HomeSounds.Examples();
    private final SoundLesson lesson = new SoundLesson(Kind.KNOCK);
    private final float[] raw = new float[6];
    private final float[] features = new float[HomeSounds.SIZE];
    private final StringJoiner oldStatus = new StringJoiner(",", "[", "]");
    private final StringJoiner newStatus = new StringJoiner(",", "[", "]");
    private final StringJoiner oldMatch = new StringJoiner(",", "[", "]");
    private final StringJoiner newMatch = new StringJoiner(",", "[", "]");

    private void frame(DataInputStream input) throws IOException {
        for (int i = 0; i < raw.length; i++) raw[i] = input.readFloat();
        for (int i = 0; i < features.length; i++) features[i] = input.readFloat();
    }

    private void capture(DataInputStream input) throws IOException {
        lesson.startCapture();
        float peak = 0;
        float[] best = null;
        int frames = input.readInt();
        if (frames < 1 || frames > 13) throw new IOException("Invalid teaching duration");
        for (int i = 0; i < frames; i++) {
            frame(input);
            float support = HomeSounds.support(Kind.KNOCK, raw);
            if (support > peak) {
                peak = support;
                best = features.clone();
            }
            lesson.observe(features, raw);
        }
        String result = peak <= .025f ? "WEAK" : examples.add(best) ? "ACCEPTED" : "DIFFERENT";
        oldStatus.add("\"" + result + "\"");
        newStatus.add("\"" + lesson.finishCapture() + "\"");
    }

    private void probe(DataInputStream input, boolean savedOld, boolean savedNew) throws IOException {
        int frames = input.readInt();
        if (frames < 1) throw new IOException("Missing probe");
        boolean before = false;
        boolean after = false;
        for (int i = 0; i < frames; i++) {
            frame(input);
            before |= legacy.match(features, raw) == Kind.KNOCK;
            after |= current.match(features, raw) == Kind.KNOCK;
        }
        if (savedOld) oldMatch.add(Boolean.toString(before));
        if (savedNew) newMatch.add(Boolean.toString(after));
    }

    private String summary(boolean installed, StringJoiner status, StringJoiner matches) {
        return "{\"installed\":" + installed + ",\"captures\":" + status + ",\"matches\":" + matches + "}";
    }

    private void trial(DataInputStream input, boolean strict) throws IOException {
        int probes = input.readInt();
        current.setStrictKnock(strict);
        for (int i = 0; i < HomeSounds.EXAMPLES; i++) capture(input);
        boolean savedOld = legacy.remember(Kind.KNOCK, examples.centroid());
        boolean savedNew = lesson.install(current);
        for (int i = 0; i < probes; i++) probe(input, savedOld, savedNew);
        System.out.println("{\"legacy\":" + summary(savedOld, oldStatus, oldMatch)
                + ",\"lesson\":" + summary(savedNew, newStatus, newMatch) + "}");
    }

    public static void main(String[] args) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(System.in, 65536))) {
            int trials = Integer.parseInt(args[0]);
            boolean strict = Boolean.parseBoolean(args[1]);
            for (int i = 0; i < trials; i++) new KnockLessonReplay().trial(in, strict);
            if (in.read() != -1) throw new IOException("Unexpected extra trial data");
        }
    }
}
