package org.shengjing.core;

/** Two causal projections of the same phone embedding. Keeps five scalar
 * observations per projection, never PCM or training examples. */
final class RoomEvidence {
    private static final int LONG = 5, SHORT = 3;
    private final double[][] dots = new double[5][LONG];
    private int next;
    private boolean priorAlarm;
    double shortBell, longBell, shortClock, longClock;
    private boolean repeatedClock;

    void reset() {
        next = 0;
        for (double[] row : dots) java.util.Arrays.fill(row, 0);
        priorAlarm = repeatedClock = false;
        shortBell = longBell = shortClock = longClock = 0;
    }

    // RingAdvisor already checked range and length. Average projections,
    // equivalent to projecting the window means used in training.
    void append(float[] embedding) {
        double norm = 0, sum = 0, bell = 0, clock = 0, rootBell = 0, rootClock = 0, contrast = 0;
        for (int i = 0; i < embedding.length; i++) {
            double value = embedding[i];
            double root = Math.sqrt(value);
            norm += value * value;
            sum += value;
            bell += value * RoomWeights.DOORBELL3[i];
            clock += value * RoomWeights.ALARM3[i];
            rootBell += root * RoomWeights.DOORBELL5[i];
            rootClock += root * RoomWeights.ALARM5[i];
            contrast += root * ContrastWeights.VALUES[i];
        }
        norm = Math.max(1, Math.sqrt(norm));
        double rootNorm = Math.max(1, Math.sqrt(sum));
        dots[0][next] = bell / norm;
        dots[1][next] = clock / norm;
        dots[2][next] = rootBell / rootNorm;
        dots[3][next] = rootClock / rootNorm;
        dots[4][next] = contrast / rootNorm;
        next = (next + 1) % LONG;
        shortBell = score(0, SHORT, RoomWeights.DOORBELL3_BIAS) / 2;
        shortClock = score(1, SHORT, RoomWeights.ALARM3_BIAS);
        longBell = score(2, LONG, RoomWeights.DOORBELL5_BIAS) / 2;
        longClock = score(3, LONG, RoomWeights.ALARM5_BIAS);
        boolean strong = Math.min(shortClock, longClock) >= 2.5 && Math.max(shortBell, longBell) < -2;
        repeatedClock = strong && priorAlarm;
        priorAlarm = strong;
    }

    private double score(int row, int size, int bias) {
        double sum = 0;
        for (int i=1; i<=size; i++) sum += dots[row][(next+LONG-i)%LONG];
        return (bias + sum/size) / 10000;
    }

    double contrast() {
        return score(4, 4, ContrastWeights.BIAS);
    }

    // A fading chime can briefly look like an alarm. Do not question a
    // clear clock, an electronic beep or a rising doorbell projection.
    boolean disputedTail(float alarm, float beep) {
        if (!(alarm >= Policy.ENHANCED_THRESHOLD && alarm < Policy.THRESHOLD && beep < .10f)) return false;
        double recent = contrast();
        return recent >= .85 && score(4, 1, ContrastWeights.BIAS) < recent;
    }

    // Input is the seven most recent windows' peak YAMNet cues in RingWeights order.
    boolean bell(float[] p) {
        if (shortBell < 1 || longBell < .75 || Math.max(shortClock,longClock) >= -1) return false;
        if (p[7]>=.20f || p[8]>=.20f || p[9]>=.20f || p[11]>=.20f || p[12]>=.20f ||
                p[14]>=.20f || p[17]>=.20f || p[18]>=.20f || p[22]>=.20f || p[23]>=.20f) return false;
        // A short strike still needs an explicit chime hint. A cluster of
        // hanging bells may lack it but must show both a bell and a jingle.
        boolean strike = longBell >= 1 && p[2]>=.40f && p[20]>.20f &&
                Math.max(p[0],p[1])>=.01f && p[19]<.90f;
        boolean jingle = p[20]>.50f && p[26]>.10f && p[19]<.65f;
        return strike || jingle;
    }

    // Five-window peak. Only consider generic bells that the two specific
    // labels missed. Ordinary chimes still go through the existing detectors.
    boolean genericBell(float[] p, double head) {
        if (p[20] < .10f || Math.max(p[0], p[1]) >= .03f || head < .50) return false;
        // An isolated generic Bell is too broad. Require a chime or jingle.
        if (Math.max(p[5], p[26]) < .10f) return false;
        if (Math.min(shortBell, longBell) < .25 || Math.max(shortClock, longClock) >= -2 ||
                contrast() < 2) return false;
        // Veto clock, bicycle, clanging/cow/church bells, wind chimes,
        // dominant music and competing speech, telephone or alarm sounds.
        return p[7] < .10f && p[10] < .50f && p[15] < .10f && p[16] < .10f &&
                p[17] < .10f && p[18] < .20f && p[19] < .70f &&
                p[8] < .35f && p[9] < .35f && p[11] < .35f && p[12] < .35f &&
                p[14] < .35f && p[22] < .35f && p[23] < .35f;
    }

    boolean clock(float[] p) {
        if (Math.max(p[0],p[1]) >= .10f || p[7]>=Policy.ENHANCED_THRESHOLD ||
                p[9]>=.25f || p[10]>=.25f || p[11]>=.25f || p[14]>=.25f ||
                p[20]>=.20f || p[23]>=.25f) return false;
        if (repeatedClock) return true;
        return Math.min(shortClock,longClock)>-.5 && Math.max(shortBell,longBell)<-1 &&
                p[7]>=.25f && p[12]>.40f;
    }
}
