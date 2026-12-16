import java.util.Arrays;
import org.shengjing.core.Impact15;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.Policy;

/** Deterministic phone-window tests. No model or recorded audio needed. */
public final class Impact15Test {
    private static final float[] WEAK = {.06f, 0, 0, .15f, .15f, 0};
    private static final Impact15 REVIEW = new Impact15();

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void burst(float[] pcm, int block, int hz, double amplitude) {
        // A short damped strike, aligned to a 10 ms envelope block.
        for (int t = 0; t < 320; t++) {
            pcm[80 + block*160 + t] += (float) (amplitude * Math.exp(-t / 90.)
                    * Math.sin(2 * Math.PI * hz * t / 16000));
        }
    }

    private static float[] pair(int second, int gap) {
        float[] pcm = new float[15600];
        burst(pcm, 10, 200, .7);
        burst(pcm, 10 + gap, second, .55);
        return pcm;
    }

    private static boolean checkWindow(float[] pcm, int age, float[] raw, double support,
                                       float wave, float general, float event) {
        REVIEW.reset();
        return REVIEW.reject(pcm, age, raw, support, wave, general, event, 3000, true);
    }

    private static boolean reject(float[] pcm) {
        return checkWindow(pcm, 9, WEAK, .5, -10, -11, -12);
    }

    private static void ongoing(float[] clatter, float[] repeated) {
        REVIEW.reset();
        long now = 3000;
        check(!REVIEW.reject(repeated, 9, WEAK, .5, -10, -11, -12, now, true),
                "Similar pair starts protection");
        now += Policy.COOLDOWN_MS;
        check(!REVIEW.reject(clatter, 12, WEAK, .5, -10, -11, -12, now, true),
                "Avoid splitting an ongoing event around cooldown expiry");
        now += Policy.COOLDOWN_MS + 250;
        check(REVIEW.reject(clatter, 12, WEAK, .5, -10, -11, -12, now, true), "Protection expired");
        check(REVIEW.reject(clatter, 12, WEAK, .5, -10, -11, -12, now+250, true),
                "Rejected evidence cannot protect another pair");
        float[] hint = WEAK.clone();
        hint[0] = .1f;
        check(!REVIEW.reject(clatter, 12, hint, .5, -10, -11, -12, now+500, false), "No pair");
        check(!REVIEW.reject(clatter, 12, WEAK, .5, -10, -11, -12, now+750, true),
                "Recent knock hint protects a pair");
        REVIEW.reset();
        check(REVIEW.reject(clatter, 9, WEAK, .5, -10, -11, -12, now+1000, true), "Reset");
    }

    public static void main(String[] args) {
        KnockImpacts detector = new KnockImpacts();
        float[] clatter = pair(2800, 25), repeated = pair(200, 25);
        for (float[] sample : new float[][] {clatter, repeated}) {
            check(detector.matches(sample, WEAK[0], WEAK[3], WEAK[4]), "Expected peak pair");
        }
        float[] original = clatter.clone();
        check(reject(clatter), "Dissimilar impacts under unanimous negative evidence");
        check(Arrays.equals(original, clatter), "PCM changed");
        check(!reject(repeated), "Similar strikes of different loudness");
        float[] shifted = repeated.clone();
        int second = 80 + 35*160;
        System.arraycopy(repeated, second, shifted, second+11, 320);
        Arrays.fill(shifted, second, second+11, 0);
        for (int i = 0; i < shifted.length; i++) shifted[i] += .002f * (float) Math.sin(i * .37);
        check(!reject(shifted), "Sub-block timing offset and quiet background");
        float[] three = clatter.clone();
        burst(three, 52, 200, .6);
        check(!reject(three), "A later good match must survive");
        check(reject(clatter), "Prior calls must not affect this result");
        ongoing(clatter, repeated);
        check(!reject(pair(2800, 7)) && !reject(pair(2800, 61)), "No current pair");
        check(reject(pair(2800, 8)) && reject(pair(2800, 60)), "Pair gap endpoints");
        check(!reject(null) && !reject(new float[15999]) && !reject(new float[15600]), "Missing input");
        check(!checkWindow(clatter, 8, WEAK, .5, -10, -10, -10), "Insufficient context");
        check(!checkWindow(clatter, 9, WEAK, .875, -10, -10, -10), "Strong knock transfer");
        check(!checkWindow(clatter, 9, WEAK, Double.NaN, -10, -10, -10), "Invalid transfer");
        check(!checkWindow(clatter, 9, WEAK, .5, Float.NEGATIVE_INFINITY, -10, -10), "Invalid logit");
        check(!checkWindow(clatter, 9, WEAK, .5, -7, -10, -10), "Wave disagrees");
        check(!checkWindow(clatter, 9, WEAK, .5, -10, -7, -10), "Transfer disagrees");
        check(!checkWindow(clatter, 9, WEAK, .5, -10, -10, -7), "Event disagrees");
        check(!checkWindow(clatter, 9, new float[5], .5, -10, -10, -10), "Missing raw classes");
        float[] invalid = WEAK.clone();
        invalid[4] = Float.NaN;
        check(!checkWindow(clatter, 9, invalid, .5, -10, -10, -10), "Invalid raw class");
        for (int index : new int[] {0, 1, 2, 5}) {
            float[] raw = WEAK.clone();
            raw[index] = index == 0 ? .10f : .08f;
            check(!checkWindow(clatter, 9, raw, .5, -10, -10, -10), "Competing raw evidence");
        }
        clatter[1] = Float.NaN;
        check(!reject(clatter), "Non-finite input");
        check(REVIEW.reject(original, 10, WEAK, .5, -10, -11, -12, 3250, true),
                "Invalid input must not start protection");
    }
}
