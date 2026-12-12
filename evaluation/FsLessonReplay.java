import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.*;

import static org.shengjing.core.Policy.Kind.KNOCK;

/** Independent one-knock profiles. Both enrollment algorithms see the same 13 windows. */
public final class FsLessonReplay {
    private final DataInputStream in = new DataInputStream(new BufferedInputStream(System.in,65536));
    private final float[] raw = new float[6], features = new float[HomeSounds.SIZE];
    private final float[] cues = new float[RingAdvisor.labels().length], window = new float[15600];

    private void read(float[] array) throws IOException {
        for (int i=0; i<array.length; i++) array[i] = in.readFloat();
    }

    private void frame() throws IOException {
        read(raw);
        read(features);
        read(cues);
        if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5])
            throw new IllegalArgumentException("Mismatched class order");
    }

    private void enroll(HomeSounds old, HomeSounds current) throws IOException {
        HomeSounds.Examples examples = new HomeSounds.Examples();
        SoundLesson lesson = new SoundLesson(KNOCK);
        StringJoiner attempts = new StringJoiner(",", "[", "]");
        for (int i=0; i<HomeSounds.EXAMPLES; i++) {
            int count = in.readInt();
            if (count != 64000) throw new IllegalArgumentException("Expected 4 seconds");
            in.skipNBytes(count * Float.BYTES);
            lesson.startCapture();
            float peak = 0;
            float[] best = null;
            for (int end=16000; end<=count; end+=4000) {
                frame();
                lesson.observe(features,raw);
                float support = HomeSounds.support(KNOCK,raw);
                if (support > peak) {
                    peak = support;
                    best = features.clone();
                }
            }
            String previous = peak <= .025f ? "WEAK" : examples.add(best) ? "ACCEPTED" : "DIFFERENT";
            attempts.add("[\"" + previous + "\",\"" + lesson.finishCapture() + "\"]");
        }
        boolean saved = old.remember(KNOCK,examples.centroid());
        System.out.println("{\"examples\":" + saved + ",\"lesson\":" + lesson.install(current)
                + ",\"attempts\":" + attempts + "}");
    }

    private static final class Run {
        private final EventEngine engine;
        private boolean matched;
        private String first = "none";
        private int knocks;

        Run() {
            Policy policy = new Policy();
            policy.setEnhanced(true);
            policy.setTemporal(true);
            engine = new EventEngine(policy,new EventHistory());
        }

        void step(int now, float[] common, boolean pair, float chime,
                  RingAdvisor.Advice advice, Policy.Kind personal) {
            float[] scores = common.clone();
            if (personal == null || advice != RingAdvisor.Advice.ROOM_CLOCK) advice.apply(scores);
            if (personal == KNOCK) {
                matched = true;
                scores[0] = Math.max(scores[0], Policy.THRESHOLD);
            }
            var frame = engine.observe(now,scores,pair,Math.max(scores[1],chime),
                    advice == RingAdvisor.Advice.CONFLICT,personal);
            for (var action : frame.actions) {
                var event = engine.record(action,now,EventHistory.Delivery.REQUESTED);
                if (event == null) throw new IllegalStateException("Missing event");
                if (action.type == EventEngine.Type.UPDATE) continue;
                if (event.kind == KNOCK) knocks++;
                if (first.equals("none"))
                    first = event.uncertainRing ? "uncertain_ring" : event.kind.name().toLowerCase(Locale.ROOT);
            }
        }

        String result() {
            return "[" + matched + ",\"" + first + "\"," + knocks + "]";
        }
    }

    private void replay(int count, boolean strict) throws IOException {
        HomeSounds[] profiles = new HomeSounds[1+2*count];
        Arrays.setAll(profiles,i -> new HomeSounds());
        for (int i=1; i<profiles.length; i+=2) {
            enroll(profiles[i],profiles[i+1]);
            // Switch only the new profile after enrollment. Legacy stays at .84.
            profiles[i+1].setStrictKnock(strict);
        }
        KnockImpacts impacts = new KnockImpacts();
        var advisor = RingAdvisor.room(RingAdvisor.labels());
        for (int n; (n=in.readInt())!=-1; ) {
            if (n<16000 || n>16000*600) throw new IllegalArgumentException("Bad length");
            float[] pcm = new float[n];
            read(pcm);
            Run[] runs = new Run[profiles.length];
            Arrays.setAll(runs,i -> new Run());
            advisor.reset();
            for (int end=16000; end<=n; end+=4000) {
                int now = end/16;
                frame();
                System.arraycopy(pcm,end-window.length,window,0,window.length);
                boolean pair = impacts.matches(window,raw[0],raw[3],raw[4]);
                float[] scores = Arrays.copyOf(raw,3);
                AcousticModel.enhance(scores,features);
                var advice = advisor.observe(window,cues,features,now);
                for (int i=0; i<profiles.length; i++)
                    runs[i].step(now,scores,pair,raw[5],advice,profiles[i].match(features,raw));
            }
            StringJoiner row = new StringJoiner(",", "[", "]");
            for (Run run : runs) row.add(run.result());
            System.out.println(row);
        }
        if (in.read()!=-1) throw new IllegalArgumentException("Trailing audio");
    }

    public static void main(String[] args) throws IOException {
        new FsLessonReplay().replay(Integer.parseInt(args[0]),args.length>1 && args[1].equals("--strict"));
    }
}
