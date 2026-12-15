import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.*;

/** Replay two versions against the identical PCM, scores and time axis. */
public final class RingReplay {
    static final class Run {
        final EventEngine engine;
        final StringJoiner actions = new StringJoiner(",", "[", "]");

        Run() {
            Policy policy = new Policy();
            policy.setEnhanced(true);
            policy.setTemporal(true);
            engine = new EventEngine(policy, new EventHistory());
        }
        void step(int now, float[] scores, boolean pair, float chime, RingAdvisor.Advice advice) {
            advice.apply(scores);
            var frame = engine.observe(now, scores, pair, Math.max(scores[1], chime),
                    advice == RingAdvisor.Advice.CONFLICT);
            for (var action : frame.actions) {
                var event = engine.record(action, now, EventHistory.Delivery.REQUESTED);
                if (event == null) throw new IllegalStateException("Missing action");
                String kind = event.uncertainRing ? "uncertain_ring" : event.kind.name().toLowerCase(Locale.ROOT);
                actions.add("[\"" + kind + "\"," + (action.type == EventEngine.Type.UPDATE) + "," + now + "]");
            }
        }
    }

    private static void read(DataInputStream input, float[] values) throws java.io.IOException {
        for (int i=0; i<values.length; i++) values[i] = input.readFloat();
    }

    public static void main(String[] args) throws Exception {
        var in = new DataInputStream(new BufferedInputStream(System.in, 65536));
        float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
        float[] cues = new float[RingAdvisor.labels().length];
        KnockImpacts impacts = new KnockImpacts();
        boolean knock = args.length == 1 && args[0].equals("--knock");
        boolean contrast = args.length == 1 && args[0].equals("--contrast");
        boolean recovery = args.length == 1 && args[0].equals("--recovery");
        boolean temporal = args.length == 1 && args[0].equals("--temporal");
        boolean room = args.length == 1 && args[0].equals("--room");
        boolean spectral = args.length == 1 && args[0].equals("--spectral");
        boolean specialist = args.length == 1 && args[0].equals("--specialist");
        boolean wideband = args.length == 1 && args[0].equals("--wideband");
        boolean resonance = args.length == 1 && args[0].equals("--resonance");
        RingAdvisor baseline = room ? RingAdvisor.spectral(RingAdvisor.labels()) :
                spectral ? RingAdvisor.specialist(RingAdvisor.labels()) :
                specialist ? RingAdvisor.wideband(RingAdvisor.labels()) : new RingAdvisor(RingAdvisor.labels());
        RingAdvisor advisor = (room || knock || contrast || recovery || temporal) ? RingAdvisor.room(RingAdvisor.labels()) :
                spectral ? RingAdvisor.spectral(RingAdvisor.labels()) :
                specialist ? RingAdvisor.specialist(RingAdvisor.labels()) :
                wideband ? RingAdvisor.wideband(RingAdvisor.labels()) : new RingAdvisor(RingAdvisor.labels(),resonance);
        while (true) {
            int count = in.readInt();
            if (count == -1) return;
            float[] pcm = new float[count];
            read(in, pcm);
            Run before = new Run(), after = new Run();
            baseline.reset();
            advisor.reset();
            for (int end=16000; end<=count; end+=4000) {
                System.arraycopy(pcm, end-window.length, window, 0, window.length);
                read(in, raw);
                read(in, embedding);
                read(in, cues);
                if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5])
                    throw new IllegalArgumentException("Mismatched score order");
                boolean pair = impacts.matches(window, raw[0], raw[3], raw[4]);
                float[] scores = Arrays.copyOf(raw, 3);
                AcousticModel.enhance(scores, embedding);
                int now = end/16;
                if (knock || contrast || recovery || temporal) {
                    // Change exactly one stage. Both runs use the same PCM and time axis.
                    var advice = advisor.observe(window, cues, embedding, now);
                    double support = raw[0] > 0 ? AcousticModel.knockConfidence(embedding) : 0;
                    boolean supported = impacts.matches(window, raw[0], raw[3], raw[4], support);
                    if (recovery || temporal) {
                        var reviewed = advisor.review(advice);
                        boolean impact = supported || raw[0] != 0;
                        var prior = advisor.recoverLegacy(reviewed, impact);
                        before.step(now, scores.clone(), supported, raw[5], temporal ? prior : reviewed);
                        after.step(now, scores, supported, raw[5],
                                temporal ? advisor.recoverTemporal(prior, impact) : prior);
                        continue;
                    }
                    before.step(now, scores.clone(), contrast ? supported : pair, raw[5], advice);
                    after.step(now, scores, supported, raw[5], contrast ? advisor.review(advice) : advice);
                    continue;
                }
                before.step(now, scores.clone(), pair, raw[5], (resonance || wideband || specialist || spectral || room) ?
                        baseline.observe(window,cues,embedding,now) : RingAdvisor.Advice.NONE);
                after.step(now, scores, pair, raw[5], advisor.observe(window, cues, embedding, now));
            }
            System.out.println("[" + before.actions + "," + after.actions + "]");
        }
    }
}
