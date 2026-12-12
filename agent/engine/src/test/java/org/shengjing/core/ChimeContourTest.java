package org.shengjing.core;

import java.util.Random;

/** Deterministic 16 kHz waveforms. No microphone or model needed. */
public final class ChimeContourTest {
    private static int checks;

    private static void expect(int expected, int actual, String reason) {
        checks++;
        if (actual != expected) throw new AssertionError(reason + ": " + actual + " != " + expected);
    }

    // Pairs of (FFT bin, number of 50 ms blocks), right-aligned to the audio frame.
    private static float[] tones(int... notes) {
        float[] samples = new float[15600];
        int start = samples.length;
        for (int i = notes.length - 2; i >= 0; i -= 2) {
            int length = notes[i + 1] * 800;
            start -= length;
            for (int j = 0; j < length; j++) {
                samples[start + j] = (float) (.4 * Math.sin(2 * Math.PI * notes[i] * j / 1024));
            }
        }
        return samples;
    }

    private static int single(int... notes) {
        return new ChimeContour().observe(tones(notes), 0);
    }

    private static void patterns() {
        expect(0, single(), "silence");
        expect(1, single(60, 6, 45, 3), "descending 300 + 150 ms");
        expect(0, single(60, 5, 45, 3), "both notes too short");
        expect(0, single(60, 8, 45, 2), "second note too short");
        expect(0, single(45, 4, 60, 6), "short rising note");
        expect(1, single(45, 5, 60, 6), "rising");
        expect(0, single(45, 6, 90, 6), "octave leap");
        expect(1, single(32, 5, 0, 1, 32, 5), "repeated high notes");
        expect(0, single(31, 6, 0, 1, 31, 6), "low repeated notes");
        expect(0, single(48, 6, 50, 6), "adjacent bins stay one note");
        expect(0, single(70, 4, 55, 6, 40, 5), "more than two notes");
        expect(0, single(60, 3, 62, 3, 64, 3, 40, 4), "no cumulative drift from run start");
        expect(0, single(109, 6, 77, 6), "bin above accepted range");
        expect(0, single(27, 6, 19, 6), "bin below accepted range");
        expect(1, single(108, 6, 77, 6), "upper endpoint");
        expect(1, single(30, 6, 20, 6), "lower endpoint");
        float[] faint = tones(60, 6, 45, 6);
        for (int i = faint.length - 4800; i < faint.length; i++) faint[i] *= .12f;
        expect(0, new ChimeContour().observe(faint, 0), "second note lacks peak strength");
        float[] noise = new float[15600];
        Random random = new Random(1234);
        for (int i = 0; i < noise.length; i++) noise[i] = random.nextFloat() - .5f;
        expect(0, new ChimeContour().observe(noise, 0), "broadband noise");
    }

    private static void stream() {
        ChimeContour track = new ChimeContour();
        float[] longNote = tones(50, 19);
        expect(0, track.observe(longNote, 0), "19 full blocks");
        expect(0, track.observe(longNote, 250), "24 blocks");
        expect(0, track.observe(longNote, 500), "29 blocks");
        expect(2, track.observe(longNote, 750), "34 blocks");
        expect(2, track.observe(tones(), 1000), "retained across a quiet hop");
        expect(2, track.observe(tones(), 1250), "30 retained blocks");
        expect(0, track.observe(tones(), 1500), "25 retained blocks");
        for (long gap : new long[]{-1, 0, 124, 125, 250, 375, 376, 1500}) {
            track.reset();
            expect(0, track.observe(tones(60, 6), 100), "start");
            int result = track.observe(tones(45, 5), 100 + gap);
            expect(gap >= 125 && gap <= 375 ? 1 : 0, result, "gap " + gap);
        }
        track.reset();
        track.observe(tones(60, 6), 0);
        track.reset();
        expect(0, track.observe(tones(45, 5), 250), "explicit reset");
        expect(0, track.observe(new float[799], 500), "wrong input length");
        float[] bad = tones(60, 6, 45, 6);
        bad[bad.length - 1] = Float.NaN;
        expect(0, track.observe(bad, 750), "invalid sample");
        expect(0, track.observe(tones(45, 5), 1000), "invalid input clears state");
    }

    private static void metallic() {
        ChimeContour track = new ChimeContour();
        expect(0, track.metallic() ? 1 : 0, "no metallic history");
        expect(0, track.observe(tones(160, 5), 0), "high notes do not change chime class");
        expect(1, track.metallic() ? 1 : 0, "metallic lower endpoint");
        track.reset();
        expect(0, track.metallic() ? 1 : 0, "reset clears metallic evidence");
        track.observe(tones(159, 8, 200, 4), 0);
        expect(0, track.metallic() ? 1 : 0, "low bin and short high note");
        track.observe(tones(202, 1, 0, 4), 250);
        expect(1, track.metallic() ? 1 : 0, "stable note across hops");
        track.observe(tones(200, 3, 0, 1, 200, 3), 1000);
        expect(0, track.metallic() ? 1 : 0, "gap clears history and silence breaks run");
        track.observe(tones(200, 2, 202, 2, 204, 2), 2000);
        expect(0, track.metallic() ? 1 : 0, "drifting pitch");
        float[] faint = tones(50, 6, 200, 6);
        for (int i = faint.length - 4800; i < faint.length; i++) faint[i] *= .12f;
        track.observe(faint, 3000);
        expect(0, track.metallic() ? 1 : 0, "weak metallic note");
        track.observe(tones(200, 5, 60, 6, 45, 3), 4000);
        expect(1, track.metallic() ? 1 : 0, "metallic with two notes");
        for (int i = 1; i <= 8; i++) track.observe(tones(), 4000 + i * 250L);
        expect(0, track.metallic() ? 1 : 0, "metallic blocks expire");
    }

    public static void main(String[] args) {
        patterns();
        stream();
        metallic();
        System.out.println("Chime contour tests passed: " + checks);
    }
}
