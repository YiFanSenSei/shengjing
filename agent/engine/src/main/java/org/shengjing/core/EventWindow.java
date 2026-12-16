package org.shengjing.core;

import java.util.Arrays;

/**
 * Eight causal observations. Compare the most recent second to the previous
 * one after projection. The original embedding is never stored in this head.
 */
final class EventWindow {
    private static final float[][] W = EventWeights.DATA;
    private final float[][] states = new float[8][40];
    private final float[] combined = new float[160], hidden = new float[32];
    private final float[] previous = new float[3], current = new float[3];
    final float[] scores = new float[3];
    private int next;

    void reset() {
        for (float[] v : states) Arrays.fill(v, 0);
        Arrays.fill(previous, 0);
        Arrays.fill(scores, 0);
        next = 0;
    }

    private static void dense(float[] x, int offset, float[] y) {
        System.arraycopy(W[offset+1], 0, y, 0, y.length);
        for (int i = 0; i < x.length; i++) {
            float value = x[i];
            if (offset == 0) value *= i < 1024 ? 1.25f : .5f;
            if (value != 0) {
                for (int k = 0; k < y.length; k++) y[k] += value * W[offset][i*y.length+k];
            }
        }
        if (offset != 4) {
            for (int i = 0; i < y.length; i++) y[i] = Math.max(0, y[i]);
        }
    }

    // Same normalized embedding and cue vector as the RC13 transfer path.
    void step(float[] input) {
        float[] now = states[next];
        dense(input, 0, now);
        for (int k = 0; k < now.length; k++) {
            float sum = 0, peak = 0, old = 0;
            for (int age = 0; age < 4; age++) {
                float x = states[(next-age+8)%8][k];
                sum += x;
                peak = Math.max(peak, x);
                old += states[(next-age+4)%8][k];
            }
            combined[k] = now[k];
            combined[40+k] = sum * .25f;
            combined[80+k] = peak;
            combined[120+k] = (sum-old) * .25f;
        }
        dense(combined, 2, hidden);
        dense(hidden, 4, current);
        for (int k = 0; k < 3; k++) {
            scores[k] = .6f*current[k] + .4f*previous[k];
            previous[k] = current[k];
        }
        next = (next+1)%8;
    }
}
