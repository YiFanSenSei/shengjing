package org.shengjing.core;

import java.util.Arrays;

/**
 * A veto, never a trigger. The current sound and four-hop mean describe its context.
 * Nine pulse statistics are measured only for plausible knocks. One instance per stream.
 */
public final class KnockContext {
    private static final int SIZE = AcousticModel.DIMENSIONS, BLOCKS = 97;
    private final float[][] recent = new float[4][SIZE];
    private final double[] db = new double[BLOCKS], diff = new double[BLOCKS], sorted = new double[BLOCKS];
    private final double[] pulse = new double[9];
    private int next;
    private long last = -1, described = -1;

    public void reset() {
        last = described = -1;
        next = 0;
        for (float[] v : recent) Arrays.fill(v, 0);
    }

    public boolean suppress(float[] pcm, float[] embedding, float raw, double support, boolean pair, long at) {
        described = -1;
        if (pcm.length != 15600 || embedding.length != SIZE || at < 0) {
            throw new IllegalArgumentException("Invalid knock frame");
        }
        for (float v : embedding) {
            if (!(v >= 0 && v <= 255)) {
                reset();
                return false;
            }
        }
        if (last < 0 || at <= last || at - last > 500) {
            for (float[] row : recent) System.arraycopy(embedding, 0, row, 0, SIZE);
            next = 0;
        } else {
            System.arraycopy(embedding, 0, recent[next], 0, SIZE);
            next = (next + 1) % recent.length;
        }
        last = at;
        // The policy still needs sub-threshold frames to corroborate soft knocks.
        if ((!pair && raw < Policy.ENHANCED_THRESHOLD) || raw >= .7f || support >= .97) return false;
        double evidence = margin(pcm, embedding);
        // Do not overrule validated pairs buried in noise or with a sharp
        // leading impact. Both are underrepresented in the training set.
        if (pair && (pulse[0] < 24 || pulse[2] >= .5)) return false;
        return evidence < -2;
    }

    // Reuse the current pulse statistics only when the ambient texture is
    // rough and the peak or attack has no distinct high-frequency contrast.
    boolean cluttered(long at) {
        return at >= 0 && described == at && pulse[4] > .20 && Math.min(pulse[2], pulse[3]) < 1.5 * pulse[4];
    }

    private double margin(float[] pcm, float[] x) {
        int[] w = KnockContextWeights.W;
        double norm = 0, meanNorm = 0, dot = 0, meanDot = 0;
        for (int i = 0; i < SIZE; i++) {
            double value = x[i];
            double mean = (recent[0][i] + recent[1][i] + recent[2][i] + recent[3][i]) * .25;
            norm += value * value;
            meanNorm += mean * mean;
            dot += w[i] * value;
            meanDot += w[i + SIZE] * mean;
        }
        if (norm == 0) return 0;
        double result = KnockContextWeights.BIAS + dot / Math.max(1, Math.sqrt(norm))
                + meanDot / Math.max(1, Math.sqrt(meanNorm));
        describe(pcm);
        described = last;
        for (int i = 0; i < pulse.length; i++) {
            double z = (Math.log(Math.max(1e-5, pulse[i])) - KnockContextWeights.MEAN[i])
                    / KnockContextWeights.STD[i];
            result += w[i + SIZE * 2] * .1 * Math.max(-3, Math.min(3, z));
        }
        return result / KnockContextWeights.SCALE;
    }

    private void describe(float[] pcm) {
        int peak = 0, attack = 3, count = 0;
        double slope = Double.NEGATIVE_INFINITY, roughness = 0;
        double sumDb = 0, squared = 0, changes = 0;
        for (int i = 0; i < BLOCKS; i++) {
            int start = 80 + i * 160;
            double total = 0, power = 0, gradient = 0;
            for (int j = start; j < start + 160; j++) {
                double x = pcm[j];
                total += x;
                power += x * x;
                if (j > start) gradient += (x - pcm[j-1]) * (x - pcm[j-1]);
            }
            double variance = Math.max(0, power / 160 - (total / 160) * (total / 160)) + 1e-12;
            diff[i] = gradient / (159 * variance);
            roughness += diff[i];
            db[i] = sorted[i] = 10 * Math.log10(variance);
            if (db[i] > db[peak]) peak = i;
            sumDb += db[i];
            squared += db[i] * db[i];
            if (i > 0) changes += (db[i]-db[i-1]) * (db[i]-db[i-1]);
            if (i < 3) continue;
            double rise = db[i] - Math.max(db[i-1], Math.max(db[i-2], db[i-3]));
            if (rise > 6) count++;
            if (rise > slope) {
                slope = rise;
                attack = i;
            }
        }
        Arrays.sort(sorted);
        int loud = 0;
        for (double value : db) if (value > db[peak] - 6) loud++;
        double avg = sumDb / BLOCKS, avgChange = (db[BLOCKS-1]-db[0]) / (BLOCKS-1);
        pulse[0] = db[peak] - sorted[BLOCKS/2];
        pulse[1] = slope;
        pulse[2] = diff[peak];
        pulse[3] = diff[attack];
        pulse[4] = roughness / BLOCKS;
        pulse[5] = Math.sqrt(Math.max(0, squared / BLOCKS - avg*avg));
        pulse[6] = Math.sqrt(Math.max(0, changes / (BLOCKS-1) - avgChange*avgChange));
        pulse[7] = (double) loud / BLOCKS;
        pulse[8] = count;
    }
}
