package org.shengjing.core;

import org.shengjing.core.RingAdvisor.Advice;

/** Deterministic boundary and state checks, no audio recordings or device input. */
public final class ResidenceBellTest {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    // Deliberately align a synthetic feature with the head so the test can
    // exercise the guards and cooldown independently of recognition accuracy.
    private static float[] feature(boolean lowContrast) {
        float[] x = new float[1024];
        for (int i=0; i<x.length; i++) {
            double value = ResidenceWeights.HEAD[i] - (lowContrast ? .3*ContrastWeights.VALUES[i] : 0);
            x[i] = (float)Math.min(255, Math.max(0, value/100));
        }
        return x;
    }

    private static float[] envelope() {
        float[] pcm = new float[15600];
        for (int i=0; i<pcm.length; i++)
            pcm[i] = (float)(Math.sin(.24*i)*(((i+400)/800)%2==0 ? 1 : .15));
        return pcm;
    }

    private static Advice step(RingAdvisor a, long now, float[] x, float[] y, boolean knock, boolean visit) {
        Advice observed = a.observe(envelope(), y, x, now);
        Advice prior = a.recoverResidence(a.review(observed), knock);
        return visit ? a.supplementVisit(prior, knock) : prior;
    }

    public static void main(String[] args) {
        check(ResidenceWeights.CENTRES.length == ResidenceWeights.SCALE.length, "quantization mismatch");
        check(ResidenceWeights.HEAD.length == 1024+ResidenceWeights.SCALE.length+125+64+1, "head width");
        for (int i=0; i<ResidenceWeights.SCALE.length; i++)
            check(ResidenceWeights.CENTRES[i].length == 1024 && ResidenceWeights.SCALE[i] > 0, "centre");
        float[] strong = feature(false), weak = feature(true);
        float[] y = new float[32];
        y[9] = .14f;
        RingAdvisor a = RingAdvisor.room(RingAdvisor.labels());
        for (int i=0; i<4; i++) check(step(a, i*250L, strong, y, false, false)==Advice.NONE, "warm-up");
        check(step(a, 1000, strong, y, true, false) == Advice.NONE, "knock has priority");
        check(step(a, 1250, strong, y, false, false) == Advice.ROOM_BELL, "missed strong evidence");
        check(step(a, 1500, strong, y, false, true) == Advice.NONE, "duplicate supplement");
        check(step(a, 2500, strong, y, false, false) == Advice.NONE, "gap must reset");
        a.reset();
        for (int i=0; i<6; i++) check(step(a, i*250L, weak, y, false, false)==Advice.NONE, "task leakage");
        check(step(a, 1500, weak, y, true, true) == Advice.NONE, "visit cannot override knock");
        check(step(a, 1750, weak, y, false, true) == Advice.ROOM_BELL, "active visit");
        check(step(a, 2000, weak, y, false, true) == Advice.NONE, "duplicate visit");
        boolean recovered = false;
        for (int i=9; i<15; i++) recovered |= step(a, i*250L, strong, y, false, false)==Advice.ROOM_BELL;
        check(recovered, "a visit suppressed ordinary recognition");
        for (Advice value : Advice.values()) if (value != Advice.NONE) {
            check(a.supplementResidence(value, false)==value, "lost existing advice");
            check(a.supplementVisit(value, false)==value, "visit overwrote existing advice");
        }
        a.reset();
        y[8] = .85f;
        for (int i=0; i<10; i++)
            check(step(a, i*250L, weak, y, false, true)!=Advice.ROOM_BELL, "alarm precedence");
        y[8] = 0;
        ResidenceBell b = new ResidenceBell();
        RoomEvidence room = new RoomEvidence();
        BellSpectrum spectrum = new BellSpectrum();
        ChimeContour contour = new ChimeContour(spectrum);
        for (int i=0; i<70; i++) {
            float[] pcm = envelope();
            contour.observe(pcm, i*250L);
            spectrum.score();
            b.append(pcm, strong, y, spectrum);
            room.append(strong);
            if (i==4) {
                check(Math.abs(b.score(0)-12.4166)<.001, "feature order or scale");
                check(Math.abs(b.score(1)-12.9352)<.001, "previous score");
            }
            if (i>4) check(b.accepts(y, room), "history wrap");
        }
        b.reset();
        check(!b.accepts(y, room), "reset retained a chime");
        System.out.println("Residential bell checks passed");
    }
}
