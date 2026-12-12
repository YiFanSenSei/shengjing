package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.zip.CRC32;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

/**
 * A small per-goal memory of explicit votes about follow-up reminders.
 * The caller owns consent, task identity and one vote per completed wait.
 * A recommendation is advisory and only applies to a future AUTO plan.
 */
public final class VisitPreferences {
    private static final int LIMIT = 4;
    // Fixed field order for v1, independent of enum declaration order.
    private static final Goal[] ORDER = {Goal.DELIVERY, Goal.FAMILY, Goal.GUEST, Goal.VISIT};
    private static final String VERSION = "vp1";
    private final EnumMap<Goal,String> votes = new EnumMap<>(Goal.class);

    public VisitPreferences() {}

    private String recent(Goal goal) {
        return goal == null ? "" : votes.getOrDefault(goal,"");
    }

    public synchronized void vote(Goal goal, boolean recheck) {
        if (goal == null) return;
        String prior = recent(goal);
        if (prior.length() == LIMIT) prior = prior.substring(1);
        votes.put(goal,prior + (recheck ? 'R' : 'O'));
    }

    public synchronized int count(Goal goal) {
        return recent(goal).length();
    }

    /** Number of explicit votes for allowing a second reminder. */
    public synchronized int inFavor(Goal goal) {
        String s = recent(goal);
        int yes = 0;
        for (int i=0; i<s.length(); i++) if (s.charAt(i)=='R') yes++;
        return yes;
    }

    public synchronized Mode recommend(Goal goal) {
        String s = recent(goal);
        int n = s.length();
        // A change of mind puts the suggestion on hold immediately.
        if (n < 2 || s.charAt(n-1) != s.charAt(n-2)) return Mode.AUTO;
        boolean recheck = s.charAt(n-1)=='R';
        int yes = inFavor(goal);
        int support = recheck ? yes : n-yes;
        // Uniform Beta(1,1) prior. Require (support + 1)/(n + 2) >= 2/3.
        if (3*(support+1) < 2*(n+2)) return Mode.AUTO;
        return recheck ? Mode.RECHECK : Mode.ONCE;
    }

    public synchronized void clear() {
        votes.clear();
    }

    private static String checksum(String body) {
        CRC32 crc = new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return Long.toHexString(crc.getValue());
    }

    /** At most 32 ASCII characters, without names, timestamps, input text or event identifiers. */
    public synchronized String encode() {
        StringBuilder body = new StringBuilder(VERSION);
        for (Goal goal : ORDER) body.append('.').append(recent(goal));
        String raw = body.toString();
        return raw + "." + checksum(raw);
    }

    /** Validate every field before accepting any votes. CRC protects against accidental damage. */
    public static VisitPreferences decode(String encoded) {
        VisitPreferences out = new VisitPreferences();
        if (encoded == null || encoded.length() > 32) return out;
        String[] fields = encoded.split("\\.",-1);
        if (fields.length != ORDER.length+2 || !VERSION.equals(fields[0])) return out;
        for (int i=1; i<=ORDER.length; i++) {
            String s = fields[i];
            if (s.length() > LIMIT) return out;
            for (int j=0; j<s.length(); j++) {
                if (s.charAt(j)!='O' && s.charAt(j)!='R') return out;
            }
        }
        String body = encoded.substring(0,encoded.lastIndexOf('.'));
        if (!checksum(body).equals(fields[fields.length-1])) return out;
        for (int i=0; i<ORDER.length; i++) out.votes.put(ORDER[i],fields[i+1]);
        return out;
    }
}
