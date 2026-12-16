package org.shengjing.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Two independently calibrated transfer heads on pooled YAMNet activations. */
public final class AcousticModel {
    private AcousticModel() {}

    public static final int DIMENSIONS = 1024;
    private static final String MODEL_SHA = "10c95ea3eb9a7bb4cb8bddf6feb023250381008177ac162ce169694d05c317de";
    private static final String FEATURE_SHA = "fe3165b659377dcf4f8fcf92d526118f259c89ed81f2f09af7572ee7dce98fdf";

    /**
     * Expose the existing pre-classification vector, without running a second interpreter.
     * Tensor indices and the location of the output offset belong exclusively to the
     * pinned FlatBuffer. Refuse any other graph before editing our private copy.
     */
    public static ByteBuffer exposeEmbedding(ByteBuffer mappedYamnet) {
        checkDigest(mappedYamnet, MODEL_SHA);
        final int outputPointer = 3836216;
        int alignedSize = (mappedYamnet.remaining() + 3) & ~3;
        ByteBuffer graph = ByteBuffer.allocateDirect(alignedSize + 12).order(ByteOrder.LITTLE_ENDIAN);
        graph.put(mappedYamnet.duplicate());
        graph.position(alignedSize);
        graph.putInt(outputPointer, alignedSize - outputPointer);
        graph.putInt(2).putInt(120).putInt(115);
        graph.rewind();
        checkDigest(graph, FEATURE_SHA);
        return graph;
    }

    private static void checkDigest(ByteBuffer buffer, String expected) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(buffer.duplicate());
            byte[] bytes = digest.digest();
            for (int i = 0; i < bytes.length; i++) {
                int value = Integer.parseInt(expected.substring(i * 2, i * 2 + 2), 16);
                if ((bytes[i] & 255) != value) throw new IllegalArgumentException("Unexpected YAMNet graph");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Input scores are knock, doorbell, alarm. Features are the signed int8
     * output plus 128. L2 normalization cancels the common quantization scale.
     * Only a validated high-confidence decision can raise a base score.
     */
    public static void enhance(float[] scores, float[] embedding) {
        if (scores.length != 3 || embedding.length != DIMENSIONS) {
            throw new IllegalArgumentException("Expected three scores and 1024 features");
        }
        project(embedding).enhance(scores);
    }

    /** One projection per captured frame. Consumers must not mutate its feature vector. */
    public static final class Projection {
        final float[] embedding;
        final double bell;
        public final double knock;

        private Projection(float[] embedding, double knock, double bell) {
            this.embedding=embedding;
            this.knock=knock;
            this.bell=bell;
        }

        public void enhance(float[] scores) {
            if (scores.length != 3) throw new IllegalArgumentException("Expected three scores");
            for (float score : scores) {
                if (!Float.isFinite(score) || score < 0 || score > 1) return;
            }
            if (knock >= .97) scores[0] = Math.max(scores[0], (float) knock);
            // Complementary bell evidence never suppresses an independent alarm.
            if (scores[1] >= .03f && scores[1] > scores[2] && bell >= .935)
                scores[1] = Math.max(scores[1], (float) bell);
        }
    }

    public static Projection project(float[] embedding) {
        if (embedding.length != DIMENSIONS) throw new IllegalArgumentException("Expected 1024 features");
        double energy = 0, knock = 0, bell = 0;
        for (int i = 0; i < DIMENSIONS; i++) {
            float value = embedding[i];
            if (!(value >= 0 && value <= 255)) return new Projection(embedding, Double.NaN, Double.NaN);
            energy += value * value;
            knock += value * AcousticWeights.KNOCK[i];
            bell += value * AcousticWeights.DOORBELL[i];
        }
        if (energy == 0) return new Projection(embedding, 0, 0);
        double norm = Math.sqrt(energy);
        return new Projection(embedding, logistic(knock / norm + AcousticWeights.KNOCK_BIAS),
                logistic(bell / norm + AcousticWeights.DOORBELL_BIAS));
    }

    /** Raw transfer evidence for the temporal model, before applying the single-frame gate. */
    static double bellConfidence(float[] embedding) {
        return confidence(embedding, AcousticWeights.DOORBELL, AcousticWeights.DOORBELL_BIAS);
    }

    /** Support for two physical impacts only. This never raises a direct alert score. */
    public static double knockConfidence(float[] embedding) {
        return confidence(embedding, AcousticWeights.KNOCK, AcousticWeights.KNOCK_BIAS);
    }

    private static double confidence(float[] embedding, short[] weights, int bias) {
        if (embedding == null || embedding.length != DIMENSIONS) return Double.NaN;
        double energy = 0, dot = 0;
        for (int i=0; i<DIMENSIONS; i++) {
            float value = embedding[i];
            if (!(value >= 0 && value <= 255)) return Double.NaN;
            energy += value * value;
            dot += value * weights[i];
        }
        return energy == 0 ? 0 : logistic(dot / Math.sqrt(energy) + bias);
    }

    private static double logistic(double milliLogit) {
        return 1.0 / (1.0 + Math.exp(-milliLogit / 1000));
    }
}
