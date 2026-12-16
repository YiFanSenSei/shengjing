import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.BufferedOutputStream;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.KnockImpacts;

/** Materialize training candidates with the same pair detector and transfer model as RC11. */
public final class KnockExamples {
    private static void read(DataInputStream in, float[] values) throws Exception {
        for (int i = 0; i < values.length; i++) values[i] = in.readFloat();
    }

    public static void main(String[] args) throws Exception {
        var impacts = new KnockImpacts();
        var in = new DataInputStream(new BufferedInputStream(System.in, 65536));
        var out = new DataOutputStream(new BufferedOutputStream(System.out));
        float[] window = new float[15600], raw = new float[6], features = new float[1024];
        for (int size; (size = in.readInt()) != -1;) {
            float[] signal = new float[size];
            read(in, signal);
            int mask = 0;
            for (int end = 16000; end <= size; end += 4000) {
                read(in, raw);
                read(in, features);
                in.skipNBytes(32 * 4L);
                double support = AcousticModel.knockConfidence(features);
                double score = support >= .97 ? Math.max(raw[0], support) : raw[0];
                mask = (mask << 1) | (score >= .10 ? 1 : 0);
                System.arraycopy(signal, end - window.length, window, 0, window.length);
                boolean pair = impacts.matchesVerified(window, raw, raw[0] > 0 ? support : 0, features);
                boolean likely = score >= .40 || pair || (mask & 17) == 17;
                out.writeByte(likely ? 2 : score >= .10 ? 1 : 0);
            }
        }
        out.flush();
    }
}
