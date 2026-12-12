package org.shengjing.core;

/** A second note may join a still ringing first note, or pulse through it several times. */
final class BellLayers {
    private static final int SPAN = 20;
    final int main, extra;
    final boolean pulse;

    private BellLayers(int main, int extra, boolean pulse) {
        this.main = main;
        this.extra = extra;
        this.pulse = pulse;
    }

    static BellLayers create(int a, int b, boolean pulse) {
        int low = Math.min(a,b), high = Math.max(a,b);
        if (low < 24 || high > 319 || high-low < 4 || high > low*1.8) return null;
        return new BellLayers(a,b,pulse);
    }

    static final class Stream {
        final int[] frames = new int[80];
        int count;
        private boolean active;

        void reset() { count = 0; active = false; }

        boolean add(int frame, BellLayers pattern) {
            frames[count++ % frames.length] = frame;
            if (pattern == null || count < SPAN) return false;
            boolean wasActive = active;
            active = pattern.strength(this,count) > 0;
            return active && !wasActive;
        }
    }

    private static boolean has(int frame, int pitch) {
        return Math.abs((frame & 511)-pitch) <= 1 || Math.abs((frame >>> 9)-pitch) <= 1;
    }

    // One second, in order. Continuous chords with no audible change are insufficient.
    private int strength(Stream stream, int end) {
        int exact = 0;
        int present = 0, together = 0, lead = 0, peaks = 0, after = 0;
        boolean both = false;
        for (int i=0; i<SPAN; i++) {
            int f = stream.frames[(end-SPAN+i)%stream.frames.length];
            boolean a = has(f,main), b = has(f,extra);
            if (a) present++;
            if (i < 6 && a && !b) lead++;
            if (a && b) {
                together++;
                if (i >= 6) {
                    after++;
                    if ((f & 511) == extra || (f >>> 9) == extra) exact++;
                }
                if (!both) peaks++;
            }
            both = a && b;
        }
        if (present < 15) return 0;
        if (!pulse) return lead >= 4 && after >= 8 && exact >= 4 ? lead+after+exact : 0;
        return peaks >= 4 && together >= 6 && together <= 16 ? peaks+together : 0;
    }

    private int best(Stream s) {
        int best = 0;
        for (int i=SPAN; i<=s.count; i++) best = Math.max(best,strength(s,i));
        return best;
    }

    /** Propose only pairs actually heard together. All three lessons must agree on the transition. */
    static BellLayers learn(Stream a, Stream b, Stream c) {
        if (Math.max(a.count,Math.max(b.count,c.count)) > a.frames.length) return null;
        BellLayers choice = null;
        int score = 0;
        java.util.Set<Integer> pairs = new java.util.TreeSet<>();
        for (Stream s : new Stream[]{a,b,c}) {
            for (int i=0; i<s.count; i++) {
                int frame = s.frames[i];
                if ((frame >>> 9) != 0) pairs.add(frame);
            }
        }
        for (int frame : pairs) {
            int x = frame & 511, y = frame >>> 9;
            for (int m=0; m<4; m++) {
                BellLayers p = create(m%2 == 0 ? x : y,m%2 == 0 ? y : x,m >= 2);
                if (p == null) continue;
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
}
