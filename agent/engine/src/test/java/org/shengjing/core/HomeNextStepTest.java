package org.shengjing.core;

import java.util.Arrays;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.HomeAgent.NextStep;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Synthetic frames through the event engine. Counts are assertions, not user trials. */
public final class HomeNextStepTest {
    private static int checks;
    private static final Item FAMILY=new Item(Goal.FAMILY,2,true,Mode.ONCE);
    private static final Item DELIVERY=new Item(Goal.DELIVERY,20,true,Mode.RECHECK);
    private static final Item ALARM=new Item(Goal.CLOCK,20,true,Mode.AUTO);

    private static void check(boolean ok,String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static HomePractice begin(Item... items) {
        HomePractice p=new HomePractice();
        check(p.start(Arrays.asList(items)),"valid practice plan");
        return p;
    }

    private static HomePractice visitors() {
        HomePractice p=begin(FAMILY,DELIVERY,ALARM);
        p.advanceMinute();
        p.hear(Kind.KNOCK);
        return p;
    }

    private static void personalExtension() {
        HomePractice p=visitors();
        HomeAgent h=p.home;
        Task family=h.tasks().get(0), delivery=h.tasks().get(1), alarm=h.tasks().get(2);
        long id=family.event(), at=p.now();
        check(h.candidates(id)==2 && h.shared()==Mode.ONCE,"shared arrival event");
        NextStep fallback=h.nextStep();
        check(fallback.task==family && fallback.extraMinutes==5,"imminent unreviewed task only");
        for (int i=0;i<3;i++) p.memory.learn(Goal.FAMILY,10,false);
        String saved=p.memory.encode();
        NextStep offer=h.nextStep();
        check(offer.extraMinutes==8 && offer.reason.contains("3 次选了 10 分钟"),"explicit local history");
        check(!h.accept(fallback,at),"stale preference must not be applied");
        check(h.accept(offer,at) && !h.accept(offer,at),"one use");
        check(family.endsAt()==600000 && family.rememberMinutes()==2,"anchored to original schedule");
        check(delivery.endsAt()==delivery.deadline && alarm.endsAt()==alarm.deadline,"no other change");
        check(h.candidates(id)==2 && !family.seen() && p.notices()==1,"does not confirm or notify");
        check(h.reversible()==offer && h.nextStep()==null,"undo is available once");
        check(h.undo(offer,at+1000) && !h.undo(offer,at+1001),"single undo");
        check(family.endsAt()==family.deadline && h.candidates(id)==2,"restores time without losing reminder");
        check(h.nextStep()==null && saved.equals(p.memory.encode()),"undo does not teach or prompt again");
    }

    private static void limitsAndFeedback() {
        HomePractice clock=begin(new Item(Goal.CLOCK,2,true,Mode.AUTO));
        clock.hear(Kind.ALARM);
        check(clock.home.nextStep()==null,"early reminder");
        clock.advanceMinute();
        NextStep alarm=clock.home.nextStep();
        check(alarm.task.clock() && clock.home.accept(alarm,clock.now()),"clock can be extended independently");
        clock.advanceMinute();
        check(!clock.home.undo(alarm,clock.now()) && clock.home.needsReview(),"no undo past original deadline");

        HomePractice p=visitors();
        NextStep before=p.home.nextStep();
        check(p.home.decline(before,p.now()),"declined");
        check(p.home.nextStep()==null && !p.home.accept(before,p.now()),"declined advice stays dismissed");
        check(p.home.answer(before.task.id,before.task.event(),false,p.now()) &&
                p.home.guidance().step==HomeAgent.Step.WAIT,"no regular extension after refusal");
        for (Feedback feedback:new Feedback[]{Feedback.ACK,Feedback.FALSE_ALARM}) {
            HomePractice q=visitors();
            NextStep old=q.home.nextStep();
            q.respond(old.task.event(),feedback);
            check(q.home.nextStep()==null && !q.home.accept(old,q.now()),"no extra offer after feedback");
        }
        HomePractice longWait=begin(new Item(Goal.FAMILY,119,true,Mode.AUTO));
        for (int i=0;i<118;i++) longWait.advanceMinute();
        longWait.hear(Kind.KNOCK);
        check(longWait.home.nextStep().extraMinutes==1,"120-minute limit");
        HomePractice late=visitors();
        NextStep original=late.home.nextStep();
        check(!late.home.accept(original,original.task.endsAt()),"cannot resurrect expired task");
        HomePractice ties=begin(FAMILY,new Item(Goal.DELIVERY,2,true,Mode.AUTO));
        ties.advanceMinute();
        ties.hear(Kind.KNOCK);
        check(ties.home.nextStep()==null && ties.home.needsReview(),
                "no person guessed from equally urgent shared event");
        HomePractice ignored=visitors();
        NextStep previous=ignored.home.nextStep();
        ignored.respond(previous.task.event(),Feedback.TOO_FREQUENT);
        check(ignored.home.nextStep()==null && !ignored.home.accept(previous,ignored.now()) &&
                ignored.home.guidance().step==HomeAgent.Step.WAIT && ignored.home.quietSuggestions(),
                "explicitly ignored event is never used for a prompt");
        ignored.hear(Kind.ALARM);
        check(ignored.home.pending(true)!=null,"quiet suggestions never block another reminder");
        HomePractice edited=visitors();
        Task target=edited.home.tasks().get(0);
        check(edited.home.apply(edited.home.adjust(target,1,target.mode(),edited.now()),edited.now()),
                "explicitly edited time");
        edited.advanceMinute();
        check(edited.home.needsReview() && edited.home.nextStep()==null,"honor a manual adjustment");
    }

    private static void handoff() {
        HomePractice p=visitors();
        HomeAgent h=p.home;
        Task family=h.tasks().get(0), delivery=h.tasks().get(1);
        long at=p.now();
        check(h.answer(family.id,family.event(),true,at),"person confirms one arrival");
        NextStep keepQuiet=h.nextStep();
        check(keepQuiet!=null && keepQuiet.task==delivery && !keepQuiet.extendsTime(),"surviving candidate");
        check(keepQuiet.reason.contains("等家人") && keepQuiet.reason.contains("等快递"),"explain both goals");
        check(h.shared()==Mode.RECHECK && h.count()==2,"no change without consent");
        check(h.accept(keepQuiet,at) && h.shared()==Mode.ONCE,"carry over quiet mode");
        check(delivery.endsAt()==delivery.deadline && p.notices()==1,"do not restart the task");
        check(h.undo(keepQuiet,at) && h.shared()==Mode.RECHECK && h.nextStep()==null,"restore old mode");
        check(family.state()==HomeAgent.State.DONE && h.has(Goal.CLOCK),"do not restore completed tasks");
        p.hear(Kind.ALARM);
        check(h.reversible()==null && h.pending(true)!=null,"new event wins");
    }

    private static void conflicts() {
        HomePractice p=visitors();
        Task family=p.home.tasks().get(0);
        NextStep old=p.home.nextStep();
        p.hear(Kind.ALARM);
        check(!p.home.accept(old,p.now()),"new alarm invalidates old action");
        check(p.home.answer(family.id,family.event(),true,p.now()),"confirm shared door");
        check(p.home.pending(true)!=null && p.home.nextStep()==null,"alarm review comes first");

        HomePractice q=begin(FAMILY);
        q.hear(Kind.KNOCK);
        Task first=q.home.tasks().get(0);
        check(q.start(Arrays.asList(DELIVERY)),"add a later goal");
        check(q.home.answer(first.id,first.event(),true,q.now()) && q.home.nextStep()==null,
                "later task did not share the event");

        HomePractice r=visitors();
        Task confirmed=r.home.tasks().get(0);
        r.home.answer(confirmed.id,confirmed.event(),true,r.now());
        NextStep proposal=r.home.nextStep();
        r.advanceMinute();
        check(r.home.nextStep()==null && !r.home.accept(proposal,r.now()),"old handoff cannot change policy");

        HomePractice s=visitors();
        NextStep extra=s.home.nextStep();
        check(s.home.accept(extra,s.now()),"accepted grace");
        s.hear(Kind.ALARM);
        check(s.home.reversible()==null && !s.home.undo(extra,s.now()),"cannot undo after a new reminder");
        check(!p.home.accept(extra,p.now()),"another household cannot act on same task numbers");
    }

    private static void declineAndNewRound() {
        HomePractice p=visitors();
        HomeAgent h=p.home;
        Task first=h.tasks().get(0);
        h.answer(first.id,first.event(),true,p.now());
        NextStep quiet=h.nextStep();
        check(h.decline(quiet,p.now()) && h.nextStep()==null && h.shared()==Mode.RECHECK,"keep original policy");
        check(!h.accept(quiet,p.now()),"old decision cannot override refusal");
        for (Task t:h.tasks()) if (t.active()) h.stop(t.id,p.now());
        check(p.start(Arrays.asList(FAMILY,DELIVERY)),"fresh round");
        p.advanceMinute();
        p.hear(Kind.KNOCK);
        Task again=h.tasks().get(0);
        h.answer(again.id,again.event(),true,p.now());
        check(h.nextStep()!=null && !h.nextStep().extendsTime(),"dismissal limited to its own round");
    }

    private static void actualReminderPolicy() {
        // Hold the event stream fixed. Only the user's response to the quiet offer changes.
        for (int response=0;response<3;response++) {
            HomePractice p=visitors();
            HomeAgent h=p.home;
            Task first=h.tasks().get(0);
            check(h.answer(first.id,first.event(),true,p.now()),"one confirmed visitor");
            NextStep quiet=h.nextStep();
            if (response==0) check(h.decline(quiet,p.now()),"keep configured recheck");
            else {
                check(h.accept(quiet,p.now()),"reduce interruptions");
                if (response==2) check(h.undo(quiet,p.now()),"restore recheck");
            }
            int before=p.notices();
            p.advanceMinute();
            p.hear(Kind.KNOCK);
            p.hear(Kind.DOORBELL);
            check(p.notices()-before==(response==1 ? 1 : 2),"same evidence, selected follow-up mode");
            check(h.pending(false).goal()==Goal.DELIVERY && h.reviewEvents(false).size()==1,
                    "one outstanding event regardless of number of requests");
        }
    }

    private static void existingTaskBeforeHabit() {
        HomePractice p=begin(FAMILY,DELIVERY);
        HouseholdHabits habits=p.habits;
        habits.setEnabled(true);
        HomeAgent empty=new HomePractice().home;
        for (int i=0;i<3;i++) habits.record(empty.draft(Arrays.asList(DELIVERY,ALARM)));
        p.hear(Kind.KNOCK);
        HomeAgent h=p.home;
        Task family=h.tasks().get(0);
        check(habits.suggest(h)==null,"review first");
        h.answer(family.id,family.event(),true,p.now());
        check(h.nextStep()!=null && habits.suggest(h)==null,"only one active decision");
        h.accept(h.nextStep(),p.now());
        check(h.reversible()!=null && habits.suggest(h)==null,"undo before unrelated recommendations");
        p.advanceMinute();
        var restored=habits.suggest(h);
        check(restored!=null && restored.plan.add.size()==1 && restored.plan.add.get(0).goal==Goal.CLOCK,
                "only suggest uncovered task after undo window");
    }

    public static void main(String[] args) {
        personalExtension();
        limitsAndFeedback();
        handoff();
        conflicts();
        declineAndNewRound();
        actualReminderPolicy();
        existingTaskBeforeHabit();
        System.out.println("Household next-step assertions: "+checks);
    }
}
