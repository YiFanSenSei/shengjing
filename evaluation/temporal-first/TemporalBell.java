package org.shengjing.core;

import static org.shengjing.core.TemporalWeights.*;

/**
 * Rejected first RC9 verifier. Used only in an isolated replay compilation.
 * The Android build must never include this copy.
 */
final class TemporalBell {
    private static final int WIDTH = 32;
    private final double[] features = new double[4 * WIDTH];

    boolean accepts(float[] p, float[][] history, double[] heads, int next, int count,
                    int hints, double head, RoomEvidence room, boolean sustained) {
        double cut = minimum(p, hints, head, room.contrast(),
                Math.min(room.shortBell, room.longBell), Math.max(room.shortClock, room.longClock), sustained);
        return Double.isFinite(cut) && logit(history, next, count) >= cut;
    }

    // Build the same three chronological means and five-hop maximum as
    // train_temporal.py. Empty history is zero. No allocation in the audio loop.
    double logit(float[][] history, int next, int count) {
        java.util.Arrays.fill(features, 0);
        for (int age = 0; age < Math.min(count, 7); age++) {
            float[] frame = history[(next + history.length - age - 1) % history.length];
            int offset = age < 2 ? 0 : age < 4 ? WIDTH : 2 * WIDTH;
            for (int i = 0; i < WIDTH; i++) {
                double value = Math.sqrt(frame[i]);
                features[offset + i] += value / (age < 4 ? 2 : 3);
                if (age < 5) features[3 * WIDTH + i] = Math.max(features[3 * WIDTH + i], value);
            }
        }
        return (predict(INPUT0, BIAS0, OUTPUT0, OFFSET0[0]) +
                predict(INPUT1, BIAS1, OUTPUT1, OFFSET1[0])) * .5;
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
                          double bell, double clock, boolean sustained) {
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
        // A door movement can corroborate weak repeated bell evidence.
        if (p[24] > .05f && p[0] > .02f && hints >= 2 && head > .5 &&
                contrast > 2 && clock < -1 && bell > -1.25)
            return 0;
        if (bell <= -.75) return required;
        if (p[13] > .10f && contrast >= 4) required = .5;
        if (head <= .45 || contrast <= 1) return required;
        boolean tone = timbre > .05f || p[2] > .05f || p[10] > .05f || p[13] > .05f ||
                p[20] > .05f || p[26] > .05f;
        if (sustained && tone && contrast >= 2.5) return 0;
        if (p[8] < .35f && ((p[2] > .10f && p[10] > .10f && bell > .75) ||
                (hints >= 2 && hint >= .015f && bell >= 2))) required = .5;
        return required;
    }
}
