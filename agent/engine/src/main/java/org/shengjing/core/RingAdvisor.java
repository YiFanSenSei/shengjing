package org.shengjing.core;

import java.util.Arrays;
import java.util.List;

/** Causal, per-stream corroboration. The new path never lowers the alarm or raises a knock score. */
public final class RingAdvisor {
    private static final int HOPS = 17, WIDTH = RingWeights.LABELS.length;
    private static final int[] COMPETING = {7, 8, 9, 10, 11, 14, 17, 18, 22, 23};
    private final float[][] history = new float[HOPS][WIDTH];
    private final double[] heads = new double[HOPS];
    private final boolean[] highMetal = new boolean[HOPS];
    private final int[] indices = new int[WIDTH];
    private final float[] peak = new float[WIDTH], sum = new float[WIDTH];
    private final ChimeContour contour = new ChimeContour();
    private int next, count;
    private long last = -1, windAt = -1, metalAt = -1;
    private int previousShape;
    private long corroboratedAt = -1;

    public enum Advice { NONE, TWO_NOTES, LONG_CHIME, MECHANICAL, CONFLICT;
        public boolean supportsBell() { return this == TWO_NOTES || this == LONG_CHIME || this == MECHANICAL; }
        public boolean apply(float[] scores) {
            if (!supportsBell() || !(scores[1] < Policy.THRESHOLD)) return false;
            scores[1] = Policy.THRESHOLD;
            return true;
        }
    }

    public RingAdvisor(String[] labels) {
        List<String> names = Arrays.asList(labels);
        for (int i=0; i<WIDTH; i++) indices[i] = names.indexOf(RingWeights.LABELS[i]);
    }
    public static String[] labels() { return RingWeights.LABELS.clone(); }

    public void reset() {
        count = next = 0;
        last = windAt = metalAt = -1;
        previousShape = 0;
        corroboratedAt = -1;
        contour.reset();
    }

    public Advice observe(float[] pcm, float[] raw, float[] embedding, long now) {
        if (raw == null || embedding == null || embedding.length != AcousticModel.DIMENSIONS ||
                pcm == null || pcm.length != 15600 || now < 0) return invalid();
        if (last >= 0 && (now - last < 125 || now - last > 375)) reset();
        float[] current = history[next];
        for (int i=0; i<WIDTH; i++) {
            int index = indices[i];
            if (index < 0 || index >= raw.length || !(raw[index] >= 0 && raw[index] <= 1)) return invalid();
            current[i] = raw[index];
        }
        double confidence = AcousticModel.bellConfidence(embedding);
        if (!Double.isFinite(confidence)) return invalid();
        int shape = contour.observe(pcm, now);
        return evaluate(current, shape, contour.metallic(), confidence, now);
    }

    private Advice invalid() {
        reset();
        return Advice.NONE;
    }

    private double sequenceScore() {
        double logit = RingWeights.BIAS;
        for (int i=0; i<WIDTH; i++) {
            logit += RingWeights.VALUES[i]*Math.sqrt(peak[i]);
            logit += RingWeights.VALUES[WIDTH+i]*Math.sqrt(sum[i]/5.0);
        }
        return 1.0/(1.0+Math.exp(-logit/10000));
    }

    /** Look over a longer interval for intermittent strikes and short falling notes. */
    private Advice secondary() {
        if (!contour.shortRing() && !contour.fallingPair()) return Advice.NONE;
        float[] recent = new float[WIDTH];
        int bells = 0, strikes = 0;
        double support = 0;
        for (int age=0; age<Math.min(9,count); age++) {
            int at = (next+HOPS-1-age)%HOPS;
            float[] r = history[at];
            if (Math.max(r[0],r[1]) >= .015f) bells++;
            if (r[10] >= .15f) strikes++;
            support = Math.max(support, heads[at]);
            for (int i=0; i<WIDTH; i++) recent[i] = Math.max(recent[i],r[i]);
        }
        float hint = Math.max(recent[0],recent[1]);
        if (bells < 2 || recent[22] >= .15f || recent[7] >= .25f) return Advice.NONE;
        if (contour.shortRing() && hint >= .06f && support >= .65 && strikes >= 2 &&
                recent[10] >= .40f && recent[2] >= .70f && recent[12] < .20f &&
                recent[9] >= .15f && recent[9] < .95f) return Advice.MECHANICAL;
        if (contour.fallingPair() && hint >= .1f && support >= .5 && recent[7] < .2f &&
                recent[10] < .4f && recent[9] < .4f && recent[23] < .2f &&
                recent[17] < .15f && recent[18] < .15f && sequenceScore() >= .48) return Advice.TWO_NOTES;
        return Advice.NONE;
    }

    private Advice evaluate(float[] current, int shape, boolean metallic, double head, long now) {
        boolean priorBell = count > 0 && history[(next+HOPS-1)%HOPS][0] >= .18f;
        // Do not turn an already recognized chime into a succession of artificial high scores.
        // Extending the bell hint here could consume the next, independent alarm.
        if (current[0] >= Policy.THRESHOLD || (priorBell && current[0] >= .18f) ||
                (current[0] >= .03f && current[0] > current[7] && head >= .935)) {
            corroboratedAt = now;
        }
        heads[next] = head;
        highMetal[next] = metallic;
        last = now;
        boolean stable = shape == previousShape;
        previousShape = shape;
        if (metallic) metalAt = now;
        if (current[18] >= .50f) windAt = now;
        next = (next+1)%HOPS;
        count = Math.min(count+1,HOPS);
        Arrays.fill(peak, 0);
        Arrays.fill(sum, 0);
        double bestHead = 0;
        float recentVeto = 0, bike = 0, ping = 0, beep = 0;
        int hints = 0;
        boolean metal = false;
        for (int age=0; age<count; age++) {
            int at = (next+HOPS-1-age)%HOPS;
            float[] r = history[at];
            bike = Math.max(bike, r[10]);
            beep = Math.max(beep, r[12]);
            ping = Math.max(ping, r[2]);
            if (age < 5) metal |= highMetal[at];
            if (age < 13) for (int i : COMPETING) recentVeto = Math.max(recentVeto, r[i]);
            if (age >= 5) continue;
            bestHead = Math.max(bestHead, heads[at]);
            if (Math.max(r[0],r[1]) >= .015f) hints++;
            for (int i=0; i<WIDTH; i++) {
                peak[i] = Math.max(peak[i], r[i]);
                sum[i] += r[i];
            }
        }
        // The clock label alone is unreliable for metallic door buzzers. Ask for clarification,
        // never assert a visitor from a bicycle bell. Sustained alarms can still resolve the ring.
        // A second burst during the same visit may be too short to reconstruct the whole strike.
        boolean recentMetal = metalAt >= 0 && now-metalAt < 10000;
        boolean repeatedBell = ping >= .06f && (bike >= .60f || (recentMetal && bike >= .25f));
        boolean ringingClock = current[7] >= Policy.THRESHOLD && current[9] >= .40f;
        boolean metallicClash = metal && bike >= .12f && ping >= .03f && !ringingClock;
        if (current[7] >= Policy.ENHANCED_THRESHOLD && beep < .20f && (metallicClash || repeatedBell)) {
            return Advice.CONFLICT;
        }
        // A gust can generate several separate note pairs after the wind chime is first recognized.
        if (windAt >= 0 && now-windAt < 10000) return Advice.NONE;
        if (corroboratedAt >= 0 && now-corroboratedAt < 5000) return Advice.NONE;
        Advice alternative = secondary();
        if (alternative != Advice.NONE) {
            corroboratedAt = now;
            return alternative;
        }
        // Require a stable pair, not the beginning of a multi-note melody.
        if (shape == 0 || !stable || hints < 2 || bestHead < .60 || recentVeto >= .4f) return Advice.NONE;
        for (int i : COMPETING) if (peak[i] >= .15f) return Advice.NONE;
        float tone = Math.max(peak[2], Math.max(peak[3],peak[4]));
        if (tone < .07f) return Advice.NONE;
        double p = sequenceScore();
        if (shape == 1 && p >= .65) {
            corroboratedAt = now;
            return Advice.TWO_NOTES;
        }
        if (shape == 2 && p >= .75 && tone >= .2f) {
            corroboratedAt = now;
            return Advice.LONG_CHIME;
        }
        return Advice.NONE;
    }
}
