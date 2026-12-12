package org.shengjing.core;

import java.nio.ByteBuffer;
import java.util.Arrays;

public final class AcousticModelTest {
    private static float[] activations(int... indices) {
        float[] values = new float[AcousticModel.DIMENSIONS];
        for (int index : indices) values[index] = 40;
        return values;
    }

    public static void main(String[] args) {
        float[] scores = {0.01f, 0.03f, 0.02f};
        float[] knock = activations(838, 130, 901, 980, 864, 344, 593, 263, 386, 669, 47, 178);
        AcousticModel.enhance(scores, knock);
        if (scores[0] < .97f || scores[2] != .02f) throw new AssertionError("Knock head");

        float[] bell = activations(667, 56, 600, 358, 31, 978, 245, 151, 174, 121);
        AcousticModel.enhance(scores, bell);
        if (scores[1] < .935f || scores[2] != .02f) throw new AssertionError("Bell head");
        float[] alarm = {0, .08f, .8f};
        float[] baseline = alarm.clone();
        AcousticModel.enhance(alarm, bell);
        if (!Arrays.equals(alarm, baseline)) throw new AssertionError("Competing alarm");
        knock[1023] = Float.NaN;
        AcousticModel.enhance(alarm, knock);
        if (!Arrays.equals(alarm, baseline)) throw new AssertionError("Invalid features");
        try {
            AcousticModel.exposeEmbedding(ByteBuffer.allocate(256));
            throw new AssertionError("Accepted an unknown model");
        } catch (IllegalArgumentException expected) {
            // The audio service can fall back to its original interpreter.
        }
    }
}
