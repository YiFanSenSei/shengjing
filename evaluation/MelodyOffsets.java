import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.shengjing.core.BellMelody;
import org.shengjing.core.ChimeContour;

/** Positive-only onset jitter probe. No embedding, eligibility gate or notification policy. */
public final class MelodyOffsets {
    private static final int WINDOW = 15600, HOP = 4000;

    private static boolean feed(float[] pcm, int pad, BellMelody.Track track, BellMelody model) {
        ChimeContour contour = new ChimeContour();
        float[] window = new float[WINDOW];
        int length = (pcm.length + pad + HOP - 1) / HOP * HOP;
        for (int end = 16000; end <= length; end += HOP) {
            // Virtual zero padding on both sides. Do not shift the enrollment examples.
            int start = end - WINDOW - pad;
            int from = Math.max(0, start), to = Math.min(pcm.length, end - pad);
            Arrays.fill(window, 0);
            System.arraycopy(pcm, from, window, from - start, to - from);
            contour.observe(window, end / 16);
            if (track.add(end / 16, contour.pitches(), model)) return true;
        }
        return false;
    }

    private static float[] read(DataInputStream input) throws IOException {
        int n = input.readInt();
        if (n < 16000 || n > 96000) throw new IOException("Unexpected positive length");
        float[] pcm = new float[n];
        for (int i = 0; i < n; i++) {
            pcm[i] = input.readFloat();
            if (!Float.isFinite(pcm[i])) throw new IOException("Non-finite PCM");
        }
        return pcm;
    }

    public static void main(String[] args) throws IOException {
        DataInputStream input = new DataInputStream(new BufferedInputStream(System.in, 65536));
        for (int count; (count = input.readInt()) != -1; ) {
            if (count <= 0) throw new IOException("No queries");
            BellMelody.Track[] tracks = new BellMelody.Track[3];
            for (int i = 0; i < tracks.length; i++) {
                float[] pcm = read(input);
                if (pcm.length != 64000) throw new IOException("Enrollment must last four seconds");
                tracks[i] = new BellMelody.Track();
                feed(pcm, 0, tracks[i], null);
            }
            BellMelody model = BellMelody.learn(tracks[0], tracks[1], tracks[2]);
            System.out.println(model == null ? "none" : model.encode().split(",")[0]);
            for (int i = 0; i < count; i++) {
                float[] pcm = read(input);
                StringBuilder hits = new StringBuilder();
                for (String ms : args) {
                    boolean hit = model != null && feed(pcm, 16 * Integer.parseInt(ms),
                            new BellMelody.Track(), model);
                    hits.append(hit ? '1' : '0');
                }
                System.out.println(hits);
            }
        }
        if (input.read() != -1) throw new IOException("Trailing replay bytes");
    }
}
