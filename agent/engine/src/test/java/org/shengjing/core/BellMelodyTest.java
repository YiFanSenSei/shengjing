package org.shengjing.core;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.shengjing.core.BellMelody.Track;
import org.shengjing.core.RingAdvisor.Advice;

/** Synthetic 16 kHz audio and hand-written pitch timelines. No model files or microphone. */
public final class BellMelodyTest {
    private static int checks;
    private static final int WINDOW = 19, BLOCK = 800, HOP = 5;
    private static final String PAIR = "v1,64,0,0,0,48,6,6,0";

    private static void check(boolean condition, String reason) {
        checks++;
        if (!condition) throw new AssertionError(reason);
    }

    // Alternating FFT bin and number of 50 ms blocks. Pad to a whole stream of hops.
    private static int[] bins(int... runs) {
        int length = 0;
        for (int i = 1; i < runs.length; i += 2) length += runs[i];
        int[] out = new int[WINDOW + HOP * ((Math.max(0, length - WINDOW) + HOP - 1) / HOP)];
        int at = 0;
        for (int i = 0; i < runs.length; i += 2) {
            Arrays.fill(out, at, at + runs[i + 1], runs[i]);
            at += runs[i + 1];
        }
        return out;
    }

    private static int push(Track track, BellMelody model, int... runs) {
        int[] stream = bins(runs);
        int hits = 0;
        for (int i = 0; i + WINDOW <= stream.length; i += HOP) {
            if (track.add(1000 + 50L * i, Arrays.copyOfRange(stream, i, i + WINDOW), model)) hits++;
        }
        return hits;
    }

    private static Track capture(int... runs) {
        Track track = new Track();
        check(push(track, null, runs) == 0, "enrollment cannot publish a hit");
        return track;
    }

    private static int[] song(int offset, int transposition) {
        return new int[]{0, offset, 64 + transposition, 8, 0, 4, 48 + transposition, 8,
                0, 6, 80 + transposition, 8, 0, 19};
    }

    private static int chord(int dominant, int secondary) {
        return dominant | (secondary << 9);
    }

    // Keep 400 leading samples. Detector windows end every 4000 samples, not every 15600.
    private static float[] tones(double amplitude, int delay, int... runs) {
        int[] notes = bins(runs);
        float[] pcm = new float[400 + notes.length * BLOCK];
        for (int t = 400 + delay; t < pcm.length; t++) {
            int frame = notes[(t - 400 - delay) / BLOCK];
            double phase = 2 * Math.PI * t / 1024;
            pcm[t] = (float) (amplitude * (Math.sin(phase * (frame & 511))
                    + .65 * Math.sin(phase * (frame >>> 9))));
        }
        return pcm;
    }

    private static int synth(Track track, BellMelody model, double amplitude, int delay, int... runs) {
        float[] pcm = tones(amplitude, delay, runs);
        ChimeContour contour = new ChimeContour();
        int hits = 0;
        for (int end = 15600; end <= pcm.length; end += BLOCK * HOP) {
            long time = 1000 + (end - 15600) / 16;
            contour.observe(Arrays.copyOfRange(pcm, end - 15600, end), time);
            if (track.add(time, contour.pitches(), model)) hits++;
        }
        return hits;
    }

    private static BellMelody learnAudio() {
        Track a = new Track(), b = new Track(), c = new Track();
        synth(a, null, .70, 0, song(2, -1));
        synth(b, null, .08, 97, song(6, 0));
        synth(c, null, .02, 211, song(9, 1));
        check(a.notes() == 3 && b.notes() == 3 && c.notes() == 3, "FFT captures three separate onsets");
        BellMelody melody = BellMelody.learn(a, b, c);
        check(melody != null && melody.size() == 3, "learn across changes in gain and onset");
        check(melody.pitch(0) == 64 && melody.pitch(1) == 48 && melody.pitch(2) == 80,
                "center pitch within one bin of all captures");
        a.reset();
        b.reset();
        c.reset();
        for (double gain : new double[]{.003, .07, .95}) {
            for (int delay : new int[]{0, 315, 627}) {
                check(synth(new Track(), melody, gain, delay, song(13, 0)) == 1,
                        "one hit across overlapping windows at gain " + gain + " and delay " + delay);
            }
        }
        check(synth(new Track(), melody, .4, 0, 80, 8, 0, 6, 48, 8, 0, 4, 64, 8) == 0,
                "same tones played backwards");
        check(synth(new Track(), melody, .2, 113, 64, 40, 0, 16) == 0, "continuous single tone");
        check(synth(new Track(), melody, .1, 73, 0, 52) == 0, "silence");
        return melody;
    }

    private static void rhythm(BellMelody model) {
        check(push(new Track(), model, 63, 8, 0, 5, 49, 8, 0, 4, 81, 8) == 1, "small drift");
        check(push(new Track(), model, song(1, 2)) == 0, "pitch outside the learned band");
        check(push(new Track(), model, 64, 8, 0, 23, 48, 8, 0, 6, 80, 8) == 0, "late second note");
        check(push(new Track(), model, 64, 6, 48, 8, 0, 6, 80, 8) == 0, "early second note");
        check(push(new Track(), model, 64, 4, 0, 8, 48, 8, 0, 6, 80, 8) == 0, "short first sustain");
        check(push(new Track(), model, 64, 8, 0, 4, 48, 8, 0, 6, 80, 3) == 0, "unstable ending");
        check(push(new Track(), model, 64, 8, 0, 4, 48, 8, 0, 6, 64, 8) == 0, "wrong last pitch");
        check(push(new Track(), model, 64, 8, 0, 4, 48, 8, 0, 6, 80, 8, 0, 10,
                64, 8, 0, 4, 48, 8, 0, 6, 80, 8) == 2, "a genuine second event may trigger again");
        BellMelody spaced = BellMelody.decode("v1,64,0,0,0,48,18,22,0");
        check(spaced != null && push(new Track(), spaced, 64, 6, 0, 2, 99, 4, 0, 8, 48, 6) == 1,
                "one brief distraction is allowed");
        check(push(new Track(), spaced, 64, 6, 0, 2, 99, 10, 0, 2, 48, 6) == 0,
                "sustained intervening tone cannot be skipped");
    }

    private static void enrollment() {
        Track a = capture(song(0, 0)), b = capture(song(1, 0));
        check(BellMelody.learn(a, b, null) == null, "missing capture");
        check(BellMelody.learn(a, b, a) == null, "same capture twice");
        check(BellMelody.learn(a, b, capture(80, 8, 48, 8, 64, 8)) == null, "no common ordered pair");
        check(BellMelody.learn(capture(64, 8, 0, 12, 64, 8), capture(64, 40), capture(64, 30)) == null,
                "repeating one tone cannot teach a melody");
        check(BellMelody.learn(capture(60, 8, 63, 8), capture(60, 8, 63, 8), capture(60, 8, 63, 8)) == null,
                "insufficient pitch separation");
        check(BellMelody.learn(capture(64, 8, 48, 7), capture(64, 8, 48, 7),
                capture(64, 8, 0, 25, 48, 7)) == null, "inconsistent tempo");
        check(capture(19, 11, 320, 11, -100, 8, Integer.MAX_VALUE, 10).notes() == 0, "bad bins");
        check(capture(20, 7, 319, 7).notes() == 2, "pitch endpoints");
        int[] runs = {40, 7, 60, 7, 80, 7, 100, 7, 120, 7, 140, 7};
        BellMelody five = BellMelody.learn(capture(runs), capture(runs), capture(runs));
        check(five != null && five.size() == 5 && BellMelody.decode(five.encode()) != null,
                "bounded five-note profile round trip");
    }

    private static void continuity() {
        BellMelody two = BellMelody.decode(PAIR);
        int[] start = bins(0, 13, 64, 6), finish = bins(0, 14, 48, 5);
        for (int gap : new int[]{124, 125, 250, 375, 376, 1200}) {
            Track t = new Track();
            check(!t.add(1000, start, two), "prefix alone");
            check(t.add(1000 + gap, finish, two) == (gap >= 125 && gap <= 375),
                    "gap boundary " + gap);
        }
        int[] phrase = bins(64, 6, 48, 7);
        Track stream = new Track();
        check(stream.add(1000, phrase, two), "both onsets in one window");
        check(!stream.add(1000, phrase, two) && !stream.add(990, phrase, two), "duplicate and late callback");
        check(!stream.add(1250, phrase, two) && stream.notes() == 2, "overlap is not new sound");
        stream.reset();
        stream.add(1000, start, two);
        check(!stream.add(950, bins(75, 19), two) && stream.add(1250, finish, two),
                "late callback cannot erase the current prefix");
        for (int[] damaged : new int[][]{null, new int[18], new int[20]}) {
            stream.reset();
            stream.add(1000, start, two);
            check(!stream.add(1250, damaged, two) && stream.notes() == 0, "malformed pitch window resets");
            check(!stream.add(1500, finish, two), "no stale notes after bad frame");
        }
        stream.reset();
        stream.add(1000, start, two);
        stream.reset();
        check(!stream.add(1250, finish, two), "explicit reset breaks the phrase");
        check(!stream.add(-1, phrase, two) && stream.notes() == 0, "negative timestamp");
        for (int i=0; i<50; i++) stream.add(1000 + 250L*i, bins(i%2 == 0 ? 30 : 90, 19), two);
        check(stream.notes() == 32, "rolling history is bounded");
        check(!stream.add(13500, bins(64, 19), two), "new prefix after rollover");
        check(stream.add(13750, bins(0, 14, 64, 1, 48, 4), two), "fresh phrase after rollover");
    }

    private static void snapshots() {
        ChimeContour c = new ChimeContour();
        check(c.pitches() == null, "nothing exposed before a valid window");
        float[] samples = new float[15600];
        for (int i = 0; i < samples.length; i++) samples[i] = (float) Math.sin(i * Math.PI / 8);
        c.observe(samples, 1000);
        int[] initial = c.pitches();
        check(initial.length == 19 && initial[18] == 64, "latest full blocks");
        Arrays.fill(initial, 0);
        check(c.pitches()[18] == 64, "caller cannot mutate worker history");
        int[] snapshot = c.pitches();
        c.observe(new float[15600], 1250);
        check(c.pitches()[13] == 64 && c.pitches()[14] == 0 && snapshot[18] == 64,
                "snapshot remains valid after worker advances five blocks");
        samples[15599] = Float.NaN;
        c.observe(samples, 1500);
        check(c.pitches() == null, "bad PCM clears pitch evidence");
        c.observe(new float[15600], 1750);
        check(Arrays.equals(c.pitches(), new int[19]), "no stale data on recovery");
        c.reset();
        check(c.pitches() == null, "stopping clears pitch output");
    }

    private static void storageAndConflicts(BellMelody melody) {
        BellMelody copy = BellMelody.decode(melody.encode());
        check(copy != null && copy.encode().equals(melody.encode()), "canonical profile round trip");
        check(push(new Track(), copy, song(5, 0)) == 1, "restored behavior");
        for (String bad : new String[]{null, "", "v2" + PAIR.substring(2), PAIR + ",", "v1,64,0,0,0",
                "v1,64,0,0,0,64,6,6,0", "v1,19,0,0,0,48,6,6,0", "v1,64,0,0,0,320,6,6,0",
                "v1,64,0,0,0,48,6,5,0", "v1,64,0,0,0,48,3,6,0", "v1,64,0,0,0,48,6,79,0",
                "v1,64,1,0,0,48,6,6,0", "v1,64,0,0,1,48,6,6,0", "v1,64,0,0,0,48,6,6,9",
                "v1,64,0,0,0,48,6,6,-1", "v1,64,0,0,0,48,foo,6,0", "9".repeat(81),
                PAIR + ",64,6,6,0,48,6,6,0,64,6,6,0,48,6,6,0"}) {
            check(BellMelody.decode(bad) == null, "corrupt profile " + bad);
        }
        float limit = Policy.ENHANCED_THRESHOLD;
        check(BellMelody.eligible(new float[]{0, 0, 0}, Advice.NONE), "clean competing evidence");
        check(!BellMelody.eligible(new float[]{limit, 0, 0}, Advice.NONE), "knock veto");
        check(!BellMelody.eligible(new float[]{0, 0, limit}, Advice.NONE), "alarm veto");
        for (Advice advice : new Advice[]{null, Advice.CONFLICT, Advice.ROOM_CLOCK})
            check(!BellMelody.eligible(new float[]{0, .15f, 0}, advice), "advisor veto " + advice);
        for (int j = 0; j < 3; j++) {
            for (float bad : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY, 1.1f}) {
                float[] scores = new float[3];
                scores[j] = bad;
                check(!BellMelody.eligible(scores, Advice.NONE), "invalid score at index " + j);
            }
        }
        check(!BellMelody.eligible(null, Advice.NONE) && !BellMelody.eligible(new float[2], Advice.NONE),
                "missing scores");
    }

    private static void independentStreams(BellMelody melody) {
        // One worker per stream. Only an immutable template is intentionally shared.
        CountDownLatch gate = new CountDownLatch(1);
        FutureTask<Integer> good = new FutureTask<>(() -> {
            gate.await();
            return synth(new Track(), melody, .03, 131, song(7, 0));
        });
        FutureTask<Integer> bad = new FutureTask<>(() -> {
            gate.await();
            return synth(new Track(), melody, .3, 131, 80, 8, 0, 6, 48, 8, 0, 4, 64, 8);
        });
        new Thread(good, "test-forward").start();
        new Thread(bad, "test-reverse").start();
        gate.countDown();
        try {
            check(good.get(10, TimeUnit.SECONDS) == 1 && bad.get(10, TimeUnit.SECONDS) == 0,
                    "independent concurrent streams");
        } catch (Exception error) {
            throw new AssertionError("Concurrent melody test failed", error);
        }
    }

    private static int[] layers(boolean pulsing, int shift, boolean flip) {
        int a = 64 + shift, b = 88 + shift;
        int together = flip ? chord(b, a) : chord(a, b);
        if (!pulsing) return new int[]{0, 4, a, 7, together, 14, 0, 20};
        return new int[]{0, 4, together, 2, a, 3, together, 2, a, 3,
                together, 2, a, 3, together, 2, a, 3, 0, 20};
    }

    private static void layeredAudio() {
        ChimeContour contour = new ChimeContour();
        contour.observe(tones(.3, 0, 64, 6, chord(64, 88), 6, chord(88, 64), 7), 1000);
        int[] pitch = contour.pitches();
        check(pitch[5] == 64, "single tone has no spurious harmonic");
        check(pitch[6] == chord(64, 88) && pitch[12] == chord(88, 64),
                "two independent FFT peaks, louder one occupies the lower nine bits");
        for (boolean pulse : new boolean[]{false, true}) {
            Track a = new Track(), b = new Track(), c = new Track();
            synth(a, null, .45, 0, layers(pulse, 0, false));
            synth(b, null, .08, 0, layers(pulse, 0, true));
            synth(c, null, .02, 0, layers(pulse, 0, false));
            BellMelody model = BellMelody.learn(a, b, c);
            check(model != null && model.layered() && model.pulsing() == pulse,
                    "learn a stable " + (pulse ? "pulse" : "join") + " from three recordings");
            check(model.size() == 2 && model.pitch(0) == 64 && model.pitch(1) == 88,
                    "retain the continuing note even when the other becomes louder");
            String form = (pulse ? "pulse1" : "join1") + ",64,88";
            check(form.equals(model.encode()), "canonical layered profile");
            BellMelody restored = BellMelody.decode(form);
            check(restored != null && restored.layered() && restored.pulsing() == pulse,
                    "restore the correct matching mode");
            for (int shift : new int[]{-1, 0, 1}) {
                int hits = synth(new Track(), restored, .18, 63, layers(pulse, shift, true));
                check(hits == (pulse || shift == 0 ? 1 : 0),
                        "pulse tolerates drift, join requires an exact extra tone: " + shift);
            }
            check(synth(new Track(), model, .2, 0, layers(pulse, 2, false)) == 0,
                    "out-of-band layers");
            check(synth(new Track(), model, .2, 0, layers(!pulse, 0, false)) == 0,
                    "different temporal pattern with the same two pitches");
            check(synth(new Track(), model, .2, 0, 64, 9, 88, 20) == 0, "successive notes do not overlap");
            check(synth(new Track(), model, .2, 0, chord(64, 88), 42) == 0, "unchanging chord");
            check(synth(new Track(), model, .2, 0, 88, 8, chord(88, 64), 14) == 0,
                    "reversed lead tone");
            check(synth(new Track(), model, .2, 0, 64, 8, chord(64, 128), 14) == 0, "octave overtone");
        }
        check(push(new Track(), BellMelody.decode(PAIR), chord(64, 96), 6, chord(48, 96), 7) == 1,
                "ordinary pitch sequence reads only dominant bits");
        int[] join = layers(false, 0, false);
        check(BellMelody.learn(capture(join), capture(join), capture(64, 25)) == null,
                "third recording must contain a compatible overlap too");
        check(BellMelody.learn(capture(join), capture(join), capture(layers(true, 0, false))) == null,
                "all three captures must agree on the transition");
        Track[] samples = {capture(layers(true, -1, false)), capture(layers(true, 0, false)),
                capture(layers(true, 1, false))};
        for (int first = 0; first < 3; first++) {
            for (int next = 0; next < 3; next++) {
                if (first == next) continue;
                BellMelody learned = BellMelody.learn(samples[first], samples[next], samples[3-first-next]);
                check(learned != null && "pulse1,64,88".equals(learned.encode()),
                        "all six capture orders must agree on the common pulse center");
            }
        }
    }

    private static boolean twenty(BellLayers pattern, int... runs) {
        BellLayers.Stream stream = new BellLayers.Stream();
        int[] frames = bins(runs);
        for (int i = 0; i < 19; i++) if (stream.add(frames[i], pattern)) {
            throw new AssertionError("layered evidence requires one full second");
        }
        return stream.add(frames[19], pattern);
    }

    private static void layeredBounds() {
        int a = 64, both = chord(88, 64);
        BellLayers join = BellLayers.create(a, 88, false), pulse = BellLayers.create(a, 88, true);
        check(twenty(join, a, 4, 0, 2, both, 8, a, 3, 0, 3), "minimum lead, overlap and presence");
        check(!twenty(join, a, 4, 0, 2, both, 8, a, 2, 0, 4), "only fourteen blocks of main tone");
        check(!twenty(join, a, 3, 0, 3, both, 14), "insufficient lead");
        check(!twenty(join, a, 6, both, 7, a, 7), "insufficient overlap");
        check(twenty(join, a, 6, both, 4, chord(a, 89), 4, a, 6), "four exact extra-tone blocks");
        check(!twenty(join, a, 6, both, 3, chord(a, 89), 5, a, 6), "three exact blocks are insufficient");
        check(twenty(pulse, both, 2, a, 2, both, 2, a, 2, both, 1, a, 2, both, 1, a, 8),
                "four pulses with six shared blocks");
        check(!twenty(pulse, both, 2, a, 2, both, 1, a, 2, both, 1, a, 2, both, 1, a, 9),
                "four pulses but not enough shared blocks");
        check(!twenty(pulse, both, 3, a, 2, both, 3, a, 2, both, 4, a, 6), "only three pulses");
        check(twenty(pulse, both, 4, a, 1, both, 4, a, 1, both, 4, a, 1, both, 4, a, 1),
                "sixteen shared blocks are allowed");
        check(!twenty(pulse, both, 4, a, 1, both, 4, a, 1, both, 4, a, 1, both, 5),
                "seventeen shared blocks are too continuous");
        BellMelody model = BellMelody.decode("join1,64,88");
        Track stream = new Track();
        check(!stream.add(1000, bins(a, 6, both, 13), model), "only nineteen blocks");
        check(!stream.add(1000, bins(both, 19), model), "duplicate does not supply the twentieth block");
        check(stream.add(1250, bins(both, 19), model), "twentieth block across windows");
        check(!stream.add(1500, bins(both, 19), model), "no duplicate over a continuous chord");
        stream.reset();
        stream.add(1000, bins(a, 6, both, 13), model);
        check(!stream.add(1500, bins(both, 19), model), "stream interruption clears layer history");
        check(push(new Track(), model, 0, 93, a, 7, both, 16, 0, 30, a, 7, both, 16) == 2,
                "ring buffer rollover and rearming after silence");
        check(BellMelody.decode("join1,50,90") != null && BellMelody.decode("pulse1,28,24") != null,
                "pitch ratio and minimum separation boundaries");
        for (String invalid : new String[]{"join1,64", "join1,64,88,1", "join2,64,88", "pulse1,NaN,80",
                "pulse1,64,64", "join1,64,67", "pulse1,23,32", "join1,240,320", "join1,50,91"}) {
            check(BellMelody.decode(invalid) == null, "malformed layered profile " + invalid);
        }
    }

    private static final int[] MELODY = {64, 84, 44, 108, 32, 56};

    // Single 50 ms strikes, separated by 100 ms of silence, with arbitrary lead-in.
    private static int[] phrase(int length, int lead, int shift) {
        int[] runs = new int[2 + 4 * length];
        runs[1] = lead;
        for (int i = 0; i < length; i++) {
            runs[2 + 4*i] = MELODY[i] + shift;
            runs[3 + 4*i] = 1;
            runs[5 + 4*i] = 2;
        }
        return runs;
    }

    private static BellMelody repeated(int... runs) {
        return BellMelody.learn(capture(runs), capture(runs), capture(runs));
    }

    private static void shortAudio() {
        for (int n = 4; n <= 6; n++) {
            Track a = new Track(), b = new Track(), c = new Track();
            synth(a, null, .60, 0, phrase(n, 0, 0));
            synth(b, null, .09, 0, phrase(n, 8, 0));
            synth(c, null, .012, 0, phrase(n, 23, 0));
            check(a.audible() && a.notes() == 0 && b.notes() == 0 && c.notes() == 0,
                    "short strikes are audible without any sustained note");
            check(BellMelody.learn(a, b, c, false) == null, "short matching is disabled in the ablation");
            BellMelody model = BellMelody.learn(a, b, c);
            check(model != null && model.shortNotes() && model.size() == n &&
                    !model.layered() && !model.pulsing(), "learn " + n + " short strikes");
            for (int i = 0; i < n; i++) check(model.pitch(i) == MELODY[i], "preserve landmark order");
            String storage = model.encode();
            BellMelody restored = BellMelody.decode(storage);
            check(storage.startsWith("short1,") && restored != null && restored.shortNotes() &&
                    restored.size() == n && storage.equals(restored.encode()), "round trip of " + n + " notes");
            check(synth(new Track(), restored, .04, 31, phrase(n, 14, 0)) == 1,
                    "one audio hit across a detector boundary");
            check(push(new Track(), restored, phrase(n, 95, 1)) == 1,
                    "after buffer rollover and one bin of pitch shift");
            check(push(new Track(), restored, phrase(n, 0, 2)) == 0, "all landmarks out of pitch range");
            check(push(new Track(), restored, phrase(n-1, 0, 0)) == 0, "missing final strike");
            check(synth(new Track(), restored, .2, 0, 56, 1, 0, 2, 32, 1, 0, 2, 108, 1, 0, 2,
                    44, 1, 0, 2, 84, 1, 0, 2, 64, 1) == 0, "reverse sequence rejected");
        }
    }

    private static void shortTiming() {
        BellMelody four = repeated(phrase(4, 0, 0));
        check(push(new Track(), four, 64, 1, 0, 1, 84, 1, 0, 3, 44, 1, 0, 1, 108, 1) == 1,
                "50 ms timing drift in both directions");
        check(push(new Track(), four, 64, 1, 0, 2, 44, 1, 0, 2, 84, 1, 0, 2, 108, 1) == 0,
                "middle strikes exchanged");
        check(push(new Track(), four, 64, 1, 0, 2, 84, 1, 0, 15, 44, 1, 0, 2, 108, 1) == 0,
                "excessive pause between strikes");
        check(push(new Track(), four, 64, 1, 0, 5, 44, 1, 0, 2, 108, 1) == 0,
                "four-note model requires all four");
        check(push(new Track(), four, chord(64, 84), 1, 0, 5, 44, 1, 0, 2, 108, 1) == 0,
                "one chord cannot be counted as two ordered notes");
        check(push(new Track(), four, chord(90, 64), 1, 0, 2, 84, 1, 0, 2,
                chord(61, 44), 1, 0, 2, 108, 1) == 1, "landmarks may be secondary peaks");
        check(push(new Track(), four, 0, 9, 64, 1, 0, 2, 84, 1, 0, 2, 44, 1, 0, 2, 108, 8) == 1,
                "sustained final tone spanning hops emits only one hit");
        Track cut = new Track();
        int[] prefix = bins(0, 11, 64, 1, 0, 2, 84, 1, 0, 2, 44, 1, 0, 1);
        int[] suffix = bins(0, 15, 108, 1, 0, 3);
        check(!cut.add(1000, prefix, four) && !cut.add(1500, suffix, four),
                "no joining short notes across a gap");
        cut.reset();
        check(!cut.add(1000, prefix, four) && cut.add(1250, suffix, four),
                "same continuation at the expected hop completes the phrase");
        check(repeated(64, 1, 0, 2, 84, 1, 0, 2, 44, 1, 0, 18, 108, 1) == null,
                "do not learn unrelated events as one short phrase");
        check(repeated(24, 1, 31, 1, 50, 1, 63, 1) == null, "missing high landmark");
        check(repeated(64, 1, 84, 1, 44, 1, 64, 1) == null, "repeated pitch is not a fourth landmark");
        check(repeated(64, 1, 84, 1, 44, 1, 68, 1) == null, "nearby pitch is not distinct");
        check(repeated(64, 1, 84, 1, 44, 1) == null, "three short notes are insufficient");
        BellMelody held = repeated(64, 4, 84, 4, 44, 4, 108, 4);
        check(held != null && !held.shortNotes() && !held.layered(),
                "existing sustained melody wins when both representations fit");
        for (String bad : new String[]{
                "short1,64,0,0,84,2,4,44,2,4", "short1,64,0,0,84,2,4,44,2,4,108,2",
                "short1,64,0,0,84,2,4,44,2,4,108,2,4,32,2,4,56,2,4,126,2,4",
                "short1,64,0,0,84,2,4,44,2,4,64,2,4", "short1,64,0,0,84,2,4,44,2,4,68,2,4",
                "short1,24,0,0,31,2,4,50,2,4,63,2,4", "short1,64,0,0,84,2,4,44,2,4,320,2,4",
                "short1,64,1,1,84,2,4,44,2,4,108,2,4", "short1,64,0,0,84,0,4,44,2,4,108,2,4",
                "short1,64,0,0,84,3,2,44,2,4,108,2,4", "short1,64,0,0,84,2,15,44,2,4,108,2,4",
                "short1,64,0,0,84,2,4,44,2,4,108,x,4", "short2,64,0,0,84,2,4,44,2,4,108,2,4"}) {
            check(BellMelody.decode(bad) == null, "invalid short melody " + bad);
        }
    }

    private static void shortAlignment() {
        Track[] examples = {capture(phrase(6, 2, -1)), capture(phrase(6, 6, 0)), capture(phrase(6, 12, 1))};
        String canonical = null;
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) if (i != j) {
            BellMelody learned = BellMelody.learn(examples[i], examples[j], examples[3-i-j]);
            check(learned != null && learned.shortNotes() && learned.size() == 6,
                    "only the center anchor is within one pitch bin of both other examples");
            if (canonical == null) canonical = learned.encode();
            check(canonical.equals(learned.encode()), "order-independent short enrollment");
        }
        int[] fast = phrase(4, 4, 0), slow = phrase(4, 7, 0);
        fast[5] = 0;
        slow[5] = 6;
        BellMelody varied = BellMelody.learn(capture(fast), capture(phrase(4, 0, 0)), capture(slow));
        check(varied != null && varied.shortNotes() && push(new Track(), varied, fast) == 1 &&
                push(new Track(), varied, slow) == 1, "tolerate relative timing drift while learning");
        for (int n = 5; n <= 6; n++) {
            BellMelody model = BellMelody.decode(repeated(phrase(n, 0, 0)).encode());
            for (int skip = 1; skip < n-1; skip++) {
                int[] masked = phrase(n, 4, 0);
                masked[2 + 4*skip] = 0;
                check(push(new Track(), model, masked) == 1, "one masked interior landmark " + skip);
                masked[2] = chord(150, MELODY[0]);
                check(push(new Track(), model, masked) == 1, "one masked note and one secondary peak");
                masked[2 + 4*(n-1)] = chord(150, MELODY[n-1]);
                check(push(new Track(), model, masked) == 0, "too many secondary peaks after masking");
            }
            int[] missing = phrase(n, 4, 0);
            missing[2] = 0;
            check(push(new Track(), model, missing) == 0, "cannot skip first strike");
            missing = phrase(n, 4, 0);
            missing[6] = missing[10] = 0;
            check(push(new Track(), model, missing) == 0, "two masked interior landmarks");
            missing[10] = MELODY[2];
            missing[9] += 5;
            check(push(new Track(), model, missing) == 0, "excessive time across missing second strike");
        }
    }

    private static void roomResponse() {
        int high = chord(256,336);
        Track a = new Track(), b = new Track(), c = new Track();
        synth(a,null,.4,0,256,8,high,16);
        synth(b,null,.2,0,0,3,256,10,high,16);
        synth(c,null,.05,0,0,7,256,8,high,16);
        check(BellMelody.learn(a,b,c,true,false) == null, "legacy learner cannot see high partner");
        BellMelody model = BellMelody.learn(a,b,c);
        check(model != null && model.needsRoomCheck() && !model.fading(),
                "a high partial is separate from the ordinary two-peak learner");
        check("rise1,256,336".equals(model.encode()), "minimal room descriptor");
        BellMelody restored = BellMelody.decode(model.encode());
        check(restored != null && restored.needsRoomCheck() && restored.pitch(1) == 336,
                "restore the high partner");
        for (int offset : new int[]{0,80,172,389,680})
            check(synth(new Track(),restored,.07,offset,0,4,256,9,high,20,0,10) == 1,
                    "room transition survives different starts " + offset);
        check(synth(new Track(),restored,.12,0,high,60) == 0,"unchanged high chord");
        check(synth(new Track(),restored,.12,0,high,16,256,8) == 0,"opposite transition");
        check(synth(new Track(),restored,.12,0,256,12,chord(256,350),16) == 0,"different partner");
        check(synth(new Track(),restored,.12,0,256,12,336,16) == 0,"successive tones");
        check(synth(new Track(),restored,.12,0,256,12,high,2,256,20) == 0,"brief coincidental peak");
        int mixed = 256 | (336 << 18);
        int[] fade = {mixed,16,256,8};
        BellMelody decay = BellMelody.learn(capture(fade),capture(fade),capture(fade));
        check(decay != null && decay.fading() && "fade1,256,336".equals(decay.encode()),
                "learn a disappearing partial");
        check(synth(new Track(),decay,.12,0,high,16,256,8) == 1,"verify decay");
        check(BellMelody.learn(a,b,capture(fade)) == null,"three attempts must agree on direction");
        check(BellMelody.learn(a,b,capture(256,79)) == null,"a single tone cannot stand in for a pair");
        check(BellMelody.learn(capture(256,8,mixed,90),b,c) == null,"ignore overlong enrollment");
        Track interrupted = new Track();
        check(!interrupted.add(1000,bins(256,8,mixed,11),model),"too little context");
        check(!interrupted.add(1500,bins(mixed,19),model),"a gap clears context");
        check(!interrupted.add(1750,bins(mixed,19),model),"cannot combine across a gap");
        for (String data : new String[]{"rise1,256", "rise1,-1,336", "rise1,256,448", "fade1,320,400",
                "fade1,40,80", "rise1,40,44", "rise1,43,43", "rise1,26,x", "rise1,265,344,0"})
            check(BellMelody.decode(data) == null, "invalid room descriptor " + data);
    }

    public static void main(String[] args) {
        BellMelody melody = learnAudio();
        rhythm(melody);
        enrollment();
        continuity();
        snapshots();
        storageAndConflicts(melody);
        independentStreams(melody);
        layeredAudio();
        layeredBounds();
        shortAudio();
        shortTiming();
        roomResponse();
        shortAlignment();
        System.out.println("Bell melody tests passed: " + checks);
    }
}
