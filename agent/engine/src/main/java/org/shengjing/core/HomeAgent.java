package org.shengjing.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import org.shengjing.core.EventEngine.Action;
import org.shengjing.core.EventEngine.Type;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

/** A single acoustic pipeline, up to three concurrent goals. Owned by the phone main thread.
 * No sound automatically completes a goal. No task creates its own notification. */
public final class HomeAgent {
    public enum State { LISTENING, CHECK, BLOCKED, DONE, EXPIRED, STOPPED }
    public static final int LIMIT = 3;
    private static final long LAST_MINUTE = 60_000L;
    public static final int EXTRA_MINUTES = 10;

    public static String title(Goal goal) {
        return switch (goal) {
            case DELIVERY -> "等快递或外卖";
            case FAMILY -> "等家人";
            case GUEST -> "等客人";
            case VISIT -> "留意门口";
            case CLOCK -> "留意闹钟或计时器";
        };
    }

    public static String policy(Mode m) {
        return switch (m) {
            case AUTO -> "根据声音强弱和间隔决定是否补一次";
            case RECHECK -> "未确认又响时，允许补一次";
            case ONCE -> "同一次来访只提醒一次";
        };
    }

    public static final class Choice {
        public final Item requested;
        public final Goal goal;
        public final int minutes;
        public final Mode mode;
        public final boolean learnedTime, learnedMode;

        private Choice(Item item, RoutineMemory memory) {
            requested = item;
            goal = item.goal;
            int usual = memory.minutes(goal);
            learnedTime = !item.specifiedDuration && usual > 0;
            minutes = learnedTime ? usual : item.minutes;
            learnedMode = item.mode == Mode.AUTO && memory.mode(goal) != Mode.AUTO;
            mode = learnedMode ? memory.mode(goal) : item.mode;
        }
    }

    public static final class Plan {
        public final List<Choice> add;
        public final Mode shared;
        public final int visitors;
        public final boolean needsDoor, needsClock;
        private final HomeAgent owner;
        private final long generation;
        private final String memory;

        private Plan(HomeAgent agent, List<Choice> list) {
            owner = agent;
            generation = agent.generation;
            memory = agent.memory.encode();
            add = Collections.unmodifiableList(list);
            shared = agent.combined(list);
            int count = agent.doorCount();
            boolean door = false, clock = false;
            for (Choice c : list) {
                if (c.goal == Goal.CLOCK) clock = true;
                else { count++; door = true; }
            }
            visitors = count;
            needsDoor = door;
            needsClock = clock;
        }
    }

    public static final class Task {
        /** Keep the original choice and deadline for comparison. Use endsAt() for scheduling. */
        public final long id, start, deadline;
        public final Choice choice;
        private State state = State.LISTENING;
        private long event = -1, observed = -1;
        private boolean seen, learned;
        private boolean manualDuration, extended;
        private int totalMinutes;
        private Mode mode;
        private long previousCorrection=-1, lastCorrection=-1;
        private Task(long id, long now, Choice choice) {
            this.id = id;
            start = now;
            this.choice = choice;
            totalMinutes = choice.minutes;
            mode = choice.mode;
            deadline = now + totalMinutes*LAST_MINUTE;
        }
        public Goal goal() { return choice.goal; }
        public boolean clock() { return goal()==Goal.CLOCK; }
        public State state() { return state; }
        public long event() { return event; }
        public boolean seen() { return seen; }
        public boolean learned() { return learned; }
        public boolean active() { return state==State.LISTENING || state==State.CHECK || state==State.BLOCKED; }
        public Mode mode() { return mode; }
        public int totalMinutes() { return totalMinutes; }
        /** A one-off suggested extension doesn't change the duration offered for explicit learning. */
        public int rememberMinutes() { return manualDuration ? totalMinutes : choice.minutes; }
        public long endsAt() { return start+totalMinutes*LAST_MINUTE; }
        public int remaining(long now) { return active() ? minutesLeft(start,endsAt(),now) : 0; }
        private void correction(long id) {
            previousCorrection=lastCorrection;
            lastCorrection=id;
        }
        private void reset(State to) { state=to; event=-1; seen=false; }
    }

    private static int minutesLeft(long start,long end,long now) {
        return now>=end ? 0 : (int)((end-Math.max(start,now)+LAST_MINUTE-1)/LAST_MINUTE);
    }

    /** A one-use preview. The proposed deadline is fixed, even while the user reads it. */
    public static final class Adjustment {
        public final Task task;
        public final int deltaMinutes, totalMinutes;
        public final Mode mode, shared;
        public final long endsAt;
        private final long revision, created;

        private Adjustment(HomeAgent owner,Task task,int delta,Mode mode,long now) {
            this.task=task;
            deltaMinutes=delta;
            totalMinutes=task.totalMinutes+delta;
            endsAt=task.start+totalMinutes*LAST_MINUTE;
            this.mode=mode;
            shared=owner.combined(Collections.emptyList(),task,mode);
            revision=owner.revision;
            created=now;
        }

        public int remaining(long now) { return minutesLeft(task.start,endsAt,now); }
    }

    /** An explanation of the next step. Reading it never changes tasks or sends a notification. */
    public enum Step { REVIEW, BLOCKED, EXTEND, RECHECK_SOUND, WAIT }
    public static final class Guidance {
        public final Step step;
        public final Task task;
        public final String summary, reason;
        private final long revision;
        private Guidance(Step step,Task task,String summary,String reason,long revision) {
            this.step=step; this.task=task; this.summary=summary; this.reason=reason; this.revision=revision;
        }
        public boolean optional() { return step==Step.EXTEND || step==Step.RECHECK_SOUND; }
    }

    private final List<Task> tasks = new ArrayList<>();
    private final List<String> trail = new ArrayList<>();
    private final EventEngine events;
    private final EventHistory history;
    private final RoutineMemory memory;
    private long next, generation, revision, doorToken=-1, clock=-1, started, explained=-1;
    private boolean skipExtensions, skipCorrections;

    public HomeAgent(EventEngine events, EventHistory history, RoutineMemory memory) {
        this.events=events;
        this.history=history;
        this.memory=memory;
    }

    public List<Task> tasks() { return Collections.unmodifiableList(new ArrayList<>(tasks)); }
    public long revision() { return revision; }
    public List<String> trail() { return Collections.unmodifiableList(new ArrayList<>(trail)); }
    public String latest() { return trail.isEmpty() ? "" : trail.get(trail.size()-1); }
    public int count() {
        int n=0;
        for (Task t : tasks) if (t.active()) n++;
        return n;
    }
    public boolean has(Goal goal) {
        for (Task t : tasks) if (t.active() && t.goal()==goal) return true;
        return false;
    }
    public int doorCount() { return count() - (has(Goal.CLOCK) ? 1 : 0); }
    public boolean linked(long event) {
        if (event>0) for (Task t: tasks) if (t.active() && t.event==event) return true;
        return false;
    }
    public Task pending(boolean alarm) {
        Task first=null;
        for (Task t : tasks) if (t.state==State.CHECK && t.clock()==alarm &&
                (first==null || t.endsAt()<first.endsAt())) first=t;
        return first;
    }
    public boolean needsReview() { return pending(true)!=null || pending(false)!=null; }
    public int candidates(long event) {
        int n=0;
        for (Task t:tasks) if (t.state==State.CHECK && t.event==event) n++;
        return n;
    }
    public boolean hasBlocked() {
        for (Task t: tasks) if (t.state==State.BLOCKED) return true;
        return false;
    }
    private Policy.Kind correctedTwice(Task task) {
        if (task.previousCorrection<0 || task.lastCorrection<0 || task.previousCorrection==task.lastCorrection)
            return null;
        Entry a=history.find(task.previousCorrection), b=history.find(task.lastCorrection);
        return a!=null && b!=null && a.scene==b.scene && a.kind==b.kind &&
                a.feedback==Feedback.FALSE_ALARM && b.feedback==Feedback.FALSE_ALARM ? a.kind : null;
    }
    /** Called after tick. Rank actual event candidates only, never all the goals near the door. */
    public Guidance guidance() {
        Task alarm=pending(true), door=pending(false);
        if (alarm!=null && door!=null) {
            Task earlier=door.endsAt()<alarm.endsAt() ? door : alarm;
            Task first;
            String why;
            if (door.endsAt()!=alarm.endsAt() && earlier.endsAt()-clock<=LAST_MINUTE) {
                first=earlier;
                why="「"+title(first.goal())+"」将在一分钟内先到期，建议先核对。";
            } else if (door.seen!=alarm.seen) {
                first=alarm.seen ? door : alarm;
                why=(alarm.seen ? "闹钟" : "门口")+"提醒已看到，尚未确认。先看另一条。";
            } else {
                first=alarm;
                why="铃声可能来自计时器。两条提醒分别核对，顺序由你决定。";
            }
            return new Guidance(Step.REVIEW,first,first.clock() ? "先核对闹钟，门口也有动静。" :
                    "先核对门口，闹钟也要确认。",why,revision);
        }
        if (alarm!=null || door!=null) {
            Task first=alarm!=null ? alarm : door;
            String prompt=first.clock() ? "听到可能的闹钟，请核对是哪台设备。" :
                    candidates(first.event)>1 ? "门口有动静。请确认对应哪一项，其余继续等。" : "门口有动静，请核对来访。";
            return new Guidance(Step.REVIEW,first,prompt,first.seen ? "你已看到提醒，任务仍待核对。" : "",revision);
        }
        if (hasBlocked()) return new Guidance(Step.BLOCKED,null,"有提醒未能发出，请检查通知。","",revision);
        Task due=null, retry=null;
        Policy.Kind kind=null;
        for (Task t:tasks) if (t.state==State.LISTENING) {
            if (!skipExtensions && !t.extended && !t.manualDuration &&
                    t.totalMinutes>1 && t.totalMinutes+EXTRA_MINUTES<=120 &&
                    t.endsAt()-clock<=LAST_MINUTE && (due==null || t.endsAt()<due.endsAt())) due=t;
            if (!skipCorrections && (retry==null || retry.lastCorrection<t.lastCorrection)) {
                Policy.Kind k=correctedTwice(t);
                if (k!=null) { retry=t;kind=k; }
            }
        }
        if (due!=null) return new Guidance(Step.EXTEND,due,"「"+title(due.goal())+"」将在一分钟内到期。",
                "还需要继续等吗？可以只延长这一项。没有确认就按原计划结束。",revision);
        if (retry!=null) return new Guidance(Step.RECHECK_SOUND,retry,
                "你已两次标记「"+kind.title+"」识别有误。",
                "可以找个安静的时候核对家里的"+kind.title+"声。任务继续，声音档案没有改动。",revision);
        return new Guidance(Step.WAIT,null,count()>0 ? "正在留意 " + count() + " 项家庭任务" :
                "可以同时等人和留意闹钟","",revision);
    }
    public String focus() { return guidance().summary; }

    /** Re-check the live task and decision after a dialog, even if IDs match in another session. */
    private boolean current(Guidance proposal,long now) {
        if (proposal==null || !proposal.optional() || !tasks.contains(proposal.task) ||
                !tick(now) || revision!=proposal.revision) return false;
        Guidance fresh=guidance();
        return fresh.step==proposal.step && fresh.task==proposal.task;
    }
    public boolean dismiss(Guidance proposal,long now) {
        if (!current(proposal,now)) return false;
        if (proposal.step==Step.EXTEND) skipExtensions=true;
        else skipCorrections=true;
        revision++;
        return true;
    }
    public boolean extend(Guidance proposal,long now) {
        if (proposal==null || proposal.step!=Step.EXTEND || !current(proposal,now)) return false;
        proposal.task.extended=true;
        proposal.task.totalMinutes+=EXTRA_MINUTES;
        generation++;
        sync();
        log(now,"按你的选择，「"+title(proposal.task.goal())+"」延长 "+EXTRA_MINUTES+" 分钟。");
        return true;
    }

    /** Change a single task relative to its current end, never restart it from the tap time. */
    public Adjustment adjust(Task task,int deltaMinutes,Mode mode,long now) {
        if (task==null || !tasks.contains(task) || !task.active() || mode==null ||
                (task.clock() && mode!=Mode.AUTO) || (deltaMinutes==0 && mode==task.mode) ||
                deltaMinutes<1-task.totalMinutes || deltaMinutes>120-task.totalMinutes ||
                !tick(now) || !task.active()) return null;
        Adjustment change=new Adjustment(this,task,deltaMinutes,mode,now);
        return change.endsAt>now ? change : null;
    }

    public boolean apply(Adjustment change,long now) {
        if (change==null || !tasks.contains(change.task) || !tick(now) || !change.task.active() ||
                change.revision!=revision || now-change.created>=LAST_MINUTE || change.endsAt<=now) return false;
        Task task=change.task;
        boolean time=change.deltaMinutes!=0, strategy=task.mode!=change.mode;
        task.totalMinutes=change.totalMinutes;
        task.manualDuration|=time;
        task.mode=change.mode;
        generation++;
        // Reuse the shared wait token and its acoustic track. Never consume pending feedback here.
        sync();
        String detail=time ? (change.deltaMinutes>0 ? "延长 " : "缩短 ")+Math.abs(change.deltaMinutes)+" 分钟" : "";
        if (strategy) detail+=(time ? "，" : "")+"改为"+policy(task.mode);
        log(now,"「"+title(task.goal())+"」"+detail+"。");
        return true;
    }
    private void log(long now, String message) {
        if (trail.size()==10) trail.remove(0);
        trail.add("第 "+Math.max(0,(now-started)/1000)+" 秒 · "+message);
        revision++;
    }

    private static Mode merge(Mode a,Mode b) {
        if (a==Mode.ONCE || b==Mode.ONCE) return Mode.ONCE;
        if (a==Mode.AUTO || b==Mode.AUTO) return Mode.AUTO;
        return Mode.RECHECK;
    }
    private Mode combined(List<Choice> add) {
        return combined(add,null,null);
    }
    private Mode combined(List<Choice> add,Task target,Mode replacement) {
        Mode mode=Mode.RECHECK;
        for (Task t: tasks) if (t.active() && !t.clock()) mode=merge(mode,t==target ? replacement : t.mode);
        for (Choice c: add) if (c.goal!=Goal.CLOCK) mode=merge(mode,c.mode);
        return mode;
    }
    public Mode shared() { return combined(Collections.emptyList()); }

    /** Invalid or conflicting bundles never start partially. */
    public Plan draft(List<Item> items) {
        if (items==null || items.isEmpty() || count()+items.size()>LIMIT) return null;
        EnumSet<Goal> goals=EnumSet.noneOf(Goal.class);
        for (Task t: tasks) if (t.active()) goals.add(t.goal());
        List<Choice> list=new ArrayList<>();
        for (Item i: items) {
            if (i==null || !goals.add(i.goal)) return null;
            list.add(new Choice(i,memory));
        }
        if (goals.contains(Goal.VISIT)) {
            goals.remove(Goal.CLOCK);
            if (goals.size()!=1) return null;
        }
        return new Plan(this,list);
    }

    public boolean valid(Plan plan) {
        return plan!=null && plan.owner==this && plan.generation==generation && plan.memory.equals(memory.encode());
    }
    public boolean start(Plan plan,long now) {
        if (!tick(now) || !valid(plan) || now>Long.MAX_VALUE-7_200_000L ||
                (plan.needsDoor && doorToken<0 && events.isWaiting(now))) return false;
        if (count()==0) {
            started=now;
            trail.clear();
            skipExtensions=skipCorrections=false;
            explained=-1;
            tasks.clear();
        }
        while (tasks.size()+plan.add.size()>LIMIT*2) {
            for (int i=0;i<tasks.size();i++) if (!tasks.get(i).active()) { tasks.remove(i); break; }
        }
        for (Choice c: plan.add) {
            tasks.add(new Task(++next,now,c));
            log(now,title(c.goal)+"，开始留意 "+c.minutes+" 分钟。");
        }
        generation++;
        sync();
        return true;
    }

    private void sync() {
        long end=0, since=Long.MAX_VALUE;
        for (Task t: tasks) if (t.active() && !t.clock()) {
            since=Math.min(since,t.start);
            end=Math.max(end,t.endsAt());
        }
        if (end==0) {
            if (doorToken>=0 && doorToken==events.waitId()) events.setWaitingUntil(0);
            doorToken=-1;
            return;
        }
        EventEngine.FollowUp mode = switch(shared()) {
            case ONCE -> EventEngine.FollowUp.NONE;
            case AUTO -> EventEngine.FollowUp.CORROBORATED;
            case RECHECK -> EventEngine.FollowUp.STANDARD;
        };
        if (doorToken<0) doorToken=events.startWait(since,end,mode);
        else if (!events.reviseWait(doorToken,since,end,mode)) throw new IllegalStateException("Lost wait ownership");
    }

    public boolean tick(long now) {
        if (now<0 || now<clock) return false;
        clock=now;
        boolean change=false;
        long handled=-1;
        for (Task t: tasks) {
            if (!t.active()) continue;
            boolean lost=!t.clock() && events.waitId()!=doorToken;
            if (now>=t.endsAt() || lost) {
                t.reset(lost ? State.STOPPED : State.EXPIRED);
                log(now,title(t.goal())+(lost ? "已停止。" : "时间到了，尚未确认。"));
                change=true;
                continue;
            }
            if (t.event<=0) continue;
            Entry e=history.find(t.event);
            if (e==null || (e.feedback!=Feedback.PENDING && e.feedback!=Feedback.ACK)) {
                t.correction(e!=null && e.feedback==Feedback.FALSE_ALARM &&
                        e.delivery==EventHistory.Delivery.REQUESTED && t.state==State.CHECK ? e.id : -1);
                if (handled!=t.event) {
                    if (e!=null && !t.clock() && e.feedback==Feedback.FALSE_ALARM) events.corrected(doorToken,e.kind);
                    log(now,e==null ? "原记录已移除，继续留意。" : "已收到反馈，继续留意。");
                }
                handled=t.event;
                t.reset(State.LISTENING);
            } else if (e.feedback==Feedback.ACK && !t.seen) {
                t.correction(-1);
                t.seen=true;
                if (handled!=t.event) log(now,"已看到提醒，仍需确认对应的任务。");
                handled=t.event;
            } else if (!t.clock() && !t.seen && t.state==State.CHECK) {
                long at=events.weakEvidenceAt(doorToken,t.event);
                if (at>explained && now>=at) {
                    explained=at;
                    log(now,"又有动静，来访证据不足，暂不补提醒。");
                }
            }
        }
        if (change) { generation++; sync(); }
        return true;
    }
    private boolean eligible(Task t,Action action) {
        boolean alarm=action.alert.kind==Policy.Kind.ALARM;
        return t.active() && t.clock()==alarm && (alarm || action.waitId()==doorToken) &&
                action.onset()>=t.start && action.alert.detectedAt<t.endsAt() &&
                action.alert.detectedAt>t.observed;
    }
    public boolean matches(Action action) {
        if (action==null || action.alert.uncertainRing || action.alert.simulated) return false;
        for (Task t:tasks) if (eligible(t,action)) return true;
        return false;
    }

    public void recorded(Action action, Entry entry, long now) {
        if (!tick(now) || !matches(action) || entry==null || entry.simulated ||
                entry.uncertainRing || entry.feedback!=Feedback.PENDING || history.find(entry.id)!=entry ||
                !action.recordedAs(entry) || now<action.alert.detectedAt) return;
        boolean posted=entry.delivery==EventHistory.Delivery.REQUESTED;
        boolean retained=false;
        for (Task t:tasks) if (eligible(t,action)) {
            boolean earlier=t.event==entry.id && t.state==State.CHECK && action.type==Type.REPEAT;
            t.state = posted || earlier ? State.CHECK : State.BLOCKED;
            retained |= earlier;
            t.event=entry.id;
            t.observed=action.alert.detectedAt;
            t.seen=false;
        }
        log(now,!posted ? retained ? "补提醒未送达系统，仍可核对首次提醒。" : entry.title()+"提醒未能发出，请检查通知。" :
                action.type==Type.REPEAT ? "再次听到"+entry.title()+"，只补一次提醒。" :
                "可能听到"+entry.title()+"，等待你核对。");
    }

    /** A single confirmation consumes one event for all candidates but finishes just one goal. */
    public boolean answer(long id, long event, boolean yes, long now) {
        if (!tick(now)) return false;
        Task selected=null;
        for (Task t: tasks) if (t.id==id && t.state==State.CHECK && t.event==event) selected=t;
        Entry entry=history.find(event);
        if (selected==null || entry==null || (entry.feedback!=Feedback.ACK &&
                history.feedback(event,Feedback.ACK)==null)) return false;
        for (Task t: tasks) if (t.active() && t.event==event) {
            t.correction(-1);
            t.reset(yes && t==selected ? State.DONE : State.LISTENING);
        }
        log(now,yes ? "已确认「"+title(selected.goal())+"」。" : "这次不符合预期，继续留意。");
        if (yes) { generation++; sync(); }
        return true;
    }

    public boolean remember(long id,boolean recheck) {
        for (Task t:tasks) if (t.id==id && t.state==State.DONE && !t.learned) {
            memory.learn(t.goal(),t.rememberMinutes(),recheck);
            t.learned=true;
            revision++;
            return true;
        }
        return false;
    }

    public boolean stop(long id,long now) {
        if (!tick(now)) return false;
        for (Task t:tasks) if (t.id==id && t.active()) {
            t.reset(State.STOPPED);
            log(now,title(t.goal())+"已停止。");
            generation++;
            sync();
            return true;
        }
        return false;
    }

    public void stopGroup(boolean alarm,long now) {
        tick(now);
        for (Task t:tasks) if (t.active() && t.clock()==alarm) stop(t.id,now);
    }

    public void clear(long now) {
        now=Math.max(now,clock);
        stopGroup(true,now);
        stopGroup(false,now);
        tasks.clear();
        trail.clear();
        memory.clear();
        generation++;
        revision++;
    }
}
