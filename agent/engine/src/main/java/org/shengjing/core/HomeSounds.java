package org.shengjing.core;

import java.util.EnumMap;

/** User-enrolled sounds. Only normalized centroids, never waveforms, are persisted. */
public final class HomeSounds {
    public static final int SIZE = 1024;
    public static final int EXAMPLES = 3;
    private float[] ignoredBell;
    private final EnumMap<Policy.Kind, float[]> profiles = new EnumMap<>(Policy.Kind.class);

    public static float[] normalized(float[] embedding) {
        if (embedding == null || embedding.length != SIZE) return null;
        double sum = 0;
        for (float v : embedding) sum += (double) v * v;
        if (!Double.isFinite(sum) || sum < 1e-9) return null;
        float[] unit = new float[SIZE];
        double norm = Math.sqrt(sum);
        for (int i = 0; i < SIZE; i++) unit[i] = (float) (embedding[i] / norm);
        return unit;
    }

    private static double similarity(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < SIZE; i++) dot += a[i] * b[i];
        return dot;
    }

    // A few strong chime activations can dominate the cosine for both a clock and a bell.
    // Check the rest of the pattern without storing examples or changing old centroids.
    // For a unit vector, the root mean square across its channels is 1/sqrt(SIZE).
    private static final float ACTIVE = (float) (1.0 / Math.sqrt(SIZE));

    private static boolean sameBellPattern(float[] sample, float[] saved) {
        int active = 0, shared = 0;
        for (int i = 0; i < SIZE; i++) {
            boolean a = sample[i] >= ACTIVE;
            boolean b = saved[i] >= ACTIVE;
            if (a) active++;
            if (b) active++;
            if (a && b) shared++;
        }
        // Sørensen–Dice coefficient of the two sets of active channels.
        return active > 0 && 2 * shared >= .60 * active;
    }

    public static final class Examples {
        private final float[][] examples = new float[EXAMPLES][];
        private int count;
        public int count() { return count; }

        public boolean add(float[] embedding) {
            float[] next = normalized(embedding);
            if (next == null || count == EXAMPLES) return false;
            for (int i = 0; i < count; i++) {
                if (similarity(examples[i], next) < .55) return false;
            }
            examples[count++] = next;
            return true;
        }

        public float[] centroid() {
            if (count != EXAMPLES) return null;
            float[] sum = new float[SIZE];
            for (float[] sample : examples) {
                for (int i = 0; i < SIZE; i++) sum[i] += sample[i];
            }
            return normalized(sum);
        }
    }

    public void forget(Policy.Kind kind) {
        profiles.remove(kind);
        if (kind == Policy.Kind.DOORBELL) clearIgnoredBell();
    }

    public boolean hasIgnoredBell() { return ignoredBell != null; }
    public void clearIgnoredBell() { ignoredBell = null; }

    // Only collect a sound that actually matches the personal bell. Use the unfiltered
    // decision, so a user can replace an example even if the profile is paused.
    public double bellCandidate(float[] features, float[] raw) {
        float[] unit = normalized(features);
        if (unit == null || raw == null || raw.length < 6) return 0;
        for (float score : raw) if (!(score >= 0 && score <= 1)) return 0;
        return classify(unit, raw, false) == Policy.Kind.DOORBELL
                ? similarity(unit, profiles.get(Policy.Kind.DOORBELL)) : 0;
    }

    public boolean distinctBellExample(float[] example) {
        float[] bell = profiles.get(Policy.Kind.DOORBELL);
        float[] unit = normalized(example);
        if (bell == null || unit == null) return false;
        double score = similarity(unit, bell);
        return score >= .84 && score < .95 && sameBellPattern(unit, bell);
    }

    // Require two independent captures with a consistent signature. Reject
    // an average that collapses back onto the genuine doorbell.
    public float[] ignoredBellCentroid(float[] first, float[] second) {
        if (!distinctBellExample(first) || !distinctBellExample(second)) return null;
        float[] a = normalized(first), b = normalized(second);
        if (similarity(a, b) < .90 || !sameBellPattern(a, b)) return null;
        float[] sum = new float[SIZE];
        for (int i = 0; i < SIZE; i++) sum[i] = a[i] + b[i];
        float[] mean = normalized(sum);
        return distinctBellExample(mean) && closerToIgnored(a, mean) && closerToIgnored(b, mean) ? mean : null;
    }

    private boolean closerToIgnored(float[] sample, float[] candidate) {
        double distractor = similarity(sample, candidate);
        double bell = similarity(sample, profiles.get(Policy.Kind.DOORBELL));
        return distractor >= .90 && distractor - bell >= .04 && sameBellPattern(sample, candidate);
    }

    public boolean rememberIgnoredBell(float[] example) {
        if (!distinctBellExample(example)) return false;
        ignoredBell = normalized(example);
        return true;
    }
    public boolean has(Policy.Kind kind) { return profiles.containsKey(kind); }
    public boolean empty() { return profiles.isEmpty(); }

    public boolean remember(Policy.Kind kind, float[] centroid) {
        float[] vector = normalized(centroid);
        if (vector == null) return false;
        if (kind == Policy.Kind.DOORBELL) clearIgnoredBell();
        profiles.put(kind, vector);
        return true;
    }

    // An example must be supported by the generic model. Speech or unrelated background
    // cannot be taught as a doorbell simply by pressing a button at the wrong time.
    public static float support(Policy.Kind kind, float[] raw) {
        return switch (kind) {
            case DOORBELL -> Math.max(raw[1], raw[5]);
            case KNOCK -> Math.max(raw[0], (float) Math.sqrt(raw[3] * raw[4]));
            case ALARM -> raw[2];
        };
    }

    public Policy.Kind match(float[] features, float[] raw) {
        return match(features, raw, false);
    }

    /** A paused profile must also stop competing with the other personal sounds. */
    public Policy.Kind match(float[] features, float[] raw, boolean skipDoorbell) {
        if (empty()) return null;
        float[] unit = normalized(features);
        if (unit == null) return null;
        Policy.Kind result = classify(unit, raw, skipDoorbell);
        if (result == Policy.Kind.DOORBELL && ignoredBell != null && closerToIgnored(unit,ignoredBell))
            return null;
        return result;
    }

    private Policy.Kind classify(float[] unit, float[] raw, boolean skipDoorbell) {
        double best = 0, next = 0;
        Policy.Kind winner = null;
        for (var entry : profiles.entrySet()) {
            if (skipDoorbell && entry.getKey() == Policy.Kind.DOORBELL) continue;
            double score = similarity(entry.getValue(), unit);
            if (score > best) {
                next = best;
                best = score;
                winner = entry.getKey();
            } else {
                next = Math.max(score, next);
            }
        }
        if (winner == null || best < .84 || best - next < .07 || !(support(winner, raw) >= .025f)) return null;
        for (Policy.Kind other : Policy.Kind.values()) {
            if (other != winner && support(other, raw) >= .40f) return null;
        }
        if (winner == Policy.Kind.DOORBELL && !sameBellPattern(unit, profiles.get(winner))) return null;
        return winner;
    }
}
