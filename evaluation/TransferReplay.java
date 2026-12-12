import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.Policy;

/** Hold the 0.15 alert policy constant while comparing new acoustic features. */
public final class TransferReplay {
    private static final class Trial {
        final Policy policy = new Policy();
        final int[] counts = new int[4];

        Trial() {
            policy.setTemporal(true);
            policy.setEnhanced(true);
        }

        void accept(int time, float[] scores, boolean impact, float chime) {
            for (Policy.Kind kind : Policy.Kind.values()) {
                var decision = policy.observeWindow(kind, scores[kind.ordinal()], time,
                        impact, Math.max(scores[1], chime));
                if (decision.alert != null) {
                    counts[decision.alert.uncertainRing ? 3 : kind.ordinal()]++;
                    policy.feedback(decision.alert.id);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        // Both implementations check the exact same reference graph checksum.
        AcousticModel.exposeEmbedding(ByteBuffer.wrap(Files.readAllBytes(Path.of(args[0]))));
        var stream = new DataInputStream(new BufferedInputStream(System.in, 65536));
        var impacts = new KnockImpacts();
        float[] window = new float[15600], raw = new float[6], features = new float[1024];
        while (true) {
            int count;
            try {
                count = stream.readInt();
            } catch (EOFException end) {
                return;
            }
            float[] audio = new float[count];
            for (int i = 0; i < count; i++) audio[i] = stream.readFloat();
            Trial old = new Trial(), enhanced = new Trial();
            for (int end = 16000; end <= count; end += 4000) {
                for (int i = 0; i < raw.length; i++) raw[i] = stream.readFloat();
                for (int i = 0; i < features.length; i++) features[i] = stream.readFloat();
                System.arraycopy(audio, end - window.length, window, 0, window.length);
                boolean pair = impacts.matches(window, raw[0], raw[3], raw[4]);
                old.accept(end / 16, raw, pair, raw[5]);
                float[] scores = Arrays.copyOf(raw, 3);
                AcousticModel.enhance(scores, features);
                enhanced.accept(end / 16, scores, pair, raw[5]);
            }
            System.out.println("[" + Arrays.toString(old.counts) + "," + Arrays.toString(enhanced.counts) + "]");
        }
    }
}
