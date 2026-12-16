package org.shengjing.core;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import org.shengjing.core.Policy.Kind;

/**
 * A single explicitly enrolled chime. Learns two recurring spectral peaks, their
 * timing and their joint timbre. New lessons use an independent check to choose
 * one of the first ring's stable pairs. No check frame is added to the template.
 */
public final class QuickBell {
    private static final int SIZE = HomeSounds.SIZE;
    private static final int BLOCKS = 19; // Last 950 ms in 50 ms steps.
    private static final int LIMIT = 448;
    private final int low, high, delay, shared;
    private final float[] center;

    private QuickBell(int low, int high, int delay, int shared, float[] center) {
        this.low = low;
        this.high = high;
        this.delay = delay;
        this.shared = shared;
        this.center = center;
    }

    // Positions of a peak in the window. A block can count at most once.
    private static int mask(int[] pitch, int bin) {
        int result = 0;
        for (int i=0; i<BLOCKS; i++) {
            for (int peaks=pitch[i]; peaks>0; peaks>>>=9) {
                if (Math.abs((peaks & 511)-bin)<=1) result |= (1 << i);
            }
        }
        return result;
    }

    private static int mean(int positions) {
        int sum = 0;
        for (int bits=positions; bits!=0; bits&=bits-1) sum += Integer.numberOfTrailingZeros(bits);
        return Math.round((float)sum/Integer.bitCount(positions));
    }

    private static boolean validPitches(int[] pitch) {
        if (pitch == null || pitch.length != BLOCKS) return false;
        for (int p : pitch) {
            if (p<0 || p>>27!=0) return false;
            if (p==0) continue;
            int main=p&511, second=(p>>9)&511, extra=p>>18;
            if (main<20 || main>=320 || second!=0 && (second<20 || second>=320) ||
                    extra!=0 && (extra<20 || extra>=LIMIT)) return false;
        }
        return true;
    }

    private static boolean eligible(float[] raw, float[] scores, RingAdvisor.Advice advice) {
        return HomeSounds.valid(raw) && HomeSounds.support(Kind.KNOCK,raw)<.40f &&
                raw[2]<.40f && BellMelody.eligible(scores,advice);
    }

    // Require repeated support from the dominant peak as well as both bands.
    private static boolean present(int[] pitch, int low, int high, int a, int b) {
        if (Integer.bitCount(a)<4 || Integer.bitCount(b)<4 || Integer.bitCount(a|b)<9) return false;
        int primary = 0;
        for (int block : pitch) {
            int bin=block&511;
            if (Math.abs(bin-low)<=1 || Math.abs(bin-high)<=1) primary++;
        }
        return primary>=6;
    }

    /** Furthest comparison reached, for guidance during an explicit lesson only. */
    public enum Match { NO_PAIR, TIMING, TIMBRE, FRAME }

    private Match compare(int[] pitch, float[] embedding) {
        int a=mask(pitch,low), b=mask(pitch,high);
        if (!present(pitch,low,high,a,b)) return Match.NO_PAIR;
        int hitsA=0, hitsB=0;
        for (int block:pitch) for (int p=block; p>0; p>>>=9) {
            int bin=p&511;
            if (bin==low) hitsA++;
            if (bin==high) hitsB++;
        }
        // A phone ring may share the neighbours of both peaks. Require both exact
        // frequencies, and only tolerate timbre changes for stable simultaneous peaks.
        if (Math.min(hitsA,hitsB)<2) return Match.NO_PAIR;
        if (Math.abs(mean(b)-mean(a)-delay)>4) return Match.TIMING;
        boolean strong = shared>=5 && Math.min(hitsA,hitsB)>=5 && Integer.bitCount(a&b)>=5;
        boolean sustained = strong && shared>=10 && hitsA+hitsB>=18 && Integer.bitCount(a&b)>=10;
        float[] unit=HomeSounds.normalized(embedding);
        return unit!=null && HomeSounds.similarity(unit,center)>=(sustained ? .18 : strong ? .50 : .75)
                ? Match.FRAME : Match.TIMBRE;
    }

    /** Two consecutive overlapping decisions, never across a blocked frame or a profile change. */
    public static final class Stream {
        private QuickBell recent;
        private long at;
        public void reset() { recent=null; }
        public boolean add(QuickBell saved, long now, int[] pitch, float[] embedding, float[] raw,
                           float[] scores, RingAdvisor.Advice advice, boolean blocked) {
            if (now<0 || saved==null || blocked || !eligible(raw,scores,advice)
                    || !validPitches(pitch) || saved.compare(pitch,embedding)!=Match.FRAME) {
                reset();
                return false;
            }
            boolean hit = recent==saved && now-at>=125 && now-at<=375;
            recent=saved;
            at=now;
            return hit;
        }
    }

    /** Candidate templates exist only between the explicit enrollment and the user's decision. */
    public static final class Draft {
        private final List<QuickBell> choices;

        private Draft(List<QuickBell> choices) {
            this.choices=choices;
        }

        public Capture trial() { return new Capture(choices); }
    }

    /** Four-second capture started by the user. Accept only complete, uninterrupted lessons. */
    public static final class Capture {
        // A change in distance can make a different partial stronger than the one
        // selected at enrollment. Bound the search and require a common anchor.
        private static final int LIMIT_PAIRS=6;
        private record Pair(QuickBell model,int quality) {}
        private final List<Pair> peaks=new ArrayList<>();
        private final List<QuickBell> targets;
        private final int[] streaks;
        private int longest, winner=-1;
        private Match closest=Match.NO_PAIR;
        private boolean interrupted, conflict;
        private long last = -1;
        private int windows;
        private int[] previous;
        private float[] prior;

        public Capture(QuickBell verify) {
            this(verify==null ? Collections.emptyList() : Collections.singletonList(verify));
        }

        private Capture(List<QuickBell> targets) {
            this.targets=targets;
            streaks=new int[targets.size()];
        }

        public void add(long elapsed, int[] pitch, float[] embedding, float[] raw,
                        float[] scores, RingAdvisor.Advice advice, boolean blocked) {
            if (elapsed<975 || elapsed>4000) return;
            if (last<0 ? elapsed>1350 : elapsed-last<125 || elapsed-last>375) interrupted=true;
            last=elapsed;
            windows++;
            float[] unit=HomeSounds.normalized(embedding);
            if (!validPitches(pitch) || !HomeSounds.valid(raw) || unit==null) interrupted=true;
            if (interrupted) return;
            for (float value:embedding) if (value<0) {
                interrupted=true;
                return;
            }
            if (blocked || !eligible(raw,scores,advice)) {
                conflict=true;
                return;
            }
            if (!targets.isEmpty()) {
                for (int i=0; i<targets.size(); i++) {
                    Match match=targets.get(i).compare(pitch,unit);
                    if (match.ordinal()>closest.ordinal()) closest=match;
                    streaks[i]=match==Match.FRAME ? streaks[i]+1 : 0;
                    // Ordinary two-frame check for the primary. An alternate must
                    // be sustained through at least three consecutive frames.
                    if (streaks[i] < (i==0 ? 2 : 3)) continue;
                    if (streaks[i]>longest || streaks[i]==longest && i<winner) {
                        longest=streaks[i];
                        winner=i;
                    }
                }
                return;
            }
            if (previous!=null) propose(pitch,unit);
            previous=pitch.clone();
            prior=unit;
        }

        private void propose(int[] pitch, float[] unit) {
            // Find a pair that persists across two adjacent views, favouring stable centers.
            int[] count=new int[LIMIT], current=new int[LIMIT], before=new int[LIMIT];
            for (int p:pitch) for (;p>0;p>>>=9) count[p&511]++;
            for (int i=20; i<LIMIT; i++) {
                if (count[i]<2) continue;
                current[i]=mask(pitch,i);
                before[i]=mask(previous,i);
                if (Integer.bitCount(current[i])<4 || Integer.bitCount(before[i])<4) continue;
                for (int j=20; j<320 && j<=i-5; j++) {
                    if (count[j]<2 || !present(pitch,j,i,current[j],current[i]) ||
                            !present(previous,j,i,before[j],before[i])) continue;
                    int now=mean(current[i])-mean(current[j]), then=mean(before[i])-mean(before[j]);
                    if (Math.abs(now-then)>4) continue;
                    int quality=count[j]+count[i]+2*(Integer.bitCount(current[i])+Integer.bitCount(current[j])
                            +Integer.bitCount(before[i])+Integer.bitCount(before[j]));
                    int rank=0;
                    while (rank<peaks.size() && peaks.get(rank).quality>=quality) rank++;
                    if (rank>=LIMIT_PAIRS) continue;
                    int old=0;
                    while (old<peaks.size() && (peaks.get(old).model.low!=j || peaks.get(old).model.high!=i)) old++;
                    if (old<rank) continue;
                    float[] sum=new float[SIZE];
                    for (int k=0;k<SIZE;k++) sum[k]=unit[k]+prior[k];
                    float[] mean=HomeSounds.normalized(sum);
                    if (mean==null) continue;
                    int shared=Math.min(Integer.bitCount(current[i]&current[j]),Integer.bitCount(before[i]&before[j]));
                    if (old<peaks.size()) peaks.remove(old);
                    peaks.add(rank,new Pair(new QuickBell(j,i,Math.round((now+then)/2f),shared,mean),quality));
                    if (peaks.size()>LIMIT_PAIRS) peaks.remove(LIMIT_PAIRS);
                }
            }
        }

        public boolean complete() { return !interrupted && windows>=11 && last>=3625; }
        public boolean detected() { return !interrupted && !conflict && (winner>=0 || !peaks.isEmpty()); }
        public boolean conflict() { return conflict; }
        public boolean verified() { return complete() && !conflict && winner>=0; }
        public Match closest() { return closest; }
        public QuickBell selected() { return verified() ? targets.get(winner) : null; }
        public QuickBell candidate() { return complete() && !conflict && !peaks.isEmpty() ? peaks.get(0).model : null; }

        public Draft draft() {
            QuickBell main=candidate();
            if (main==null) return null;
            List<QuickBell> choices=new ArrayList<>();
            for (Pair pair : peaks) {
                QuickBell model=pair.model;
                if (model!=main && (model.shared<6 || 5*pair.quality<4*peaks.get(0).quality ||
                        !(model.low==main.low || model.low==main.high ||
                          model.high==main.low || model.high==main.high))) continue;
                // The check must use the exact timbre precision of the on-disk template.
                QuickBell stored=decode(model.encode());
                if (stored==null) return null;
                choices.add(stored);
            }
            return new Draft(choices);
        }
    }

    // Persist a quantized unit prototype and two peak bins only, never a sequence of frames.
    private static final int HEADER=0x51424c01, LENGTH=16+SIZE;
    public byte[] encode() {
        ByteBuffer out = ByteBuffer.allocate(LENGTH);
        out.putInt(HEADER).putShort((short)low).putShort((short)high).putShort((short)delay).putShort((short)shared);
        float max=0;
        for (float value:center) max=Math.max(max,value);
        for (float value:center) out.put((byte)Math.round(255*value/max));
        CRC32 crc=new CRC32();
        crc.update(out.array(),0,LENGTH-4);
        return out.putInt((int)crc.getValue()).array();
    }

    public static QuickBell decode(byte[] bytes) {
        if (bytes==null || bytes.length!=LENGTH) return null;
        ByteBuffer in=ByteBuffer.wrap(bytes);
        if (in.getInt()!=HEADER) return null;
        int low=in.getShort(), high=in.getShort(), delay=in.getShort(), shared=in.getShort();
        if (shared<0 || shared>BLOCKS) return null;
        if (low<20 || low>=320 || high<low+5 || high>=LIMIT || delay<-18 || delay>18) return null;
        float[] vector=new float[SIZE];
        for (int i=0;i<SIZE;i++) vector[i]=in.get()&255;
        CRC32 crc=new CRC32();
        crc.update(bytes,0,LENGTH-4);
        if (in.getInt()!=(int)crc.getValue()) return null;
        float[] center=HomeSounds.normalized(vector);
        return center==null ? null : new QuickBell(low,high,delay,shared,center);
    }
}
