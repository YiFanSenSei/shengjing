package org.shengjing.core;

import java.util.Arrays;

/** Short strikes can be over before a sustained note is confirmed. Require four
 * distinct frequency landmarks in the same order, including a high partial. */
final class BellPhrase {
    private static final int LIMIT = 6, SPAN = 18;
    final int[] bins;
    private final int[] min, max;

    private BellPhrase(int[] bins, int[] min, int[] max, int length) {
        this.bins = Arrays.copyOf(bins,length);
        this.min = Arrays.copyOf(min,length);
        this.max = Arrays.copyOf(max,length);
    }

    private static boolean present(int frame, int pitch) {
        return Math.abs((frame & 511)-pitch) <= 1 || Math.abs((frame >>> 9)-pitch) <= 1;
    }

    private static boolean fresh(int[] bins, int count, int pitch) {
        if (pitch < 24 || pitch > 319) return false;
        for (int i=0; i<count; i++) if (Math.abs(bins[i]-pitch) < 5) return false;
        return true;
    }

    private static int find(BellLayers.Stream t, int expected, int last, int pitch) {
        for (int shift : SHIFTS) {
            int i = expected+shift;
            if (i > last && i < t.count && present(t.frames[i],pitch)) return i;
        }
        return -1;
    }

    private static final int[] SHIFTS = {0,-1,1,-2,2,-3,3,-4,4,-5,5,-6,6,-7,7,-8,8};

    /** Align three short passages with free starting offsets. Ignore unrelated
     * peaks, but never reuse a frame or treat a sustained pitch as two notes. */
    static BellPhrase learn(BellLayers.Stream a, BellLayers.Stream b, BellLayers.Stream c) {
        if (a.count > 80 || b.count > 80 || c.count > 80) return null;
        BellPhrase best = aligned(a,b,c);
        best = better(best,aligned(b,c,a));
        return better(best,aligned(c,a,b));
    }

    private int precision() {
        int score = bins.length*64;
        for (int i=1; i<bins.length; i++) score -= max[i]-min[i];
        return score;
    }

    private static BellPhrase better(BellPhrase a, BellPhrase b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a.precision() != b.precision()) return a.precision() > b.precision() ? a : b;
        return a.encode().compareTo(b.encode()) < 0 ? a : b;
    }

    private static BellPhrase aligned(BellLayers.Stream a, BellLayers.Stream b, BellLayers.Stream c) {
        int[] bins = new int[LIMIT], lo = new int[LIMIT], hi = new int[LIMIT];
        BellPhrase best = null;
        int bestScore = 0;
        // Limit alignment work even when a recording is a nearly constant tone.
        for (int i=0; i<a.count; i++) for (int shift=0; shift<=9; shift+=9) {
            int first = (a.frames[i] >>> shift) & 511;
            if (!fresh(bins,0,first) || i>0 && present(a.frames[i-1],first)) continue;
            bins[0] = first;
            for (int j=0; j<b.count; j++) {
                if (!present(b.frames[j],first) || j>0 && present(b.frames[j-1],first)) continue;
                for (int k=0; k<c.count; k++) {
                    if (!present(c.frames[k],first) || k>0 && present(c.frames[k-1],first)) continue;
                    int length = 1, u = i, v = j, w = k, spread = 0, high = first;
                    for (int d=1; d<=SPAN && i+d<a.count && length<LIMIT; d++) {
                        for (int side=0; side<=9; side+=9) {
                            int pitch = (a.frames[i+d] >>> side) & 511;
                            if (!fresh(bins,length,pitch)) continue;
                            int y = find(b,j+d,v,pitch), z = find(c,k+d,w,pitch);
                            if (y < 0 || z < 0) continue;
                            int shortest = Math.min(i+d-u,Math.min(y-v,z-w));
                            int longest = Math.max(i+d-u,Math.max(y-v,z-w));
                            if (longest > 13) continue;
                            spread += longest-shortest;
                            high = Math.max(high,pitch);
                            bins[length] = pitch;
                            lo[length] = Math.max(1,shortest-1);
                            hi[length] = longest+1;
                            length++;
                            u=i+d;
                            v=y;
                            w=z;
                            break;
                        }
                    }
                    int score = length*64-spread;
                    if (length >= 4 && high >= 64 && score > bestScore) {
                        bestScore = score;
                        best = new BellPhrase(bins,lo,hi,length);
                    }
                }
            }
        }
        return best;
    }

    boolean matches(BellLayers.Stream s) {
        return back(s,s.count-1,bins.length-1,bins.length>=5,0,false);
    }

    private boolean back(BellLayers.Stream s, int at, int index, boolean maySkip, int secondary, boolean skipped) {
        if (at < 0 || !present(s.frames[at%s.frames.length],bins[index])) return false;
        int f = s.frames[at%s.frames.length];
        if (Math.abs((f & 511)-bins[index]) > 1) secondary++;
        // If a note is missing, require all but one remaining tone to be dominant.
        if (skipped && secondary > 1) return false;
        if (index == 0) return true;
        for (int gap=min[index]; gap<=max[index]; gap++) {
            if (back(s,at-gap,index-1,maySkip,secondary,skipped)) return true;
        }
        // One weak middle partial may be masked. Keep both endpoints, chronological
        // order and the total elapsed time over the missing landmark.
        if (maySkip && index >= 2) {
            for (int gap=min[index]+min[index-1]; gap<=max[index]+max[index-1]; gap++)
                if (back(s,at-gap,index-2,false,secondary,true)) return true;
        }
        return false;
    }

    String encode() {
        StringBuilder s = new StringBuilder("short1");
        for (int i=0; i<bins.length; i++) s.append(',').append(bins[i]).append(',').append(min[i])
                .append(',').append(max[i]);
        return s.toString();
    }

    static BellPhrase decode(String[] fields) {
        int n = (fields.length-1)/3;
        if (n < 4 || n > LIMIT || fields.length != 3*n+1) return null;
        int[] bins = new int[n], min = new int[n], max = new int[n];
        int high = 0;
        try {
            for (int i=0; i<n; i++) {
                bins[i] = Integer.parseInt(fields[3*i+1]);
                min[i] = Integer.parseInt(fields[3*i+2]);
                max[i] = Integer.parseInt(fields[3*i+3]);
                if (!fresh(bins,i,bins[i]) || (i==0 ? min[i]!=0 || max[i]!=0 :
                        min[i]<1 || max[i]>14 || min[i]>max[i])) return null;
                high = Math.max(high,bins[i]);
            }
        } catch (NumberFormatException bad) { return null; }
        return high < 64 ? null : new BellPhrase(bins,min,max,n);
    }
}
