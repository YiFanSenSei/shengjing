package org.shengjing.core;

import static org.shengjing.core.TemporalWeights.*;

/**
 * Supplemental verifier for weak residential chimes. The two small heads
 * consume only an existing ring buffer of 32 scores, never audio. No lookahead.
 */
final class TemporalBell {
    private static final int WIDTH = 32;
    private static final int[] RING = {0, 1, 2, 3, 4, 5, 6, 10, 13, 20, 26};
    private final double[] features = new double[4 * WIDTH];
    private double weaker;

    // Build the same three chronological means and five-hop maximum as
    // train_temporal.py. Empty history is zero. No allocation in the audio loop.
    double logit(float[][] history, int next, int count) {
        return logit(history, next, count, -1);
    }

    private double logit(float[][] history, int next, int count, int mask) {
        java.util.Arrays.fill(features, 0);
        for (int age = 0; age < Math.min(count, 7); age++) {
            if (age == mask) continue;
            float[] frame = history[(next + history.length - age - 1) % history.length];
            int offset = age < 2 ? 0 : age < 4 ? WIDTH : 2 * WIDTH;
            for (int i = 0; i < WIDTH; i++) {
                double value = Math.sqrt(frame[i]);
                features[offset + i] += value / (age < 4 ? 2 : 3);
                if (age < 5) features[3 * WIDTH + i] = Math.max(features[3 * WIDTH + i], value);
            }
        }
        double a = predict(INPUT0, BIAS0, OUTPUT0, OFFSET0[0]);
        double b = predict(INPUT1, BIAS1, OUTPUT1, OFFSET1[0]);
        weaker = Math.min(a, b);
        return (a + b) * .5;
    }

    private double predict(int[] kernel, int[] bias, int[] weights, int intercept) {
        double z = intercept;
        for (int j = 0; j < UNITS; j++) {
            double sum = bias[j];
            for (int i = 0; i < features.length; i++) sum += features[i] * kernel[i * UNITS + j];
            z += Math.tanh(sum / SCALE) * weights[j];
        }
        return z / SCALE;
    }

    // Require independent acoustic support before running the verifier.
    // These are conservative raw-logit cutoffs, not calibrated probabilities.
    static double minimum(float[] p, int hints, double head, double contrast,
                          double bell, double clock) {
        if (clock >= -.5 || p[7] >= .10f || p[9] >= .40f || p[11] >= .35f ||
                p[12] >= .30f || p[14] >= .25f || p[17] >= .20f || p[18] >= .20f ||
                p[19] >= .75f || p[23] >= .40f) return Double.POSITIVE_INFINITY;
        float hint = Math.max(p[0], p[1]);
        double required = Double.POSITIVE_INFINITY;
        // A tubular chime can also receive a generic Clock score. Require
        // repeated explicit evidence and strong separation from the alarm head.
        if (p[6] > .25f && p[22] < .40f && p[15] < .10f && p[16] < .10f &&
                hint > .10f && hints >= 2 && head >= .80 && contrast >= 2 &&
                clock < -2 && bell > -2) required = 1;
        if (p[22] >= .10f) return required;
        float timbre = Math.max(Math.max(p[3], p[4]), Math.max(p[5], p[6]));
        boolean strike = p[10] > .25f && p[12] < .15f && head >= .70 && contrast > .75 &&
                (p[2] > .20f || (p[20] > .10f && timbre > .25f && contrast > 2));
        if (strike) required = .75;
        if (bell > -.75 && p[13] > .10f && contrast >= 4) required = .5;
        return required;
    }

    private static float support(float[] slot) {
        float best = 0;
        for (int k : RING) best = Math.max(best, slot[k]);
        return best;
    }

    // The replay-only first verifier accepts a sustained tone. Keep its
    // signature so both versions receive identical observations. This
    // verifier cannot promote a ring just because the tone is sustained.
    boolean accepts(float[] p, float[][] history, double[] heads, int next, int count,
                    int hints, double head, RoomEvidence room, boolean sustained) {
        double contrast = room.contrast();
        double clock = Math.max(room.shortClock, room.longClock);
        double physical = minimum(p, hints, head, contrast, Math.min(room.shortBell, room.longBell), clock);
        // Weak buzzer rescue needs repeated specific evidence and a
        // much stronger separation from both phone and clock sounds.
        boolean explicit = contrast >= 2 && clock < -2 && p[7] < .10f && p[8] < .25f &&
                p[9] < .25f && p[11] < .25f && p[12] < .25f && p[14] < .25f &&
                p[17] < .20f && p[18] < .20f && p[19] < .75f && p[22] < .10f &&
                p[23] < .40f && p[13] > .10f;
        if (!Double.isFinite(physical) && !explicit) return false;
        boolean prior = false, pair = false, directPrior = false, directPair = false;
        float best = -1, directPeak = 0;
        int strongest = -1;
        for (int age = 0; age < Math.min(7, count); age++) {
            int i = (next + history.length - 1 - age) % history.length;
            float[] frame = history[i];
            float cue = support(frame);
            if (cue > best) {
                strongest = age;
                best = cue;
            }
            if (age >= 5) continue;
            float hint = Math.max(frame[0], frame[1]);
            boolean direct = heads[i] >= .5 && hint >= .01f;
            boolean confirmed = direct || (heads[i] >= .5 && cue >= .10f);
            pair |= prior && confirmed;
            directPair |= directPrior && direct;
            if (direct) directPeak = Math.max(directPeak, hint);
            prior = confirmed;
            directPrior = direct;
        }
        if (!pair) return false;
        if (logit(history, next, count) >= physical) return true;
        if (!explicit || !directPair || directPeak < .05f || weaker < 1) return false;
        // Remove the strongest timestep before recomputing both predictions.
        // The gap remains in its original position, including at the boundary.
        return logit(history, next, count, strongest) >= 1;
    }
}
