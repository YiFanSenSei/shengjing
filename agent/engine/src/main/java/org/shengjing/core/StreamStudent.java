package org.shengjing.core;

import java.util.Arrays;

/** Causal spectrogram convolutions and an embedding path, updated once every 250 ms.
 * Only projected activations from earlier observations are retained between windows. */
final class StreamStudent {
    private static final float[][] W = StreamWeights.DATA;
    private static final int WIDTH = 104;
    private final float[][] input = new float[1][640];
    private final float[][] low = new float[3][32*12], mid = new float[3][16*16];
    private final float[] high = new float[8*16];
    private final float[][] feature = new float[3][WIDTH], state = new float[5][48];
    final float[] scores = new float[4];
    private int pos;

    void reset() {
        for (float[] v : low) Arrays.fill(v, 0);
        for (float[] v : mid) Arrays.fill(v, 0);
        for (float[] v : feature) Arrays.fill(v, 0);
        for (float[] v : state) Arrays.fill(v, 0);
        Arrays.fill(scores, 0);
        pos = 0;
    }

    private static void accumulate(float value, float[] weights, int at, float[] out, int start, int width) {
        if (value == 0) return;
        for (int o = 0; o < width; o++) out[start+o] += value*weights[at+o];
    }

    private static void relu(float[] v) {
        for (int i = 0; i < v.length; i++) v[i] = Math.max(v[i], 0);
    }

    private void conv(float[][] layers, int bins, int channels, float[] out, int index) {
        float[] kernel = W[index], bias = W[index+1];
        int units = bias.length;
        for (int bin = 0; bin < bins/2; bin++) {
            int dest = bin*units;
            System.arraycopy(bias, 0, out, dest, units);
            int left = 2*bin-1;
            for (int t = 0; t < layers.length; t++) {
                float[] src = layers[(pos+1+t)%layers.length];
                for (int f = Math.max(0,left); f < Math.min(bins,left+4); f++) {
                    int at = (4*t+f-left)*channels*units;
                    for (int j = 0; j < channels; j++, at += units)
                        accumulate(src[f*channels+j], kernel, at, out, dest, units);
                }
            }
        }
        relu(out);
    }

    private void temporal(float[][] history, int lag, float[] target, int index) {
        System.arraycopy(W[index+1], 0, target, 0, target.length);
        int offset = 0;
        for (int t = 0; t < 3; t++) {
            float[] x = history[(pos+history.length-t*lag)%history.length];
            for (float value : x) {
                accumulate(value, W[index], offset, target, 0, target.length);
                offset += target.length;
            }
        }
    }

    void step(float[] embedding, FrequencyMap map) {
        map.copy(input[0]);
        conv(input, 64, 10, low[pos%3], 0);
        conv(low, 32, 12, mid[pos%3], 2);
        conv(mid, 16, 16, high, 4);
        float[] current = feature[pos%3];
        System.arraycopy(W[7], 0, current, 0, 40);
        System.arraycopy(W[9], 0, current, 40, 64);
        for (int i = 0; i < high.length; i++)
            accumulate(high[i], W[6], 40*i, current, 0, 40);
        for (int i = 0; i < embedding.length; i++)
            accumulate(embedding[i]*(i < 1024 ? 1.25f : .5f), W[8], 64*i, current, 40, 64);
        relu(current);
        temporal(feature, 1, state[pos%5], 10);
        relu(state[pos%5]);
        temporal(state, 2, scores, 12);
        pos = (pos+1)%15;
    }
}
