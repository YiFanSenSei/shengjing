package org.shengjing.core;

/** Detect related short impacts within the current 975 ms phone window. */
public final class KnockImpacts {
    private static final int BLOCK=160, COUNT=97, FEATURES=13;
    private static final int[] LAGS={1,2,4,8,16,32,64};
    private static final int[] ENVELOPE={-4,-2,-1,1,2,4};
    // First half weights the average pulse shape, second half the difference.
    private static final double[] WEIGHTS={
        -0.324642828311, -0.0610326847641, 0.0681900849116, 0.131715195089,
        0.223096314414, -0.11657954045, 0.00114186880696, -0.100817420727,
        -0.179848857279, -0.322547789857, 0.217699873392, -0.0460600182435,
        0.110386621281, 0.134678988062, 0.0764039138646, 0.108003625538,
        0.0834753990752, 0.0075325295413, 0.0169448666353, -0.0999243601223,
        -0.208644267446, 0.0401869311295, -0.0152550823696, -0.150070632726,
        -0.0205918725144, -0.0858922346365
    };
    private static final double BIAS=-1.81931618753;
    private static final double MIN_LOGIT=Math.log(.765/.235);
    private static final double SUPPORTED_LOGIT=Math.log(.60/.40);
    private static final double MAX_LOG_DIFFERENCE=Math.log(.125);
    private final double[] energy=new double[COUNT], contrast=new double[COUNT];
    private final double[][] shape=new double[COUNT][FEATURES];
    private final boolean[] ready=new boolean[COUNT];

    public boolean matches(float[] samples, float knock, float door, float wood) {
        return matches(samples, knock, door, wood, 0);
    }

    /** The extra evidence must be from this same window with both experimental modes on. */
    public boolean matches(float[] samples, float knock, float door, float wood, double confidence) {
        return check(samples, knock, door, wood, confidence, null);
    }

    /** Only the weak, peak-only shortcut is subject to the extra review.
     * An existing shape match or a strong observation always survives. */
    public boolean matchesVerified(float[] samples, float[] raw,
                                   double confidence, float[] embedding) {
        if (raw == null || raw.length != 6) throw new IllegalArgumentException("Expected six phone scores");
        // Preserve the original evidence in mixed doorbell/clock windows.
        boolean isolated = raw[1] == 0 && raw[2] == 0 && raw[5] == 0;
        return check(samples, raw[0], raw[3], raw[4], confidence, isolated ? embedding : null);
    }

    private boolean check(float[] samples, float knock, float door, float wood,
                          double confidence, float[] embedding) {
        boolean usePeaks=knock + .7*Math.sqrt(door*wood)>=.09;
        boolean useShape=knock>=.012f;
        boolean supported=knock>0 && knock<=1 && confidence>=.875 && confidence<=1;
        if (!usePeaks && !useShape && !supported) return false;
        if (samples.length!=15600) throw new IllegalArgumentException("Expected phone inference window");
        for (int i=0; i<COUNT; i++) {
            double sum=0;
            // The 250 ms input chunks start on a 10 ms boundary. Omit the half-bin at the left edge.
            int start=80+i*BLOCK;
            for (int j=start; j<start+BLOCK; j++) sum+=(double)samples[j]*samples[j];
            energy[i]=sum/BLOCK+1e-10;
            ready[i]=false;
        }
        boolean reviewed = false, allowShortcut = true;
        for (int i=6; i<COUNT-6; i++) {
            double center=energy[i];
            contrast[i]=0;
            if (center<energy[i-1] || center<=energy[i+1]) continue;
            double before=0,after=0;
            for (int j=3;j<=6;j++) {before+=energy[i-j]; after+=energy[i+j];}
            contrast[i]=4*center/Math.max(before,after);
            if (contrast[i]<=2.5) continue;
            for (int j=Math.max(6,i-60);j<=i-8;j++) {
                if (contrast[j]<=2.5 || Math.min(center,energy[j])<.12*Math.max(center,energy[j])) continue;
                if (usePeaks && Math.min(contrast[i],contrast[j])>=6) {
                    if (!reviewed) {
                        allowShortcut = !ImpactGuard.ambiguous(knock, confidence, embedding);
                        reviewed = true;
                    }
                    if (allowShortcut) return true;
                }
                // Similar impact levels (within 6 dB) make an isolated loud clatter
                // plus a weak fluctuation poor evidence, even with embedding support.
                boolean balanced=supported && Math.min(center,energy[j])>=.25*Math.max(center,energy[j]);
                if (!useShape && !balanced) continue;
                double logit=shapeLogit(samples,i,j);
                if (useShape && logit>=MIN_LOGIT) return true;
                // LAGS[1] = 2 samples. Limit the geometric mean of the normalized
                // difference energies to favour dull impacts over sharp clicks.
                if (balanced && logit>=SUPPORTED_LOGIT &&
                        .5*(shape[i][1]+shape[j][1])<=MAX_LOG_DIFFERENCE) return true;
            }
        }
        return false;
    }

    private double shapeLogit(float[] samples,int a,int b) {
        describe(samples,a);
        describe(samples,b);
        double logit=BIAS;
        for (int j=0;j<FEATURES;j++) {
            double first=shape[a][j], second=shape[b][j];
            logit+=WEIGHTS[j]*.5*(first+second)+WEIGHTS[j+FEATURES]*Math.abs(first-second);
        }
        return logit;
    }

    private void describe(float[] samples,int i) {
        if (ready[i]) return;
        int start=80+i*BLOCK;
        for (int j=0;j<LAGS.length;j++) {
            int lag=LAGS[j];
            double sum=0;
            for (int t=start+lag;t<start+BLOCK;t++) {
                double difference=samples[t]-samples[t-lag];
                sum+=difference*difference;
            }
            shape[i][j]=Math.log(.002+sum/(BLOCK-lag)/energy[i]);
        }
        for (int j=0;j<ENVELOPE.length;j++) {
            double ratio=Math.log(energy[i+ENVELOPE[j]]/energy[i]);
            shape[i][j+LAGS.length]=Math.max(-6,Math.min(3,ratio));
        }
        ready[i]=true;
    }
}
