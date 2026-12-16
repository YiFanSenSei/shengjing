package org.shengjing.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Feed synthetic spectra and the shared transfer vector without an Android runtime. */
public final class StreamProbe {
    private static float read(DataInputStream input) throws IOException {
        float value = input.readFloat();
        if (!Float.isFinite(value) || value < 0) throw new IOException("Invalid input feature");
        return value;
    }

    public static void main(String[] args) throws IOException {
        boolean includeMap = args.length == 1 && "--map".equals(args[0]);
        if (!includeMap && args.length != 0) throw new IllegalArgumentException("Expected [--map]");
        var in = new DataInputStream(new BufferedInputStream(System.in));
        var out = new DataOutputStream(new BufferedOutputStream(System.out));
        FrequencyMap map = new FrequencyMap();
        StreamStudent student = new StreamStudent();
        double[] power = new double[320];
        float[] input = new float[1056], bands = new float[640];
        for (int n = in.readInt(); n != -1; n = in.readInt()) {
            if (n < 1) throw new IOException("Invalid recording length");
            map.reset();
            student.reset();
            map.copy(bands);
            for (float x : bands) if (x != 0) throw new AssertionError("Spectrum after reset");
            for (float x : student.scores) if (x != 0) throw new AssertionError("Scores after reset");
            for (int frame = 0; frame < n; frame++) {
                for (int j = 0; j < (frame == 0 ? 19 : 5); j++) {
                    double total = 0;
                    for (int i = 15; i < 320; i++) {
                        power[i] = read(in);
                        total += power[i];
                    }
                    map.append(power, total);
                }
                for (int j = 0; j < input.length; j++) input[j] = read(in);
                student.step(input, map);
                if (includeMap) {
                    map.copy(bands);
                    for (float value : bands) out.writeFloat(value);
                }
                for (float score : student.scores) {
                    if (!Float.isFinite(score)) throw new AssertionError("Invalid score");
                    out.writeFloat(score);
                }
            }
        }
        if (in.read() != -1) throw new IOException("Trailing samples");
        out.flush();
    }
}
