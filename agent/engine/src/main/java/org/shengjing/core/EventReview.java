package org.shengjing.core;

/**
 * Joint acoustic review. Only learned, weak or absent suggestions can move.
 * No local enrollment or active visit is inferred from sound.
 */
final class EventReview {
    private final EventWindow window = new EventWindow();
    private final Impact15 impact = new Impact15();
    private final StreamGate stream = new StreamGate();
    private final float[] votes = new float[3];
    private int age;
    private long owner = -1;
    private boolean previousBell, previousClock;
    private int masking;
    // Indices in the pinned 521-label graph. Negative evidence only.
    // Voices, metallic bells, traffic, appliances, sirens and breaking glass.
    private static final int[] DISTRACTORS = {11, 13, 19, 20, 21, 22, 24, 196, 197, 198, 201,
            202, 302, 303, 304, 362, 376, 390, 391, 393, 394, 395, 396, 397, 435, 436, 437, 464};

    static boolean competing(float[] scene) {
        if (scene == null || scene.length != 521) return true;
        for (int i : DISTRACTORS) if (!(scene[i] < .12f)) return true;
        // Animal vocalizations, including birds and farm animals.
        for (int i = 67; i < 120; i++) if (!(scene[i] < .12f)) return true;
        return false;
    }
    private long last = -1;

    void reset() {
        window.reset();
        impact.reset();
        stream.reset();
        age = masking = 0;
        owner = last = -1;
        previousBell = previousClock = false;
    }

    RingAdvisor.Choice step(DuplexBell duplex, float[] peak, float[] raw, double knock,
                            boolean pair, RingAdvisor.Advice prior, boolean eligible,
                            long now, long focus, float[] scene, PulseBands spectrum, float[] pcm) {
        if (owner != focus || last < 0 || now-last < 125 || now-last > 375) reset();
        last = now;
        owner = focus;
        duplex.pool(window);
        age = Math.min(12, age+1);
        masking = competing(scene) ? 6 : Math.max(0, masking-1);
        RingAdvisor.Choice choice = decide(duplex.wave, duplex.general, window.scores, peak, raw, knock, pair, prior,
                age >= 5 && eligible, focus >= 0 && age >= 8);
        if (pcm != null) {
            boolean free = eligible && prior == RingAdvisor.Advice.NONE
                    && choice == RingAdvisor.Choice.KEEP && !pair;
            RingAdvisor.Choice extra = stream.observe(duplex, spectrum, peak, raw, knock, scene, age, free,
                    focus >= 0 && age >= 8);
            if (choice == RingAdvisor.Choice.KEEP && eligible && prior == RingAdvisor.Advice.NONE &&
                    impact.reject(pcm, age, raw, knock, duplex.wave[2], duplex.general[2],
                            window.scores[2], now, pair, stream.unlikelyKnock())) choice = RingAdvisor.Choice.REJECT_PAIR;
            if (extra != RingAdvisor.Choice.KEEP) return extra;
        }
        if (choice == RingAdvisor.Choice.KEEP || choice == RingAdvisor.Choice.REJECT_PAIR)
            return choice;
        if (masking > 0 || !spectrum.steadyTone()) return RingAdvisor.Choice.KEEP;
        return choice;
    }

    RingAdvisor.Choice decide(float[] wave, float[] general, float[] event, float[] peak,
                              float[] raw, double knock, boolean pair, RingAdvisor.Advice prior,
                              boolean eligible, boolean visit) {
        for (int i = 0; i < 3; i++) {
            // Weaken the spectral vote when both embedding heads strongly disagree with it.
            float w = Math.abs(general[i]-event[i]) < 2 && Math.abs(wave[i]-event[i]) > 5 ? .14f : .24f;
            votes[i] = w*wave[i] + (.6f-w)*general[i] + .4f*event[i];
            if (!Float.isFinite(votes[i])) {
                previousBell = previousClock = false;
                return RingAdvisor.Choice.KEEP;
            }
        }
        float bell = votes[0], clock = votes[1], impact = votes[2];
        boolean chime = bell > 0 && bell-Math.max(clock, impact) > 5;
        boolean alarm = clock > .5 && clock-Math.max(bell, impact) > 5;
        boolean sustained = chime && previousBell;
        boolean sustainedClock = alarm && previousClock;
        previousBell = chime;
        previousClock = alarm;
        if (!eligible || !Double.isFinite(knock) || prior != RingAdvisor.Advice.NONE ||
                raw[0] >= Policy.ENHANCED_THRESHOLD || knock >= .97 ||
                raw[1] >= .10f || raw[2] >= .12f || raw[5] >= .1f) return RingAdvisor.Choice.KEEP;

        boolean weakPair = pair && raw[0] < .08 && knock < .2 && wave[2] < -4
                && general[2] < -4 && impact < -9 && event[2] < -4;
        if (weakPair && peak[24] < .16)
            return RingAdvisor.Choice.REJECT_PAIR;
        if (pair) return RingAdvisor.Choice.KEEP;
        boolean phone = peak[9] > .6 || peak[11] > .45 || peak[14] > .3;
        boolean generic = peak[10] > .35 || peak[16] > .35 || peak[17] > .3 ||
                peak[18] > .18 || peak[20] > .55;
        boolean hasTone = Math.max(peak[0], peak[1]) > .01 || peak[2] > .06 ||
                peak[5] > .05 || peak[13] > .06 || peak[12] > .08;
        // Repeating telephone motifs and weak single beeps need more than the
        // two embedding projections. Preserve unambiguous ringtone evidence.
        boolean telephone = peak[9] >= .98 || peak[14] >= .95 ||
                (peak[9] > .8 && peak[11] > .45) || (peak[11] >= .7 && peak[8] > .5);
        boolean clearTone = peak[0] > .06 || peak[1] > .06 || peak[5] >= .08;
        boolean melodic = peak[19] >= .4 || peak[21] >= .12;
        if (chime && !telephone && peak[7] < .02 && peak[18] < .12 && event[0] > -.5 &&
                general[0] > -1.5 && peak[20] < .25 && peak[26] < .1 && peak[15] < .15 &&
                peak[13] < .5 && peak[10] < .12 && (!melodic || clearTone && peak[12] < .1 &&
                peak[19] < .4) && knock < .42) {
            float threshold = sustained ? .48f : 1.5f;
            if (!hasTone) threshold += .35f;
            if (phone || generic) threshold += .85f;
            // A percussive melody without a chime, or an isolated mechanical click,
            // cannot override strong contrary spectral evidence.
            if (!hasTone && peak[28] > .18 && wave[0] < 0) return RingAdvisor.Choice.KEEP;
            if (wave[0] < -4 && (!hasTone || melodic && peak[5] < .1)) return RingAdvisor.Choice.KEEP;
            if (phone && peak[9] > .8 && bell-clock < 11) return RingAdvisor.Choice.KEEP;
            if (bell > threshold) return RingAdvisor.Choice.BELL;
            if (visit && sustained && !generic && bell > threshold-.45f) return RingAdvisor.Choice.VISIT;
        }
        if (sustainedClock && !phone && !generic && peak[0] < .03 && peak[1] < .03 &&
                peak[7] >= .06 && event[1] > .6 && general[1] > 0 && clock > 1.6)
            return RingAdvisor.Choice.CLOCK;
        return RingAdvisor.Choice.KEEP;
    }
}
