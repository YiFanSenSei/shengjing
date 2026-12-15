package org.shengjing.core;

import java.util.Map;
import java.util.TreeMap;

/**
 * Last-resort personal pattern. A stable peak is first heard alone and then
 * together with a second, weaker peak (or the reverse as the chime dies away).
 * Reuse the existing FFT. Neither steady tones nor a continuous chord suffice.
 */
final class BellResonance {
    private static final int SPAN = 24; // 1.2 seconds, overlapping 50 ms observations
    final int anchor, partner;
    final boolean fading;

    private BellResonance(int anchor, int partner, boolean fading) {
        this.anchor = anchor;
        this.partner = partner;
        this.fading = fading;
    }

    private static boolean valid(int a, int b) {
        int low = Math.min(a,b), high = Math.max(a,b);
        return low >= 24 && a <= 319 && high < 448 && high-low >= 5
                && 10*high >= 11*low && 10*high <= 18*low;
    }

    static final class Stream {
        private final int[] frames = new int[80];
        private int count, quiet;

        void reset() { count = quiet = 0; }

        boolean add(int frame, BellResonance pattern) {
            frames[count++ % frames.length] = frame;
            if (pattern == null || count < SPAN) return false;
            if (pattern.strength(this,count) == 0) {
                if (quiet > 0) quiet--;
                return false;
            }
            boolean first = quiet == 0;
            quiet = SPAN;
            return first;
        }
    }

    private static boolean has(int frame, int bin, int tolerance) {
        return Math.abs((frame & 511)-bin) <= tolerance
                || Math.abs(((frame >>> 9) & 511)-bin) <= tolerance
                || Math.abs(((frame >>> 18) & 511)-bin) <= tolerance;
    }

    private int strength(Stream stream, int end) {
        int stable = 0, exact = 0, alone = 0, before = 0, joint = 0, precise = 0;
        for (int i=0; i<SPAN; i++) {
            int at = fading ? end-1-i : end-SPAN+i;
            int f = stream.frames[at % stream.frames.length];
            if (!has(f,anchor,1)) continue;
            stable++;
            if (has(f,anchor,0)) exact++;
            boolean both = has(f,partner,1);
            if (i < 8) {
                if (both) before++;
                else alone++;
            } else if (both) {
                joint++;
                if (has(f,partner,0)) precise++;
            }
        }
        // The second peak must actually become more frequent in the latter
        // two thirds. Require exact bins as well as nearby ones at both pitches.
        return stable >= 13 && exact >= 6 && alone >= 3 && joint >= 5
                && precise >= 2 && joint > 2*before ? alone+joint+precise : 0;
    }

    private int best(Stream s) {
        int result = 0;
        for (int i=SPAN; i<=s.count; i++) result = Math.max(result,strength(s,i));
        return result;
    }

    static BellResonance learn(Stream a, Stream b, Stream c) {
        Map<Integer,Integer> pairs = new TreeMap<>();
        for (Stream stream : new Stream[]{a,b,c}) {
            if (stream.count < SPAN || stream.count > stream.frames.length) return null;
            for (int i=0; i<stream.count; i++) {
                int frame = stream.frames[i];
                for (int u=0; u<=18; u+=9) for (int v=0; v<=18; v+=9) {
                    // Only propose a pair actually recovered by the extra peak.
                    // Never relax an inconsistent pair of regular strong notes.
                    if (u != 18 && v != 18) continue;
                    int first = (frame >>> u) & 511, second = (frame >>> v) & 511;
                    if (valid(first,second)) pairs.merge((first << 9) | second,1,Integer::sum);
                }
            }
        }
        BellResonance choice = null;
        int score = 0;
        for (var entry : pairs.entrySet()) {
            if (entry.getValue() < 4) continue;
            int id = entry.getKey();
            for (int reverse=0; reverse<2; reverse++) {
                var p = new BellResonance(id >>> 9,id & 511,reverse != 0);
                int fit = p.best(a);
                if (fit > score) fit = Math.min(fit,p.best(b));
                if (fit > score) fit = Math.min(fit,p.best(c));
                if (fit > score) {
                    score = fit;
                    choice = p;
                }
            }
        }
        return choice;
    }

    String encode() { return (fading ? "fade1," : "rise1,") + anchor + "," + partner; }

    static BellResonance decode(String[] parts) {
        if (parts.length != 3 || !("rise1".equals(parts[0]) || "fade1".equals(parts[0]))) return null;
        try {
            int a = Integer.parseInt(parts[1]), b = Integer.parseInt(parts[2]);
            return valid(a,b) ? new BellResonance(a,b,"fade1".equals(parts[0])) : null;
        } catch (NumberFormatException invalid) { return null; }
    }
}
