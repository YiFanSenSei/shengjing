package org.shengjing.core;

import java.util.EnumMap;

/** User-enrolled sounds. Only normalized centroids, never waveforms, are persisted. */
public final class HomeSounds {
    public static final int SIZE = 1024;
    public static final int EXAMPLES = 3;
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

    public void forget(Policy.Kind kind) { profiles.remove(kind); }
    public boolean has(Policy.Kind kind) { return profiles.containsKey(kind); }
    public boolean empty() { return profiles.isEmpty(); }

    public boolean remember(Policy.Kind kind, float[] centroid) {
        float[] vector = normalized(centroid);
        if (vector == null) return false;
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
        if (empty()) return null;
        float[] unit = normalized(features);
        if (unit == null) return null;
        double best = 0, next = 0;
        Policy.Kind winner = null;
        for (var entry : profiles.entrySet()) {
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
        return winner;
    }
}
