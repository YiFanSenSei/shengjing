package org.shengjing.core;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** CPU microbenchmark of the RC13 branches including spectrum extraction and RC15 review. No microphone or file inputs. */
public final class StreamCost {
    private static volatile double checksum;

    public static void main(String[] args) {
        Random random = new Random(704);
        float[] y = new float[32];
        float[][] embedding = new float[64][1024];
        double[][] power = new double[64][320];
        double[] total = new double[64];
        for (int i = 0; i < 64; i++) {
            for (int b = 15; b < 320; b++) {
                power[i][b] = b == i+30 ? 100 : random.nextDouble();
                total[i] += power[i][b];
            }
            for (int j = 0; j < 1024; j++) {
                if (random.nextDouble() < .4) embedding[i][j] = random.nextInt(120);
            }
        }
        PulseBands pulse = new PulseBands();
        DuplexBell model = new DuplexBell();
        EventReview review = new EventReview();
        float[] pcm = new float[15600];
        for (int i = 0; i < pcm.length; i++) pcm[i] = random.nextFloat()*.05f;
        float[] raw = new float[6], scene = new float[521];
        com.sun.management.ThreadMXBean bean=(com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean();
        long[] samples = new long[345600], base = new long[samples.length];
        long bytes=0;
        for (int i = -3000; i < samples.length; i++) {
            int k = i & 63;
            y[k & 31] = random.nextFloat();
            if(i==0)bytes=bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int j = 0; j < 5; j++) {
                int n = (k*5+j)&63;
                pulse.append(power[n], n+30, 100, total[n]);
            }
            model.observe(pulse, embedding[k], y);
            boolean accepted = model.accepts(y, true);
            long previous=System.nanoTime();
            scene[67]=(i%251==1)?.9f:0f;
            long focus=(i/1200)%2==0 ? -1 : i/1200;
            RingAdvisor.Choice c = review.step(model,y,raw,.01,(i&7)==3,RingAdvisor.Advice.NONE,true,((long)i+3000L)*250L,focus,scene,pulse,pcm);
            if(i>=0){samples[i]=System.nanoTime()-previous; base[i]=previous-start;}
            checksum+=c.ordinal();
            checksum += model.general[0]+model.wave[0]+(accepted ? 1 : 0);
        }
        bytes=bean.getCurrentThreadAllocatedBytes()-bytes;
        Arrays.sort(samples);Arrays.sort(base);
        int count = 0;
        for (float[] a : StreamWeights.DATA) count += a.length;
        System.out.printf(Locale.ROOT,"Student parameters %d, windows %d, incremental p50 %.4f ms p95 %.4f p99 %.4f; preceding branches incl. band aggregation p50 %.4f ms p95 %.4f p99 %.4f; allocated across both %d bytes; checksum %.4f%n", count,samples.length,samples[172799]/1e6,samples[328319]/1e6,samples[342143]/1e6,base[172799]/1e6,base[328319]/1e6,base[342143]/1e6,bytes,checksum);
        if (count!=94312) throw new AssertionError("Unexpected count");
        if (!Double.isFinite(checksum)) throw new AssertionError("Non-finite output");
    }
}
