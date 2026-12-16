package org.shengjing.core;

import java.util.Arrays;

/**
 * Two independent, causal time-delay networks. New activations are computed
 * once, then reused at delays 1 and 2, and at delays 3 and 6. No lookahead.
 * Scores are logits for bell, clock and knock, not calibrated probabilities.
 */
final class DuplexBell {
    private static final float[][] WEIGHTS = DuplexWeights.DATA;

    private static final class Branch {
        final float[] input;
        private final int start;
        private final float[][] shortTerm, longTerm = new float[7][28];
        private final float[] hidden = new float[20];
        private int next;
        final float[] output = new float[3];

        Branch(int start, int width, int first) {
            this.start = start;
            input = new float[width];
            shortTerm = new float[3][first];
        }

        void reset() {
            next = 0;
            Arrays.fill(input, 0);
            Arrays.fill(output, 0);
            for (float[] row : shortTerm) Arrays.fill(row, 0);
            for (float[] row : longTerm) Arrays.fill(row, 0);
        }

        private static void add(float[] input, float[] y, float[] matrix, int offset) {
            int pos = offset;
            for (float value : input) {
                if (value != 0) {
                    for (int k = 0; k < y.length; k++) y[k] += value * matrix[pos+k];
                }
                pos += y.length;
            }
        }

        private static void positive(float[] y) {
            for (int i = 0; i < y.length; i++) y[i] = Math.max(0, y[i]);
        }

        private static void delay(float[][] history, int at, int lag, float[] y, int layer) {
            System.arraycopy(WEIGHTS[layer+1], 0, y, 0, y.length);
            for (int i = 0; i <= 2; i++) {
                float[] x = history[(at+history.length-i*lag)%history.length];
                add(x, y, WEIGHTS[layer], i*x.length*y.length);
            }
            positive(y);
        }

        void step() {
            float[] first = shortTerm[next%3];
            System.arraycopy(WEIGHTS[start+1], 0, first, 0, first.length);
            add(input, first, WEIGHTS[start], 0);
            positive(first);
            delay(shortTerm, next, 1, longTerm[next%7], start+2);
            delay(longTerm, next, 3, hidden, start+4);
            System.arraycopy(WEIGHTS[start+7], 0, output, 0, output.length);
            add(hidden, output, WEIGHTS[start+6], 0);
            next = (next+1)%21;
        }
    }

    private final Branch waveform = new Branch(2, 154, 40);
    private final Branch transfer = new Branch(10, 1056, 36);
    final float[] wave = waveform.output, general = transfer.output;
    private int frames;

    void reset() {
        frames = 0;
        waveform.reset();
        transfer.reset();
    }

    void observe(PulseBands bands, float[] embedding, float[] cues) {
        if (!bands.read(waveform.input)) {
            reset();
            return;
        }
        for (int i = 0; i < waveform.input.length; i++) {
            float value = (waveform.input[i]-WEIGHTS[0][i])*WEIGHTS[1][i];
            waveform.input[i] = Math.min(2.5f, Math.max(-2.5f, value));
        }
        double scale = 0;
        for (float v : embedding) scale += v*v;
        float factor = (float)(8/Math.max(1, Math.sqrt(scale)));
        for (int i = 0; i < 1024; i++) transfer.input[i] = embedding[i]*factor;
        for (int i = 0; i < 32; i++) transfer.input[1024+i] = (float)(4*Math.sqrt(cues[i]));
        waveform.step();
        transfer.step();
        frames = Math.min(12, frames+1);
    }

    void pool(EventWindow window) { window.step(transfer.input); }

    void project(StreamStudent student, FrequencyMap bands) { student.step(transfer.input, bands); }

    boolean accepts(float[] peak, boolean focus) {
        if (frames < 5 || peak[7] >= .32f || peak[18] >= .4f || peak[14] >= .55f ||
                peak[9] >= .75f || peak[17] >= .24f) return false;
        double score = fused(0);
        double margin = score - Math.max(fused(1), fused(2));
        if (!(margin > 6)) return false;
        float other = maximum(peak, OTHER);
        float phone = maximum(peak, CALL);
        if (other >= .60f || peak[13] >= .5f) return false;
        float hint = Math.max(peak[0], peak[1]);
        float tone = maximum(peak, TONE);
        // Alarm melodies can have both a bell attack and a digital beep.
        // Preserve the existing alarm path even if the two heads agree.
        if (peak[7] >= .06f && peak[12] >= .025f && hint >= .08f) return false;
        // The same pitch may be a clock or phone. A melody alone needs both
        // branches to agree, and an electromechanical buzz needs a quiet rival.
        if (wave[0] > 0 && peak[13] >= .12f && peak[12] < .15f && phone < .23f && other < .3f &&
                peak[10] < .25f && peak[19] < .35f && margin > 7 && score > (focus ? 1.75 : 2.25))
            return true;
        if (Math.max(tone, Math.max(hint, phone)) >= .01f &&
                peak[19] > .35f && peak[20] < .2f && peak[12] < .20f && peak[7] < .06f &&
                margin > 10 && score > (focus ? 2.35 : 3.) && wave[0] > 0 && general[0] > 0)
            return true;
        // Do not turn a generic bell, speech or a telephone into a doorbell
        // in the absence of corroborating chime evidence.
        if ((peak[20] >= .20f && hint <= .10f) || (peak[23] >= .22f && tone <= .1f) ||
                (phone >= .20f && hint <= .03f && tone <= .02f)) return false;
        boolean competing = peak[20] >= .20f || phone >= .24f || other >= .25f || peak[19] >= .4f;
        boolean cue = hint >= .015f || tone >= .02f;
        return cue && peak[20] < .4f && wave[0] > -1.8 && general[0] > -1.25 &&
                score > (competing ? 2.8 : 1.25) - (focus ? .55 : 0);
    }

    private static final int[] OTHER = {12,15,16,17,18,21,22,26,27,30,31};
    private static final int[] CALL = {8,9,11,14};
    private static final int[] TONE = {2,3,4,5,6,20};

    private static float maximum(float[] cues, int[] indices) {
        float value = 0;
        for (int i : indices) value = Math.max(value, cues[i]);
        return value;
    }

    private double fused(int task) {
        return .45*wave[task] + .55*general[task];
    }
}
