package org.shengjing.core;

/**
 * Causal second look at an ambiguous impact pair. An actual pair is required
 * to arm the review. No samples, embeddings or notification objects are kept.
 */
final class DeferredKnock {
    private long first = -1, last = -1, owner = -1;
    private int remaining;

    void reset() {
        first = last = owner = -1;
        remaining = 0;
    }

    boolean review(boolean pair, boolean veto, float[] raw, double support, boolean cluttered,
                   float wave, float general, long at, long focus, boolean ring) {
        // Never carry a request across a task change, skipped hop or discontinuity.
        if (first >= 0 && (focus != owner || at - last < 125 || at - last > 375 || at - first > 500))
            reset();
        if (at < 0 || veto || ring || raw[1] >= .08f || raw[2] >= .08f || raw[5] >= .08f
                || !Double.isFinite(support) || !Float.isFinite(wave) || !Float.isFinite(general)
                || raw[0] >= Policy.ENHANCED_THRESHOLD || support >= .97) {
            reset();
            return pair;
        }
        // A clear current pair or evidence above the ordinary temporal floor
        // passes immediately. Review only a weak pair in a busy background.
        boolean doubtful = wave < -4 && general < -4 && .42*wave + .58*general < -9;
        if (pair && (!cluttered || raw[0] >= .10f || support >= .94 || !doubtful)) {
            reset();
            return true;
        }
        if (first >= 0) {
            if (!doubtful) {
                reset();
                return true;
            }
            // The same pair can recur in overlapping windows. Do not extend
            // its deadline on every hop.
            last = at;
            if (--remaining == 0) reset();
        } else if (pair) {
            first = last = at;
            owner = focus;
            remaining = 2;
        }
        return false;
    }
}
