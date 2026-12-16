import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import org.shengjing.core.*;

/**
 * One causal action trace per recording, no labels or file IDs on stdin.
 * Use separate processes for each arm: a changed decision can change future cooldowns.
 */
public final class AcousticReplay13 {
    private static void read(DataInputStream source, float[] values) throws IOException {
        for (int i = 0; i < values.length; i++) {
            values[i] = source.readFloat();
            if (!Float.isFinite(values[i])) throw new IllegalArgumentException("Non-finite feature");
        }
    }

    private static boolean allZero(float[] samples) {
        for (float sample : samples) if (sample != 0) return false;
        return true;
    }

    public static void main(String[] args) throws IOException {
        boolean skipZero = args.length > 3 && "--skip-zero".equals(args[args.length - 1]);
        int positional = args.length - (skipZero ? 1 : 0);
        boolean live = positional > 0 && "rc15".equals(args[0]);
        if (positional < 3 || positional != (live || "rc14".equals(args[0]) ? 4 : 3)
                || (skipZero && "rc12".equals(args[0]))
                || !List.of("rc12", "rc13", "rc14", "rc15").contains(args[0])
                || !List.of("normal", "visit").contains(args[1])
                || !List.of("full", "home32").contains(args[2])) {
            throw new IllegalArgumentException("Expected rc12|rc13|rc14|rc15 normal|visit full|home32"
                    + " [scene.bin for rc14/rc15] [--skip-zero for rc13 and later]");
        }
        boolean review = live || args[0].equals("rc14");
        boolean candidate = review || args[0].equals("rc13");
        boolean visit = args[1].equals("visit");
        // The fixed RC12 knock veto trained on part of Home32. Exclude it
        // on both sides of these creator folds, just as in residence_replay.py.
        boolean full = args[2].equals("full");
        var input = new DataInputStream(new BufferedInputStream(System.in, 65536));
        float[] scene = new float[521];
        var other = review ? new DataInputStream(new BufferedInputStream(
                new java.io.FileInputStream(args[3]))) : null;
        float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
        float[] hints = new float[RingAdvisor.labels().length];
        for (int n = input.readInt(); n != -1; n = input.readInt()) {
            if (n < 16000 || n > 16000 * 1800) throw new IllegalArgumentException("Invalid clip length");
            var output = new ResidenceReplay.Run();
            var impacts = new KnockImpacts();
            var context = new KnockContext();
            var rings = RingAdvisor.room(RingAdvisor.labels());
            float[] pcm = new float[n];
            read(input, pcm);
            for (int end = 16000; end <= n; end += 4000) {
                int now = end / 16;
                System.arraycopy(pcm, end - window.length, window, 0, window.length);
                read(input, raw);
                read(input, embedding);
                read(input, hints);
                if (hints[0] != raw[1] || hints[7] != raw[2] || hints[1] != raw[5])
                    throw new IllegalArgumentException("Incorrect label order");
                if (review) {
                    for (int k = 0; k < scene.length; k++) scene[k] = other.readUnsignedByte()/256f;
                    if (scene[349] != raw[1] || scene[389] != raw[2] || scene[353] != raw[0])
                        throw new IllegalArgumentException("Misaligned context");
                }
                // Match SoundDetector.restartEvidence() after consuming both input streams.
                // Keep the sample clock and existing notification history across a blank window.
                if (skipZero && allZero(window)) {
                    rings.reset();
                    context.reset();
                    continue;
                }
                float[] scores = Arrays.copyOf(raw, 3);
                var projection = AcousticModel.project(embedding);
                projection.enhance(scores);
                boolean pair = impacts.matchesVerified(window, raw, raw[0] > 0 ? projection.knock : 0, embedding);
                boolean knock = pair || raw[0] != 0;
                var observed = rings.observeProjected(window, hints, projection, now);
                var advice = rings.recoverResidence(rings.review(observed), knock);
                if (candidate) advice = rings.refine(advice, knock);
                var ordinary = advice;
                long focus = visit ? 1 : -1;
                boolean visitCandidate = false;
                if (rings.focusReady(focus) && advice == RingAdvisor.Advice.NONE) {
                    var extra = rings.supplementVisit(advice, knock);
                    if (candidate) extra = rings.refineVisit(extra, knock);
                    visitCandidate = extra == RingAdvisor.Advice.ROOM_BELL;
                    if (scores[0] < Policy.ENHANCED_THRESHOLD && scores[2] < Policy.ENHANCED_THRESHOLD)
                        advice = extra;
                }
                boolean veto = full && context.suppress(window, embedding, raw[0], projection.knock, pair, now);
                if (full && candidate) {
                    pair = rings.reviewPair(context, pair, veto, raw, projection.knock, now, focus,
                            advice != RingAdvisor.Advice.NONE || visitCandidate);
                }
                if (review) {
                    var choice = rings.choose(ordinary, raw, projection.knock, pair && !veto, now, focus,
                            scene, live ? window : null);
                    if (choice == RingAdvisor.Choice.REJECT_PAIR) pair = false;
                    if (choice == RingAdvisor.Choice.BELL) advice = RingAdvisor.Advice.ROOM_BELL;
                    if (choice == RingAdvisor.Choice.CLOCK && !visitCandidate)
                        advice = RingAdvisor.Advice.ROOM_CLOCK;
                    if (choice == RingAdvisor.Choice.VISIT && scores[0] < Policy.ENHANCED_THRESHOLD &&
                            scores[2] < Policy.ENHANCED_THRESHOLD)
                        advice = RingAdvisor.Advice.ROOM_BELL;
                }
                if (veto) {
                    pair = false;
                    scores[0] = 0;
                }
                output.step(now, scores, pair, raw[5], advice);
            }
            System.out.println(output.actions);
        }
        if (other != null) {
            if (other.read() != -1) throw new IllegalArgumentException("Trailing context");
            other.close();
        }
        if (input.read() != -1) throw new IllegalArgumentException("Trailing data");
    }
}
