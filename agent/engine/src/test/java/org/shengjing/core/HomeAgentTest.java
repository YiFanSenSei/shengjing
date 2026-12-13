package org.shengjing.core;

import java.util.Arrays;
import java.util.Collections;
import org.shengjing.core.EventEngine.Action;
import org.shengjing.core.EventEngine.Frame;
import org.shengjing.core.EventEngine.Type;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.HomeAgent.Adjustment;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.Guidance;
import org.shengjing.core.HomeAgent.Step;
import org.shengjing.core.HomeAgent.State;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Use the real acoustic event engine and committed history, with synthetic frame scores. */
public final class HomeAgentTest {
    private static int checks;
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine engine = new EventEngine(policy,history);
    private final RoutineMemory memory = new RoutineMemory();
    private final HomeAgent home = new HomeAgent(engine,history,memory);
    private static final Item FAMILY = item(Goal.FAMILY,3,Mode.AUTO);
    private static final Item PARCEL = item(Goal.DELIVERY,2,Mode.RECHECK);
    private static final Item CLOCK = item(Goal.CLOCK,5,Mode.AUTO);
    private static final Item GUEST = item(Goal.GUEST,1,Mode.ONCE);
    private static final Item DOOR = item(Goal.VISIT,4,Mode.AUTO);

    private HomeAgentTest() {
        policy.setEnhanced(true);
        policy.setTemporal(true);
    }

    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static Item item(Goal goal, int minutes, Mode mode) {
        return new Item(goal,minutes,true,mode);
    }

    private Plan draft(Item... items) { return home.draft(Arrays.asList(items)); }

    private void start(long at,Item... items) {
        Plan plan=draft(items);
        check(plan!=null && home.valid(plan) && home.start(plan,at),"Expected a valid start at "+at);
        check(!home.valid(plan) && !home.start(plan,at),"An already started draft cannot be reused");
    }

    private Task task(Goal goal) {
        for (Task t:home.tasks()) if (t.active() && t.goal()==goal) return t;
        throw new AssertionError("No active "+goal);
    }

    private Frame frame(long at,Kind kind) {
        check(home.tick(at),"Unexpected time reversal");
        float[] scores=new float[3];
        scores[kind.ordinal()]=.91f;
        return engine.observe(at,scores,false,scores[1]);
    }

    private static Action only(Frame frame,Type type) {
        check(frame.actions.size()==1 && frame.actions.get(0).type==type,"Expected a single "+type);
        return frame.actions.get(0);
    }

    private Entry commit(Action action,Delivery outcome) {
        long at=action.alert.detectedAt;
        Entry e=engine.record(action,1000000+at,outcome);
        check(e!=null && e==history.find(e.id),"Expected a retained history entry");
        home.recorded(action,e,at);
        return e;
    }

    private Entry event(long at,Kind kind) {
        return commit(only(frame(at,kind),Type.NEW),Delivery.REQUESTED);
    }

    private void parallel(boolean alarmFirst) {
        start(0,FAMILY,CLOCK,PARCEL);
        Task relative=task(Goal.FAMILY), box=task(Goal.DELIVERY), clock=task(Goal.CLOCK);
        check(home.count()==3 && home.doorCount()==2 && engine.waitingUntil()==relative.deadline,
                "Shared wait tracks the last door deadline, independent of the clock");
        Frame frame=engine.observe(1000,new float[]{.9f,0,.9f},false,0);
        check(frame.actions.size()==2,"One knock and one alarm, regardless of the number of goals");
        for (Action a:frame.actions) {
            check(home.matches(a),"Notification can route to active tasks");
            commit(a,Delivery.REQUESTED);
            check(!home.matches(a),"Do not reconsume the same frame for this group");
        }
        long door=relative.event(), bell=clock.event();
        check(door>0 && door==box.event() && bell>0 && bell!=door && history.snapshot().size()==2,
                "One shared door record and one separate alarm");
        check(home.candidates(door)==2 && home.candidates(bell)==1,"Count only actual candidates");
        check(home.pending(true)==clock && home.pending(false)!=null && home.focus().contains("闹钟"),
                "Clock and door both need confirmation");
        check(!home.answer(clock.id,door,true,1100) && !home.answer(relative.id,bell,true,1100),
                "Cross-task event mismatch");
        history.feedback(door,Feedback.ACK);
        home.tick(1200);
        check(relative.seen() && box.seen() && !clock.seen() && home.count()==3,
                "ACK marks all eligible candidates but completes none");
        check(frame(6000,Kind.DOORBELL).actions.isEmpty(),"ACK prevents a second door reminder");
        if (alarmFirst) check(home.answer(clock.id,bell,true,6100) && home.linked(door),"Door retained");
        check(home.answer(box.id,door,true,6200) && box.state()==State.DONE &&
                relative.state()==State.LISTENING && !home.linked(door),"One sound can finish only one visit");
        check(!home.answer(relative.id,door,true,6300) && !home.answer(box.id,door,true,6300),
                "The consumed sound is unavailable to everyone");
        if (!alarmFirst) check(home.answer(clock.id,bell,true,6400),"Clock retained");
        check(home.count()==1 && home.has(Goal.FAMILY) && !memory.hasMemory(),"Completion does not imply consent");
        Entry another=event(20000,Kind.KNOCK);
        check(home.answer(relative.id,another.id,false,20100) && home.count()==1 &&
                history.find(another.id).feedback==Feedback.ACK,"An unrelated visit keeps the goal active");
        Entry last=event(40000,Kind.KNOCK);
        check(home.answer(relative.id,last.id,true,41000) && home.count()==0 && engine.waitingUntil()==0,
                "The last visit releases the shared wait");
    }

    private void invalidAndStalePlans() {
        check(home.draft(null)==null && home.draft(Collections.emptyList())==null &&
                draft(FAMILY,null)==null && draft(FAMILY,FAMILY)==null && draft(DOOR,GUEST)==null &&
                draft(FAMILY,PARCEL,CLOCK,GUEST)==null && !home.start(null,0),"Reject invalid bundles");
        Plan foreign=new HomeAgentTest().draft(FAMILY);
        Plan old=draft(FAMILY);
        check(!home.start(foreign,0) && !home.start(old,-1) && home.count()==0,"Invalid owner or time");
        start(0,GUEST);
        check(!home.start(old,1) && draft(DOOR)==null && draft(GUEST)==null &&
                draft(FAMILY,CLOCK,PARCEL)==null,"Existing tasks constrain the next bundle");
        Plan next=draft(FAMILY);
        check(!home.start(next,60000) && home.count()==0,"Expiry invalidates the reviewed combination");
        Plan stale=draft(FAMILY);
        memory.learn(Goal.FAMILY,60,true);
        check(!home.valid(stale) && !home.start(stale,61000),"A changed memory requires a new preview");
        check(!home.start(draft(CLOCK),59000),"Reject a clock that goes backwards");
        start(62000,DOOR,CLOCK);
        check(draft(GUEST)==null && draft(CLOCK)==null,"Door catch-all cannot mix with a named visitor");
        check(home.count()==2,"A rejected change leaves the group intact");
    }

    private void deadlines() {
        start(0,GUEST,FAMILY,CLOCK);
        long token=engine.waitId();
        Task guest=task(Goal.GUEST), relative=task(Goal.FAMILY), clock=task(Goal.CLOCK);
        check(guest.remaining(59999)==1 && relative.remaining(60000)==2,"Minute rounding");
        Entry e=event(55000,Kind.KNOCK);
        check(!home.answer(guest.id,e.id,true,60000) && guest.state()==State.EXPIRED &&
                relative.event()==e.id && engine.waitId()==token,"Only the expired candidate is removed");
        check(home.shared()==Mode.AUTO && !home.remember(guest.id,true),"No learning on expiry");
        home.tick(180000);
        check(relative.state()==State.EXPIRED && home.count()==1 && clock.active() &&
                engine.waitingUntil()==0,"Clock survives the end of the door group");
        home.tick(300000);
        check(clock.state()==State.EXPIRED && home.count()==0 && !memory.hasMemory(),"Final expiry");
    }

    private static void strategies() {
        for (Mode a:Mode.values()) for (Mode b:Mode.values()) {
            HomeAgentTest t=new HomeAgentTest();
            Mode expected=a==Mode.ONCE || b==Mode.ONCE ? Mode.ONCE :
                    a==Mode.RECHECK && b==Mode.RECHECK ? Mode.RECHECK : Mode.AUTO;
            Item first=item(Goal.FAMILY,3,a), second=item(Goal.GUEST,2,b);
            Plan preview=t.draft(first,second,CLOCK);
            check(preview.needsClock && preview.needsDoor && preview.visitors==2 && preview.shared==expected,
                    "Preview must respect the quieter visitor");
            t.start(0,first,second,CLOCK);
            Entry door=t.event(1000,Kind.KNOCK);
            Frame same=t.frame(5000,Kind.KNOCK);
            if (expected==Mode.RECHECK) t.commit(only(same,Type.REPEAT),Delivery.REQUESTED);
            else check(same.actions.isEmpty(),"Same sound after four seconds should not interrupt");
            Frame other=t.frame(9000,Kind.DOORBELL);
            if (expected==Mode.AUTO) t.commit(only(other,Type.REPEAT),Delivery.REQUESTED);
            else check(other.actions.isEmpty(),"No second repeat or explicit ONCE");
            check(t.history.snapshot().size()==1 && t.home.linked(door.id),"One event and shared answer");
        }
    }

    private void addAndRemove() {
        start(0,PARCEL);
        Task old=task(Goal.DELIVERY);
        long token=engine.waitId();
        Entry e=event(1000,Kind.KNOCK);
        start(2000,FAMILY);
        Task later=task(Goal.FAMILY);
        check(engine.waitId()==token && engine.waitingUntil()==later.deadline,"Addition preserves ownership");
        Entry repeat=commit(only(frame(5000,Kind.DOORBELL),Type.REPEAT),Delivery.REQUESTED);
        check(home.candidates(e.id)==1 && !home.focus().contains("哪一项"),"Only one candidate saw the first sound");
        check(e.id==repeat.id && old.event()==e.id && later.event()<0 &&
                !home.answer(later.id,e.id,true,5100),"New tasks do not inherit a previous onset");
        check(home.stop(old.id,5200) && home.count()==1 && !home.linked(e.id) &&
                !home.answer(old.id,e.id,true,5300),"Stopped candidate cannot confirm");
        Entry fresh=event(20000,Kind.KNOCK);
        start(21000,GUEST);
        check(home.stop(later.id,22000) && engine.waitingUntil()==81000,"Shrink the shared deadline");
        check(frame(25000,Kind.DOORBELL).actions.isEmpty() && !home.linked(fresh.id),
                "A remaining task must never revive an earlier sound");
        home.stopGroup(false,26000);
        check(home.count()==0 && !memory.hasMemory(),"Manual stop is not a preference");
    }

    private void feedback() {
        start(0,FAMILY,CLOCK);
        Task task=task(Goal.FAMILY);
        Entry wrong=event(1000,Kind.KNOCK);
        history.feedback(wrong.id,Feedback.FALSE_ALARM);
        home.tick(1200);
        check(task.state()==State.LISTENING && !home.linked(wrong.id),"Correction resumes listening");
        Entry current=event(20000,Kind.KNOCK);
        check(frame(28000,Kind.KNOCK).actions.isEmpty(),"Do not repeat the corrected class by itself");
        commit(only(frame(32000,Kind.DOORBELL),Type.REPEAT),Delivery.REQUESTED);
        history.feedback(current.id,Feedback.ACK);
        home.tick(32100);
        history.feedback(current.id,Feedback.TOO_FREQUENT);
        home.tick(32200);
        check(!task.seen() && !home.linked(current.id) && !memory.hasMemory(),"A frequency report is not consent");
        Entry alarm=event(40000,Kind.ALARM);
        history.clear();
        check(!home.answer(task(Goal.CLOCK).id,alarm.id,true,40100) && home.pending(true)==null,
                "Cleared history cannot confirm a task");
    }

    private void ambiguity(boolean resolveToBell) {
        start(0,DOOR,CLOCK);
        engine.observe(100,new float[]{0,.1f,0},false,.1f);
        Action uncertain=only(engine.observe(350,new float[]{0,.1f,.8f},false,.1f),Type.NEW);
        check(!home.matches(uncertain),"An ambiguous ring cannot identify the task");
        Entry first=commit(uncertain,Delivery.REQUESTED);
        check(first.uncertainRing && !home.linked(first.id),"Unresolved ring stays separate");
        Action update;
        if (resolveToBell) update=only(frame(600,Kind.DOORBELL),Type.UPDATE);
        else {
            for (int i=0; i<3; i++) check(frame(600+i*250,Kind.ALARM).actions.isEmpty(),"Need stronger evidence");
            update=only(frame(1350,Kind.ALARM),Type.UPDATE);
        }
        Entry resolved=commit(update,Delivery.REQUESTED);
        check(first.id==resolved.id && home.pending(!resolveToBell).event()==resolved.id &&
                home.pending(resolveToBell)==null,"One correction opens only the corresponding task");
    }

    private void blocked(Delivery failure) {
        start(0,FAMILY,PARCEL,CLOCK);
        Task relative=task(Goal.FAMILY);
        Entry blocked=commit(only(frame(1000,Kind.KNOCK),Type.NEW),failure);
        check(home.hasBlocked() && !home.answer(relative.id,blocked.id,true,1100),"Blocked first request");
        Entry second=event(1500,Kind.DOORBELL);
        check(second.id!=blocked.id && relative.event()==second.id && !home.hasBlocked(),"Other channel recovers");
        Action again=only(frame(6000,Kind.KNOCK),Type.REPEAT);
        engine.record(again,1006000,Delivery.REQUESTED);
        history.delivery(second.id,failure);
        home.recorded(again,history.find(second.id),6000);
        check(home.answer(relative.id,second.id,true,6300),"Failed repeat preserves the first request");
        Entry alert=commit(only(frame(12000,Kind.ALARM),Type.NEW),failure);
        check(!home.answer(task(Goal.CLOCK).id,alert.id,true,12100),"Blocked clock cannot be confirmed");
        home.stopGroup(true,12200);
        check(home.has(Goal.DELIVERY) && home.doorCount()==1 && !home.hasBlocked(),"Keep the visitor");
    }

    private void identity() {
        start(0,FAMILY,CLOCK);
        Task old=task(Goal.FAMILY);
        Action stale=only(frame(1000,Kind.KNOCK),Type.NEW);
        Entry prior=engine.record(stale,1,Delivery.REQUESTED);
        home.stop(old.id,1100);
        start(1200,FAMILY);
        Task current=task(Goal.FAMILY);
        home.recorded(stale,prior,1300);
        check(!home.linked(prior.id) && !home.answer(old.id,prior.id,true,1400),
                "A replaced task cannot receive a stale callback");
        Action now=only(frame(20000,Kind.KNOCK),Type.NEW);
        Entry real=engine.record(now,2,Delivery.REQUESTED);
        Entry fake=history.add(policy.simulate(Kind.KNOCK,20000),3,Delivery.REQUESTED);
        home.recorded(now,prior,20000);
        home.recorded(now,fake,20000);
        home.recorded(now,new EventHistory.Entry(real.id,real.time,real.kind,real.scene,
                real.score,false,real.delivery,real.feedback),20000);
        check(home.pending(false)==null,"Reject mismatched, simulated and foreign records");
        home.recorded(now,real,20000);
        long version=home.revision();
        home.recorded(now,real,20001);
        check(home.revision()==version && current.event()==real.id,"Duplicate receipt is idempotent");
        check(!home.answer(current.id,real.id,true,19999),"Stale time");
        engine.setWaitingUntil(100000);
        home.tick(21000);
        check(current.state()==State.STOPPED && home.has(Goal.CLOCK) && engine.waitingUntil()==100000,
                "An external wait replaces only our visitor tasks");
        check(!home.start(draft(FAMILY),22000),"Do not displace an existing wait");
        home.clear(23000);
        check(engine.waitingUntil()==100000 && home.tasks().isEmpty() && home.trail().isEmpty(),
                "Clearing must not cancel another owner's wait");
    }

    private void learning() {
        Item customized=item(Goal.FAMILY,20,Mode.ONCE);
        for (int i=0;i<3;i++) {
            long at=i*30000L;
            start(at,customized,CLOCK);
            Task visit=task(Goal.FAMILY), alarm=task(Goal.CLOCK);
            Entry door=event(at+1000,Kind.KNOCK);
            check(!home.remember(visit.id,false) && home.answer(visit.id,door.id,true,at+1100) &&
                    memory.count(Goal.FAMILY)==i,"Only after completion and opt-in");
            check(home.remember(visit.id,false) && !home.remember(visit.id,true),"Exactly one vote");
            Entry ring=event(at+2000,Kind.ALARM);
            check(home.answer(alarm.id,ring.id,true,at+2100) && home.remember(alarm.id,true),"Clock vote");
        }
        Item family=new Item(Goal.FAMILY,30,false,Mode.AUTO);
        Plan learned=draft(family,new Item(Goal.CLOCK,30,false,Mode.AUTO));
        check(learned.add.get(0).learnedTime && learned.add.get(0).learnedMode &&
                learned.add.get(0).minutes==20 && learned.shared==Mode.ONCE,"Fill missing fields from memory");
        check(learned.add.get(1).learnedTime && !learned.add.get(1).learnedMode &&
                learned.add.get(1).minutes==5,"Only clock duration can be learned");
        Plan direct=draft(item(Goal.FAMILY,40,Mode.RECHECK));
        check(direct.add.get(0).minutes==40 && direct.shared==Mode.RECHECK &&
                !direct.add.get(0).learnedTime && !direct.add.get(0).learnedMode,"Manual choices win");
        check(draft(PARCEL).shared==Mode.RECHECK,"Other goals keep their own plans");
        start(90000,family,CLOCK);
        home.clear(89999);  // Even a stale clear request must release our own acoustic wait.
        check(!memory.hasMemory() && home.count()==0 && engine.waitingUntil()==0 &&
                !home.valid(learned),"Clear active goals and preferences");
    }

    private void bounded() {
        start(0,CLOCK);
        for (int i=0; i<20; i++) {
            start(1+2*i,GUEST);
            check(home.stop(task(Goal.GUEST).id,2+2*i),"Stop visitor");
        }
        check(home.tasks().size()<=6 && home.trail().size()<=10 && home.count()==1 && home.has(Goal.CLOCK),
                "Bound retained tasks and explanations without discarding active ones");
    }

    private void priorities() {
        start(0,FAMILY,PARCEL,CLOCK);
        Entry door=event(1000,Kind.KNOCK);
        Entry ring=event(8000,Kind.ALARM);
        check(home.needsReview() && home.guidance().task.clock(),"With no deadline pressure start with timer");
        history.feedback(ring.id,Feedback.ACK);
        home.tick(8100);
        check(!home.guidance().task.clock() && home.guidance().reason.contains("已看到") &&
                home.linked(ring.id) && home.count()==3,"Keep the seen clock, put unread door first");
        history.feedback(door.id,Feedback.ACK);
        home.tick(59999);
        check(home.guidance().task.clock(),"Both seen, original order until final minute");
        long revision=home.revision();
        home.tick(60000);
        check(home.guidance().task.goal()==Goal.DELIVERY && home.guidance().reason.contains("一分钟") &&
                home.revision()==revision,"Reorder on time alone using the earliest task tied to this door event");
        check(home.answer(task(Goal.FAMILY).id,door.id,true,60001) && home.guidance().task.clock() &&
                home.has(Goal.DELIVERY),"Deadline does not identify who arrived or finish the other task");
        check(home.answer(task(Goal.CLOCK).id,ring.id,false,60002) && !home.needsReview() &&
                home.guidance().step==Step.EXTEND,"Only offer optional help after the events are dealt with");
    }

    private void laterVisitorDoesNotReorder() {
        start(0,FAMILY,CLOCK);
        event(1000,Kind.KNOCK);
        start(2000,GUEST);
        event(3000,Kind.ALARM);
        check(home.guidance().task.clock(),"New guest cannot make a prior door alert urgent");
        check(!home.dismiss(home.guidance(),3100),"Cannot dismiss a reminder through a suggestion callback");
    }

    private void optionalExtension() {
        start(0,FAMILY,PARCEL,CLOCK);
        Task parcel=task(Goal.DELIVERY);
        long token=engine.waitId();
        home.tick(59999);
        check(home.guidance().step==Step.WAIT,"No early nudge");
        home.tick(60000);
        Guidance offer=home.guidance();
        check(offer.step==Step.EXTEND && offer.task==parcel && parcel.endsAt()==120000 &&
                engine.waitingUntil()==180000,"Suggestion alone cannot change the shared waiting window");
        HomeAgentTest other=new HomeAgentTest();
        other.start(0,FAMILY,PARCEL,CLOCK);
        check(!other.home.extend(offer,60000),"Cross-session matching numeric IDs are not a grant");
        check(home.extend(offer,61000) && !home.extend(offer,62000) &&
                parcel.endsAt()==720000 && parcel.remaining(62000)==11 &&
                engine.waitId()==token && engine.waitingUntil()==720000 &&
                task(Goal.CLOCK).endsAt()==300000 && task(Goal.FAMILY).endsAt()==180000,
                "Extend one goal once from the original deadline, not from the button tap");
        home.tick(300000);
        Entry e=event(310000,Kind.KNOCK);
        check(parcel.event()==e.id && home.count()==1 && home.answer(parcel.id,e.id,false,310100),
                "Old deadline must not prevent a new event");
        home.tick(660000);
        check(home.guidance().step==Step.WAIT && !memory.hasMemory(),"No second extension or inferred routine");
        home.tick(720000);
        check(home.count()==0 && engine.waitingUntil()==0,"Extended task releases wait on time");
        start(730000,item(Goal.CLOCK,2,Mode.AUTO));
        Plan old=draft(FAMILY);
        home.tick(790000);
        check(home.extend(home.guidance(),790001) && !home.valid(old) && engine.waitingUntil()==0,
                "Timer-only extension invalidates previous plan without taking over the door");
    }

    private void staleAndDismissed() {
        start(0,PARCEL,CLOCK);
        home.tick(61000);
        Guidance stale=home.guidance();
        event(62000,Kind.KNOCK);
        check(!home.extend(stale,62001) && home.needsReview(),"New alert vetoes an open extension dialog");
        home.tick(120000);
        check(!home.extend(stale,120001) && !home.has(Goal.DELIVERY),"No resurrection after deadline");
        home.tick(241000);
        check(home.dismiss(home.guidance(),241001) && home.guidance().step==Step.WAIT,
                "Silence suggestions for the current round");
        home.tick(300000);
        start(310000,PARCEL);
        home.tick(370000);
        check(home.guidance().step==Step.EXTEND,"New round resets dismissal");
        check(!home.extend(home.guidance(),430000),"Confirmation at the deadline is too late");
        start(440000,item(Goal.CLOCK,111,Mode.AUTO));
        home.tick(7040000);
        check(home.guidance().step==Step.WAIT,"Never suggest extending beyond the 120 minute maximum");
    }

    private void correctionGuidance() {
        start(0,FAMILY,PARCEL,CLOCK);
        Entry wrong=event(1000,Kind.KNOCK);
        history.feedback(wrong.id,Feedback.FALSE_ALARM);
        home.tick(1010);
        check(home.guidance().step==Step.WAIT,"Two candidates sharing one correction are not two errors");
        history.feedback(event(20000,Kind.DOORBELL).id,Feedback.FALSE_ALARM);
        home.tick(20010);
        check(home.guidance().step==Step.WAIT,"Two different sounds do not justify retraining advice");
        history.feedback(event(40000,Kind.DOORBELL).id,Feedback.FALSE_ALARM);
        home.tick(40010);
        Guidance retry=home.guidance();
        check(retry.step==Step.RECHECK_SOUND && retry.summary.contains("门铃") && !home.needsReview() &&
                !memory.hasMemory() && home.count()==3,"Two independent corrections yield a local suggestion only");
        Entry bell=event(43000,Kind.ALARM);
        check(home.guidance().task.clock() && !home.dismiss(retry,43010),"An active event preempts optional advice");
        check(home.answer(task(Goal.CLOCK).id,bell.id,false,44000),"Resume after unrelated timer");
        check(home.dismiss(home.guidance(),44001) && home.guidance().step==Step.WAIT,
                "Do not repeat the same suggestion for a second door candidate");
        home.tick(61000);
        check(home.guidance().step==Step.EXTEND,"Independent advice categories");
    }

    private void liveAdjustment() {
        start(0,FAMILY,CLOCK,PARCEL);
        Task family=task(Goal.FAMILY), timer=task(Goal.CLOCK), parcel=task(Goal.DELIVERY);
        long token=engine.waitId();
        Entry door=event(1000,Kind.KNOCK), ring=event(8000,Kind.ALARM);
        long before=home.revision();
        Adjustment change=home.adjust(family,-2,Mode.ONCE,8100);
        check(change!=null && change.task==family && change.deltaMinutes==-2 &&
                change.totalMinutes==1 && change.endsAt==60000 && change.remaining(8100)==1 &&
                change.mode==Mode.ONCE && change.shared==Mode.ONCE,"Preview the whole effect of one edit");
        check(home.revision()==before && home.guidance().task==timer && family.mode()==Mode.AUTO &&
                engine.waitingUntil()==180000 && family.totalMinutes()==3,"Preview has no side effects");
        Adjustment alternative=home.adjust(parcel,10,Mode.RECHECK,8200);
        check(home.apply(change,10000) && !home.apply(change,10001) && !home.apply(alternative,10002),
                "One confirmation applies once and invalidates competing offers");
        check(family.totalMinutes()==1 && family.deadline==180000 && family.endsAt()==60000 &&
                family.mode()==Mode.ONCE && family.choice.mode==Mode.AUTO && family.start==0 &&
                home.shared()==Mode.ONCE && engine.waitingUntil()==parcel.deadline &&
                engine.waitId()==token,"Preserve original choice and shared tracking, shorten only the selected goal");
        check(timer.event()==ring.id && family.event()==door.id && parcel.event()==door.id &&
                home.candidates(door.id)==2 && home.pending(false)==family && home.guidance().task==family &&
                history.find(door.id).feedback==Feedback.PENDING && history.find(ring.id).feedback==Feedback.PENDING,
                "Re-rank actual pending events without acknowledging, deleting or replaying either");
        check(home.apply(home.adjust(timer,10,Mode.AUTO,12000),13000) && timer.endsAt()==900000 &&
                timer.event()==ring.id && engine.waitingUntil()==120000 && home.shared()==Mode.ONCE,
                "Moving a clock deadline cannot enlarge the door window");
        check(home.answer(parcel.id,door.id,true,14000) && family.state()==State.LISTENING &&
                engine.waitingUntil()==60000 && home.pending(true)==timer,"Only the selected answer finishes");
        check(home.answer(timer.id,ring.id,true,15000) && home.guidance().step==Step.WAIT &&
                !memory.hasMemory(),"Do not counter a manual reduction with a suggestion to extend");
        home.tick(60000);
        check(family.state()==State.EXPIRED && engine.waitingUntil()==0 && home.count()==0,
                "An edited deadline releases the shared wait exactly on time");
    }

    private void adjustmentGuards() {
        start(0,FAMILY,CLOCK);
        Task family=task(Goal.FAMILY), timer=task(Goal.CLOCK);
        Plan draft=draft(PARCEL);
        check(home.adjust(null,1,Mode.AUTO,0)==null && home.adjust(family,1,null,0)==null &&
                home.adjust(timer,1,Mode.ONCE,0)==null && home.adjust(timer,1,Mode.RECHECK,0)==null &&
                home.adjust(family,0,Mode.AUTO,0)==null && home.adjust(family,1,Mode.AUTO,-1)==null &&
                home.adjust(family,-3,Mode.ONCE,0)==null && home.adjust(family,118,Mode.AUTO,0)==null &&
                home.adjust(family,Integer.MAX_VALUE,Mode.RECHECK,0)==null &&
                home.adjust(family,Integer.MIN_VALUE,Mode.AUTO,0)==null && !home.apply(null,0) &&
                home.valid(draft) && family.totalMinutes()==3,"Reject invalid requests atomically");
        HomeAgentTest other=new HomeAgentTest();
        other.start(0,FAMILY,CLOCK);
        Adjustment preview=home.adjust(family,117,Mode.RECHECK,100);
        check(other.home.adjust(family,1,Mode.AUTO,100)==null && !other.home.apply(preview,100) &&
                !home.apply(preview,99) && !home.apply(preview,60100) && family.totalMinutes()==3,
                "Reject matching IDs in another session, time reversal and stale dialog");
        Adjustment shrink=home.adjust(family,-1,Mode.ONCE,61000);
        check(!home.apply(shrink,120000) && family.mode()==Mode.AUTO && family.endsAt()==180000 &&
                home.adjust(family,-1,Mode.ONCE,120000)==null,"Do not expire a task by applying a late reduction");
        Guidance offer=home.guidance();
        check(offer.step==Step.EXTEND && home.apply(home.adjust(family,117,Mode.ONCE,120100),120110) &&
                !home.valid(draft) && !home.extend(offer,120120) && family.totalMinutes()==120 &&
                family.endsAt()==7200000 && home.adjust(family,1,Mode.AUTO,120120)==null,
                "Cap total time from original start, invalidate open plans and deadline suggestions");
        Adjustment late=home.adjust(timer,5,Mode.AUTO,299999);
        check(!home.apply(late,300000) && !timer.active() && timer.totalMinutes()==5,
                "An expired task cannot be resurrected by confirmation");
        Adjustment revoked=home.adjust(family,0,Mode.AUTO,301000);
        engine.setWaitingUntil(500000);
        check(!home.apply(revoked,301100) && !family.active() && engine.waitingUntil()==500000,
                "Do not take over an unrelated visitor wait");
        start(302000,CLOCK);
        Task replacement=task(Goal.CLOCK);
        check(home.adjust(timer,5,Mode.AUTO,302001)==null &&
                home.apply(home.adjust(replacement,-1,Mode.AUTO,302001),302002) &&
                engine.waitingUntil()==500000,"Old task handles cannot edit new tasks or other owners");
    }

    private void adjustmentDuringEvents() {
        start(0,PARCEL,CLOCK);
        Task parcel=task(Goal.DELIVERY);
        Adjustment obsolete=home.adjust(parcel,5,Mode.ONCE,100);
        Entry door=event(1000,Kind.KNOCK);
        check(!home.apply(obsolete,1200) && home.linked(door.id),"Arriving alert vetoes an open edit");
        check(home.apply(home.adjust(parcel,0,Mode.ONCE,1300),1400) && frame(5000,Kind.DOORBELL).actions.isEmpty(),
                "Changing mode prevents a repeat without dismissing the first event");
        check(home.apply(home.adjust(parcel,0,Mode.RECHECK,5100),5200),"Allow repeat again");
        Entry again=commit(only(frame(9000,Kind.KNOCK),Type.REPEAT),Delivery.REQUESTED);
        check(again.id==door.id && home.apply(home.adjust(parcel,10,Mode.AUTO,9100),9200) &&
                home.apply(home.adjust(parcel,0,Mode.RECHECK,9300),9400) &&
                frame(13000,Kind.DOORBELL).actions.isEmpty() && history.snapshot().size()==1,
                "Editing cannot grant a second repeat or recreate a reminder");
        Adjustment old=home.adjust(parcel,-1,Mode.ONCE,13100);
        history.feedback(door.id,Feedback.ACK);
        check(!home.apply(old,13200) && parcel.seen() && parcel.mode()==Mode.RECHECK &&
                parcel.event()==door.id,"Reject a change reviewed before acknowledgment");
        check(home.apply(home.adjust(parcel,0,Mode.ONCE,13300),13400) && parcel.seen() &&
                parcel.state()==State.CHECK && parcel.event()==door.id,"Keep acknowledged reminders reviewable");
        Adjustment prior=home.adjust(parcel,5,Mode.AUTO,13500);
        check(history.feedback(door.id,Feedback.TOO_FREQUENT)!=null,"Confirmed user's frequency report");
        check(!home.apply(prior,13600) && parcel.state()==State.LISTENING && parcel.totalMinutes()==12,
                "A frequency report invalidates the preview");
        Entry blocked=commit(only(frame(22000,Kind.ALARM),Type.NEW),Delivery.BLOCKED);
        Task timer=task(Goal.CLOCK);
        check(home.apply(home.adjust(timer,10,Mode.AUTO,22100),22200) &&
                timer.state()==State.BLOCKED && timer.event()==blocked.id && home.guidance().step==Step.BLOCKED &&
                !home.answer(timer.id,blocked.id,true,22300),"Editing does not pretend a blocked delivery succeeded");
    }

    private void adjustmentLearning(boolean manual) {
        start(0,PARCEL);
        Task parcel=task(Goal.DELIVERY);
        home.tick(60000);
        check(home.extend(home.guidance(),60100) && parcel.totalMinutes()==12 && parcel.rememberMinutes()==2,
                "One-off extension leaves the proposed routine unchanged");
        check(home.apply(home.adjust(parcel,manual ? -5 : 0,Mode.ONCE,60200),60300) &&
                parcel.rememberMinutes()==(manual ? 7 : 2) && !memory.hasMemory(),"No unconsented learning");
        Entry door=event(61000,Kind.DOORBELL);
        check(home.answer(parcel.id,door.id,true,62000) && home.remember(parcel.id,false) &&
                home.adjust(parcel,1,Mode.ONCE,63000)==null,"Only the explicit choice on a completed task is stored");
        RoutineMemory expected=new RoutineMemory();
        expected.learn(Goal.DELIVERY,manual ? 7 : 2,false);
        check(memory.encode().equals(expected.encode()),"Save exactly the duration the user reviewed");
    }

    private static void adjustedStrategies() {
        for (Mode a:Mode.values()) for (Mode b:Mode.values()) for (Mode target:Mode.values()) {
            HomeAgentTest test=new HomeAgentTest();
            test.start(0,item(Goal.FAMILY,10,a),item(Goal.GUEST,8,b));
            Task family=test.task(Goal.FAMILY);
            Mode expected=target==Mode.ONCE || b==Mode.ONCE ? Mode.ONCE :
                    target==Mode.RECHECK && b==Mode.RECHECK ? Mode.RECHECK : Mode.AUTO;
            Adjustment change=test.home.adjust(family,-5,target,100);
            check(change.shared==expected && test.home.apply(change,110) && test.home.shared()==expected &&
                    test.draft(CLOCK).shared==expected && test.engine.waitingUntil()==480000 &&
                    family.mode()==target && test.task(Goal.GUEST).mode()==b,
                    "Preview, effective wait and subsequent plans agree for every visitor mode combination");
        }
        HomeAgentTest test=new HomeAgentTest();
        long base=Long.MAX_VALUE-7200000L;
        test.start(base,PARCEL);
        Task task=test.task(Goal.DELIVERY);
        Adjustment last=test.home.adjust(task,118,Mode.AUTO,base);
        check(last.endsAt==Long.MAX_VALUE && last.remaining(base)==120 && test.home.apply(last,base+1) &&
                task.remaining(Long.MAX_VALUE-1)==1 && test.home.tick(Long.MAX_VALUE) && !task.active(),
                "Largest supported start time cannot wrap a revised deadline");
    }

    public static void main(String[] args) {
        checks=0;
        for (boolean first : new boolean[]{true,false}) {
            new HomeAgentTest().parallel(first);
            new HomeAgentTest().ambiguity(first);
        }
        for (Delivery failure : new Delivery[]{Delivery.BLOCKED,Delivery.FAILED})
            new HomeAgentTest().blocked(failure);
        strategies();
        new HomeAgentTest().invalidAndStalePlans();
        HomeReviewTest.main(args);
        new HomeAgentTest().deadlines();
        new HomeAgentTest().addAndRemove();
        new HomeAgentTest().feedback();
        new HomeAgentTest().identity();
        new HomeAgentTest().learning();
        new HomeAgentTest().bounded();
        new HomeAgentTest().priorities();
        new HomeAgentTest().laterVisitorDoesNotReorder();
        new HomeAgentTest().optionalExtension();
        new HomeAgentTest().staleAndDismissed();
        new HomeAgentTest().correctionGuidance();
        new HomeAgentTest().liveAdjustment();
        new HomeAgentTest().adjustmentGuards();
        new HomeAgentTest().adjustmentDuringEvents();
        new HomeAgentTest().adjustmentLearning(true);
        new HomeAgentTest().adjustmentLearning(false);
        adjustedStrategies();
        System.out.println("Home task coordinator passed "+checks+" checks");
    }
}
