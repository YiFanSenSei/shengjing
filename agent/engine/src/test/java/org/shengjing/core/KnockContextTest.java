package org.shengjing.core;

public final class KnockContextTest {
    private static int passed;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Context check " + (passed+1));
        passed++;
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
