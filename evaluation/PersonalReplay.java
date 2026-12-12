import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;

import org.shengjing.core.AcousticModel;
import org.shengjing.core.EventEngine;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.Policy;

/** Enroll exactly three preselected knocks, then compare two independent production event engines. */
public final class PersonalReplay {
    private static final int FIRST_END = 16000;
    private static final int HOP = 4000;
    private final float[] raw = new float[6];
    private final float[] features = new float[HomeSounds.SIZE];
    private final float[] window = new float[15600];
    private final KnockImpacts impacts = new KnockImpacts();
    private final HomeSounds profile = new HomeSounds();

    private static DataInputStream open(Path file) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 65536));
    }

    private void readWindow(DataInputStream in) throws IOException {
        for (int i = 0; i < raw.length; i++) raw[i] = in.readFloat();
        for (int i = 0; i < features.length; i++) features[i] = in.readFloat();
    }

    private void enroll(Path file, int[] indices) throws IOException {
        HomeSounds.Examples examples = new HomeSounds.Examples();
        try (DataInputStream in = open(file)) {
            int next = 0;
            for (int index = 0; next < indices.length; index++) {
                int count = in.readInt();
                in.skipNBytes((long) count * Float.BYTES);
                if (index != indices[next]) {
                    int windows = count < FIRST_END ? 0 : 1 + (count - FIRST_END) / HOP;
                    in.skipNBytes((long) windows * (raw.length + features.length) * Float.BYTES);
                    continue;
                }
                // As in PersonalSounds.observe, take the first maximum in the four-second capture.
                float peak = 0;
                float[] best = null;
                int at = -1;
                for (int end = FIRST_END; end <= count; end += HOP) {
                    readWindow(in);
                    int time = end / 16;
                    if (time > 4000) continue;
                    float support = HomeSounds.support(Policy.Kind.KNOCK, raw);
                    if (support > peak) {
                        peak = support;
                        best = features.clone();
                        at = time;
                    }
                }
                String result;
                if (!(peak > .025f)) result = "weak";
                else if (!examples.add(best)) result = "inconsistent";
                else result = "accepted";
                System.out.println("[" + index + "," + at + "," + peak + ",\"" + result + "\"]");
                next++;
            }
        }
        boolean saved = profile.remember(Policy.Kind.KNOCK, examples.centroid());
        System.out.println(saved);
    }

    private static final class Run {
        private final EventEngine events;
        final StringJoiner labels = new StringJoiner(",", "[", "]");

        Run() {
            Policy policy = new Policy();
            policy.setTemporal(true);
            policy.setEnhanced(true);
            events = new EventEngine(policy, new EventHistory());
        }

        void observe(int time, float[] scores, boolean pair, float chime) {
            var frame = events.observe(time, scores, pair, Math.max(scores[1], chime));
            for (EventEngine.Action action : frame.actions) {
                if (events.record(action, time, EventHistory.Delivery.REQUESTED) == null) {
                    throw new IllegalStateException("Unrecorded action");
                }
                if (action.type == EventEngine.Type.UPDATE) continue;
                labels.add("\"" + (action.alert.uncertainRing ? "uncertain_ring" :
                        action.alert.kind.name().toLowerCase(Locale.ROOT)) + "\"");
            }
        }
    }

    private void compare(DataInputStream in) throws IOException {
        float[] audio = new float[in.readInt()];
        for (int i = 0; i < audio.length; i++) audio[i] = in.readFloat();
        Run baseline = new Run();
        Run learned = new Run();
        int matches = 0;
        for (int end = FIRST_END; end <= audio.length; end += HOP) {
            readWindow(in);
            System.arraycopy(audio, end - window.length, window, 0, window.length);
            boolean pair = impacts.matches(window, raw[0], raw[3], raw[4]);
            float[] scores = Arrays.copyOf(raw, 3);
            AcousticModel.enhance(scores, features);
            baseline.observe(end / 16, scores, pair, raw[5]);
            Policy.Kind match = profile.match(features, raw);
            if (match != null) {
                matches++;
                int slot = match.ordinal();
                scores[slot] = Math.max(scores[slot], Policy.THRESHOLD);
            }
            learned.observe(end / 16, scores, pair, raw[5]);
        }
        System.out.println("[" + audio.length + "," + matches + "," + baseline.labels + "," + learned.labels + "]");
    }

    public static void main(String[] args) throws IOException {
        Path path = Path.of(args[0]);
        int tracks = Integer.parseInt(args[1]);
        int[] indices = Arrays.stream(args).skip(2).mapToInt(Integer::parseInt).toArray();
        if (indices.length != HomeSounds.EXAMPLES || indices[0] < 0 || indices[2] >= tracks ||
                indices[0] >= indices[1] || indices[1] >= indices[2]) {
            throw new IllegalArgumentException("Expected three increasing enrollment track indices");
        }
        PersonalReplay replay = new PersonalReplay();
        replay.enroll(path, indices);
        try (DataInputStream in = open(path)) {
            for (int i = 0; i < tracks; i++) replay.compare(in);
            if (in.read() != -1) throw new IOException("Unexpected trailing tracks");
        }
    }
}
