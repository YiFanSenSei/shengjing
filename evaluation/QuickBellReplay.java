import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;
import org.shengjing.core.*;

/** Paired RC12 front end with and without personal profiles. No labels or file IDs in inference. */
public final class QuickBellReplay {
    private final float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
    private final float[] cues = new float[RingAdvisor.labels().length];
    private final RingAdvisor rings = RingAdvisor.room(RingAdvisor.labels());
    private final Profile[] profiles;
    private final boolean adaptive, retry;
    private int training;

    private static final class Profile {
        final SoundLesson lesson = new SoundLesson(Policy.Kind.DOORBELL);
        final HomeSounds regular = new HomeSounds();
        final BellMelody.Track[] tracks = new BellMelody.Track[3];
        boolean heardAlarm;
        QuickBell draft, saved;
        QuickBell.Draft choices;
        BellMelody melody;

        QuickBell.Capture start(int take, boolean retry) {
            if (saved != null || (take == 2 && !retry)) return null;
            return choices != null ? choices.trial() : new QuickBell.Capture(draft);
        }

        void finish(int take, QuickBell.Capture quick, boolean adaptive, boolean retry) {
            lesson.finishCapture();
            if (take == 0 || (retry && take == 1 && draft == null)) {
                QuickBell candidate = quick.candidate();
                if (candidate != null) draft = QuickBell.decode(candidate.encode());
                if (adaptive) {
                    choices = quick.draft();
                    if ((choices == null) != (draft == null))
                        throw new IllegalStateException("Disagreement about the reference");
                }
            } else if (draft != null && quick != null) {
                saved = quick.selected();
            }
            if (take == 2) {
                // The regular and melody comparisons always use the first three takes.
                if (lesson.selfMatches(regular.preview(lesson)) > 0) lesson.install(regular);
                if (!heardAlarm) melody = BellMelody.learn(tracks[0], tracks[1], tracks[2]);
                if (melody != null && melody.needsRoomCheck()) melody = null;
                System.out.println("[" + (draft != null) + "," + (saved != null) + "," +
                        !regular.empty() + "," + (melody != null) + "]");
            }
        }
    }

    private QuickBellReplay(int count) {
        adaptive = Boolean.getBoolean("quick.adaptive");
        retry = Boolean.getBoolean("quick.retry");
        profiles = new Profile[count];
        Arrays.setAll(profiles, i -> new Profile());
    }

    private static final class Run {
        final EventEngine engine;
        final StringJoiner actions = new StringJoiner(",", "[", "]");
        Run() {
            Policy policy = new Policy();
            policy.setTemporal(true);
            policy.setEnhanced(true);
            engine = new EventEngine(policy, new EventHistory());
        }

        void step(int now, float[] common, boolean pair, float chime, RingAdvisor.Advice advice,
                  boolean suppressKnock, boolean hit) {
            float[] scores = common.clone();
            if (suppressKnock) scores[0] = 0;
            if (advice != RingAdvisor.Advice.ROOM_CLOCK || !hit) advice.apply(scores);
            if (hit) scores[1] = Math.max(scores[1], Policy.THRESHOLD);
            var frame = engine.observe(now, scores, pair && !suppressKnock, Math.max(scores[1], chime),
                    advice == RingAdvisor.Advice.CONFLICT, hit ? Policy.Kind.DOORBELL : null);
            for (var action : frame.actions) {
                var event = engine.record(action, now, EventHistory.Delivery.REQUESTED);
                if (event == null) throw new IllegalStateException("Missing action");
                String kind = event.uncertainRing ? "uncertain_ring" : event.kind.name().toLowerCase(Locale.ROOT);
                actions.add("[\"" + kind + "\"," + (action.type == EventEngine.Type.UPDATE) + "," + now + "]");
            }
        }
    }

    private static final class Trial {
        final QuickBell.Stream stream = new QuickBell.Stream();
        final BellMelody.Track sequence = new BellMelody.Track();
        final Run regular = new Run(), quick = new Run(), both = new Run();
        boolean matched;
    }

    private void read(DataInputStream in, float[] values) throws IOException {
        for (int i = 0; i < values.length; i++) {
            values[i] = in.readFloat();
            if (!Float.isFinite(values[i])) throw new IOException("Invalid feature");
        }
    }

    private void track(DataInputStream in, int n) throws IOException {
        if (n < 16000 || n > 600 * 16000) throw new IOException("Invalid clip length");
        int take = training % 3;
        Profile user = training < profiles.length * 3 ? profiles[training++ / 3] : null;
        QuickBell.Capture capture = null;
        if (user != null) {
            if (n != 64000) throw new IOException("Expected a four-second lesson");
            capture = user.start(take, retry);
            user.tracks[take] = new BellMelody.Track();
        }
        Run generic = new Run();
        Trial[] trials = new Trial[profiles.length];
        if (user == null) Arrays.setAll(trials, i -> new Trial());
        float[] pcm = new float[n];
        read(in, pcm);
        var impacts = new KnockImpacts();
        var knocks = new KnockContext();
        rings.reset();
        for (int end = 16000; end <= n; end += 4000) {
            int now = end / 16;
            read(in, raw);
            read(in, embedding);
            read(in, cues);
            if (cues[0] != raw[1] || cues[1] != raw[5] || cues[7] != raw[2])
                throw new IOException("Incorrect label order");
            System.arraycopy(pcm, end-window.length, window, 0, window.length);
            var projection = AcousticModel.project(embedding);
            boolean pair = impacts.matchesVerified(window, raw, raw[0] > 0 ? projection.knock : 0, embedding);
            boolean suppress = knocks.suppress(window, embedding, raw[0], projection.knock, pair, now);
            var obs = rings.observeProjected(window, cues, projection, now);
            boolean knock = pair || raw[0] != 0;
            var advice = rings.recoverResidence(rings.review(obs), knock);
            int[] pitch = rings.pitches();
            float[] scores = Arrays.copyOf(raw, 3);
            projection.enhance(scores);
            if (user != null) {
                if (capture != null) capture.add(now, pitch, embedding, raw, scores, advice, false);
                user.lesson.observe(embedding, raw);
                user.tracks[take].add(now, pitch, null);
                user.heardAlarm |= raw[2] >= .40f;
                continue;
            }
            generic.step(now, scores, pair, raw[5], advice, suppress, false);
            for (int i=0; i<profiles.length; i++) {
                Trial t = trials[i];
                Profile p = profiles[i];
                boolean fast = t.stream.add(p.saved, now, pitch, embedding, raw, scores, advice, false);
                boolean regular = (t.sequence.add(now, pitch, p.melody) && BellMelody.eligible(scores, advice)) ||
                        p.regular.match(embedding, raw) == Policy.Kind.DOORBELL;
                t.matched |= fast;
                t.regular.step(now, scores, pair, raw[5], advice, suppress, regular);
                t.quick.step(now, scores, pair, raw[5], advice, suppress, fast);
                t.both.step(now, scores, pair, raw[5], advice, suppress, regular || fast);
            }
        }
        if (user != null) {
            user.finish(take, capture, adaptive, retry);
            return;
        }
        StringJoiner row = new StringJoiner(",", "[" + n + "," + generic.actions + ",", "]");
        for (Trial t : trials) row.add("[" + t.matched + "," + t.regular.actions + "," +
                t.quick.actions + "," + t.both.actions + "]");
        System.out.println(row);
    }

    public static void main(String[] args) throws IOException {
        if (args.length<2) throw new IllegalArgumentException("Expected profile count and local input files");
        var replay = new QuickBellReplay(Integer.parseInt(args[0]));
        for (int i=1; i<args.length; i++) {
            try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[i]))))) {
                for (int n; (n=in.readInt())!=-1;) replay.track(in, n);
                if (in.read()!=-1 || replay.training!=3*replay.profiles.length)
                    throw new IOException("Incomplete or misaligned stream");
            }
        }
    }
}
