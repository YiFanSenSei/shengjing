package org.shengjing.core;

import java.util.Arrays;
import org.shengjing.core.RingAdvisor.Advice;

/** Synthetic activations isolate arbitration from the trained weights. */
public final class DuplexBellTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void scores(DuplexBell model, float wave, float transfer) {
        Arrays.fill(model.wave, -9);
        Arrays.fill(model.general, -9);
        model.wave[0] = wave;
        model.general[0] = transfer;
    }

    public static void main(String[] args) {
        float[] cue = new float[32];
        cue[1] = .08f;
        DuplexBell model = new DuplexBell();
        PulseBands bands = new PulseBands();
        float[] embedding = new float[1024];
        double[] power = new double[320];
        power[33] = 100;
        for (int i = 0; i < 19; i++) bands.append(power, 33, 100, 100);
        for (int i = 0; i < 4; i++) {
            model.observe(bands, embedding, cue);
            scores(model, 12, 12);
            check(!model.accepts(cue, true), "Warm-up bypass");
        }
        model.observe(bands, embedding, cue);
        scores(model, 4, 4);
        check(model.accepts(cue, false), "Both heads agree on a clear ring");
        cue[7] = .08f;
        cue[12] = .06f;
        check(!model.accepts(cue, true), "Digital alarm melody guard");
        cue[7] = cue[12] = 0;
        for (int k : new int[]{7, 9, 14, 17, 18}) {
            cue[k] = .95f;
            check(!model.accepts(cue, true), "Competing cue " + k);
            cue[k] = 0;
        }
        scores(model, 1, 1);
        check(!model.accepts(cue, false) && model.accepts(cue, true), "Visit-only boundary");
        model.wave[1] = model.general[1] = 4;
        check(!model.accepts(cue, true), "Clock rival must win");
        scores(model, -10, 15);
        check(!model.accepts(cue, true), "Transfer branch alone");
        scores(model, 15, -10);
        check(!model.accepts(cue, true), "Wave branch alone");
        model.reset();
        scores(model, 4, 4);
        check(!model.accepts(cue, true), "Stale scores after reset");
        bands.reset();
        check(!bands.read(new float[154]), "Spectral history retained");

        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        for (int i = 0; i < 12; i++) {
            advisor.observe(new float[15600], cue, embedding, 250L*i);
            for (Advice before : Advice.values()) {
                if (before != Advice.NONE) {
                    check(advisor.refine(before, false) == before, "Primary decision lost");
                    check(advisor.refineVisit(before, false) == before, "Visit changed a decision");
                }
            }
            check(advisor.refine(Advice.NONE, true) == Advice.NONE, "Knock overridden");
            check(!advisor.focusReady(i), "Reused previous visit");
            check(advisor.refineVisit(Advice.NONE, false) == Advice.NONE, "Premature review");
        }
        System.out.println("Duplex decision checks passed");
    }
}
