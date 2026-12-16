package org.shengjing.core;

/** A negative vote only on the peak shortcut. The ordinary pulse-shape
 * check still gets to inspect this pair and all remaining pairs. */
final class ImpactGuard {
    private ImpactGuard() {}

    static boolean ambiguous(float knock, double confidence, float[] embedding) {
        if (!(knock > 0 && knock < .10f && confidence > 0 && confidence < .875)
                || embedding == null || embedding.length != ImpactGuardWeights.VALUES.length) return false;
        double sum = 0, dot = 0;
        for (int i = 0; i < embedding.length; i++) {
            double value = embedding[i];
            if (!(value >= 0 && value <= 255)) return false;
            sum += value;
            dot += Math.sqrt(value) * ImpactGuardWeights.VALUES[i];
        }
        // Square-rooted, normalized YAMNet embedding. Margin in 1/10000 units.
        return sum > 0 && dot / Math.sqrt(sum) + ImpactGuardWeights.BIAS < -12500;
    }
}
