import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.EventEngine;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.BellMelody;
import org.shengjing.core.SoundLesson;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.Policy;
import org.shengjing.core.RingAdvisor;
import org.shengjing.core.VisitAgent;
import org.shengjing.core.VisitPreferences;
import org.shengjing.core.VisitIntent;

/** Compare one unpersonalized phone to N phones, each with a different single doorbell. */
public final class HouseholdReplay {
    private final DataInputStream input = new DataInputStream(new BufferedInputStream(System.in, 65536));
    private final float[] raw = new float[6], embedding = new float[HomeSounds.SIZE];
    private final float[] cues = new float[RingAdvisor.labels().length], window = new float[15600];
    private final KnockImpacts impacts = new KnockImpacts();
    private final RingAdvisor advisor;

    private final boolean lessons, melody;
    private final boolean currentDetector;
    private final boolean melodyOnly = Boolean.getBoolean("shengjing.melodyOnly");

    private HouseholdReplay(boolean beta4, boolean lessons, boolean melody) {
        this.melody = melody;
        currentDetector = melody && !Boolean.getBoolean("shengjing.historicalDetector");
        this.lessons = lessons;
        advisor = lessons ? RingAdvisor.room(RingAdvisor.labels()) : beta4 ? RingAdvisor.wideband(RingAdvisor.labels()) :
                RingAdvisor.specialist(RingAdvisor.labels());
    }

    private void read(float[] values) throws IOException {
        for (int i=0; i<values.length; i++) values[i] = input.readFloat();
    }

    private void readFrame() throws IOException {
        read(raw);
        read(embedding);
        read(cues);
        if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5])
            throw new IllegalArgumentException("Mismatched score order");
    }

    private static final class Profile {
        final HomeSounds current = new HomeSounds();
        final HomeSounds calibrated = new HomeSounds();
        float[] centroid;
        BellMelody motif;
        final BellMelody.Track stream = new BellMelody.Track();
        int firstHit;

        // Frozen Beta 4 single-doorbell matcher. No other household profile is enrolled.
        Policy.Kind legacy(float[] embedding, float[] raw) {
            if (centroid == null || HomeSounds.support(Policy.Kind.DOORBELL, raw) < .025f ||
                    HomeSounds.support(Policy.Kind.KNOCK, raw) >= .40f || raw[2] >= .40f) return null;
            float[] unit = HomeSounds.normalized(embedding);
            if (unit == null) return null;
            double dot = 0;
            for (int i=0; i<unit.length; i++) dot += unit[i] * centroid[i];
            return dot >= .84 ? Policy.Kind.DOORBELL : null;
        }
    }

    private Profile enroll() throws IOException {
        Profile profile = new Profile();
        SoundLesson lesson = new SoundLesson(Policy.Kind.DOORBELL);
        HomeSounds.Examples examples = new HomeSounds.Examples();
        BellMelody.Track[] captures = new BellMelody.Track[3];
        StringJoiner attempts = new StringJoiner(",", "[", "]");
        for (int i=0; i<HomeSounds.EXAMPLES; i++) {
            int count = input.readInt();
            if (count != 64000) throw new IllegalArgumentException("Expected 4s per example");
            float[] pcm = melody ? new float[count] : null;
            if (melody) {
                read(pcm);
                advisor.reset();
                captures[i] = new BellMelody.Track();
            } else input.skipNBytes((long)count * Float.BYTES);
            float peak = 0;
            float[] best = null;
            for (int end=16000; end<=count; end+=4000) {
                readFrame();
                if (melody) {
                    System.arraycopy(pcm,end-window.length,window,0,window.length);
                    advisor.observe(window,cues,embedding,end/16);
                    captures[i].add(end/16,advisor.pitches(),null);
                }
                if (lessons) lesson.observe(embedding,raw);
                float support = HomeSounds.support(Policy.Kind.DOORBELL, raw);
                if (support > peak) {
                    best = embedding.clone();
                    peak = support;
                }
            }
            if (lessons) lesson.finishCapture();
            String result = !(peak > .025f) ? "weak" : examples.add(best) ? "accepted" : "inconsistent";
            attempts.add("[" + peak + ",\"" + result + "\"]");
        }
        profile.centroid = HomeSounds.normalized(examples.centroid());
        boolean saved = profile.current.remember(Policy.Kind.DOORBELL, examples.centroid());
        if (lessons) {
            HomeSounds draft = profile.calibrated.preview(lesson);
            boolean installed = lesson.selfMatches(draft) > 0 && lesson.install(profile.calibrated);
            if (melody) {
                profile.motif = BellMelody.learn(captures[0],captures[1],captures[2],
                        !Boolean.getBoolean("shengjing.sustainedOnly"),
                        !Boolean.getBoolean("shengjing.legacyMelody"));
                System.out.print("{\"melody\":" + (profile.motif == null ? "null" : "\"" + profile.motif.encode() + "\"") + ",\"base\":");
            }
            System.out.println("{\"beta7\":" + saved + ",\"saved\":" + installed +
                    ",\"floor\":" + lesson.floor() + ",\"matched_examples\":" +
                    lesson.selfMatches(profile.calibrated) + (melody ? "}}" : "}"));
        } else System.out.println("{\"attempts\":" + attempts + ",\"saved\":" + saved + "}");
        return profile;
    }

    private static final class Run {
        private final EventEngine engine;
        private final StringJoiner actions = new StringJoiner(",", "[", "]");
        private boolean matched;

        private final VisitAgent coach;

        Run(VisitIntent.Mode mode) {
            Policy policy = new Policy();
            policy.setEnhanced(true);
            policy.setTemporal(true);
            EventHistory history = new EventHistory();
            engine = new EventEngine(policy,history);
            coach = mode == null ? null : new VisitAgent(engine,history,new VisitPreferences());
            if (coach != null && !coach.start(coach.draft(VisitIntent.Goal.FAMILY,30,mode),0))
                throw new IllegalStateException("Expected a fresh wait");
        }

        void step(int now, float[] common, boolean pair, float chime,
                  RingAdvisor.Advice advice, Policy.Kind personal) {
            float[] scores = common.clone();
            if (advice != RingAdvisor.Advice.ROOM_CLOCK || personal == null) advice.apply(scores);
            if (personal != null) {
                matched = true;
                int index = personal.ordinal();
                scores[index] = Math.max(scores[index], Policy.THRESHOLD);
            }
            var frame = engine.observe(now, scores, pair, Math.max(scores[1], chime),
                    advice == RingAdvisor.Advice.CONFLICT, personal);
            for (var action : frame.actions) {
                var event = engine.record(action, now, EventHistory.Delivery.REQUESTED);
                if (event == null) throw new IllegalStateException("Missing action");
                String kind = event.uncertainRing ? "uncertain_ring" : event.kind.name().toLowerCase(Locale.ROOT);
                if (coach != null) {
                    coach.recorded(action,event,now);
                    if (!event.uncertainRing && event.kind != Policy.Kind.ALARM &&
                            (coach.phase() != VisitAgent.Phase.CHECK || coach.linkedId() != event.id))
                        throw new IllegalStateException("Lost a committed visitor event");
                    if (action.type == EventEngine.Type.REPEAT) kind += "-repeat";
                }
                actions.add("[\"" + kind + "\"," + (action.type == EventEngine.Type.UPDATE) + "," + now + "]");
            }
        }
    }

    private void compare(int profiles, VisitIntent.Mode mode) throws IOException {
        Profile[] phones = new Profile[profiles];
        for (int i=0; i<phones.length; i++) phones[i] = enroll();
        for (int count; (count=input.readInt())!=-1; ) {
            if (count < 16000 || count > 16000*600) throw new IllegalArgumentException("Bad track size");
            float[] pcm = new float[count];
            read(pcm);
            Run[] runs = new Run[2*phones.length+1];
            Arrays.setAll(runs, i -> new Run(mode));
            advisor.reset();
            for (Profile p : phones) {
                p.stream.reset();
                p.firstHit = 0;
            }
            for (int end=16000; end<=count; end+=4000) {
                System.arraycopy(pcm, end-window.length, window, 0, window.length);
                readFrame();
                boolean pair = currentDetector
                        ? impacts.matches(window, raw[0], raw[3], raw[4],
                                raw[0] > 0 ? AcousticModel.knockConfidence(embedding) : 0)
                        : impacts.matches(window, raw[0], raw[3], raw[4]);
                float[] scores = Arrays.copyOf(raw, 3);
                AcousticModel.enhance(scores, embedding);
                int now = end/16;
                RingAdvisor.Advice advice = advisor.observe(window,cues,embedding,now);
                if (currentDetector)
                    advice = advisor.recover(advisor.review(advice), pair || raw[0]!=0);
                // Doorbells only. A saved alarm would require ListeningService's alarm override.
                runs[0].step(now, scores, pair, raw[5], advice, null);
                int[] pitches = melody ? advisor.pitches() : null;
                for (int i=0; i<phones.length; i++) {
                    if (melody) {
                        Profile p = phones[i];
                        Policy.Kind base = melodyOnly ? null : p.calibrated.match(embedding,raw);
                        boolean hit = p.stream.add(now,pitches,p.motif) && BellMelody.eligible(scores,advice);
                        if (hit && p.firstHit == 0) p.firstHit = now;
                        runs[2*i+1].step(now,scores,pair,raw[5],advice,base);
                        runs[2*i+2].step(now,scores,pair,raw[5],advice,hit ? Policy.Kind.DOORBELL : base);
                        continue;
                    }
                    if (lessons) {
                        runs[2*i+1].step(now,scores,pair,raw[5],advice,phones[i].current.match(embedding,raw));
                        runs[2*i+2].step(now,scores,pair,raw[5],advice,phones[i].calibrated.match(embedding,raw));
                        continue;
                    }
                    runs[2*i+1].step(now, scores, pair, raw[5], advice, phones[i].legacy(embedding,raw));
                    runs[2*i+2].step(now, scores, pair, raw[5], advice, phones[i].current.match(embedding,raw));
                }
            }
            StringJoiner row = new StringJoiner(",", "[", "]");
            row.add(runs[0].actions.toString());
            for (int i=1; i<runs.length; i+=2) {
                Run old = runs[i], current = runs[i+1];
                if (melody) {
                    row.add("[" + phones[(i-1)/2].firstHit + "," + old.actions + "," + current.actions + "]");
                    continue;
                }
                row.add("[" + old.matched + "," + old.actions + "," + current.matched + "," + current.actions + "]");
            }
            System.out.println(row);
        }
    }

    public static void main(String[] args) throws IOException {
        boolean melody = args.length > 1 && args[1].equals("--melody");
        VisitIntent.Mode mode = args.length > 2 ? VisitIntent.Mode.valueOf(args[2]) : null;
        new HouseholdReplay(args.length > 1 && args[1].equals("--beta4"),
                args.length > 1 && args[1].equals("--lessons") || melody, melody).compare(Integer.parseInt(args[0]),mode);
    }
}
