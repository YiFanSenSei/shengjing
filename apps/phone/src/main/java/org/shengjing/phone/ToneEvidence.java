package org.shengjing.phone;

/** A reason to ask about a visible alarm, never evidence for an automatic alert. */
final class ToneEvidence {
    private int stableWindows, windows;
    private long last = -1, since = -1;
    private boolean interrupted;

    void reset() {
        stableWindows = windows = 0;
        last = since = -1;
        interrupted = false;
    }

    // Adjacent windows overlap. Count only their five new 50 ms slices.
    private static boolean stableTone(int[] pitches) {
        int run = 0, previous = 0;
        for (int i=14; i<19; i++) {
            int pitch = pitches[i] & 511;
            if (pitch<20 || pitch>447) { run=0; continue; }
            run = Math.abs(pitch-previous)<=2 ? run+1 : 1;
            if (run>=3) return true;
            previous = pitch;
        }
        return false;
    }

    void observe(long elapsed, int[] pitches, boolean blocked) {
        if (elapsed<975 || elapsed>8000 || elapsed<=last) return;
        if (last<0 ? elapsed>1350 : elapsed-last<125 || elapsed-last>375) interrupted=true;
        last=elapsed;
        windows++;
        if (pitches==null || pitches.length!=19) interrupted=true;
        else if (!blocked && stableTone(pitches)) stableWindows++;
    }

    void offer(long end, long now) {
        if (!interrupted && windows>=27 && last>=7625 && stableWindows>=4
                && end>=0 && now>=end && now-end<=60_000) since=end;
    }

    boolean pending() { return since>=0; }

    boolean expire(long now) {
        if (since<0 || (now>=since && now-since<=60_000)) return false;
        reset();
        return true;
    }
}
