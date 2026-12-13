package org.shengjing.core;

import java.util.EnumMap;

/** User-enrolled sounds. Only normalized centroids, never waveforms, are persisted. */
public final class HomeSounds {
    public static final int SIZE = 1024;
    public static final int EXAMPLES = 3;
    private float[] ignoredBell;
    // Optional second position for the same doorbell. Never displace a primary winner.
    private float[] alternateBell;
    private boolean strictKnock;
    /** Restrict only the personal vote, never change the generic knock score. */
    public void setStrictKnock(boolean strict) { strictKnock = strict; }

    private int bellFloor = 840; // thousandths. Legacy centroids have no enrollment spread.
    private final EnumMap<Policy.Kind, float[]> profiles = new EnumMap<>(Policy.Kind.class);

    public static float[] normalized(float[] embedding) {
        if (embedding == null || embedding.length != SIZE) return null;
        double sum = 0;
        for (float v : embedding) sum += (double) v * v;
        if (!Double.isFinite(sum) || sum < 1e-9) return null;
        float[] unit = new float[SIZE];
        double norm = Math.sqrt(sum);
        for (int i = 0; i < SIZE; i++) unit[i] = (float) (embedding[i] / norm);
        return unit;
    }

    static double similarity(float[] a, float[] b) {
        double dot = 0;
        for (int i = 0; i < SIZE; i++) dot += a[i] * b[i];
        return dot;
    }

    // A few strong chime activations can dominate the cosine for both a clock and a bell.
    // Check the rest of the pattern without storing examples or changing old centroids.
    // For a unit vector, the root mean square across its channels is 1/sqrt(SIZE).
    private static final float ACTIVE = (float) (1.0 / Math.sqrt(SIZE));

    private static boolean sameBellPattern(float[] sample, float[] saved) {
        return overlap(sample, saved) >= .60;
    }

    static double overlap(float[] sample, float[] saved) {
        int active = 0, shared = 0;
        for (int i = 0; i < SIZE; i++) {
            boolean a = sample[i] >= ACTIVE;
            boolean b = saved[i] >= ACTIVE;
            if (a) active++;
            if (b) active++;
            if (a && b) shared++;
        }
        // Sørensen–Dice coefficient of the two sets of active channels.
        return active > 0 ? 2. * shared / active : 0;
    }

    public static final class Examples {
        private final float[][] examples = new float[EXAMPLES][];
        private int count;
        public int count() { return count; }

        public boolean add(float[] embedding) {
            float[] next = normalized(embedding);
            if (next == null || count == EXAMPLES) return false;
            for (int i = 0; i < count; i++) {
                if (similarity(examples[i], next) < .55) return false;
            }
            examples[count++] = next;
            return true;
        }

        public float[] centroid() {
            if (count != EXAMPLES) return null;
            float[] sum = new float[SIZE];
            for (float[] sample : examples) {
                for (int i = 0; i < SIZE; i++) sum[i] += sample[i];
            }
            return normalized(sum);
        }
    }

    public void forget(Policy.Kind kind) {
        profiles.remove(kind);
        if (kind == Policy.Kind.DOORBELL) {
            clearIgnoredBell();
            alternateBell=null;
            bellFloor = 840;
        }
    }

    public boolean hasIgnoredBell() { return ignoredBell != null; }
    public void clearIgnoredBell() { ignoredBell = null; }
    public boolean hasAlternate(){return alternateBell!=null;}
    public void forgetAlternate(){alternateBell=null;}
    public boolean rememberAlternate(float[] vector){
        float[] next=normalized(vector);
        float[] primary=profiles.get(Policy.Kind.DOORBELL);
        if(primary==null || next==null || similarity(primary,next)<.55)return false;
        if(ignoredBell!=null && similarity(next,ignoredBell)>=.84)return false;
        alternateBell=next;
        return true;
    }

    private boolean alternateMatch(float[] unit,float[] raw){
        if(alternateBell==null || support(Policy.Kind.DOORBELL,raw)<.01f ||
                raw[2]>=.10f || support(Policy.Kind.KNOCK,raw)>=.40f)return false;
        double score=similarity(unit,alternateBell);
        if(score<.93 || overlap(unit,alternateBell)<.70 ||
                (ignoredBell!=null && similarity(unit,ignoredBell)>=.84))return false;
        for(var candidate:profiles.entrySet())
            if(candidate.getKey()!=Policy.Kind.DOORBELL && score-similarity(unit,candidate.getValue())<.07)
                return false;
        return true;
    }

    /** Require the held-out ring to match the added location itself. */
    public boolean confirmsAlternate(float[] embedding,float[] raw){
        if(!valid(raw))return false;
        float[] unit=normalized(embedding);
        return unit!=null && alternateMatch(unit,raw);
    }

    // Only collect a sound that actually matches the personal bell. Use the unfiltered
    // decision, so a user can replace an example even if the profile is paused.
    public double bellCandidate(float[] features, float[] raw) {
        float[] unit = normalized(features);
        if (unit == null || raw == null || raw.length < 6) return 0;
        for (float score : raw) if (!(score >= 0 && score <= 1)) return 0;
        return classify(unit, raw, false) == Policy.Kind.DOORBELL
                ? similarity(unit, profiles.get(Policy.Kind.DOORBELL)) : 0;
    }

    public boolean distinctBellExample(float[] example) {
        float[] bell = profiles.get(Policy.Kind.DOORBELL);
        float[] unit = normalized(example);
        if (bell == null || unit == null) return false;
        double score = similarity(unit, bell);
        return score >= .84 && score < .95 && sameBellPattern(unit, bell);
    }

    // Require two independent captures with a consistent signature. Reject
    // an average that collapses back onto the genuine doorbell.
    public float[] ignoredBellCentroid(float[] first, float[] second) {
        if (!distinctBellExample(first) || !distinctBellExample(second)) return null;
        float[] a = normalized(first), b = normalized(second);
        if (similarity(a, b) < .90 || !sameBellPattern(a, b)) return null;
        float[] sum = new float[SIZE];
        for (int i = 0; i < SIZE; i++) sum[i] = a[i] + b[i];
        float[] mean = normalized(sum);
        return distinctBellExample(mean) && closerToIgnored(a, mean) && closerToIgnored(b, mean) ? mean : null;
    }

    private boolean closerToIgnored(float[] sample, float[] candidate) {
        double distractor = similarity(sample, candidate);
        double bell = similarity(sample, profiles.get(Policy.Kind.DOORBELL));
        return distractor >= .90 && distractor - bell >= .04 && sameBellPattern(sample, candidate);
    }

    public boolean ignoredBellMatches(float[] features) {
        if (ignoredBell == null || !has(Policy.Kind.DOORBELL)) return false;
        float[] unit = normalized(features);
        return unit != null && closerToIgnored(unit,ignoredBell);
    }

    public boolean rememberIgnoredBell(float[] example) {
        if (!distinctBellExample(example)) return false;
        float[] candidate=normalized(example);
        if(alternateBell!=null && similarity(candidate,alternateBell)>=.84)return false;
        ignoredBell = candidate;
        return true;
    }
    public boolean has(Policy.Kind kind) { return profiles.containsKey(kind); }
    public boolean empty() { return profiles.isEmpty(); }

    public boolean remember(Policy.Kind kind, float[] centroid) {
        return remember(kind, centroid, 840);
    }

    private HomeSounds copy(){
        HomeSounds copy = new HomeSounds();
        copy.profiles.putAll(profiles);
        copy.bellFloor = bellFloor;
        copy.strictKnock = strictKnock;
        copy.ignoredBell = ignoredBell;
        copy.alternateBell=alternateBell;
        return copy;
    }

    public HomeSounds previewAlternate(float[] vector){
        HomeSounds copy=copy();
        return copy.rememberAlternate(vector)?copy:null;
    }

    /** Preview a replacement with the same competing profiles, leaving live matching untouched. */
    public HomeSounds preview(SoundLesson lesson) {
        HomeSounds copy=copy();
        return lesson.install(copy) ? copy : null;
    }

    public boolean remember(Policy.Kind kind, float[] centroid, int floor) {
        if (kind == null || (floor != 840 && (kind != Policy.Kind.DOORBELL || floor < 870 || floor > 890)))
            return false;
        float[] vector = normalized(centroid);
        if (vector == null) return false;
        if (kind == Policy.Kind.DOORBELL) {
            clearIgnoredBell();
            alternateBell=null;
            bellFloor = floor;
        }
        profiles.put(kind, vector);
        return true;
    }

    // An example must be supported by the generic model. Speech or unrelated background
    // cannot be taught as a doorbell simply by pressing a button at the wrong time.
    public static float support(Policy.Kind kind, float[] raw) {
        return switch (kind) {
            case DOORBELL -> Math.max(raw[1], raw[5]);
            case KNOCK -> Math.max(raw[0], (float) Math.sqrt(raw[3] * raw[4]));
            case ALARM -> raw[2];
        };
    }

    public Policy.Kind match(float[] features, float[] raw) {
        return match(features, raw, false);
    }

    /** A paused profile must also stop competing with the other personal sounds. */
    public Policy.Kind match(float[] features, float[] raw, boolean skipDoorbell) {
        if (empty() || !valid(raw)) return null;
        float[] unit = normalized(features);
        if (unit == null) return null;
        Policy.Kind result = classify(unit, raw, skipDoorbell);
        if (result == Policy.Kind.DOORBELL && ignoredBell != null && closerToIgnored(unit,ignoredBell))
            return null;
        if(result==null && !skipDoorbell && alternateMatch(unit,raw))return Policy.Kind.DOORBELL;
        return result;
    }

    static boolean valid(float[] raw) {
        if (raw == null || raw.length < 6) return false;
        for (float value : raw) if (!(value >= 0 && value <= 1)) return false;
        return true;
    }

    private Policy.Kind classify(float[] unit, float[] raw, boolean skipDoorbell) {
        double best = 0, next = 0;
        Policy.Kind winner = null;
        for (var entry : profiles.entrySet()) {
            if (skipDoorbell && entry.getKey() == Policy.Kind.DOORBELL) continue;
            double score = similarity(entry.getValue(), unit);
            if (score > best) {
                next = best;
                best = score;
                winner = entry.getKey();
            } else {
                next = Math.max(score, next);
            }
        }
        if (winner == null || best - next < .07) return null;
        boolean bell = winner == Policy.Kind.DOORBELL;
        boolean strict = winner == Policy.Kind.KNOCK && strictKnock;
        double threshold = bell ? bellFloor / 1000. : strict ? .90 : .84;
        if (best < threshold || (strict && overlap(unit, profiles.get(winner)) < .65)) return null;
        float evidence = support(winner, raw);
        // A weak generic cue is usable only for an exceptionally close, calibrated bell.
        if (evidence < .025f && !(bell && bellFloor > 840 && evidence >= .01f &&
                best >= .93 && raw[2] < .10f && overlap(unit, profiles.get(winner)) >= .70)) return null;
        for (Policy.Kind other : Policy.Kind.values()) {
            if (other != winner && support(other, raw) >= .40f) return null;
        }
        if (winner == Policy.Kind.DOORBELL && !sameBellPattern(unit, profiles.get(winner))) return null;
        return winner;
    }
}
