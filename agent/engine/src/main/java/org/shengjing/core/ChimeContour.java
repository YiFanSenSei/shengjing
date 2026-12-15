package org.shengjing.core;

import java.util.Arrays;

/** Streaming pitch evidence at 16 kHz. One instance per stream, called by one worker. */
public final class ChimeContour {
    private static final int BLOCK = 800, FFT = 1024, HISTORY = 40;
    private static final int WINDOW = 15600, HOP_BLOCKS = 5;
    private static final double[] HANN = new double[BLOCK];
    private static final int[] REVERSED = new int[BLOCK];
    private static final double[] COS = new double[FFT / 2], SIN = new double[FFT / 2];
    static {
        for (int i = 0; i < BLOCK; i++) {
            HANN[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (BLOCK - 1));
            REVERSED[i] = Integer.reverse(i) >>> (32 - 10);
        }
        for (int i = 0; i < FFT / 2; i++) {
            COS[i] = Math.cos(-2 * Math.PI * i / FFT);
            SIN[i] = Math.sin(-2 * Math.PI * i / FFT);
        }
    }

    // FFT scratch and a two-second ring buffer of descriptors. Never keep the PCM array.
    private final double[] real = new double[FFT], imag = new double[FFT];
    private final int[] bins = new int[HISTORY];
    private final int[] pitches = new int[WINDOW / BLOCK];
    private final int[] highBins = new int[HISTORY];
    private final boolean[] treble = new boolean[HISTORY];
    private boolean falling;
    private final double[] peaks = new double[HISTORY];
    private int next, count;
    private long last = -1;
    private final BellSpectrum spectrum;

    public ChimeContour() { this(null); }

    ChimeContour(BellSpectrum spectrum) { this.spectrum = spectrum; }

    public void reset() {
        last = -1;
        count = next = 0;
        falling = false;
        if (spectrum != null) spectrum.reset();
    }

    /** Return 0 for no contour, 1 for a two-note chime, 2 for a sustained tone. */
    public int observe(float[] samples, long now) {
        if (samples == null || samples.length != WINDOW || now < 0) {
            reset();
            return 0;
        }
        if (last >= 0 && (now - last < 125 || now - last > 375)) reset();
        // Align complete 50 ms blocks to the end of the window, skipping the initial 400 samples.
        int blocks = last < 0 ? WINDOW / BLOCK : HOP_BLOCKS;
        for (int offset = WINDOW - blocks * BLOCK; offset < WINDOW; offset += BLOCK) {
            if (!append(samples, offset)) {
                reset();
                return 0;
            }
        }
        last = now;
        return classify(false);
    }

    /** Latest 950 ms. Three nine-bit peak bins per block, never spectra or PCM. */
    public int[] pitches() {
        if (count < pitches.length) return null;
        return pitches.clone();
    }

    private boolean append(float[] samples, int offset) {
        Arrays.fill(real, 0);
        Arrays.fill(imag, 0);
        for (int i = 0; i < BLOCK; i++) {
            float value = samples[offset + i];
            if (!Float.isFinite(value)) return false;
            real[REVERSED[i]] = HANN[i] * value;
        }
        // Radix-2, zero-padded to 1024 bins. Input was loaded in bit-reversed order.
        for (int width = 2; width <= FFT; width <<= 1) {
            int half = width / 2, stride = FFT / width;
            for (int start = 0; start < FFT; start += width) {
                for (int a = start, t = 0; a < start + half; a++, t += stride) {
                    int b = a + half;
                    double x = COS[t] * real[b] - SIN[t] * imag[b];
                    double y = SIN[t] * real[b] + COS[t] * imag[b];
                    real[b] = real[a] - x;
                    imag[b] = imag[a] - y;
                    real[a] += x;
                    imag[a] += y;
                }
            }
        }
        int pitch = 0;
        double tonal = 0;
        int bin = 0;
        double peak = 0, total = 0;
        for (int i = 15; i < 320; i++) {
            double power = real[i] * real[i] + imag[i] * imag[i];
            total += power;
            if (i >= 20 && power > tonal) {
                pitch = i;
                tonal = power;
            }
            real[i] = power; // FFT output is no longer needed.
            if (power > peak) {
                bin = i;
                peak = power;
            }
        }
        if (spectrum != null) spectrum.append(real, bin, peak, total);
        double fraction = peak / Math.max(total, 1e-12);
        System.arraycopy(pitches, 1, pitches, 0, pitches.length - 1);
        int secondary = 0;
        double limit = Math.max(.0009,.06*total);
        if (tonal > limit) {
            for (int i=20; i<319; i++) {
                if (Math.abs(i-pitch) >= 4 && real[i] > limit && real[i] > real[i-1] && real[i] >= real[i+1]) {
                    limit = real[i];
                    secondary = i;
                }
            }
        }
        // Keep the original two peaks bit-for-bit. A quieter partial, possibly
        // above 5 kHz, may distinguish a repeated two-tone change in a room.
        // It cannot create a pitch on its own or affect the general classifier.
        pitches[pitches.length - 1] = tonal > .0009 && tonal >= .055 * total
                ? pitch | (secondary << 9) | (companion(pitch,secondary,total) << 18) : 0;
        bins[next] = fraction >= .075 ? bin : 0;
        highBins[next] = fraction >= .05 && bin >= 160 ? bin : 0;
        treble[next] = fraction >= .045 && bin >= 128;
        // The amplitude reference includes all blocks, even ones ineligible as notes.
        peaks[next] = Math.sqrt(peak);
        next = (next + 1) % HISTORY;
        if (count < HISTORY) count++;
        return true;
    }

    private int companion(int main, int nextPeak, double total) {
        // Bins through 319 are already power. Include 448 just for the local maximum check.
        for (int i=320; i<=448; i++) {
            real[i] = real[i]*real[i] + imag[i]*imag[i];
            if (i < 448) total += real[i];
        }
        double minimum = Math.max(.0009, .02*total);
        int extra = 0;
        for (int i=20; i<448; i++) {
            if (real[i] > minimum && Math.abs(i-main) >= 4 && Math.abs(i-nextPeak) >= 4
                    && real[i] > real[i-1] && real[i] >= real[i+1]) {
                extra = i;
                minimum = real[i];
            }
        }
        return extra;
    }

    /** Five consecutive 50 ms blocks with a stable high-frequency metallic peak. */
    public boolean metallic() {
        if (count < 5) return false;
        double max = 0;
        for (int i = 0; i < count; i++) max = Math.max(max, peaks[i]);
        int oldest = (next + HISTORY - count) % HISTORY;
        int first = 0, length = 0;
        for (int i = 0; i < count; i++) {
            int at = (oldest + i) % HISTORY;
            int bin = highBins[at];
            if (bin == 0 || peaks[at] < .15 * max) {
                length = 0;
                continue;
            }
            if (length == 0 || Math.abs(first - bin) > 2) {
                first = bin;
                length = 0;
            }
            if (++length >= 5) return true;
        }
        return false;
    }

    boolean fallingPair() { return falling; }

    /** At least 200 ms of bright ringing, but no sustained high-pitched tone. */
    boolean shortRing() {
        double max = 0;
        for (int i=0; i<count; i++) max = Math.max(max, peaks[i]);
        if (max == 0) return false;
        int blocks = 0;
        for (int i=0; i<count; i++) if (treble[i] && peaks[i] >= .1*max) blocks++;
        return blocks >= 4 && blocks < 30;
    }

    // The ordinary path looks for stable fundamentals below 1.7 kHz. A metal
    // chime may be dominated by higher partials. Re-read the same FFT peaks
    // across the full band, so a third, higher note can also veto a match.
    int extendedShape() { return classify(true); }

    private int classify(boolean wide) {
        if (!wide) falling = false;
        double max = 0;
        for (int i = 0; i < count; i++) max = Math.max(max, peaks[i]);
        if (max == 0) return 0;
        int oldest = (next + HISTORY - count) % HISTORY;
        int startBin = 0, length = 0, runs = 0;
        double strength = 0;
        int first = 0, second = 0, firstLength = 0, secondLength = 0;
        // Include a silent sentinel to flush the final run. A rejected block always
        // breaks a run. Compare to its initial bin, not the last accepted bin.
        for (int i = 0; i <= count; i++) {
            int at = (oldest + i) % HISTORY;
            int bin = i == count ? 0 : bins[at];
            if (bin < (wide ? 15 : 20) || (!wide && bin > 108) || peaks[at] < (wide ? .10 : .09) * max) bin = 0;
            if (bin == 0 || Math.abs(startBin - bin) > 2) {
                if (length >= 3 && strength >= .15 * max) {
                    if (++runs > 2) return 0;
                    if (runs == 1) {
                        first = startBin;
                        firstLength = length;
                    } else {
                        second = startBin;
                        secondLength = length;
                    }
                }
                startBin = bin;
                length = 0;
                strength = 0;
            }
            if (bin != 0) {
                length++;
                strength = Math.max(strength, peaks[at]);
            }
        }
        if (runs == 1) return firstLength >= 30 && (!wide || first >= 22 && first <= 108) ? 2 : 0;
        if (runs != 2) return 0;
        int shorter = Math.min(firstLength, secondLength);
        int longer = Math.max(firstLength, secondLength);
        double ratio = (double) second / first;
        // At least 150 and 300 ms. A downward shift of roughly one octave
        // is allowed only when the caller corroborates it with model evidence.
        if (wide) return second >= 24 && ratio >= .52 && ratio <= .91 && longer >= 6 ? 1 : 0;
        boolean down = ratio >= .62 && ratio <= .91 && shorter >= 3;
        falling = down && shorter >= 4 && longer <= 3*shorter && second >= 25 && ratio > 2.0/3;
        boolean up = ratio >= 1.10 && ratio <= 1.62 && shorter >= 5;
        boolean same = ratio >= .96 && ratio <= 1.04 && shorter >= 5
                && Math.min(first, second) >= 32
                && Math.max(first, second) <= 1.05 * Math.min(first, second);
        return (down || up) && longer >= 6 || same ? 1 : 0;
    }
}
