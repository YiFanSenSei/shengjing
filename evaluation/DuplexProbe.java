package org.shengjing.core;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;

/** Private stdin/stdout bridge for numerical parity tests. Never used by the phone. */
public final class DuplexProbe {
    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var out = new DataOutputStream(System.out);
        var spectrum = new BellSpectrum();
        var contour = new ChimeContour(spectrum);
        var network = new DuplexBell();
        float[] samples = new float[15600], e = new float[1024], cues = new float[32];
        float[] wave = new float[154];
        int count;
        while ((count = input.readInt()) != -1) {
            if (count < 1 || count > 1000) throw new IllegalArgumentException("Invalid window count");
            contour.reset();
            network.reset();
            for (int step = 0; step < count; step++) {
                for (int k = 0; k < samples.length; k++) samples[k] = input.readFloat();
                for (int k = 0; k < e.length; k++) e[k] = input.readFloat();
                for (int k = 0; k < cues.length; k++) cues[k] = input.readFloat();
                contour.observe(samples, 1000L+250L*step);
                if (!spectrum.pulse.read(wave)) throw new IllegalStateException();
                network.observe(spectrum.pulse, e, cues);
                for (float v : wave) out.writeFloat(v);
                for (float v : network.wave) out.writeFloat(v);
                for (float v : network.general) out.writeFloat(v);
            }
        }
        out.flush();
    }
}
