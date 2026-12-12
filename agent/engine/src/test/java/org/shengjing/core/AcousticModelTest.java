package org.shengjing.core;

import java.nio.ByteBuffer;
import java.util.Arrays;

public final class AcousticModelTest {
    private static float[] activations(int... indices) {
        float[] values = new float[AcousticModel.DIMENSIONS];
        for (int index : indices) values[index] = 40;
        return values;
    }

    private static void householdDoorbell() {
        float[] reference = activations(1, 2, 3, 4, 5);
        float[] different = activations(1, 2, 6, 7, 8);
        float[] similar = activations(1, 2, 3, 7, 8);
        // A shared dominant response makes both cosine similarities exceed .90.
        reference[1] = different[1] = similar[1] = 240;
        float[] raw = {0, .12f, .02f, 0, 0, .05f};
        HomeSounds profile = new HomeSounds();
        var bell = Policy.Kind.DOORBELL;
        profile.remember(bell, reference);
        if (profile.match(different, raw) != null)
            throw new AssertionError("One dominant channel cannot turn a clock into a personal bell");
        if (profile.match(similar, raw) != bell)
            throw new AssertionError("Accept 60% overlap despite weaker channel changes");
        for (int i = 0; i < similar.length; i++) similar[i] /= 4;
        if (profile.match(similar, raw) != bell) throw new AssertionError("Gain invariance");
        raw[2] = .50f;
        if (profile.match(reference, raw) != null) throw new AssertionError("Strong alarm still wins");
        profile.forget(bell);
        for (var kind : new Policy.Kind[]{Policy.Kind.ALARM, Policy.Kind.KNOCK}) {
            profile.remember(kind, reference);
            float[] evidence = new float[6];
            evidence[kind.ordinal()] = .15f;
            if (profile.match(different, evidence) != kind)
                throw new AssertionError("Only doorbells require the pattern check");
            profile.forget(kind);
        }
    }

    public static void main(String[] args) {
        householdDoorbell();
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
