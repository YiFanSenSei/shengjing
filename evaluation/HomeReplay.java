import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.*;

/** Runs the 0.15 independent-kind policy and 2.0 whole-frame engine on identical PCM. */
public final class HomeReplay {
    private static Policy enhancedPolicy() {
        Policy policy = new Policy();
        policy.setEnhanced(true);
        policy.setTemporal(true);
        return policy;
    }

    private static String event(Policy.Alert alert, boolean update) {
        String label = alert.uncertainRing ? "uncertain_ring" : alert.kind.name().toLowerCase(Locale.ROOT);
        return "[\"" + label + "\"," + update + "]";
    }

    public static void main(String[] args) throws Exception {
        var stream = new DataInputStream(new BufferedInputStream(System.in, 65536));
        var impacts = new KnockImpacts();
        float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
        while (true) {
            int count;
            try { count = stream.readInt(); }
            catch (java.io.EOFException end) { return; }
            float[] audio = new float[count];
            for (int i = 0; i < count; i++) audio[i] = stream.readFloat();
            Policy old = enhancedPolicy();
            EventEngine events = new EventEngine(enhancedPolicy(), new EventHistory());
            var before = new StringJoiner(",", "[", "]");
            var after = new StringJoiner(",", "[", "]");
            for (int end = 16000; end <= count; end += 4000) {
                for (int i = 0; i < raw.length; i++) raw[i] = stream.readFloat();
                for (int i = 0; i < embedding.length; i++) embedding[i] = stream.readFloat();
                System.arraycopy(audio, end - window.length, window, 0, window.length);
                boolean pair = impacts.matches(window, raw[0], raw[3], raw[4]);
                int time = end / 16;
                for (Policy.Kind kind : Policy.Kind.values()) {
                    var action = old.observeWindow(kind, raw[kind.ordinal()], time, pair, Math.max(raw[1], raw[5]));
                    if (action.alert != null) before.add(event(action.alert, false));
                }
                float[] scores = Arrays.copyOf(raw, 3);
                AcousticModel.enhance(scores, embedding);
                var frame = events.observe(time, scores, pair, Math.max(scores[1], raw[5]));
                for (EventEngine.Action action : frame.actions) {
                    if (events.record(action, time, EventHistory.Delivery.REQUESTED) == null) throw new AssertionError();
                    after.add(event(action.alert, action.type == EventEngine.Type.UPDATE));
                }
            }
            System.out.println("[" + before + "," + after + "]");
        }
    }
}
