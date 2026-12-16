package org.shengjing.core;

import java.util.Arrays;

/** Feature-only rolling state. Uses the existing contour FFT, never the PCM or the YAMNet output. */
final class PulseBands {
    private static final int[] EDGE = {15,17,18,20,22,24,27,29,32,35,39,43,47,52,57,63,69,
            76,84,92,102,112,123,135,149,164,180,198,218,240,264,291,320};
    private static final int[] LAGS = {1, 4, 10, 16, 25};
    private static final int CAPACITY = 26;
    private final double[][] colour = new double[CAPACITY][32];
    private final double[] energy = new double[CAPACITY], peak = new double[CAPACITY];
    private final int[] pitch = new int[CAPACITY];
    private final double[] memory = new double[32];
    private final double[][] values = new double[5][94];
    private int next, count, position;

    final FrequencyMap map = new FrequencyMap();

    void reset() {
        map.reset();
        next = count = position = 0;
        for (double[] row : values) Arrays.fill(row, 0);
        for (double[] row : colour) Arrays.fill(row, 0);
        Arrays.fill(memory, 0);
        Arrays.fill(energy, 0);
        Arrays.fill(peak, 0);
        Arrays.fill(pitch, 0);
    }

    void append(double[] power, int bin, double maximum, double total) {
        map.append(power, total);
        double[] row = values[position];
        double e = energy[next] = Math.max(1e-10, total);
        double concentration = peak[next] = maximum/e;
        pitch[next] = Math.max(15, bin);
        double spread = 0, fine = 0;
        for (int i = 0; i < 32; i++) {
            double band = 0;
            for (int b = EDGE[i]; b < EDGE[i+1]; b++) {
                band += power[b];
                fine += Math.sqrt(power[b]);
            }
            double level = Math.sqrt(band);
            double value = colour[next][i] = Math.sqrt(band/e);
            memory[i] = count == 0 ? level : .917*memory[i]+.083*level;
            row[i] = value*3;
            row[i+32] = Math.sqrt(1+level/(memory[i]+.0003))-1;
            spread += value;
        }
        row[64] = concentration;
        row[65] = Math.sqrt(concentration);
        row[66] = pitch[next]/320.;
        row[67] = spread/6;
        row[68] = fine/(16*Math.sqrt(e));
        int offset = 69;
        for (int lag : LAGS) {
            int past = (next + CAPACITY - Math.min(count, lag)) % CAPACITY;
            double similarity = 0;
            for (int b = 0; b < 32; b++) similarity += colour[next][b]*colour[past][b];
            double change = Math.log(pitch[next]/(double)pitch[past]);
            double weight = Math.sqrt(concentration*peak[past]);
            row[offset++] = similarity;
            row[offset++] = Math.min(1, Math.max(-1, Math.log(e/energy[past])/6));
            row[offset++] = Math.abs(change) < .04 ? weight : 0;
            row[offset++] = change < -.10 ? weight : 0;
            row[offset++] = change > .10 ? weight : 0;
        }
        position = (position+1)%5;
        next = (next+1)%CAPACITY;
        count = Math.min(CAPACITY, count+1);
    }

    // Four or more near-unison peaks across the last 1.3 seconds.
    // Count distinct 50 ms blocks, never overlapping analysis windows.
    boolean steadyTone() {
        double largest = 0;
        for (int i = 0; i < count; i++) largest = Math.max(largest, energy[i]*peak[i]);
        if (largest <= 1e-10) return false;
        for (int i = 0; i < count; i++) {
            if (peak[i] < .08 || energy[i]*peak[i] < .0064*largest || pitch[i] < 20 || pitch[i] > 218) continue;
            int matching = 0;
            for (int j = 0; j < count; j++) {
                if (peak[j] >= .08 && energy[j]*peak[j] >= .0064*largest &&
                        Math.abs(pitch[j]-pitch[i]) <= 1 && ++matching >= 4) return true;
            }
        }
        return false;
    }

    boolean read(float[] out) {
        if (count < 19) return false;
        for (int i = 0; i < 94; i++) {
            double sum = 0, min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (double[] row : values) {
                sum += row[i];
                min = Math.min(min, row[i]);
                max = Math.max(max, row[i]);
            }
            out[i] = (float)(sum*.2);
            if (i >= 64) {
                out[i+30] = (float)max;
                out[i+60] = (float)min;
            }
        }
        return true;
    }
}
