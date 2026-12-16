package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.zip.CRC32;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

/**
 * Last eight explicit choices per kind of household task. The coordinator must verify
 * completion and consent, and submit at most one choice per task. Advice is only for
 * future drafts and a user-confirmed, one-off extension of an unanswered task.
 */
public final class RoutineMemory {
    private static final int LIMIT = 8;
    private static final String VERSION = "rm1";
    // Wire order is fixed, independent of the declaration order of Goal.
    private static final Goal[] ORDER = {Goal.FAMILY, Goal.DELIVERY, Goal.GUEST, Goal.VISIT, Goal.CLOCK};
    private static final String HEX = "0123456789abcdef";
    private static final int MAX_LENGTH = VERSION.length() + ORDER.length * (1 + 2*LIMIT) + 1 + 8;
    private static final int RECHECK = 0x80;

    private static final class Choice {
        final int minutes;
        final boolean recheck;

        Choice(int minutes, boolean recheck) {
            this.minutes = minutes;
            this.recheck = recheck;
        }
    }

    private final EnumMap<Goal,List<Choice>> history = new EnumMap<>(Goal.class);

    public RoutineMemory() {}

    private List<Choice> choices(Goal goal) {
        List<Choice> list = history.get(goal);
        return list == null ? Collections.emptyList() : list;
    }

    public synchronized void learn(Goal goal, int minutes, boolean recheck) {
        if (goal == null || minutes < 1 || minutes > 120) return;
        List<Choice> list = history.computeIfAbsent(goal, unused -> new ArrayList<>(LIMIT));
        if (list.size() == LIMIT) list.remove(0);
        list.add(new Choice(minutes,goal != Goal.CLOCK && recheck));
    }

    public synchronized int count(Goal goal) { return choices(goal).size(); }
    public synchronized boolean hasMemory() { return !history.isEmpty(); }
    public synchronized void clear() { history.clear(); }
    public synchronized void forget(Goal goal) { history.remove(goal); }

    // Only the newest choice is eligible. A conflicting vote immediately suspends advice
    // on that dimension. Linear rank weights favour recent shifts without using dates.
    // Return a plain count for the explanation, never present weights as observations.
    private static int support(List<Choice> list, boolean duration) {
        int n = list.size();
        if (n < 3) return 0;
        Choice latest = list.get(n-1);
        int matches = 0, weight = 0;
        for (int i=0; i<n; i++) {
            Choice sample = list.get(i);
            if (duration ? sample.minutes == latest.minutes : sample.recheck == latest.recheck) {
                matches++;
                weight += i+1;
            } else if (i == n-2) return 0;
        }
        int total = n*(n+1)/2;
        return matches >= 3 && 3*weight >= 2*total ? matches : 0;
    }

    /** Zero means there is no recommendation. Never suggest an unobserved duration. */
    public synchronized int minutes(Goal goal) {
        List<Choice> list = choices(goal);
        return support(list,true) == 0 ? 0 : list.get(list.size()-1).minutes;
    }

    public synchronized Mode mode(Goal goal) {
        List<Choice> list = choices(goal);
        if (goal == Goal.CLOCK || support(list,false) == 0) return Mode.AUTO;
        return list.get(list.size()-1).recheck ? Mode.RECHECK : Mode.ONCE;
    }

    public synchronized String explain(Goal goal) {
        return explain(goal,true,true);
    }

    /** When the person overrides a dimension, don't describe its old value as a draft suggestion. */
    public synchronized String explain(Goal goal,boolean suggestDuration,boolean suggestReminders) {
        List<Choice> list = choices(goal);
        int n = list.size();
        if (n == 0) return "还没有记下这类任务的选择。";
        if (n < 3) return "已记下 " + n + " 次选择，至少有 3 次相同才会建议。";
        int duration = suggestDuration ? support(list,true) : 0;
        int reminders = suggestReminders && goal != Goal.CLOCK ? support(list,false) : 0;
        if (duration == 0 && reminders == 0) return "最近 " + n + " 次选择有变化，暂不建议。";
        Choice last = list.get(n-1);
        String reason = "最近 " + n + " 次中，";
        if (duration > 0) reason += duration + " 次选了 " + last.minutes + " 分钟";
        if (reminders > 0) reason += (duration > 0 ? "，" : "") + reminders +
                (last.recheck ? " 次允许补提醒" : " 次只提醒一次");
        return reason + "。最近的选择更重要。";
    }

    private static String checksum(String body) {
        CRC32 crc = new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return Long.toHexString(crc.getValue());
    }

    /** At most 97 ASCII characters. One byte per choice, no text, timestamps or task IDs. */
    public synchronized String encode() {
        StringBuilder body = new StringBuilder(VERSION);
        for (Goal goal : ORDER) {
            body.append('.');
            for (Choice c : choices(goal)) {
                int value = c.minutes | (c.recheck ? RECHECK : 0);
                body.append(HEX.charAt(value >>> 4)).append(HEX.charAt(value & 15));
            }
        }
        String raw = body.toString();
        return raw + "." + checksum(raw);
    }

    /** Fail closed on any noncanonical field. CRC detects accidental damage only. */
    public static RoutineMemory decode(String encoded) {
        if (encoded == null || encoded.length() > MAX_LENGTH) return new RoutineMemory();
        String[] fields = encoded.split("\\.",-1);
        if (fields.length != ORDER.length+2 || !VERSION.equals(fields[0])) return new RoutineMemory();
        String body = encoded.substring(0,encoded.lastIndexOf('.'));
        if (!checksum(body).equals(fields[fields.length-1])) return new RoutineMemory();
        RoutineMemory result = new RoutineMemory();
        for (int i=0; i<ORDER.length; i++) {
            String field = fields[i+1];
            if (field.length() > 2*LIMIT || field.length()%2 != 0) return new RoutineMemory();
            for (int j=0; j<field.length(); j+=2) {
                int hi = HEX.indexOf(field.charAt(j)), lo = HEX.indexOf(field.charAt(j+1));
                if (hi < 0 || lo < 0) return new RoutineMemory();
                int minutes = ((hi & 7) << 4) | lo;
                boolean recheck = hi >= 8;
                if (minutes < 1 || minutes > 120 || (ORDER[i] == Goal.CLOCK && recheck))
                    return new RoutineMemory();
                result.learn(ORDER[i],minutes,recheck);
            }
        }
        return result;
    }
}
