package org.shengjing.core;

import java.util.Arrays;

/** Streaming spectral classification over 30 successive 50 ms FFT blocks.
 * One instance per microphone stream. No raw waveform or recording is kept. */
final class BellSpectrum {
    final PulseBands pulse = new PulseBands();
    private static final int[] EDGES = {15,19,23,27,31,35,40,45,50,56,63,71,80,
            90,101,113,127,143,160,180,202,227,255,286,320};
    private static final int[] LAGS = {1,4,8,12,16};
    private static final int BLOCKS = 30, WIDTH = 27;
    private final double[][] bands = new double[BLOCKS][WIDTH];
    private final double[] amplitude = new double[BLOCKS], level = new double[BLOCKS];
    private final int[] bins = new int[BLOCKS], pitch = new int[BLOCKS];
    private final double[] weight = new double[BLOCKS];
    private final double[][] groups = new double[6][WIDTH];
    private final double[] features = new double[125];
    private int next;

    void reset() {
        pulse.reset();
        next = 0;
        Arrays.fill(amplitude, 0);
    }

    void append(double[] power, int bin, double max, double total) {
        pulse.append(power, bin, max, total);
        double[] row = bands[next];
        double scale = Math.max(1e-12, total);
        for (int i = 0; i < EDGES.length-1; i++) {
            double value = 0;
            for (int b = EDGES[i]; b < EDGES[i+1]; b++) value += power[b];
            row[i] = Math.sqrt(value / scale);
        }
        row[24] = max / scale;
        row[25] = Math.sqrt(bin / 320.0);
        row[26] = row[24] * row[25];
        amplitude[next] = Math.sqrt(max);
        bins[next] = bin;
        next = (next+1)%BLOCKS;
    }

    void copyFeatures(double[] target) {
        System.arraycopy(features, 0, target, 0, features.length);
    }

    double score() {
        double max = 1e-6;
        for (double a : amplitude) max = Math.max(max, a);
        Arrays.fill(features, 0);
        if (max == 1e-6) return 0;
        for (double[] row : groups) Arrays.fill(row, 0);
        // Six 250 ms slices preserve the envelope regardless of overall gain.
        double mean = 0, square = 0;
        double rise = -1, fall = -1, movement = 0;
        for (int i = 0; i < BLOCKS; i++) {
            int at = (next+i)%BLOCKS;
            double value = level[i] = amplitude[at]/max;
            double scale = Math.sqrt(value);
            double[] row = bands[at];
            weight[i] = scale * Math.min(1, row[24]/.15);
            pitch[i] = bins[at];
            for (int j = 0; j < WIDTH; j++) groups[i/5][j] += row[j]*scale/5;
            features[86+i/5] += value/5;
            mean += value/BLOCKS;
            square += value*value/BLOCKS;
            if (i > 0) {
                double delta = value-level[i-1];
                rise = Math.max(rise,delta);
                fall = Math.max(fall,-delta);
                movement += Math.abs(delta);
            }
        }
        for (int j = 0; j < WIDTH; j++) {
            double sum = 0, squares = 0;
            for (double[] group : groups) {
                features[j] = Math.max(features[j],group[j]);
                sum += group[j];
                squares += group[j]*group[j];
            }
            features[WIDTH+j] = sum/6;
            features[2*WIDTH+j] = Math.sqrt(Math.max(0,squares/6-sum*sum/36));
        }
        features[81] = mean;
        features[82] = Math.sqrt(Math.max(0, square-mean*mean));
        features[83] = rise;
        features[84] = fall;
        features[85] = movement/(BLOCKS-1);
        // Compare tonal peaks at five lags, down-weighting quiet or broadband blocks.
        int offset = 92;
        for (int lag : LAGS) {
            for (int i = lag; i < BLOCKS; i++) {
                double ratio = (double)pitch[i]/Math.max(pitch[i-lag],1);
                double pair = weight[i] * weight[i-lag];
                if (Math.abs(ratio-1)<.05) features[offset] += pair;
                if (ratio>=.55 && ratio<.94) features[offset+1] += pair;
                if (ratio>1.07 && ratio<1.85) features[offset+2] += pair;
                features[offset+3] += pair;
                features[offset+4] += Math.abs(level[i]-level[i-lag]);
            }
            for (int i = 0; i < 5; i++) features[offset+i] *= 2.0/(BLOCKS-lag);
            offset += 5;
        }
        for (int i = 0; i < BLOCKS; i++) {
            int region = pitch[i]<30 ? 0 : pitch[i]<85 ? 1 : pitch[i]<135 ? 2 : 3;
            int at = offset+region*2;
            features[at] += weight[i]*2/BLOCKS;
            features[at+1] = Math.max(features[at+1],weight[i]*2);
        }
        double logit = SpectrumWeights.BIAS;
        for (int i = 0; i < features.length; i++) logit += features[i]*SpectrumWeights.VALUES[i];
        return 1/(1+Math.exp(-logit/10000));
    }
}
