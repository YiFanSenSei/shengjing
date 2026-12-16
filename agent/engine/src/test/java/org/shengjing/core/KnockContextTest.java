package org.shengjing.core;

public final class KnockContextTest {
    private static int passed;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Context check " + (passed+1));
        passed++;
    }

    private static void deferred() {
        DeferredKnock gate = new DeferredKnock();
        float[] low = {.03f, 0, 0, 0, 0, 0};
        check(!gate.review(false, false, low, .5, true, 2, 3, 250, 1, false));
        check(!gate.review(true, false, low, .7, true, -12, -11, 500, 1, false));
        check(!gate.review(false, false, low, .5, false, -12, -11, 750, 1, false));
        check(gate.review(false, false, low, .5, false, 2, 3, 1000, 1, false));
        check(!gate.review(false, false, low, .5, false, 2, 3, 1250, 1, false));
        for (int i = 0; i < 3; i++)
            check(!gate.review(true, false, low, .5, true, -12, -11, 1500 + i*250, 1, false));
        check(!gate.review(false, false, low, .5, false, 2, 3, 2250, 1, false));

        // Direct, quiet-background and supported pairs are never deferred.
        check(gate.review(true, false, low, .5, false, -11, -12, 2500, -1, false));
        check(gate.review(true, false, low, .95, true, -11, -12, 2750, -1, false));
        check(gate.review(true, false, low, .5, true, -11, 1, 3000, -1, false));
        low[0] = .10f;
        check(gate.review(true, false, low, .5, true, -11, -12, 3250, -1, false));
        low[0] = .03f;
        check(gate.review(true, false, low, .5, true, -11, -12, 3500, -1, true));
        for (int i = 0; i < 10; i++) {
            gate.reset();
            check(!gate.review(true, false, low, .5, true, -11, -12, 4000, 1, false));
            if (i == 0) gate.reset();
            long at = i == 1 ? 4500 : i == 2 ? 4000 : 4250;
            long focus = i == 3 ? 2 : i == 4 ? -1 : 1;
            if (i == 5) low[2] = .5f;
            if (i == 6) low[5] = .2f;
            check(!gate.review(false, i == 7, low, .5, false,
                    i == 8 ? Float.NaN : 2, 3, at, focus, i == 9));
            low[2] = low[5] = 0;
            check(!gate.review(false, false, low, .5, false, 2, 3, 4500, 1, false));
        }
    }

    public static void main(String[] args) {
        KnockContext verifier = new KnockContext();
        float[] pcm = new float[15600];
        java.util.Random random = new java.util.Random(4815);
        for (int i=0; i<pcm.length; i++)
            pcm[i]=(float)(Math.sin(i*.15) * (i > 4000 && i < 4800 ? .6 : .005) + random.nextGaussian()*.0001);
        float[] interference = new float[1024];
        for (int i=0; i<1024; i++) {
            int weight = KnockContextWeights.W[i]+KnockContextWeights.W[i+1024];
            interference[i] = Math.min(255, Math.max(0, -weight/100));
        }
        check(verifier.suppress(pcm,interference,.42f,.7,false,500));
        check(!verifier.suppress(pcm,interference,.7f,.2,false,750));
        check(!verifier.suppress(pcm,interference,.2f,.6,false,1000));
        check(!verifier.suppress(pcm,interference,.6f,.97,true,1250));
        check(!verifier.suppress(new float[15600],interference,.03f,.2,true,1500));
        check(!verifier.suppress(pcm,new float[1024],.42f,.7,false,1750));
        float[] malformed = interference.clone();
        malformed[7]=Float.NaN;
        check(!verifier.suppress(pcm,malformed,.42f,.7,false,2000));
        check(verifier.suppress(pcm,interference,.42f,.7,false,2250));
        verifier.reset();
        check(verifier.suppress(pcm,interference,.42f,.7,false,100));
        for (int i=0; i<pcm.length; i++) pcm[i]=(float)random.nextGaussian()*.01f;
        verifier.suppress(pcm, interference, .03f, .5, true, 350);
        check(verifier.cluttered(350));
        check(!verifier.cluttered(600));
        verifier.suppress(pcm, interference, 0, .5, false, 600);
        check(!verifier.cluttered(350) && !verifier.cluttered(600));
        deferred();
        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        for (int i=0; i<4; i++) check(!advisor.focusReady(7));
        check(advisor.focusReady(7));
        check(!advisor.focusReady(8));
        check(!advisor.focusReady(-1));
        check(!advisor.focusReady(8));
        advisor.reset();
        for (int i=0; i<4; i++) check(!advisor.focusReady(8));
        check(advisor.focusReady(8));
        System.out.println("Knock context and visit transitions: " + passed);
    }
}
