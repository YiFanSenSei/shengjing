package org.shengjing.core;

import java.util.Arrays;
import java.util.List;

/** Field-only comparison of the phone doorbell score and a frozen FSD50K transfer head. */
public final class DoorbellProbe {
    public static final String MODEL = "fsd-linear-20261211";
    private static final String[] LABELS = {
        "Doorbell", "Ding-dong", "Ding", "Door",
        "Bell", "Chime", "Telephone", "Telephone bell ringing",
        "Alarm clock", "Buzzer", "Ringtone", "Bicycle bell",
        "Church bell", "Wind chime", "Music", "Beep, bleep",
        "Clock", "Knock", "Alarm", "Tap"
    };
    private static final double[] WEIGHTS = {
        3.3763474099588957, 2.5712006765204545, 0.593867062752486, -0.582835391202787,
        0.3144830387638924, 0.1818235075322394, 0.4493538656217749, 0.1672003577027216,
        0.7842835363505047, 0.18582996432843207, -0.007338922795645286, -0.5841636910040798,
        -0.6728350570736847, -0.6605147186340172, 0.776655492889097, -0.665959676211558,
        -0.5075562231839245, -0.5921897555767226, 0.7009217774163888, -0.4011615947438688
    };
    private static final double BIAS = -1.8744239821499091;
    private final int[] indices = new int[LABELS.length];

    public DoorbellProbe(String[] outputLabels) {
        List<String> names = Arrays.asList(outputLabels);
        for (int i=0; i<LABELS.length; i++) indices[i] = names.indexOf(LABELS[i]);
    }

    // 0 unavailable, 1 neither, 2 production threshold crossed, 3 candidate alone crossed.
    public byte compare(float[] output) {
        double logit = BIAS;
        for (int i=0; i<indices.length; i++) {
            int j=indices[i];
            if (j<0 || j>=output.length) return 0;
            float value=output[j];
            if (!Float.isFinite(value) || value<0 || value>1) return 0;
            logit += WEIGHTS[i]*Math.sqrt(value);
        }
        if (output[indices[0]] >= Policy.THRESHOLD) return 2;
        return (byte)(logit >= Math.log(9.0) ? 3 : 1);
    }
}
