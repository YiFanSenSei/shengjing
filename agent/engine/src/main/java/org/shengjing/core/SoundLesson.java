package org.shengjing.core;

import org.shengjing.core.Policy.Kind;

/** Three independent captures. Pending features never leave this in-memory lesson. */
public final class SoundLesson {
    public enum Result { EMPTY, WEAK, CONFLICT, DIFFERENT, ACCEPTED }
    private final Kind kind;
    private final float[][] samples = new float[HomeSounds.EXAMPLES][];
    private final float[][] cues = new float[HomeSounds.EXAMPLES][];
    private int count;
    private float[] candidate, evidence;
    private double rank;
    private boolean valid, conflict, different;

    public SoundLesson(Kind kind) {
        if (kind == null) throw new IllegalArgumentException("Missing sound");
        this.kind = kind;
    }

    public int count() { return count; }
    public boolean ready() { return count == samples.length; }
    public boolean detected() { return candidate != null; }

    public void startCapture() {
        candidate = evidence = null;
        rank = 0;
        valid = conflict = different = false;
    }

    // Select a supported window that resembles the earlier captures. Strong, unrelated
    // sounds cannot displace a valid example merely by occurring later or being louder.
    public void observe(float[] embedding, float[] raw) {
        if (ready() || !HomeSounds.valid(raw)) return;
        float[] unit = HomeSounds.normalized(embedding);
        if (unit == null) return;
        valid = true;
        float support = HomeSounds.support(kind, raw);
        boolean weak = support <= .025f;
        if (weak && !(kind == Kind.DOORBELL && count == 2 && support >= .01f && raw[2] < .10f)) return;
        if (weak && (HomeSounds.support(kind,cues[0]) <= .025f || HomeSounds.support(kind,cues[1]) <= .025f)) return;
        for (Kind other : Kind.values()) {
            if (kind != other && HomeSounds.support(other, raw) >= .40f) {
                conflict = true;
                return;
            }
        }
        double nearest = 1;
        for (int i = 0; i < count; i++)
            nearest = Math.min(nearest, HomeSounds.similarity(samples[i],unit));
        if (nearest < (weak ? .75 : .55)) {
            different = true;
            return;
        }
        double score = weak ? support + .25 * nearest : 1 + support;
        if (score > rank) {
            rank = score;
            candidate = unit;
            evidence = raw.clone();
        }
    }

    public Result finishCapture() {
        Result result = !valid ? Result.EMPTY : different ? Result.DIFFERENT :
                conflict ? Result.CONFLICT : Result.WEAK;
        if (!ready() && candidate != null) {
            samples[count] = candidate;
            cues[count++] = evidence;
            result = Result.ACCEPTED;
        }
        startCapture();
        return result;
    }

    public boolean remove(int index) {
        if (index < 0 || index >= count) return false;
        startCapture();
        int after = --count - index;
        System.arraycopy(samples, index+1, samples, index, after);
        System.arraycopy(cues, index+1, cues, index, after);
        samples[count] = cues[count] = null;
        return true;
    }

    public float[] centroid() {
        if (!ready()) return null;
        float[] mean = new float[HomeSounds.SIZE];
        for (float[] sample : samples)
            for (int i=0; i<mean.length; i++) mean[i] += sample[i];
        return HomeSounds.normalized(mean);
    }

    public int floor() {
        if (!ready() || kind != Kind.DOORBELL) return 840;
        float[] center = centroid();
        double minimum = 1;
        for (float[] sample : samples)
            minimum = Math.min(minimum, HomeSounds.similarity(sample,center));
        return Math.max(870, Math.min(890, (int) Math.floor(1000*minimum)-20));
    }

    public boolean install(HomeSounds target) {
        return ready() && target.remember(kind,centroid(),floor());
    }

    /** Returns the least representative capture, not a prediction of accuracy. */
    public int weakest() {
        if (!ready()) return -1;
        float[] center = centroid();
        double low = Double.POSITIVE_INFINITY;
        int index = 0;
        for (int i=0; i<count; i++) {
            double score = HomeSounds.similarity(center,samples[i]);
            if (score < low) {
                low = score;
                index = i;
            }
        }
        return index;
    }

    public int selfMatches(HomeSounds preview) {
        return selfMatches(preview,false);
    }

    public int selfMatches(HomeSounds preview, boolean skipDoorbell) {
        if (!ready() || preview == null) return 0;
        int matches = 0;
        for (int i=0; i<count; i++)
            if (preview.match(samples[i],cues[i],skipDoorbell) == kind) matches++;
        return matches;
    }
}
