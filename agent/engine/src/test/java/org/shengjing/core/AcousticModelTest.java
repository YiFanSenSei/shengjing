package org.shengjing.core;

import java.nio.ByteBuffer;
import java.util.Arrays;

public final class AcousticModelTest {
    private static float[] activations(int... indices) {
        float[] values = new float[AcousticModel.DIMENSIONS];
        for (int index : indices) values[index] = 40;
        return values;
    }

    private static void householdDoorbell() {
        float[] reference = activations(1, 2, 3, 4, 5);
        float[] different = activations(1, 2, 6, 7, 8);
        float[] similar = activations(1, 2, 3, 7, 8);
        // A shared dominant response makes both cosine similarities exceed .90.
        reference[1] = different[1] = similar[1] = 240;
        float[] raw = {0, .12f, .02f, 0, 0, .05f};
        HomeSounds profile = new HomeSounds();
        var bell = Policy.Kind.DOORBELL;
        profile.remember(bell, reference);
        if (profile.match(different, raw) != null)
            throw new AssertionError("One dominant channel cannot turn a clock into a personal bell");
        if (profile.match(similar, raw) != bell)
            throw new AssertionError("Accept 60% overlap despite weaker channel changes");
        for (int i = 0; i < similar.length; i++) similar[i] /= 4;
        if (profile.match(similar, raw) != bell) throw new AssertionError("Gain invariance");
        raw[2] = .50f;
        if (profile.match(reference, raw) != null) throw new AssertionError("Strong alarm still wins");
        profile.forget(bell);
        for (var kind : new Policy.Kind[]{Policy.Kind.ALARM, Policy.Kind.KNOCK}) {
            profile.remember(kind, reference);
            float[] evidence = new float[6];
            evidence[kind.ordinal()] = .15f;
            if (profile.match(different, evidence) != kind)
                throw new AssertionError("Only doorbells require the pattern check");
            profile.forget(kind);
        }
    }

    private static void ignorePersonalDoorbellOnly() {
        HomeSounds profile = new HomeSounds();
        var bell = Policy.Kind.DOORBELL;
        float[] visitor = activations(12);
        float[] distraction = visitor.clone();
        distraction[7] = 20;
        float[] distinct = visitor.clone();
        distinct[8] = 20;
        float[] nearVisitor = visitor.clone();
        nearVisitor[7] = 9;
        float[] raw = {0, .18f, 0, 0, 0, 0};
        if (profile.rememberIgnoredBell(distraction)) throw new AssertionError("No enrolled bell");
        profile.remember(bell, visitor);
        if (profile.bellCandidate(distraction, raw) < .84 || profile.match(distraction, raw) != bell)
            throw new AssertionError("Distraction must actually resemble the enrolled bell");
        if (profile.rememberIgnoredBell(visitor) || profile.rememberIgnoredBell(nearVisitor) ||
                profile.rememberIgnoredBell(activations(1)) || profile.rememberIgnoredBell(new float[0]))
            throw new AssertionError("Reject genuine or unrelated bells");
        if (profile.ignoredBellCentroid(distraction, distinct) != null)
            throw new AssertionError("Two different distractions");
        float[] capture = profile.ignoredBellCentroid(distraction, distraction);
        if (!profile.rememberIgnoredBell(capture)) throw new AssertionError("Expected a valid correction");
        Arrays.fill(capture,0);
        if (profile.match(distraction, raw) != null || profile.bellCandidate(distraction, raw) < .84)
            throw new AssertionError("Correct only the personal match, not future enrollment");
        if (profile.match(visitor,raw) != bell || profile.match(nearVisitor,raw) != bell ||
                profile.match(distinct,raw) != bell || profile.match(visitor,raw,true) != null)
            throw new AssertionError("Preserve likely visits and pause behavior");
        float[] unchanged = raw.clone();
        profile.match(distraction,raw);
        if (!Arrays.equals(raw, unchanged)) throw new AssertionError("Do not alter generic scores");
        for (var kind : new Policy.Kind[]{Policy.Kind.ALARM, Policy.Kind.KNOCK}) {
            profile.remember(kind,distraction);
            float[] other = new float[6];
            other[kind.ordinal()] = .15f;
            if (profile.match(distraction,other) != kind) throw new AssertionError("Never ignore " + kind);
            profile.forget(kind);
        }
        if (!profile.hasIgnoredBell()) throw new AssertionError("Keep correction across unrelated edits");
        profile.remember(bell,visitor);
        if (profile.hasIgnoredBell() || profile.match(distraction,raw) != bell)
            throw new AssertionError("Re-enrollment clears the correction");
        profile.rememberIgnoredBell(distraction);
        profile.forget(bell);
        if (profile.hasIgnoredBell()) throw new AssertionError("Deletion clears the correction");
    }

    private static float[] impacts(int hz, float second) {
        float[] pcm = new float[15600];
        for (int i = 0; i < 1600; i++) {
            float impact = (float) (.2 * Math.sin(i * 2 * Math.PI * hz / 16000) * Math.exp(-i / 200.));
            pcm[80 + 160 * 24 + i] = impact;
            pcm[80 + 160 * 52 + i] = second * impact;
        }
        return pcm;
    }

    private static void supportedImpacts() {
        KnockImpacts detector = new KnockImpacts();
        float[] dull = impacts(200, 1);
        float weak = 1f / 256;
        if (!detector.matches(dull, weak, 0, 0, .875))
            throw new AssertionError("Balanced low-frequency pair with transfer support");
        if (detector.matches(dull, weak, 0, 0) ||
                detector.matches(dull, weak, 0, 0, .874) ||
                detector.matches(dull, 0, 0, 0, .95) ||
                detector.matches(dull, weak, 0, 0, AcousticModel.knockConfidence(null)) ||
                detector.matches(dull, weak, 0, 0, Double.POSITIVE_INFINITY))
            throw new AssertionError("No transfer-only or stale impact evidence");
        if (detector.matches(impacts(200, 0), weak, 0, 0, .95) ||
                detector.matches(impacts(200, .4f), weak, 0, 0, .95) ||
                detector.matches(impacts(1500, 1), weak, 0, 0, .95))
            throw new AssertionError("Single, unbalanced or sharp impacts");
    }

    private static void bellTailReview() {
        var advisor = RingAdvisor.room(RingAdvisor.labels());
        float[] pcm = new float[15600], cue = new float[RingAdvisor.labels().length];
        float[] bell = activations(98), weak = activations(8);
        var none = RingAdvisor.Advice.NONE;
        var conflict = RingAdvisor.Advice.CONFLICT;
        long now = 1000;
        // The three preceding bell projections and the current weak frame
        // must belong to the same uninterrupted stream.
        for (int condition = 0; condition < 6; condition++) {
            advisor.reset();
            Arrays.fill(cue, 0);
            for (int i = 0; i < 3; i++, now += 250) {
                advisor.observe(pcm, cue, condition == 4 ? weak : bell, now);
                if (advisor.review(none) != none) throw new AssertionError("Premature review");
            }
            cue[7] = condition == 1 ? .60f : condition == 2 ? .39f : .45f;
            cue[12] = condition == 3 ? .10f : 0;
            if (condition == 5) now += 1000;
            var original = advisor.observe(pcm, cue, condition == 4 ? bell : weak, now);
            if (original != none || advisor.review(original) != (condition == 0 ? conflict : none))
                throw new AssertionError("Tail review condition " + condition);
            if (advisor.review(RingAdvisor.Advice.ROOM_CLOCK) != RingAdvisor.Advice.ROOM_CLOCK ||
                    advisor.review(RingAdvisor.Advice.ROOM_BELL) != RingAdvisor.Advice.ROOM_BELL)
                throw new AssertionError("Must preserve prior evidence");
            float[] scores = {0, 0, cue[7]};
            if (advisor.review(original).apply(scores) || scores[1] != 0 || scores[2] != cue[7])
                throw new AssertionError("Uncertain advice must not create an alert or alter scores");
            now += 250;
            cue[7] = Float.NaN;
            if (advisor.review(advisor.observe(pcm, cue, weak, now)) != none)
                throw new AssertionError("Invalid input must clear context");
            now += 250;
        }
    }

    public static void main(String[] args) {
        bellTailReview();
        supportedImpacts();
        ignorePersonalDoorbellOnly();
        householdDoorbell();
        float[] scores = {0.01f, 0.03f, 0.02f};
        float[] knock = activations(838, 130, 901, 980, 864, 344, 593, 263, 386, 669, 47, 178);
        AcousticModel.enhance(scores, knock);
        if (scores[0] != (float) AcousticModel.knockConfidence(knock))
            throw new AssertionError("Paired path must use the frozen knock head");
        if (scores[0] < .97f || scores[2] != .02f) throw new AssertionError("Knock head");

        float[] bell = activations(667, 56, 600, 358, 31, 978, 245, 151, 174, 121);
        AcousticModel.enhance(scores, bell);
        if (scores[1] < .935f || scores[2] != .02f) throw new AssertionError("Bell head");
        float[] alarm = {0, .08f, .8f};
        float[] baseline = alarm.clone();
        AcousticModel.enhance(alarm, bell);
        if (!Arrays.equals(alarm, baseline)) throw new AssertionError("Competing alarm");
        knock[1023] = Float.NaN;
        if (!Double.isNaN(AcousticModel.knockConfidence(knock)))
            throw new AssertionError("Reject invalid embedding support");
        AcousticModel.enhance(alarm, knock);
        if (!Arrays.equals(alarm, baseline)) throw new AssertionError("Invalid features");
        try {
            AcousticModel.exposeEmbedding(ByteBuffer.allocate(256));
            throw new AssertionError("Accepted an unknown model");
        } catch (IllegalArgumentException expected) {
            // The audio service can fall back to its original interpreter.
        }
    }
}
