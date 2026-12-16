package org.shengjing.core;

import java.util.Arrays;

/** A second chance for a weak or missing suggestion. Never override a prior positive. */
final class StreamGate {
    private final StreamStudent student = new StreamStudent();
    private final float[][] history = new float[10][6];
    private final float[] peak = new float[6];
    // Keep independent knock evidence for the whole pair, even if it preceded this frame.
    private final float[] impacts = new float[5];
    private int next;
    private float prior = Float.NEGATIVE_INFINITY;
    // YAMNet graph order. Block salient vocalizations, animals and traffic;
    // other plausible household sources raise the bar for unseen chimes.
    private static final int[] MASK = {11,13,19,20,21,22,24,302,304,312,341,390,393,394,395,396,397};
    private static final int[] OTHER = {196,197,198,201,202,133,358,362,367,371,376,408,435,464,391,337,317,318,313};

    void reset() {
        student.reset();
        prior = Float.NEGATIVE_INFINITY;
        Arrays.fill(impacts, 0);
        next = 0;
        for (float[] row : history) Arrays.fill(row, 0);
    }

    boolean unlikelyKnock() {
        for (float value : impacts) if (!(value < -4.5f)) return false;
        return true;
    }

    private static float highest(float[] x, int[] ids) {
        float p = 0;
        for (int i : ids) p = Math.max(p, x[i]);
        return p;
    }

    RingAdvisor.Choice observe(DuplexBell duplex, PulseBands spectrum, float[] cues,
                               float[] raw, double support, float[] scene, int age, boolean free, boolean visit) {
        if (scene == null || scene.length != 521) {
            reset();
            return RingAdvisor.Choice.KEEP;
        }
        duplex.project(student, spectrum.map);
        float[] row = history[next];
        next = (next+1)%history.length;
        row[0] = highest(scene,MASK);
        for (int i = 67; i < 120; i++) row[0] = Math.max(row[0], scene[i]);
        row[1] = highest(scene,OTHER);
        row[2] = Math.max(scene[382],scene[392]);
        row[3] = scene[0];
        row[4] = scene[400];
        row[5] = scene[389];
        Arrays.fill(peak,0);
        for (float[] recent : history)
            for (int i = 0; i < row.length; i++) peak[i] = Math.max(peak[i],recent[i]);
        float[] z = student.scores;
        impacts[next % impacts.length] = raw[0] >= .05f ? 0 : z[2];
        float current = z[0]+.3f*z[3]-.15f*Math.max(-3,Math.min(z[1],4));
        float score = Math.min(current,prior+1);
        prior = current;
        if (!free || age < 5 || !(support < .6) || raw[0] >= .15f ||
                !(z[0] > 0 && z[0]-z[1] > 4.5 && z[0]-z[2] > 3 && score > .60))
            return RingAdvisor.Choice.KEEP;
        float phone = Math.max(cues[9],cues[14]);
        float hint = Math.max(Math.max(cues[0],cues[1]),cues[5]);
        if (peak[0] >= .25 || peak[3] >= .78 || peak[4] >= .15 || peak[5] >= .05 ||
                cues[7] >= .10 || phone > .82 || cues[11] >= .75 || cues[19] > .68)
            return RingAdvisor.Choice.KEEP;
        boolean tone = spectrum.steadyTone();
        float limit;
        // A door intercom often shares tone labels with phones. Require temporal
        // evidence against an alarm, and exclude a dominant actual telephone.
        if (phone >= .1f && z[1] < -4 && cues[12] <= .36) {
            if (peak[1] > .5 && phone < .20) return RingAdvisor.Choice.KEEP;
            limit = z[3] > .35f && (phone > .18 || z[1] < -5) ? .80f : 2.35f;
            if (peak[2] > .65 || cues[19] > .52 || cues[11] > .57) limit += 1.3f;
        } else if (peak[2] >= .10 && peak[2] < .65 && phone < .10 && z[1] < -5 &&
                peak[0] < .15 && peak[1] < .3 && cues[19] < .3 && cues[12] < .25 &&
                z[3] > .7f && (tone || hint >= .06)) {
            // A brief buzzer can finish before the score peaks.
            limit = 1.55f;
        } else {
            if (peak[0] >= .12 || peak[1] >= .24 || cues[12] > .24 || cues[20] > .24 ||
                    cues[19] >= .24 || !tone) return RingAdvisor.Choice.KEEP;
            if (z[3] < .45f || peak[2] < .10 && hint < .05 && z[3] < 2) return RingAdvisor.Choice.KEEP;
            limit = hint >= .05 ? 1.9f : peak[2] >= .1 ? 2.35f : 3.45f;
        }
        if (score >= limit) return RingAdvisor.Choice.BELL;
        if (visit && score >= limit-.4f) return RingAdvisor.Choice.VISIT;
        return RingAdvisor.Choice.KEEP;
    }
}
