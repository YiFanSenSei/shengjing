package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import org.shengjing.core.HomeAgent.Choice;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.Step;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

/**
 * Opt-in memory of whole combinations confirmed together. Main thread only.
 * Never combine separately learned durations into a plan nobody chose.
 */
public final class HouseholdHabits {
    public static final int LIMIT = 12;
    private static final String VERSION = "hh1";
    private static final String HEX = "0123456789abcdef";
    private static final Goal[] ORDER = {Goal.FAMILY,Goal.DELIVERY,Goal.GUEST,Goal.VISIT,Goal.CLOCK};
    private static final int WIDTH = 2*ORDER.length;
    private static final int MAX_LENGTH = VERSION.length() + LIMIT*(1+WIDTH) + 9;

    // One byte per goal. Zero means absent. A row contains neither a timestamp
    // nor any text, task id, reminder mode, sound data or reference to an owner.
    private final List<String> rows = new ArrayList<>(LIMIT);
    private boolean enabled;
    private long revision;

    public boolean enabled() { return enabled; }
    public boolean hasMemory() { return !rows.isEmpty(); }
    public int count() { return rows.size(); }
    public long revision() { return revision; }

    public boolean setEnabled(boolean value) {
        if (enabled==value) return false;
        enabled=value;
        if (!value) rows.clear();
        revision++;
        return true;
    }

    /** Caller supplies exactly one successful, user-confirmed start. Skip practice and suggested starts. */
    public boolean record(Plan plan) {
        if (!enabled || plan==null || plan.add.size()<2) return false;
        StringBuilder row=new StringBuilder(WIDTH);
        for (Goal goal:ORDER) {
            int minutes=0;
            for (Choice choice:plan.add) if (choice.goal==goal) minutes=choice.minutes;
            row.append(HEX.charAt(minutes>>>4)).append(HEX.charAt(minutes&15));
        }
        if (rows.size()==LIMIT) rows.remove(0);
        rows.add(row.toString());
        revision++;
        return true;
    }

    public boolean undo() {
        if (rows.isEmpty()) return false;
        rows.remove(rows.size()-1);
        revision++;
        return true;
    }

    public boolean clear() {
        if (rows.isEmpty()) return false;
        rows.clear();
        revision++;
        return true;
    }

    /** Remove entire observations, never turn three goals into invented two-goal observations. */
    public boolean forget(Goal goal) {
        if (goal==null || !rows.removeIf(row->minutes(row,goal)>0)) return false;
        revision++;
        return true;
    }

    private static int minutes(String row,Goal goal) {
        for (int i=0;i<ORDER.length;i++) if (ORDER[i]==goal) {
            int hi=HEX.indexOf(row.charAt(2*i)), lo=HEX.indexOf(row.charAt(2*i+1));
            return hi<0 || lo<0 ? -1 : hi*16+lo;
        }
        return -1;
    }

    // A change suspends advice immediately. Weights 1..n follow choice order,
    // not elapsed time. Show people actual counts rather than weighted scores.
    private int support() {
        int n=rows.size();
        if (n<3) return 0;
        String latest=rows.get(n-1);
        if (!latest.equals(rows.get(n-2))) return 0;
        int matches=0, weight=0;
        for (int i=0;i<n;i++) if (latest.equals(rows.get(i))) {
            matches++;
            weight+=i+1;
        }
        return matches>=3 && 3*weight>=n*(n+1) ? matches : 0;
    }

    public String explain() {
        int n=rows.size(), matches=support();
        if (!enabled) return "已关闭组合学习。";
        if (n<3) return "已记下 "+n+" 次组合，至少 3 次选相同任务和时长才会建议。";
        if (matches==0) return "最近 "+n+" 次组合有变化，暂不建议。";
        return "最近 "+n+" 次组合中，"+matches+" 次选了相同的任务和时长。最近的选择更重要。";
    }

    public final class Suggestion {
        public final Plan plan;
        public final String title, explanation;
        public final int support, total;
        private final long learnedAt, taskRevision;

        private Suggestion(HomeAgent home,Plan plan,int matches) {
            this.plan=plan;
            total=rows.size();
            support=matches;
            learnedAt=revision;
            taskRevision=home.revision();
            List<String> names=new ArrayList<>();
            for (Choice c:plan.add) names.add(HomeAgent.title(c.goal)+" "+c.minutes+" 分钟");
            boolean partial=home.count()>0;
            title=(partial ? "还可补上" : "常用组合 · ")+String.join("、",names);
            explanation=explain()+(partial ? "已有任务和剩余时间保持不变。" : "");
        }

        /** Call after ticking the live tasks, including before accepting a preview. */
        public boolean current(HomeAgent home) {
            return enabled && revision==learnedAt && home!=null && home.revision()==taskRevision &&
                    home.valid(plan) && available(home);
        }
    }

    private static boolean available(HomeAgent home) {
        return home.guidance().step==Step.WAIT && home.unclassified()<0 && !home.quietSuggestions() &&
                home.nextStep()==null && home.reversible()==null;
    }

    /** A fresh draft only. Never preempt a review, an extension or a blocked task. */
    public Suggestion suggest(HomeAgent home) {
        int matches=support();
        if (!enabled || matches==0 || home==null || !available(home)) return null;
        String row=rows.get(rows.size()-1);
        boolean partial=home.count()>0;
        if (partial) {
            List<Task> tasks=home.tasks();
            // At the coordinator's retention cap, earlier stops may no longer be visible.
            if (tasks.size()>=HomeAgent.LIMIT*2) return null;
            for (Task task:tasks) {
                boolean included=minutes(row,task.goal())>0;
                if (task.active() && !included) return null;
                // Never offer to restart a stopped, completed or expired task in this round.
                if (!task.active() && included && !home.has(task.goal())) return null;
            }
        }
        List<Item> missing=new ArrayList<>();
        for (Goal goal:ORDER) {
            int duration=minutes(row,goal);
            if (duration>0 && !home.has(goal)) missing.add(new Item(goal,duration,true,Mode.AUTO));
        }
        Plan plan=home.draft(missing);
        return plan==null ? null : new Suggestion(home,plan,matches);
    }

    private static String checksum(String body) {
        CRC32 crc=new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return Long.toHexString(crc.getValue());
    }

    /** Disabled is represented by an absent key. An enabled, empty history is distinct. */
    public String encode() {
        if (!enabled) return "";
        StringBuilder out=new StringBuilder(VERSION);
        for (String row:rows) out.append('.').append(row);
        String body=out.toString();
        return body+"."+checksum(body);
    }

    private static boolean valid(String row) {
        if (row.length()!=WIDTH) return false;
        int count=0;
        for (Goal goal:ORDER) {
            int duration=minutes(row,goal);
            if (duration<0 || duration>120) return false;
            if (duration>0) count++;
        }
        if (minutes(row,Goal.VISIT)>0 && (count!=2 || minutes(row,Goal.CLOCK)==0)) return false;
        return count>=2 && count<=HomeAgent.LIMIT;
    }

    /** Reject damaged, unknown and noncanonical data without assuming consent. */
    public static HouseholdHabits decode(String encoded) {
        if (encoded==null || encoded.length()>MAX_LENGTH) return new HouseholdHabits();
        String[] fields=encoded.split("\\.",-1);
        if (fields.length<2 || fields.length>LIMIT+2 || !VERSION.equals(fields[0])) return new HouseholdHabits();
        String body=encoded.substring(0,encoded.lastIndexOf('.'));
        if (!checksum(body).equals(fields[fields.length-1])) return new HouseholdHabits();
        HouseholdHabits habits=new HouseholdHabits();
        for (int i=1;i<fields.length-1;i++) {
            if (!valid(fields[i])) return new HouseholdHabits();
            habits.rows.add(fields[i]);
        }
        habits.enabled=true;
        return habits;
    }
}
