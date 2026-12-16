package org.shengjing.core;

/**
 * Final veto for a weak impact pair. Only eligible frames reach this review.
 * Does not create evidence, postpone a decision or retain the input.
 * One instance per audio worker. Reset with the enclosing event review.
 */
public final class Impact15 {
    private static final int BLOCK = 160, COUNT = 97;
    private static final int[] LAGS = {1, 2, 4, 8, 16, 32, 64};
    private final double[] energy = new double[COUNT];
    private final int[] peaks = new int[COUNT];
    private final double[][] profile = new double[COUNT][LAGS.length];
    private long recent = -1;

    public void reset() {
        recent = -1;
    }

    /** Use the same 975 ms phone window, continuous frame count and knock
     * logits as the current event review. Pass non-pair frames too, so a
     * direct or temporal knock can protect subsequent weaker observations. */
    public boolean reject(float[] pcm, int age, float[] raw, double support,
                          float wave, float general, float event, long now, boolean pair) {
        return reject(pcm, age, raw, support, wave, general, event, now, pair, false);
    }

    boolean reject(float[] pcm, int age, float[] raw, double support, float wave,
                   float general, float event, long now, boolean pair, boolean unlikely) {
        if (age < 1 || now < 0 || pcm == null || pcm.length != 15600 || raw == null || raw.length != 6 ||
                !(support >= 0 && support <= 1) ||
                !Float.isFinite(wave) || !Float.isFinite(general) || !Float.isFinite(event)) return false;
        if (!pair && raw[0] < .10f && support < .97) return false;
        for (float value : raw) if (!(value >= 0 && value <= 1)) return false;
        for (float value : pcm) if (!Float.isFinite(value)) return false;
        // Do not cut a continuing knock into separate requests around cooldown
        // expiry. Only surviving evidence can start or extend this protection.
        boolean active = recent >= 0 && now >= recent && now - recent <= Policy.COOLDOWN_MS;
        // Nine consecutive hops fill the longest duplex receptive field.
        if (pair && !active && age >= 9 && support < .875 && raw[0] < .10f &&
                raw[1] < .08f && raw[2] < .08f && raw[5] < .08f &&
                wave < -7 && general < -7 && event < -7 && unrelated(pcm, .35, 3)) return true;
        // Sustained rejection from the causal student must be corroborated
        // by all three older heads. A lone low score cannot cancel an impact.
        if (pair && !active && unlikely && age >= 7 && support < .84 && raw[0] < .05f &&
                wave < -4 && general < -4 && event < -4 && unrelated(pcm, .20, 2)) return true;
        recent = now;
        return false;
    }

    private boolean unrelated(float[] pcm, double tolerance, double ratio) {
        // Same 10 ms grid and loose peak criteria as KnockImpacts. Search all
        // plausible pairs so that a single outlier cannot erase a good match.
        for (int i = 0; i < COUNT; i++) {
            int start = 80 + i * BLOCK;
            double power = 0;
            for (int t = start; t < start + BLOCK; t++) power += (double) pcm[t] * pcm[t];
            energy[i] = power / BLOCK + 1e-10;
        }
        boolean paired = false;
        int count = 0;
        for (int i = 6; i < COUNT - 6; i++) {
            double center = energy[i];
            if (center < energy[i-1] || center <= energy[i+1]) continue;
            double before = 0, after = 0;
            for (int k = 3; k <= 6; k++) {
                before += energy[i-k];
                after += energy[i+k];
            }
            if (4 * center <= 2.5 * Math.max(before, after)) continue;
            describe(pcm, i);
            for (int p = count-1; p >= 0; p--) {
                int j = peaks[p];
                if (i-j > 60) break;
                if (i-j < 8) continue;
                double weak = Math.min(center, energy[j]), strong = Math.max(center, energy[j]);
                if (weak < .12 * strong) continue;
                paired = true;
                if (weak * ratio < strong) continue;
                double distance = 0;
                for (int k = 0; k < LAGS.length; k++)
                    distance += Math.abs(profile[i][k] - profile[j][k]);
                if (distance <= tolerance * LAGS.length) return false;
            }
            peaks[count++] = i;
        }
        // A deferred decision may no longer have both impacts in this window.
        return paired;
    }

    // Compare 40 ms of attack and decay around each peak. Normalized difference
    // energy at several lags measures timbre without phase alignment or an FFT.
    private void describe(float[] pcm, int i) {
        int start = 80 + (i-1) * BLOCK, end = start + 4 * BLOCK;
        double level = (energy[i-1] + energy[i] + energy[i+1] + energy[i+2]) * .25;
        for (int k = 0; k < LAGS.length; k++) {
            int lag = LAGS[k];
            double sum = 0;
            for (int t = start + lag; t < end; t++) {
                double delta = (double) pcm[t] - pcm[t-lag];
                sum += delta * delta;
            }
            profile[i][k] = Math.log(.001 + sum / (end - start - lag) / level);
        }
    }
}
