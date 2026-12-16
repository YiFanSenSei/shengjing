package org.shengjing.core;

import java.util.Arrays;

/** Five non-overlapping spectra, with a separate causal background estimate per band. */
final class FrequencyMap {
    private static final int[] EDGE = new int[65];
    static {
        for (int i = 0; i <= 64; i++)
            EDGE[i] = Math.max(15+i, (int)Math.round(15*Math.pow(320./15, i/64.)));
    }
    private final double[] average = new double[64];
    private final float[][] frames = new float[5][128];
    private int next;
    private boolean ready;

    void reset() {
        next = 0;
        ready = false;
        for (float[] row : frames) Arrays.fill(row, 0);
    }

    void append(double[] power, double total) {
        float[] target = frames[next];
        double scale = 16/Math.sqrt(Math.max(total, 1.e-12));
        for (int i = 0; i < 64; i++) {
            double band = 0;
            for (int b = EDGE[i]; b < EDGE[i+1]; b++) band += power[b];
            double level = Math.sqrt(band);
            average[i] = ready ? .95*average[i] + .05*level : level;
            target[2*i] = (float)Math.log1p(level*scale);
            target[2*i+1] = (float)(Math.sqrt(1+level/(average[i]+.0003))-1);
        }
        next = (next+1)%5;
        ready = true;
    }

    void copy(float[] target) {
        for (int k = 0; k < 5; k++) {
            float[] row = frames[(next+k)%5];
            for (int i = 0; i < 64; i++) {
                target[10*i+2*k] = row[i*2];
                target[10*i+2*k+1] = row[i*2+1];
            }
        }
    }
}
