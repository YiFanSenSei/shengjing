package org.shengjing.core;

/**
 * On-screen placement advice, independent of recognition and delivery. Input is the
 * level of an already processed, overlapping audio window, not calibrated sound pressure.
 * Keep one quiet reference and timers only. No samples, level log, or wall clock.
 */
public final class ListeningConditions {
    public enum Hint { NONE, NO_SIGNAL, HIGH_INPUT }

    private static final long GAP_MS=650, HIGH_MS=12_000, ZERO_MS=5_000, CLEAR_MS=3_000;
    private long last=-1, zero=-1, high=-1, lastHigh=-1, quiet=-1;
    private double reference, quietMax;
    private boolean showingHigh, hidden;

    public void reset() {
        last=zero=high=lastHigh=quiet=-1;
        reference=quietMax=Double.NaN;
        showingHigh=hidden=false;
    }

    public ListeningConditions() { reset(); }

    /** Elapsed capture milliseconds, normally 250 ms apart. Never bridge a dropout. */
    public void observe(long at,double dbfs) {
        if (at<0 || Double.isNaN(dbfs) || dbfs>0) { reset(); return; }
        if (at<=last) return;
        if (last>=0 && at-last>GAP_MS) reset();
        last=at;
        if (dbfs==Double.NEGATIVE_INFINITY) {
            if (zero<0) zero=at;
            quiet=high=lastHigh=-1;
            showingHigh=hidden=false;
            return;
        }
        zero=-1;
        // Learn from a sustained quiet interval, never a single low frame. Use the
        // loudest value in that interval so a pause in conversation is insufficient.
        if (dbfs<=-42) {
            if (quiet<0) { quiet=at; quietMax=dbfs; }
            quietMax=Math.max(quietMax,dbfs);
            if (at-quiet>=5_000) {
                reference=quietMax;
                quiet=-1;
            }
        } else quiet=-1;
        // Bound per-device adaptation. Tiny relative changes near silence must not
        // prompt a user to move the phone. Also handle a loud start with no reference.
        double threshold=Double.isNaN(reference) ? -26 : Math.max(-38,reference+12);
        if (dbfs>=threshold) {
            if (high<0) high=at;
            lastHigh=at;
            if (at-high>=HIGH_MS) showingHigh=true;
        } else if (lastHigh>=0 && at-lastHigh>=(showingHigh ? CLEAR_MS : 1000)) {
            high=lastHigh=-1;
            showingHigh=hidden=false;
        }
    }

    public Hint current(long now) {
        if (last<0 || now<last || now-last>1500) return Hint.NONE;
        if (zero>=0 && last-zero>=ZERO_MS) return Hint.NO_SIGNAL;
        return showingHigh && !hidden ? Hint.HIGH_INPUT : Hint.NONE;
    }

    /** A muted placement hint must never suppress a subsequent input fault. */
    public void hidePlacement() { if (showingHigh) hidden=true; }
}
