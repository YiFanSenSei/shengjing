package org.shengjing.core;

import java.util.Arrays;

/** Causal residential-bell supplement. Pool three overlapping embeddings and
 * their spectra, then compare with positive AND hard-negative centres. Only
 * score a plausible ring. No waveform is retained or allocated here. */
final class ResidenceBell {
    private static final int D = AcousticModel.DIMENSIONS;
    private static final int C = RingWeights.LABELS.length;
    private final float[][] vectors = new float[4][D];
    private final double[][] spectra = new double[5][125];
    private final double[][] roots = new double[6][C];
    private final float[] pooled = new float[D];
    private final double[] level = new double[5], edge = new double[5];
    private int next;

    void reset() {
        next = 0;
        Arrays.fill(level, 0);
        Arrays.fill(edge, 0);
        for (float[] v : vectors) Arrays.fill(v, 0);
        for (double[] r : spectra) Arrays.fill(r, 0);
        for (double[] r : roots) Arrays.fill(r, 0);
        Arrays.fill(pooled, 0);
    }

    void append(float[] pcm, float[] embedding, float[] cues, BellSpectrum spectrum) {
        double sum = 0;
        for (float v : embedding) sum += (double)v * v;
        double norm = Math.max(1, Math.sqrt(sum));
        float[] x = vectors[next % 4];
        for (int i=0; i<D; i++) x[i] = (float)(embedding[i] / norm);
        double[] y = roots[next % 6];
        for (int i=0; i<C; i++) y[i] = Math.sqrt(cues[i]);
        spectrum.copyFeatures(spectra[next % 5]);

        // Compare the first difference with ten local RMS levels. Ignore
        // quiet tails, which would otherwise be dominated by noise.
        double mean = 0, motion = 0;
        for (int j=pcm.length-4000; j<pcm.length; j+=400) {
            double energy = 0;
            for (int i=j; i<j+400; i++) {
                double v = pcm[i];
                energy += v*v;
                if (i > pcm.length-4000) {
                    double delta = v-pcm[i-1];
                    motion += delta*delta;
                }
            }
            mean += Math.sqrt(energy / 400 + 1e-14);
        }
        mean /= 10;
        level[next % 5] = mean;
        double maximum = 0;
        for (double v : level) maximum = Math.max(maximum, v);
        edge[next % 5] = mean >= .30*maximum ? Math.sqrt(motion/3999 + 1e-14)/mean : 0;
        next = (next+1) % 60; // common multiple of 4, 5 and 6
    }

    boolean accepts(float[] p, RoomEvidence room) {
        if (p[7] >= .25f || p[8] >= .60f || p[12] >= .18f || p[11] >= .70f || p[14] >= .60f ||
                p[19] >= .85f || p[23] >= .35f || Math.max(room.shortClock, room.longClock) >= -1.2 ||
                room.contrast() <= 1) return false;
        for (int i=15; i<=18; i++) if (p[i] >= .15f) return false;
        float ring = Math.max(p[9], Math.max(p[11], p[14]));
        if (ring >= .90f) return false;
        double sharp = 0, movement = 0, tonal = 0;
        for (int i=0; i<5; i++) {
            sharp = Math.max(sharp, edge[i]);
            movement = Math.max(movement, spectra[i][85]);
            tonal = Math.max(tonal, spectra[i][24]);
        }
        if (!(sharp > 0 && sharp <= .95 && movement > .11)) return false;
        // An unfamiliar mechanical chime may have no familiar ringing cue.
        // Require stronger modulation, a narrow peak and more model evidence.
        boolean acousticOnly = ring <= .05f;
        if (acousticOnly && !(movement > .14 && tonal > .22)) return false;
        double threshold = acousticOnly ? 1.65 : 1.25;
        return score(0) >= threshold && score(1) >= threshold-.5;
    }

    /** Separate low-contrast regime for a bounded, user-requested visit.
     * Do not loosen the acoustic vetoes on high-contrast competing chimes. */
    boolean awaited(float[] p, RoomEvidence room) {
        if (room.contrast() >= .75 || Math.max(room.shortClock, room.longClock) >= -1.25 ||
                p[7] >= .20f || p[8] >= .20f || p[12] >= .15f || p[23] >= .20f) return false;
        for (int i=15; i<=18; i++) if (p[i] >= .25f) return false;
        float ring = Math.max(p[9], Math.max(p[11], p[14]));
        if (ring >= .95f || (ring <= .10f && Math.max(p[0], p[1]) <= .005f)) return false;
        return score(0) >= .65 && score(1) >= .15;
    }

    double score(int age) {
        int tail = next+59-age;
        int[] w = ResidenceWeights.HEAD;
        double logit = w[w.length-1], mass = 0;
        int k=0;
        float[] a=vectors[tail%4], b=vectors[(tail-1)%4], c=vectors[(tail-2)%4];
        for (int i=0; i<D; i++) {
            float v = (a[i]+b[i]+c[i])/3;
            pooled[i] = v;
            logit += w[k++]*v;
            mass += v*v;
        }
        double norm = Math.max(1e-5, Math.sqrt(mass));
        for (int i=0; i<ResidenceWeights.CENTRES.length; i++) {
            byte[] centre = ResidenceWeights.CENTRES[i];
            double dot = 0;
            for (int j=0; j<D; j++) dot += pooled[j]*centre[j];
            double similarity = Math.min(1, Math.max(0, dot*ResidenceWeights.SCALE[i]/norm-.4));
            logit += w[k++]*4.0*similarity*similarity;
        }
        for (int i=0; i<125; i++) {
            double sum = spectra[tail%5][i] + spectra[(tail-1)%5][i] + spectra[(tail-2)%5][i];
            logit += w[k++]*sum*(.22/3);
        }
        for (int i=0; i<C; i++) {
            double sum = 0, peak = 0;
            for (int j=0; j<5; j++) {
                double r = roots[(tail-j)%6][i];
                if (j<3) sum += r;
                peak = Math.max(peak, r);
            }
            logit += w[k+i]*sum*(.25/3) + w[k+C+i]*peak*.15;
        }
        return logit/10000;
    }
}
