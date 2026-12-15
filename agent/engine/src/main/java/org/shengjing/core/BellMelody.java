package org.shengjing.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A single household chime. Durations are in 50 ms blocks, pitches in 15.625 Hz bins. */
public final class BellMelody {
    private static final int CAP = 5, WINDOW = 19, HOP = 5, MAX_SPAN = 78;
    private final int[] bins, early, late, sustain;

    private final BellLayers layers;
    private final BellPhrase phrase;
    private final BellResonance resonance;
    private BellMelody(BellResonance resonance) {
        this.resonance = resonance;
        bins = new int[]{resonance.anchor,resonance.partner};
        early = late = sustain = null;
        layers = null;
        phrase = null;
    }

    private BellMelody(BellPhrase phrase) {
        this.phrase = phrase;
        resonance = null;
        bins = phrase.bins;
        early = late = sustain = null;
        layers = null;
    }

    private BellMelody(int length) { this(length,null); }

    private BellMelody(int length, BellLayers layers) {
        this.layers = layers;
        phrase = null;
        resonance = null;
        bins = new int[length];
        early = new int[length];
        if (layers != null) {
            bins[0] = layers.main;
            bins[1] = layers.extra;
        }
        late = new int[length];
        sustain = new int[length];
    }

    public boolean shortNotes() { return phrase != null; }
    public boolean needsRoomCheck() { return resonance != null; }
    public boolean fading() { return resonance != null && resonance.fading; }
    public boolean layered() { return layers != null; }
    public boolean pulsing() { return layered() && layers.pulse; }
    public int size() { return bins.length; }
    public int pitch(int index) { return bins[index]; }

    private static boolean near(int a, int b) { return Math.abs(a-b) <= 1; }
    private static boolean distinct(int a, int b) {
        return Math.abs(a-b) >= Math.max(4, Math.min(a,b)/20);
    }

    /** A rolling causal tokenizer. Retain only stable note onsets and the last seven bins. */
    public static final class Track {
        private final BellLayers.Stream layers = new BellLayers.Stream();
        private final BellResonance.Stream resonance = new BellResonance.Stream();
        private final int[] recent = new int[7], notes = new int[32], times = new int[32];
        private final int[] support = new int[32];
        private int count, lastHit, tick;
        private boolean phraseActive;
        private long last = -1;

        public void reset() {
            layers.reset();
            resonance.reset();
            phraseActive = false;
            Arrays.fill(recent,0);
            tick = count = lastHit = 0;
            last = -1;
        }

        public int notes() { return count; }
        public boolean audible() {
            int tones = 0;
            for (int i=0; i<Math.min(layers.count,layers.frames.length); i++)
                if (layers.frames[i] != 0) tones++;
            return tones >= 4;
        }

        /** Feed one complete detector window. Only consume the new blocks of overlapping windows. */
        public boolean add(long now, int[] pitch, BellMelody model) {
            if (now < 0 || pitch == null || pitch.length != WINDOW) {
                reset();
                return false;
            }
            if (now <= last) return false;
            if (last >= 0 && (now-last < 125 || now-last > 375)) reset();
            int start = last < 0 ? 0 : WINDOW-HOP;
            last = now;
            boolean hit = false;
            for (int i=start; i<WINDOW; i++) {
                // Earlier profiles must see exactly their original pair of nine-bit bins.
                if (layers.add(pitch[i] & 0x3ffff,model == null ? null : model.layers)) hit = true;
                if (resonance.add(pitch[i],model == null ? null : model.resonance)) hit = true;
                if (model != null && model.needsRoomCheck()) continue;
                if (model != null && model.shortNotes()) {
                    boolean found = model.phrase.matches(layers);
                    if (found && !phraseActive) hit = true;
                    phraseActive = found;
                    continue;
                }
                if (append(pitch[i] & 511) && model != null && !model.layered()
                        && model.matches(this,count-1,model.size()-1)) hit = true;
            }
            return hit;
        }

        private boolean append(int bin) {
            if (bin < 20 || bin > 319) bin = 0;
            recent[tick % recent.length] = bin;
            ++tick;
            if (bin == 0) return false;
            int votes = 0;
            for (int candidate : recent) if (near(candidate,bin)) votes++;
            if (votes < 4) return false;
            if (count > 0 && near(bin,notes[count-1]) && tick-lastHit <= 7) {
                support[count-1]++;
                lastHit = tick;
                return false;
            }
            lastHit = tick;
            if (count == notes.length) {
                --count;
                System.arraycopy(notes,1,notes,0,count);
                System.arraycopy(times,1,times,0,count);
                System.arraycopy(support,1,support,0,count);
            }
            support[count] = 0;
            notes[count] = bin;
            times[count++] = tick;
            return true;
        }
    }

    private boolean matches(Track t, int pos, int i) {
        if (!near(bins[i],t.notes[pos])) return false;
        if (i == 0) return true;
        for (int j=pos-1; j>=0 && j>=pos-2; j--) {
            int gap = t.times[pos]-t.times[j];
            if (gap > late[i]) break;
            if (j < pos-1 && t.support[j+1] >= 5) break;
            if (gap >= early[i] && t.support[j] >= sustain[i] && matches(t,j,i-1)) return true;
        }
        return false;
    }

    /** One node in a three-way, time-constrained common subsequence alignment. */
    private static final class Node {
        final int bin, a, b, c, held;
        int depth = 1, cost, lo, hi;
        Node previous;

        Node(int bin, int a, int b, int c, int held) {
            this.held = held;
            this.bin = bin;
            this.a = a;
            this.b = b;
            this.c = c;
        }

        boolean better(Node other) {
            return other == null || depth > other.depth || depth == other.depth && cost < other.cost;
        }

        void extend(Node p) {
            if (p.depth >= CAP || p.depth+1 < depth || !distinct(p.bin,bin)) return;
            int min = Math.min(a-p.a, Math.min(b-p.b, c-p.c));
            int max = Math.max(a-p.a, Math.max(b-p.b, c-p.c));
            if (min < 4 || max > 55 || max-min > Math.max(4,min)) return;
            int penalty = p.cost + max-min;
            if (p.depth+1 == depth && penalty >= cost) return;
            depth = p.depth+1;
            previous = p;
            cost = penalty;
            // Allow a quarter beat of timing drift. A weak next note can take
            // another observed spread plus two blocks to become stable in noise.
            int tolerance = Math.max(3, (max+3)/4);
            lo = Math.max(4,min-tolerance);
            hi = Math.min(MAX_SPAN,max+Math.max(tolerance,Math.min(12,max-min+2)));
        }
    }

    /** Require the same ordered changes in all three attempts. No one-note fallback. */
    public static BellMelody learn(Track a, Track b, Track c) {
        return learn(a,b,c,true);
    }

    public static BellMelody learn(Track a, Track b, Track c, boolean includeShort) {
        return learn(a,b,c,includeShort,includeShort);
    }

    /** A separate switch lets the replay compare both learners on the same audio. */
    public static BellMelody learn(Track a, Track b, Track c, boolean includeShort, boolean includeRoom) {
        if (a == null || b == null || c == null || a == b || a == c || b == c ||
                !a.audible() || !b.audible() || !c.audible()) return null;
        BellLayers overlap = BellLayers.learn(a.layers,b.layers,c.layers);
        if (overlap != null) return new BellMelody(2,overlap);
        BellMelody sustained = sustained(a,b,c);
        if (sustained != null || !includeShort) return sustained;
        BellPhrase phrase = BellPhrase.learn(a.layers,b.layers,c.layers);
        if (phrase != null) return new BellMelody(phrase);
        if (!includeRoom) return null;
        BellResonance echo = BellResonance.learn(a.resonance,b.resonance,c.resonance);
        return echo == null ? null : new BellMelody(echo);
    }

    private static BellMelody sustained(Track a, Track b, Track c) {
        List<Node> nodes = new ArrayList<>();
        Node best = null;
        for (int i=0; i<a.count; i++) {
            for (int j=0; j<b.count; j++) {
                if (Math.abs(a.notes[i]-b.notes[j]) > 2) continue;
                for (int k=0; k<c.count; k++) {
                    int low = Math.min(a.notes[i],Math.min(b.notes[j],c.notes[k]));
                    int high = Math.max(a.notes[i],Math.max(b.notes[j],c.notes[k]));
                    if (high-low > 2) continue;
                    int bin = high-low == 2 ? low+1 : a.notes[i]+b.notes[j]+c.notes[k]-low-high;
                    int held = Math.min(a.support[i],Math.min(b.support[j],c.support[k]));
                    Node n = new Node(bin,a.times[i],b.times[j],c.times[k],held);
                    for (Node p : nodes) n.extend(p);
                    nodes.add(n);
                    if (n.better(best)) best = n;
                }
            }
        }
        if (best == null || best.depth < 2) return null;
        BellMelody result = new BellMelody(best.depth);
        for (Node n=best; n!=null; n=n.previous) {
            int i = n.depth-1;
            result.bins[i] = n.bin;
            result.early[i] = n.lo;
            result.late[i] = n.hi;
            if (n.previous != null) result.sustain[i] = Math.min(8,2*n.previous.held/3);
        }
        return result.contains(a) && result.contains(b) && result.contains(c) ? result : null;
    }

    private boolean contains(Track track) {
        for (int i=0; i<track.count; i++) if (matches(track,i,size()-1)) return true;
        return false;
    }

    /** Block ambiguous cases even if the pitch order agrees. */
    public static boolean eligible(float[] scores, RingAdvisor.Advice advice) {
        return scores != null && scores.length >= 3 && scores[1] >= 0 && scores[1] <= 1 &&
                scores[0] >= 0 && scores[2] >= 0 &&
                scores[0] < Policy.ENHANCED_THRESHOLD && scores[2] < Policy.ENHANCED_THRESHOLD &&
                advice != null && advice != RingAdvisor.Advice.ROOM_CLOCK && advice != RingAdvisor.Advice.CONFLICT;
    }

    public String encode() {
        if (needsRoomCheck()) return resonance.encode();
        if (shortNotes()) return phrase.encode();
        if (layered()) return (pulsing() ? "pulse1," : "join1,") + bins[0] + "," + bins[1];
        StringBuilder out = new StringBuilder("v1");
        for (int i=0; i<size(); i++) out.append(',').append(bins[i]).append(',').append(early[i])
                .append(',').append(late[i]).append(',').append(sustain[i]);
        return out.toString();
    }

    public static BellMelody decode(String data) {
        if (data == null || data.length() > 80) return null;
        String[] parts = data.split(",",-1);
        if ("rise1".equals(parts[0]) || "fade1".equals(parts[0])) {
            BellResonance echo = BellResonance.decode(parts);
            return echo == null ? null : new BellMelody(echo);
        }
        if ("short1".equals(parts[0])) {
            BellPhrase p = BellPhrase.decode(parts);
            return p == null ? null : new BellMelody(p);
        }
        if (parts.length == 3 && ("pulse1".equals(parts[0]) || "join1".equals(parts[0]))) {
            try {
                BellLayers p = BellLayers.create(Integer.parseInt(parts[1]),Integer.parseInt(parts[2]),
                        "pulse1".equals(parts[0]));
                return p == null ? null : new BellMelody(2,p);
            } catch (NumberFormatException invalid) { return null; }
        }
        int count = (parts.length-1)/4;
        if (count < 2 || count > CAP || parts.length != 1+count*4 || !"v1".equals(parts[0])) return null;
        BellMelody model = new BellMelody(count);
        try {
            for (int i=0; i<count; i++) {
                int bin = Integer.parseInt(parts[4*i+1]);
                int lo = Integer.parseInt(parts[4*i+2]);
                int hi = Integer.parseInt(parts[4*i+3]);
                int held = Integer.parseInt(parts[4*i+4]);
                if (bin < 20 || bin > 319 || held < 0 || held > 8 || (i == 0 && held != 0)) return null;
                model.sustain[i] = held;
                if (i == 0 ? lo != 0 || hi != 0 :
                        !distinct(bin,model.bins[i-1]) || lo < 4 || hi < lo || hi > MAX_SPAN) return null;
                model.bins[i] = bin;
                model.early[i] = lo;
                model.late[i] = hi;
            }
        } catch (NumberFormatException invalid) { return null; }
        return model;
    }
}
