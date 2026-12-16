package org.shengjing.core;

import java.util.Arrays;
import org.shengjing.core.EventEngine.FollowUp;
import org.shengjing.core.EventHistory.Basis;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** An unfamiliar-chime suggestion belongs to the confirmed visit, never to a draft. */
public final class VisitFocusTest {
    private static int checks;
    private final Policy policy=new Policy();
    private final EventHistory history=new EventHistory();
    private final EventEngine events=new EventEngine(policy,history);
    private final HomeAgent home=new HomeAgent(events,history,new RoutineMemory());

    private VisitFocusTest(){
        policy.setEnhanced(true);
        policy.setTemporal(true);
    }

    private static void check(boolean ok,String reason){
        checks++;
        if(!ok)throw new AssertionError(reason);
    }

    private void boundaries(){
        check(events.bellFocus(1000)<0 && !events.acceptsBellFocus(-1,1000,1000),"No wait");
        long first=events.startWait(1000,6000,FollowUp.STANDARD);
        check(events.bellFocus(999)<0 && !events.acceptsBellFocus(first,999,1001),"Predates start");
        check(events.bellFocus(1000)==first && events.acceptsBellFocus(first,1000,1000),"Inclusive start");
        check(!events.acceptsBellFocus(first,1002,1001),"Future timestamp");
        check(events.acceptsBellFocus(first,5900,5999),"Valid while waiting");
        check(!events.acceptsBellFocus(first,5900,6000) && events.bellFocus(6000)<0,"Exclusive end");
        long replacement=events.startWait(6100,8000,FollowUp.NONE);
        long newer=events.startWait(6100,8000,FollowUp.NONE);
        check(replacement!=newer && !events.acceptsBellFocus(replacement,6101,6102),"Same dates, new task");
        check(events.acceptsBellFocus(newer,6101,6102),"Single-alert strategy still accepts a first bell");
        events.setWaitingUntil(0);
        check(!events.acceptsBellFocus(newer,6101,6103),"User ended wait before UI delivery");
        events.setWaitingUntil(9000);
        check(events.isWaiting(7000) && events.bellFocus(7000)<0 &&
                !events.acceptsBellFocus(events.waitId(),6999,7000),"Quick wait keeps ordinary recognition");
    }

    private void controls(){
        long task=events.startWait(0,9000,FollowUp.CORROBORATED);
        long revision=policy.evidenceRevision();
        policy.setQuiet(true);
        check(events.bellFocus(200)<0 && !events.acceptsBellFocus(task,198,200),"Pause during inference");
        policy.setQuiet(false);
        check(policy.evidenceRevision()!=revision,"A pause and resume must invalidate the queued window");
        policy.setEnhanced(false);
        check(events.bellFocus(300)<0 && !events.acceptsBellFocus(task,298,300),"Enhancement off");
        policy.setEnhanced(true);
        policy.setTemporal(false);
        check(events.bellFocus(400)<0 && !events.acceptsBellFocus(task,398,400),"Multi-window off");
        policy.setTemporal(true);
        policy.setEnabled(Kind.DOORBELL,false);
        check(events.bellFocus(500)<0 && !events.acceptsBellFocus(task,498,500),"Bell disabled");
        policy.setEnabled(Kind.DOORBELL,true);
        events.corrected(task-1,Kind.DOORBELL);
        events.corrected(task,Kind.ALARM);
        events.corrected(task,Kind.KNOCK);
        check(events.bellFocus(600)==task,"An unrelated correction cannot turn off visit bells");
        events.corrected(task,Kind.DOORBELL);
        check(!events.acceptsBellFocus(task,598,601) && events.bellFocus(601)<0,"Correction while queued");
        events.reset();
        check(events.bellFocus(602)<0,"Restarting acoustic evidence does not undo the correction");
        check(!events.observe(800,new float[]{0,.95f,0},false,.95f).actions.isEmpty(),
                "A clear ordinary bell remains eligible after correction");
        long fresh=events.startWait(1000,9000,FollowUp.STANDARD);
        check(events.bellFocus(1000)==fresh && fresh!=task,"Correction lasts only for the current wait");
    }

    private void family(){
        var plan=home.draft(Arrays.asList(new Item(Goal.DELIVERY,2,true,Mode.AUTO),
                new Item(Goal.CLOCK,20,true,Mode.AUTO)));
        check(events.bellFocus(1000)<0 && home.start(plan,1000),"Confirm household plan before listening");
        long token=events.bellFocus(1000);
        check(token>=0,"Household visit establishes focus");
        var visit=home.tasks().get(0);
        long oldEnd=events.waitingUntil();
        check(home.apply(home.adjust(visit,5,Mode.AUTO,oldEnd-400),oldEnd-300),"Extend current visit");
        check(events.waitingUntil()==oldEnd+300000 && events.acceptsBellFocus(token,oldEnd-500,oldEnd+10),
                "Extension preserves both task and queued observations");
        var action=events.observe(oldEnd+250,new float[]{0,.60f,0},false,.60f).actions.get(0);
        var entry=events.record(action,12345,Delivery.REQUESTED,Basis.VISIT_BELL);
        home.recorded(action,entry,oldEnd+250);
        check(entry.basis==Basis.VISIT_BELL && home.pending(false)!=null,"Visit-specific basis and task");
        check(history.feedback(entry.id,Feedback.FALSE_ALARM)!=null && home.tick(oldEnd+300),"Household correction");
        check(!events.acceptsBellFocus(token,oldEnd+251,oldEnd+301),"Correction blocks queued supplement");
        check(home.apply(home.adjust(visit,1,Mode.ONCE,oldEnd+350),oldEnd+400),"Adjust corrected task");
        check(events.bellFocus(oldEnd+401)<0,"Edit must not undo the correction");
        check(home.stop(visit.id,oldEnd+500) && home.has(Goal.CLOCK) && events.bellFocus(oldEnd+501)<0,
                "Alarm alone never establishes a visit");
    }

    private void handoff(){
        check(home.start(home.draft(Arrays.asList(new Item(Goal.DELIVERY,2,true,Mode.AUTO))),1000),
                "Start the first visit");
        long token=events.bellFocus(1000);
        long first=home.tasks().get(0).id;
        check(home.start(home.draft(Arrays.asList(new Item(Goal.FAMILY,5,true,Mode.AUTO))),1300),
                "Add a second visit");
        check(events.acceptsBellFocus(token,1250,1310),"The earlier visitor still owns the observation");
        check(home.stop(first,1400) && home.doorCount()==1 && events.bellFocus(1400)==token,
                "Later visit keeps the shared token");
        check(!events.acceptsBellFocus(token,1250,1410) && events.acceptsBellFocus(token,1300,1410),
                "The remaining visitor cannot adopt a sound from before their wait");
    }

    private void visitFeedback(){
        for(Feedback feedback:new Feedback[]{Feedback.ACK,Feedback.FALSE_ALARM,Feedback.TOO_FREQUENT}){
            var agent=new VisitAgent(events,history,new VisitPreferences());
            long time=1000+feedback.ordinal()*1_000_000L;
            var plan=agent.draft(VisitIntent.Goal.FAMILY,5,Mode.AUTO);
            check(events.bellFocus(time)<0 && agent.start(plan,time),"Explicit plan confirmation");
            long token=events.bellFocus(time);
            check(token==agent.token(),"Agent owns the supplement");
            var action=events.observe(time+250,new float[]{0,.60f,0},false,.60f).actions.get(0);
            var entry=events.record(action,time+250,Delivery.REQUESTED,Basis.VISIT_BELL);
            agent.recorded(action,entry,time+250);
            agent.feedback(history.feedback(entry.id,feedback),time+500);
            check(agent.active() && events.acceptsBellFocus(token,time+300,time+501)==(feedback!=Feedback.FALSE_ALARM),
                    "Only a false-bell correction disables the supplement: "+feedback);
            agent.stop(time+600);
            check(events.bellFocus(time+601)<0,"Visit stopped");
        }
    }

    public static void main(String[] args){
        checks=0;
        new VisitFocusTest().boundaries();
        new VisitFocusTest().controls();
        new VisitFocusTest().family();
        new VisitFocusTest().handoff();
        new VisitFocusTest().visitFeedback();
        System.out.println("Visit focus passed "+checks+" checks");
    }
}
