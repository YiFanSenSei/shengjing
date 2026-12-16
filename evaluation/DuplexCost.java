package org.shengjing.core;

import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** CPU microbenchmark of the incremental RC13 paths. No microphone or file inputs. */
public final class DuplexCost {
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
        long[] samples = new long[10000];
        for (int i = -3000; i < samples.length; i++) {
            int k = i & 63;
            y[k & 31] = random.nextFloat();
            long start = System.nanoTime();
            for (int j = 0; j < 5; j++) {
                int n = (k*5+j)&63;
                pulse.append(power[n], n+30, 100, total[n]);
            }
            model.observe(pulse, embedding[k], y);
            boolean accepted = model.accepts(y, true);
            if (i >= 0) samples[i] = System.nanoTime()-start;
            checksum += model.general[0]+model.wave[0]+(accepted ? 1 : 0);
        }
        Arrays.sort(samples);
        int count = 0;
        for (float[] a : DuplexWeights.DATA) count += a.length;
        System.out.printf(Locale.ROOT, "parameters=%d 10k desktop CPU hops p50=%.3f ms p95=%.3f ms p99=%.3f ms%n",
                count, samples[4999]/1.e6, samples[9499]/1.e6, samples[9899]/1.e6);
        if (!Double.isFinite(checksum)) throw new AssertionError("Non-finite output");
    }
}
