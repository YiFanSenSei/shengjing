package org.shengjing.core;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import org.shengjing.core.Policy.Kind;

/**
 * A single explicitly enrolled chime. Learns two recurring spectral peaks, their
 * timing and their joint timbre. The second ring is a held-out check, never fitted.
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

    private boolean matches(int[] pitch, float[] embedding) {
        int a=mask(pitch,low), b=mask(pitch,high);
        if (!present(pitch,low,high,a,b) || Math.abs(mean(b)-mean(a)-delay)>4) return false;
        int hitsA=0, hitsB=0;
        for (int block:pitch) for (int p=block; p>0; p>>>=9) {
            int bin=p&511;
            if (bin==low) hitsA++;
            if (bin==high) hitsB++;
        }
        // A phone ring may share the neighbours of both peaks. Require both exact
        // frequencies, and only tolerate timbre changes for stable simultaneous peaks.
        if (Math.min(hitsA,hitsB)<2) return false;
        boolean strong = shared>=5 && Math.min(hitsA,hitsB)>=5 && Integer.bitCount(a&b)>=5;
        boolean sustained = strong && shared>=10 && hitsA+hitsB>=18 && Integer.bitCount(a&b)>=10;
        float[] unit=HomeSounds.normalized(embedding);
        return unit!=null && HomeSounds.similarity(unit,center)>=(sustained ? .18 : strong ? .50 : .75);
    }

    /** Two consecutive overlapping decisions, never across a blocked frame or a profile change. */
    public static final class Stream {
        private QuickBell recent;
        private long at;
        public void reset() { recent=null; }
        public boolean add(QuickBell saved, long now, int[] pitch, float[] embedding, float[] raw,
                           float[] scores, RingAdvisor.Advice advice, boolean blocked) {
            if (now<0 || saved==null || blocked || !eligible(raw,scores,advice)
                    || !validPitches(pitch) || !saved.matches(pitch,embedding)) {
                reset();
                return false;
            }
            boolean hit = recent==saved && now-at>=125 && now-at<=375;
            recent=saved;
            at=now;
            return hit;
        }
    }

    /** Four-second capture started by the user. Accept only complete, uninterrupted lessons. */
    public static final class Capture {
        private final QuickBell trial;
        private final Stream check = new Stream();
        private boolean interrupted, conflict, matched;
        private long last = -1;
        private int windows;
        private QuickBell candidate;
        private int[] previous;
        private float[] prior;
        private int best;

        public Capture(QuickBell verify) { trial=verify; }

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
            if (trial!=null) {
                matched |= check.add(trial,elapsed,pitch,unit,raw,scores,advice,false);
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
                    if (quality<=best) continue;
                    float[] sum=new float[SIZE];
                    for (int k=0;k<SIZE;k++) sum[k]=unit[k]+prior[k];
                    float[] mean=HomeSounds.normalized(sum);
                    if (mean==null) continue;
                    int shared=Math.min(Integer.bitCount(current[i]&current[j]),Integer.bitCount(before[i]&before[j]));
                    candidate=new QuickBell(j,i,Math.round((now+then)/2f),shared,mean);
                    best=quality;
                }
            }
        }

        public boolean complete() { return !interrupted && windows>=11 && last>=3625; }
        public boolean detected() { return !interrupted && !conflict && (matched || candidate!=null); }
        public boolean conflict() { return conflict; }
        public boolean verified() { return complete() && !conflict && matched; }
        public QuickBell candidate() { return complete() && !conflict ? candidate : null; }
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
