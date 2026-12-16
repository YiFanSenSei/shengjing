package org.shengjing.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

/** Check Java/Python parity on synthetic normalized inputs, with stream resets. */
public final class EventProbe {
    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var out = new DataOutputStream(System.out);
        var window = new EventWindow();
        float[] vector = new float[1056];
        for (int n = input.readInt(); n != -1; n = input.readInt()) {
            if (n < 1 || n > 200) throw new IllegalArgumentException("Invalid count");
            window.reset();
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < vector.length; j++) vector[j] = input.readFloat();
                window.step(vector);
                for (float v : window.scores) out.writeFloat(v);
            }
        }
        out.flush();
        checkChoices();
    }

    private static void checkChoices() {
        var reviewer = new EventReview();
        float[] supported = {4, -6, -10}, raw = new float[6], cues = new float[32];
        cues[0] = .04f;
        var none = RingAdvisor.Advice.NONE;
        if (reviewer.decide(supported, supported, supported, cues, raw, .02, false, none,
                true, false) != RingAdvisor.Choice.BELL) throw new AssertionError("agreed doorbell");
        for (var advice : RingAdvisor.Advice.values()) {
            if (advice != none && reviewer.decide(supported, supported, supported, cues, raw, .02,
                    false, advice, true, true) != RingAdvisor.Choice.KEEP)
                throw new AssertionError("overrode prior advice");
        }
        for (int i : new int[]{0, 1, 2, 5}) {
            raw[i] = .72f;
            if (reviewer.decide(supported, supported, supported, cues, raw, .02,
                    false, none, true, true) != RingAdvisor.Choice.KEEP)
                throw new AssertionError("overrode explicit target");
            raw[i] = 0;
        }
        if (reviewer.decide(supported, supported, supported, cues, raw, .99, true, none,
                true, false) != RingAdvisor.Choice.KEEP) throw new AssertionError("protected knock");
        if (reviewer.decide(supported, supported, supported, cues, raw, .02, false, none,
                false, true) != RingAdvisor.Choice.KEEP) throw new AssertionError("ignored cooldown");
        float[] scene = new float[521];
        scene[349] = .9f;
        if (EventReview.competing(scene)) throw new AssertionError("direct bell");
        for (int label : new int[]{19, 67, 110, 198, 302, 394, 435}) {
            scene[label] = .4f;
            if (!EventReview.competing(scene)) throw new AssertionError("competing sound");
            scene[label] = 0;
        }
        if (!EventReview.competing(new float[32])) throw new AssertionError("wrong label set");

        PulseBands tone = new PulseBands();
        double[] spectrum = new double[320];
        spectrum[64] = 1;
        for (int i = 0; i < 4; i++) tone.append(spectrum, 64, 1, 1);
        if (!tone.steadyTone()) throw new AssertionError("stable note");
        tone.reset();
        if (tone.steadyTone()) throw new AssertionError("note carried across reset");
        for (int i = 0; i < 30; i++) tone.append(spectrum, 64, .02, 1);
        if (tone.steadyTone()) throw new AssertionError("broadband noise");
        for (int i = 0; i < 30; i++) tone.append(spectrum, 250, 1, 1);
        if (tone.steadyTone()) throw new AssertionError("isolated high beep");

        float[] adverse = {-7, -7, -12};
        if (reviewer.decide(adverse, adverse, adverse, cues, raw, .03, true, none,
                true, false) != RingAdvisor.Choice.REJECT_PAIR) throw new AssertionError("weak pair");
        if (reviewer.decide(adverse, adverse, adverse, cues, raw, .8, true, none,
                true, false) != RingAdvisor.Choice.KEEP) throw new AssertionError("credible pair");
        float[] bad = {Float.NaN, 0, 0};
        if (reviewer.decide(bad, supported, supported, cues, raw, .02, false, none,
                true, true) != RingAdvisor.Choice.KEEP) throw new AssertionError("invalid score");
    }
}
