import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.*;

/** Replay two versions against the identical PCM, scores and time axis. */
public final class ResidenceReplay {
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
        boolean visitOnly = Arrays.equals(args, new String[]{"--visit-only"});
        boolean visit = visitOnly || Arrays.equals(args, new String[]{"--visit"});
        boolean full = !visitOnly && (visit || Arrays.equals(args, new String[]{"--full"}));
        if (!full && !visit && args.length != 0)
            throw new IllegalArgumentException("Expected --full, --visit, --visit-only or no options");
        KnockContext context = new KnockContext();
        var in = new DataInputStream(new BufferedInputStream(System.in, 65536));
        float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
        float[] cues = new float[RingAdvisor.labels().length];
        KnockImpacts impacts = new KnockImpacts();
        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        while (true) {
            int count = in.readInt();
            if (count == -1) return;
            float[] pcm = new float[count];
            read(in, pcm);
            Run before = new Run(), after = new Run();
            advisor.reset();
            context.reset();
            int changed = 0;
            for (int end=16000; end<=count; end+=4000) {
                System.arraycopy(pcm, end-window.length, window, 0, window.length);
                read(in, raw);
                read(in, embedding);
                read(in, cues);
                if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5])
                    throw new IllegalArgumentException("Mismatched score order");
                float[] scores = Arrays.copyOf(raw, 3);
                AcousticModel.enhance(scores, embedding);
                int now = end/16;
                var advice = advisor.observe(window, cues, embedding, now);
                double support = raw[0] > 0 ? AcousticModel.knockConfidence(embedding) : 0;
                boolean verified = impacts.matchesVerified(window, raw, support, embedding);
                boolean knock = verified || raw[0] != 0;
                var prior = advisor.recover(advisor.review(advice), knock);
                var next = advisor.supplementResidence(prior, knock);
                if (advisor.focusReady(visit ? 1 : -1) && next == RingAdvisor.Advice.NONE) {
                    var focused = advisor.supplementVisit(next, knock);
                    if (scores[0] < Policy.ENHANCED_THRESHOLD && scores[2] < Policy.ENHANCED_THRESHOLD)
                        next = focused;
                }
                if (next != prior) changed++;
                before.step(now, scores.clone(), verified, raw[5], prior);
                if (full && context.suppress(window, embedding, raw[0],
                        AcousticModel.knockConfidence(embedding), verified, now)) {
                    verified = false;
                    scores[0] = 0;
                }
                after.step(now, scores, verified, raw[5], next);
            }
            System.out.println("[" + before.actions + "," + after.actions + "," + changed + "]");
        }
    }
}
