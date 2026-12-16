package org.shengjing.core;

import java.util.Arrays;
import java.util.List;

/** Causal, per-stream corroboration. Supplemental decisions never lower existing scores. */
public final class RingAdvisor {
    private static final int HOPS = 17, WIDTH = RingWeights.LABELS.length;
    // Do not let repeated fallback hits join separate visits into one.
    private static final long RECOVERY_GAP_MS = 2 * Policy.COOLDOWN_MS;
    private static final int[] COMPETING = {7, 8, 9, 10, 11, 14, 17, 18, 22, 23};
    private final float[][] history = new float[HOPS][WIDTH];
    private final double[] heads = new double[HOPS];
    private final double[] sequences = new double[HOPS];
    private final boolean resonance, wideband;
    private final double[] specialist;
    private final boolean[] highMetal = new boolean[HOPS];
    private final int[] indices = new int[WIDTH];
    private final float[] peak = new float[WIDTH], sum = new float[WIDTH];
    private final ChimeContour contour;
    private final BellSpectrum spectrum;
    private final RoomEvidence room;
    private final float[] roomPeak = new float[WIDTH];
    private final double[] spectralScores = new double[HOPS];
    private int next, count;
    private long last = -1, windAt = -1, metalAt = -1;
    private int previousShape;
    private long corroboratedAt = -1, recoveredAt = -1, temporalAt = -1;
    private final TemporalBell temporal;
    private final ResidenceBell residence;
    private final DuplexBell duplex;
    private EventReview reviewer;
    private final float[] reviewPeak = new float[WIDTH];
    private long decisionAt = -1;
    private final DeferredKnock pending = new DeferredKnock();
    private long duplexAt = -1;
    private long residenceAt = -1;
    private long visitAt = -1;
    private long focusId = -1;
    private int focusedFrames;
    private final boolean[] sustained = new boolean[HOPS];
    private long lastClock = -1;

    public enum Advice { NONE, TWO_NOTES, LONG_CHIME, MECHANICAL, CONFLICT, SPECIALIST, SPECTRUM, ROOM_BELL, ROOM_CLOCK;
        public boolean supportsBell() { return this == TWO_NOTES || this == LONG_CHIME || this == MECHANICAL || this == SPECIALIST || this == SPECTRUM || this == ROOM_BELL; }
        public boolean apply(float[] scores) {
            if (this == ROOM_CLOCK) {
                if (!(scores[2] < Policy.ENHANCED_THRESHOLD && scores[1] < .10f && scores[0] < Policy.ENHANCED_THRESHOLD))
                    return false;
                scores[2] = Policy.ENHANCED_THRESHOLD;
                return true;
            }
            if (!supportsBell() || !(scores[1] < Policy.THRESHOLD)) return false;
            scores[1] = Policy.THRESHOLD;
            return true;
        }
    }

    public RingAdvisor(String[] labels) {
        this(labels, false);
    }

    /** Research replay only. The default stays on Beta 2 until independent alarms pass. */
    public RingAdvisor(String[] labels, boolean resonance) {
        this(labels, resonance, false, false);
    }

    public static RingAdvisor wideband(String[] labels) {
        return new RingAdvisor(labels, false, true, false);
    }

    public static RingAdvisor specialist(String[] labels) {
        return new RingAdvisor(labels, false, true, true);
    }

    public static RingAdvisor spectral(String[] labels) {
        return new RingAdvisor(labels, false, true, true, new BellSpectrum(), null);
    }

    public static RingAdvisor room(String[] labels) {
        return new RingAdvisor(labels, false, true, true, new BellSpectrum(), new RoomEvidence());
    }

    private RingAdvisor(String[] labels, boolean resonance, boolean wideband, boolean learned) {
        this(labels, resonance, wideband, learned, null, null);
    }

    private RingAdvisor(String[] labels, boolean resonance, boolean wideband, boolean learned,
                        BellSpectrum spectrum, RoomEvidence room) {
        this.room = room;
        temporal = room == null ? null : new TemporalBell();
        residence = room == null ? null : new ResidenceBell();
        duplex = room == null ? null : new DuplexBell();
        this.spectrum = spectrum;
        contour = new ChimeContour(spectrum);
        specialist = learned ? new double[HOPS] : null;
        this.resonance = resonance;
        this.wideband = wideband;
        List<String> names = Arrays.asList(labels);
        for (int i=0; i<WIDTH; i++) indices[i] = names.indexOf(RingWeights.LABELS[i]);
    }
    public static String[] labels() { return RingWeights.LABELS.clone(); }

    public int[] pitches() { return contour.pitches(); }

    /** Recheck the just-observed advice without consuming a second window.
     * Never creates a bell or clock, or overrides evidence from another stage. */
    public Advice review(Advice observed) {
        if (room == null || count < 4 || observed != Advice.NONE) return observed;
        float[] current = history[(next+HOPS-1)%HOPS];
        return room.disputedTail(current[7], current[12]) ? Advice.CONFLICT : observed;
    }

    /** Last resort after review. Never extend an existing bell, compete with
     * a knock or change the history used by the primary detectors. */
    public Advice recover(Advice reviewed, boolean knock) {
        return recoverTemporal(recoverLegacy(reviewed, knock), knock);
    }

    /** Separate stage for exact RC7/8 playback on the same window. */
    public Advice recoverLegacy(Advice reviewed, boolean knock) {
        if (!eligible(reviewed, knock)) return reviewed;
        double support = 0;
        for (int age = 0; age < 5; age++) {
            support = Math.max(support, heads[(next + HOPS - 1 - age) % HOPS]);
        }
        if (!room.genericBell(peak, support)) return reviewed;
        recoveredAt = last;
        return Advice.ROOM_BELL;
    }

    private boolean eligible(Advice prior, boolean knock) {
        return prior == Advice.NONE && !knock && room != null && count >= 5 &&
                (lastClock < 0 || last - lastClock > 5000) &&
                (windAt < 0 || last - windAt >= 10000) &&
                (corroboratedAt < 0 || last - corroboratedAt >= RECOVERY_GAP_MS) &&
                (recoveredAt < 0 || last - recoveredAt >= RECOVERY_GAP_MS);
    }

    /** Accept only the result of recoverLegacy for the current frame.
     * Keep a separate cooldown so a supplemental decision cannot change
     * what the legacy detectors would produce on any later window. */
    public Advice recoverTemporal(Advice prior, boolean knock) {
        if (!eligible(prior, knock) || (temporalAt >= 0 && last - temporalAt < RECOVERY_GAP_MS))
            return prior;
        double support = 0;
        boolean tone = false;
        int hints = 0;
        for (int age = 0; age < 5; age++) {
            int i = (next + HOPS - 1 - age) % HOPS;
            support = Math.max(support, heads[i]);
            tone |= sustained[i];
            if (Math.max(history[i][0], history[i][1]) >= .01f) hints++;
        }
        if (!temporal.accepts(peak, history, heads, next, count, hints, support, room, tone)) return prior;
        temporalAt = last;
        return Advice.ROOM_BELL;
    }

    /** Apply once per observation, instead of recover(), after reviewing the frame. */
    public Advice recoverResidence(Advice reviewed, boolean knock) {
        return supplementResidence(recover(reviewed, knock), knock);
    }

    /** The replay path supplies the already evaluated legacy result to avoid a second recovery. */
    public Advice supplementResidence(Advice prior, boolean knock) {
        if (!eligible(prior, knock) || (temporalAt >= 0 && last - temporalAt < RECOVERY_GAP_MS) ||
                (residenceAt >= 0 && last - residenceAt < RECOVERY_GAP_MS) ||
                !residence.accepts(peak, room)) return prior;
        residenceAt = last;
        return Advice.ROOM_BELL;
    }

    /** Run after recoverResidence. This state never changes the older models' cooldowns. */
    public Advice refine(Advice prior, boolean knock) {
        if (!eligible(prior, knock) || !acceptDuplex(false)) return prior;
        duplexAt = last;
        return Advice.ROOM_BELL;
    }

    /** Called only with a live, warmed-up visit and the result of supplementVisit. */
    public Advice refineVisit(Advice prior, boolean knock) {
        if (focusedFrames < 5 || focusId < 0 || !eligible(prior, knock) ||
                (visitAt >= 0 && last-visitAt < RECOVERY_GAP_MS) || !acceptDuplex(true)) return prior;
        visitAt = last;
        return Advice.ROOM_BELL;
    }

    private boolean acceptDuplex(boolean focus) {
        return (duplexAt < 0 || last-duplexAt >= RECOVERY_GAP_MS) &&
                (temporalAt < 0 || last-temporalAt >= RECOVERY_GAP_MS) &&
                (residenceAt < 0 || last-residenceAt >= RECOVERY_GAP_MS) &&
                duplex.accepts(peak, focus);
    }

    /** Review only a weak double impact. Do not carry a held pair across a task change. */
    public boolean reviewPair(KnockContext context, boolean pair, boolean veto, float[] raw,
                              double support, long at, long focus, boolean ring) {
        if (duplex == null) return pair;
        return pending.review(pair, veto, raw, support, context.cluttered(at),
                duplex.wave[2], duplex.general[2], at, focus, ring);
    }

    /** Only while explicitly awaiting a visitor. Supply this observation's
     * recoverResidence result. Its cooldown cannot mute ordinary recognition. */
    public Advice supplementVisit(Advice prior, boolean knock) {
        if (!eligible(prior, knock) || (temporalAt >= 0 && last - temporalAt < RECOVERY_GAP_MS) ||
                (residenceAt >= 0 && last - residenceAt < RECOVERY_GAP_MS) ||
                (visitAt >= 0 && last - visitAt < RECOVERY_GAP_MS) ||
                !residence.awaited(peak, room)) return prior;
        visitAt = last;
        return Advice.ROOM_BELL;
    }

    /** Called once per captured frame. Do not reuse another task's extra cooldown
     * or let a newly started visit take ownership of its predecessor's evidence. */
    public boolean focusReady(long id) {
        if (id < 0 || focusId != id) {
            visitAt = -1;
            focusId = id;
            focusedFrames = 0;
        }
        if (id >= 0 && focusedFrames < 5) focusedFrames++;
        return focusedFrames >= 5;
    }

    public enum Choice { KEEP, REJECT_PAIR, BELL, CLOCK, VISIT }

    /** Call at most once per valid dual-head observation, after pair verification. */
    public Choice choose(Advice prior, float[] raw, double knock, boolean pair, long now, long focus,
                         float[] scene) {
        return choose(prior, raw, knock, pair, now, focus, scene, null);
    }

    /** Live stream path. PCM is consumed synchronously for impact verification only. */
    public Choice choose(Advice prior, float[] raw, double knock, boolean pair, long now, long focus,
                         float[] scene, float[] pcm) {
        if (duplex == null || raw == null || raw.length != 6 || now < 0 || last != now) {
            if (reviewer != null) reviewer.reset();
            return Choice.KEEP;
        }
        if (reviewer == null) reviewer = new EventReview();
        boolean available = eligible(prior, false) &&
                (decisionAt < 0 || now-decisionAt >= RECOVERY_GAP_MS) &&
                (temporalAt < 0 || now-temporalAt >= RECOVERY_GAP_MS) &&
                (duplexAt < 0 || now-duplexAt >= RECOVERY_GAP_MS) &&
                (residenceAt < 0 || now-residenceAt >= RECOVERY_GAP_MS);
        // Check the full recent episode, not just the peak from the last five hops.
        Arrays.fill(reviewPeak, 0);
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < WIDTH; j++) reviewPeak[j] = Math.max(reviewPeak[j], history[i][j]);
        }
        Choice result = reviewer.step(duplex, reviewPeak, raw, knock, pair, prior, available, now, focus,
                scene, spectrum.pulse, pcm);
        if (result == Choice.BELL || result == Choice.CLOCK) decisionAt = now;
        if (result == Choice.VISIT) {
            if (visitAt >= 0 && now-visitAt < RECOVERY_GAP_MS) return Choice.KEEP;
            visitAt = now;
        }
        return result;
    }

    public void reset() {
        if (reviewer != null) reviewer.reset();
        decisionAt = -1;
        count = next = 0;
        last = windAt = metalAt = -1;
        previousShape = 0;
        corroboratedAt = recoveredAt = temporalAt = lastClock = -1;
        contour.reset();
        if (room != null) room.reset();
        if (residence != null) residence.reset();
        if (duplex != null) duplex.reset();
        pending.reset();
        duplexAt = -1;
        residenceAt = -1;
        visitAt = -1;
        focusId = -1;
        focusedFrames = 0;
    }

    public Advice observe(float[] pcm, float[] raw, float[] embedding, long now) {
        return observe(pcm, raw, embedding, now, null);
    }

    /** Reuse the validated capture-worker projection, including its exact embedding. */
    public Advice observeProjected(float[] pcm, float[] raw, AcousticModel.Projection projection, long now) {
        if (projection == null) return invalid();
        return observe(pcm, raw, projection.embedding, now, projection);
    }

    private Advice observe(float[] pcm, float[] raw, float[] embedding, long now, AcousticModel.Projection projection) {
        if (raw == null || embedding == null || embedding.length != AcousticModel.DIMENSIONS ||
                pcm == null || pcm.length != 15600 || now < 0) return invalid();
        if (last >= 0 && (now - last < 125 || now - last > 375)) reset();
        float[] current = history[next];
        for (int i=0; i<WIDTH; i++) {
            int index = indices[i];
            if (index < 0 || index >= raw.length || !(raw[index] >= 0 && raw[index] <= 1)) return invalid();
            current[i] = raw[index];
        }
        double confidence = projection == null ? AcousticModel.bellConfidence(embedding) : projection.bell;
        if (!Double.isFinite(confidence)) return invalid();
        if (specialist != null) specialist[next] = projection(embedding);
        if (room != null) room.append(embedding);
        int shape = contour.observe(pcm, now);
        if (spectrum != null) spectralScores[next] = spectrum.score();
        if (residence != null) residence.append(pcm, embedding, current, spectrum);
        if (duplex != null) duplex.observe(spectrum.pulse, embedding, current);
        return evaluate(current, shape, contour.metallic(), confidence, now);
    }

    private static double projection(float[] embedding) {
        // Already range-checked by bellConfidence. Only the projection is
        // retained. Averaging projections equals projecting the rolling mean.
        double dot = 0, energy = 0;
        for (int i = 0; i < embedding.length; i++) {
            double value = embedding[i];
            energy += value * value;
            dot += value * SpecialistWeights.VALUES[i];
        }
        return energy == 0 ? 0 : dot / Math.sqrt(energy);
    }

    /** Require two weak hints plus support from both transfer models.
     * Check competing sounds over a longer span than the learned projection. */
    private boolean corroborates(double bestHead, int hints) {
        if (count < 3 || hints < 2 || bestHead < .50) return false;
        float bell = Math.max(peak[0],peak[1]);
        if (bell < .05f || peak[1] < .03f) return false;
        double sum = 0;
        float music = 0;
        for (int age = 0; age < Math.min(count, 9); age++) {
            int at = (next+HOPS-1-age)%HOPS;
            if (age < 3) sum += specialist[at];
            float[] r = history[at];
            // Alarm clock, alarm, telephone, ringtone, beep and telephone bell.
            if (r[7]>=.15f || r[8]>=.15f || r[9]>=.15f || r[11]>=.15f ||
                    r[12]>=.10f || r[14]>=.15f) return false;
            // Other bells, clock, speech, percussive instruments and glass.
            if (r[17]>=.15f || r[18]>=.15f || r[20]>=.40f || r[22]>=.10f || r[23]>=.10f ||
                    r[3]>=.25f || r[4]>=.25f || r[21]>=.25f || r[27]>=.25f ||
                    r[15]>=.50f || r[25]>=.25f) return false;
            music = Math.max(music, r[19]);
        }
        if (music >= .30f && music >= bell) return false;
        double logit = (SpecialistWeights.BIAS + sum/3) / 10000;
        return 1.0/(1.0 + Math.exp(-logit)) >= .72;
    }

    // The spectrum score can corroborate a weak bell, but high spectral
    // confidence alone is insufficient: instruments can produce similar notes.
    private boolean spectralBell(double head) {
        double score = spectralScores[(next+HOPS-1)%HOPS];
        float hint = Math.max(peak[0],peak[1]);
        if (score < .62 || head < .60 || hint < .015f) return false;
        int hints = 0;
        for (int age = 0; age < Math.min(count,9); age++) {
            float[] r = history[(next+HOPS-1-age)%HOPS];
            if (age < 5 && Math.max(r[0],r[1]) >= .01f) hints++;
            if (r[7]>=.25f || r[8]>=.25f || r[9]>=.25f || r[11]>=.25f || r[12]>=.25f ||
                    r[14]>=.25f || r[17]>=.15f || r[18]>=.15f || r[20]>=.50f || r[22]>=.25f || r[23]>=.10f)
                return false;
            if (r[10]>=.50f || r[15]>=.50f || r[25]>=.50f || r[3]>=.30f || r[4]>=.30f ||
                    r[21]>=.30f || r[27]>=.30f || r[19]>=.60f) return false;
        }
        if (score >= .90 && head >= .80 && hints >= 2) return true;
        return hints >= 4 && hint >= .05f && peak[2] >= .10f && peak[19] < .30f &&
                peak[20] < .40f && peak[12] < .15f && peak[28] < .15f;
    }

    // A borderline clock label with no corroborating alarm/beep evidence
    // stays audible to the policy as an unresolved ring, never a confirmed visit.
    private boolean disputedClock(float clock, double head) {
        if (clock < Policy.ENHANCED_THRESHOLD || clock >= Policy.THRESHOLD ||
                count < 5 || head < .60 || peak[8] >= .10f || peak[9] >= .15f ||
                peak[12] >= .10f || peak[13] >= .10f || peak[22] >= .10f ||
                peak[23] >= .10f || peak[7] >= Policy.THRESHOLD) return false;
        for (int age = 0; age < 5; age++) {
            if (spectralScores[(next+HOPS-1-age)%HOPS] >= .40) return true;
        }
        return false;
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

    /**
     * Reverberant mechanical bells may alternate between several overtones, so a
     * stable pitch contour is not always available. Look for repeated agreement
     * over at most two seconds, rejecting competing events across the same span.
     * Windows overlap: four hints do not mean four independent button presses.
     */
    private boolean resonantStrike() {
        int hints = 0, metallic = 0, clangs = 0;
        double support = 0, sequence = 0;
        float bell = 0, tone = 0, cowbell = 0;
        for (int age=0; age<Math.min(count, 9); age++) {
            int at = (next+HOPS-1-age)%HOPS;
            float[] r = history[at];
            // Alarm clock, alarm, telephone, ringtone, beep, telephone bell.
            if (r[7]>=.2f || r[8]>=.25f || r[9]>=.25f || r[11]>=.25f ||
                    r[12]>=.25f || r[14]>=.25f) return false;
            // Church bells, wind chimes, clocks and speech.
            if (r[17]>=.15f || r[18]>=.15f || r[22]>=.15f || r[23]>=.15f) return false;
            float hint = Math.max(r[0],r[1]);
            if (hint >= .03f) hints++;
            if (r[10] >= .25f) metallic++;
            if (r[15] >= .15f) clangs++;
            for (int j=2; j<=6; j++) tone = Math.max(tone,r[j]);
            bell = Math.max(bell,hint);
            cowbell = Math.max(cowbell,r[16]);
            support = Math.max(support,heads[at]);
            sequence = Math.max(sequence,sequences[at]);
        }
        if (hints<4 || bell<.04f || tone<.15f || support<.45) return false;
        return (metallic>=2 && sequence>=.55) ||
                (hints>=5 && clangs>=2 && cowbell>=.25f && sequence>=.50);
    }

    /** Correlate a falling strike or sustained tone with the preceding two seconds.
     * Two or more overlapping windows can support one strike, not several visits. */
    private Advice extended() {
        int shape = contour.extendedShape();
        if (shape == 0) return Advice.NONE;
        double head = 0, sequence = 0;
        int hints = 0;
        float bell = 0, tone = 0, bike = 0;
        for (int age=0; age<Math.min(count, 9); age++) {
            int at = (next+HOPS-1-age)%HOPS;
            float[] r = history[at];
            // Avoid confusing clocks, alarms, telephone bells or wind chimes with a visitor.
            if (r[7]>=.25f || r[8]>=.25f || r[9]>=.25f || r[11]>=.25f ||
                    r[12]>=.25f || r[14]>=.25f || r[17]>=.15f || r[18]>=.15f ||
                    r[22]>=.15f || r[23]>=.15f) return Advice.NONE;
            float hint = Math.max(r[0],r[1]);
            if (hint >= .015f) hints++;
            bell = Math.max(bell,hint);
            bike = Math.max(bike,r[10]);
            for (int j=2; j<=6; j++) tone = Math.max(tone,r[j]);
            head = Math.max(head,heads[at]);
            sequence = Math.max(sequence,sequences[at]);
        }
        if (shape==1 && hints>=2 && bell>=.04f && head>=.55 && sequence>=.45 &&
                (tone>=.30f || bike>=.50f)) return Advice.TWO_NOTES;
        if (shape==2 && hints>=4 && bell>=.06f && head>=.45 && sequence>=.40 &&
                tone>=.20f) return Advice.LONG_CHIME;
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
        sustained[next] = shape == 2;
        highMetal[next] = metallic;
        last = now;
        boolean stable = shape == previousShape;
        previousShape = shape;
        if (metallic) metalAt = now;
        if (current[7] >= Policy.ENHANCED_THRESHOLD) lastClock = now;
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
        if (resonance || wideband) sequences[(next+HOPS-1)%HOPS] = sequenceScore();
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
        if (spectrum != null && disputedClock(current[7],bestHead)) return Advice.CONFLICT;
        Advice alternative = secondary();
        if (alternative == Advice.NONE && wideband && count>=2 && (lastClock<0 || now-lastClock>5000))
            alternative = extended();
        if (alternative != Advice.NONE) {
            corroboratedAt = now;
            return alternative;
        }
        // Do not convert a pending clock conflict into a new alert via the more
        // permissive metallic path. Give clear clock evidence time to resolve it.
        if (resonance && count>=4 && (lastClock<0 || now-lastClock>5000) && resonantStrike()) {
            corroboratedAt = now;
            return Advice.MECHANICAL;
        }
        if (specialist != null && (lastClock < 0 || now-lastClock > 5000) && corroborates(bestHead, hints)) {
            corroboratedAt = now;
            return Advice.SPECIALIST;
        }
        if (spectrum != null && (lastClock < 0 || now-lastClock > 5000) && spectralBell(bestHead)) {
            corroboratedAt = now;
            return Advice.SPECTRUM;
        }
        if (room != null && count >= 5 && (lastClock < 0 || now-lastClock > 5000)) {
            Arrays.fill(roomPeak, 0);
            for (int age = 0; age < Math.min(count, 7); age++) {
                float[] r = history[(next+HOPS-1-age)%HOPS];
                for (int i=0; i<WIDTH; i++) roomPeak[i] = Math.max(roomPeak[i], r[i]);
            }
            if (room.bell(roomPeak)) {
                corroboratedAt = now;
                return Advice.ROOM_BELL;
            }
            if (room.clock(roomPeak)) return Advice.ROOM_CLOCK;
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
