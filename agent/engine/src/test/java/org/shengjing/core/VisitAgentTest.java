package org.shengjing.core;

import java.util.List;
import org.shengjing.core.EventEngine.Action;
import org.shengjing.core.EventEngine.Frame;
import org.shengjing.core.EventEngine.Type;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitAgent.Phase;
import org.shengjing.core.VisitAgent.Plan;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

/** End-to-end task traces. Commit real engine actions to history before reporting the delivery outcome. */
public final class VisitAgentTest {
    private static int checks;
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine engine = new EventEngine(policy,history);
    private final VisitAgent agent = new VisitAgent(engine,history,new VisitPreferences());

    private VisitAgentTest() {
        policy.setEnhanced(true);
        policy.setTemporal(true);
    }

    private static void check(boolean condition, String why) {
        checks++;
        if (!condition) throw new AssertionError(why);
    }

    private static void invalid(Runnable r) {
        try { r.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Invalid plan accepted");
    }

    private long start(Mode mode, long now) {
        check(agent.start(agent.draft(Goal.DELIVERY,5,mode),now),"Start confirmed plan");
        check(agent.active() && agent.phase()==Phase.LISTENING && agent.token()==engine.waitId(),
                "Live task identity");
        return agent.token();
    }

    private Frame observe(long now, Kind kind) {
        float[] scores = new float[3];
        scores[kind.ordinal()] = .9f;
        return engine.observe(now,scores,false,scores[Kind.DOORBELL.ordinal()]);
    }

    private void silent(long at, Kind kind) {
        check(observe(at,kind).actions.isEmpty(),"Unexpected " + kind + " at " + at);
    }

    private Action only(Frame frame, Type type) {
        check(frame.actions.size()==1 && frame.actions.get(0).type==type,"Expected one " + type);
        return frame.actions.get(0);
    }

    private Entry commit(Action action, Delivery outcome) {
        long at = action.alert.detectedAt;
        Entry e = engine.record(action,1000000+at,outcome);
        check(e!=null && e==history.find(e.id),"Read committed record");
        agent.recorded(action,e,at);
        return e;
    }

    private Entry event(long now, Kind kind, Type type) {
        return commit(only(observe(now,kind),type),Delivery.REQUESTED);
    }

    private void followUp(Mode mode, Kind next, int age, boolean allowed) {
        start(mode,0);
        Entry first = event(1000,Kind.KNOCK,Type.NEW);
        agent.tick(1000+age);
        check(agent.repeats()==0 && history.snapshot().size()==1,"Timer alone cannot generate a follow-up");
        if (allowed) {
            Entry second = event(1000+age,next,Type.REPEAT);
            check(second.id==first.id && second.time==first.time && second.basis==EventHistory.Basis.REPEATED,
                    "One visit keeps one history ID");
            silent(1000+age+6000,Kind.DOORBELL);
        } else silent(1000+age,next);
        check(agent.visits()==1 && agent.repeats()==(allowed ? 1 : 0) &&
                agent.phase()==Phase.CHECK && agent.linkedId()==first.id,"One bounded follow-up");
    }

    private Frame softKnock(long at) {
        return engine.observe(at,new float[]{.45f,0,0},false,0);
    }

    private static void qualityGate() {
        VisitAgentTest t = new VisitAgentTest();
        t.start(Mode.AUTO,0);
        t.commit(t.only(t.softKnock(1000),Type.NEW),Delivery.REQUESTED);
        check(t.softKnock(8000).actions.isEmpty(),"Two enhanced-only knocks cannot repeat in auto");
        t.agent.tick(8000);
        check(t.agent.latest().contains("证据不足"),"Explain weak evidence");
        int length = t.agent.trail().size();
        t.agent.tick(8100);
        check(t.agent.trail().size()==length,"Do not flood the trail on each tick");
        t.event(8250,Kind.KNOCK,Type.REPEAT);
        check(t.agent.repeats()==1,"A stronger overlapping frame can confirm the second onset");

        t = new VisitAgentTest();
        t.start(Mode.AUTO,0);
        t.event(1000,Kind.KNOCK,Type.NEW);
        check(t.softKnock(8000).actions.isEmpty(),"Even a strong first knock needs another clear knock");
        t.silent(9001,Kind.KNOCK);
        t.event(13000,Kind.KNOCK,Type.REPEAT);

        t = new VisitAgentTest();
        t.start(Mode.AUTO,0);
        t.event(1000,Kind.DOORBELL,Type.NEW);
        t.commit(t.only(t.softKnock(5000),Type.REPEAT),Delivery.REQUESTED);
        check(t.agent.repeats()==1,"A clear bell and a softer knock support each other");

        t = new VisitAgentTest();
        t.start(Mode.RECHECK,0);
        t.commit(t.only(t.softKnock(1000),Type.NEW),Delivery.REQUESTED);
        t.commit(t.only(t.softKnock(5000),Type.REPEAT),Delivery.REQUESTED);
        check(t.agent.repeats()==1,"Explicit recheck retains the sensitive setting");

        t = new VisitAgentTest();
        t.start(Mode.AUTO,0);
        Entry first = t.event(1000,Kind.KNOCK,Type.NEW);
        check(t.softKnock(8000).actions.isEmpty(),"No premature repeat");
        t.agent.feedback(t.history.feedback(first.id,Feedback.ACK),8050);
        t.silent(8250,Kind.KNOCK);
        check(t.agent.seen() && t.agent.repeats()==0,"Acknowledgement blocks even a stronger window");
    }

    private static void timing() {
        new VisitAgentTest().followUp(Mode.AUTO,Kind.KNOCK,6999,false);
        new VisitAgentTest().followUp(Mode.AUTO,Kind.KNOCK,7000,true);
        new VisitAgentTest().followUp(Mode.AUTO,Kind.DOORBELL,3999,false);
        new VisitAgentTest().followUp(Mode.AUTO,Kind.DOORBELL,4000,true);
        new VisitAgentTest().followUp(Mode.RECHECK,Kind.KNOCK,4000,true);
        new VisitAgentTest().followUp(Mode.RECHECK,Kind.KNOCK,3999,false);
        new VisitAgentTest().followUp(Mode.ONCE,Kind.DOORBELL,8000,false);
        for (Kind reduced : new Kind[]{Kind.KNOCK,Kind.DOORBELL}) {
            VisitAgentTest t = new VisitAgentTest();
            t.policy.setLessFrequent(Policy.Scene.HOME,reduced,true);
            t.followUp(Mode.RECHECK,Kind.DOORBELL,7000,false);
        }
        VisitAgentTest t = new VisitAgentTest();
        t.start(Mode.RECHECK,0);
        t.event(0,Kind.KNOCK,Type.NEW);
        for (int at=1000; at<=10000; at+=1000) t.silent(at,Kind.KNOCK);
        t.silent(12500,Kind.DOORBELL);
        check(t.agent.repeats()==0,"Continuous sound cannot cause another vibration");
    }

    private void feedbackAndLearning() {
        Plan old = agent.draft(Goal.DELIVERY,5,Mode.AUTO);
        for (long at : new long[]{0,30000}) {
            long task = start(Mode.AUTO,at);
            Entry e = event(at+1000,Kind.KNOCK,Type.NEW);
            check(!agent.vote(task,false),"A sound is not a completed task");
            agent.feedback(history.feedback(e.id,Feedback.ACK),at+2000);
            check(agent.seen() && agent.phase()==Phase.CHECK && agent.active(),"ACK is not arrival");
            silent(at+8000,Kind.KNOCK);
            check(!agent.answer(task+1,e.id,true,at+9000) && !agent.answer(task,e.id+1,true,at+9000),
                    "Wrong task or event ID");
            check(agent.answer(task,e.id,true,at+10000) && agent.phase()==Phase.ARRIVED &&
                    !agent.active() && engine.waitingUntil()==0,"Explicit arrival finishes the task");
            check(!agent.answer(task,e.id,true,at+11000),"Arrival is consumed once");
            check(!agent.vote(task-1,true) && agent.vote(task,false) && !agent.vote(task,true),
                    "Exactly one explicit vote for this completed goal");
        }
        check(!agent.start(old,60000),"Reject stale preview after strategy changes");
        Plan trained = agent.draft(Goal.DELIVERY,5,Mode.AUTO);
        check(trained.effective==Mode.ONCE && trained.personalized() && trained.votes==2 &&
                trained.inFavor==0 && !trained.reason().isEmpty(),"Two explicit votes affect AUTO");
        check(agent.draft(Goal.FAMILY,5,Mode.AUTO).effective==Mode.AUTO,"Never borrow another goal");
        check(VisitPreferences.decode(agent.memory()).recommend(Goal.DELIVERY)==Mode.ONCE,"Persist votes");
        start(Mode.RECHECK,60000);
        check(!agent.plan().personalized() && agent.plan().effective==Mode.RECHECK,"Manual override");
        event(61000,Kind.KNOCK,Type.NEW);
        event(65000,Kind.KNOCK,Type.REPEAT);
        agent.stop(66000);
        start(Mode.AUTO,90000);
        event(91000,Kind.KNOCK,Type.NEW);
        silent(98000,Kind.KNOCK);
        agent.forgetPreferences();
        check(!agent.hasMemory() && agent.draft(Goal.DELIVERY,5,Mode.AUTO).effective==Mode.AUTO,
                "Forget affects future plans");
        check(trained.votes==2 && trained.effective==Mode.ONCE,"Preview is an immutable snapshot");
    }

    private void correctionAndRecovery() {
        long task = start(Mode.AUTO,0);
        Entry e = event(1000,Kind.KNOCK,Type.NEW);
        check(agent.answer(task,e.id,false,1100) && agent.phase()==Phase.LISTENING &&
                history.find(e.id).feedback==Feedback.ACK,"Unexpected visitor is not a misclassification");
        Entry wrong = event(17000,Kind.KNOCK,Type.NEW);
        agent.feedback(history.feedback(wrong.id,Feedback.FALSE_ALARM),18000);
        check(agent.linkedId()==-1 && agent.phase()==Phase.LISTENING,"Correction resumes the task");
        event(34000,Kind.KNOCK,Type.NEW);
        silent(41000,Kind.KNOCK);
        event(45000,Kind.DOORBELL,Type.REPEAT);
        check(agent.visits()==3 && agent.repeats()==1,"A different sound can still corroborate");
        agent.stop(46000);
        check(!agent.vote(task,true) && !agent.hasMemory(),"Stopping or correcting is not a preference");
        start(Mode.AUTO,60000);
        event(62000,Kind.KNOCK,Type.NEW);
        event(69000,Kind.KNOCK,Type.REPEAT);
        check(agent.repeats()==1,"Correction does not persist into the next task");
    }

    private void uncertainAndBlocked() {
        long task = start(Mode.AUTO,0);
        engine.observe(0,new float[]{0,.1f,0},false,.1f);
        Entry ring = commit(only(engine.observe(250,new float[]{0,.1f,.8f},false,.1f),Type.NEW),
                Delivery.REQUESTED);
        check(ring.uncertainRing && agent.visits()==0 && !agent.answer(task,ring.id,true,300),
                "An unresolved alarm is not a visit");
        Entry bell = event(500,Kind.DOORBELL,Type.UPDATE);
        check(bell.id==ring.id && agent.linkedId()==bell.id && agent.visits()==1,"Resolved doorbell links once");
        event(20000,Kind.ALARM,Type.NEW);
        check(agent.linkedId()==bell.id,"Independent alarm does not replace the visitor");
        history.clear();
        agent.tick(21000);
        check(agent.phase()==Phase.LISTENING && agent.linkedId()==-1,"Removed record cannot be answered");
        for (Delivery d : new Delivery[]{Delivery.BLOCKED,Delivery.FAILED}) {
            long at = d==Delivery.BLOCKED ? 30000 : 60000;
            Entry blocked = commit(only(observe(at,Kind.KNOCK),Type.NEW),d);
            check(agent.phase()==Phase.BLOCKED && !agent.answer(task,blocked.id,true,at+100),
                    "No successful arrival from a failed request");
            silent(at+7000,Kind.KNOCK);
        }
        event(90000,Kind.DOORBELL,Type.NEW);
        check(agent.phase()==Phase.CHECK && agent.repeats()==0,"New evidence can recover from blocking");
    }

    private void alternateChannel(Mode mode, Kind first, Delivery failure) {
        long task = start(mode,0);
        Kind other = first==Kind.KNOCK ? Kind.DOORBELL : Kind.KNOCK;
        Entry blocked = commit(only(observe(1000,first),Type.NEW),failure);
        silent(1250,first);
        Entry good = event(1500,other,Type.NEW);
        check(blocked.id!=good.id && history.find(blocked.id)==blocked && good.kind==other &&
                good.basis==EventHistory.Basis.LOCAL && history.snapshot().size()==2,
                "Alternate channel is a fresh first request with the failed record intact");
        check(agent.phase()==Phase.CHECK && agent.linkedId()==good.id && agent.repeats()==0 &&
                !agent.answer(task,blocked.id,true,1600),"Only the alternate request can be answered");
        agent.feedback(history.feedback(blocked.id,Feedback.ACK),1700);
        check(!agent.seen() && agent.answer(task,good.id,true,1800),"Old failed ACK cannot displace alternate");
    }

    private void failedFollowUp(Delivery failure, boolean arrived) {
        long task = start(Mode.AUTO,0);
        Entry original = event(1000,Kind.KNOCK,Type.NEW);
        Action follow = only(observe(5000,Kind.DOORBELL),Type.REPEAT);
        if (failure==Delivery.FAILED) {
            // The phone commits REQUESTED before notify() can throw.
            engine.record(follow,1005000,Delivery.REQUESTED);
            history.delivery(original.id,Delivery.FAILED);
            agent.recorded(follow,history.find(original.id),5000);
        } else commit(follow,failure);
        Entry latest = history.find(original.id);
        check(latest.delivery==failure && latest.basis==EventHistory.Basis.REPEATED &&
                latest.kind==Kind.DOORBELL && latest.time==original.time && history.snapshot().size()==1,
                "History reports the failed repeat, still under the original ID");
        check(agent.phase()==Phase.CHECK && agent.linkedId()==original.id && agent.visits()==1 &&
                agent.repeats()==0 && !agent.answer(task+1,original.id,true,5100),
                "Failed repeat preserves only the original check, with no successful repeat counted");
        silent(9000,Kind.DOORBELL);
        silent(13000,Kind.KNOCK);
        if (!arrived) {
            agent.feedback(history.feedback(original.id,Feedback.ACK),13100);
            check(agent.seen() && agent.phase()==Phase.CHECK,"Original notification ACK remains valid");
        }
        check(agent.answer(task,original.id,arrived,13200) &&
                agent.phase()==(arrived ? Phase.ARRIVED : Phase.LISTENING) &&
                history.find(original.id).feedback==Feedback.ACK && history.find(original.id).delivery==failure &&
                !agent.answer(task,original.id,true,13300),"Original check can be answered exactly once");
    }

    private static void deliveryFailures() {
        for (Delivery failure : new Delivery[]{Delivery.BLOCKED,Delivery.FAILED}) {
            for (Mode mode : Mode.values()) {
                new VisitAgentTest().alternateChannel(mode,Kind.KNOCK,failure);
                new VisitAgentTest().alternateChannel(mode,Kind.DOORBELL,failure);
            }
            new VisitAgentTest().failedFollowUp(failure,true);
            new VisitAgentTest().failedFollowUp(failure,false);
        }
        VisitAgentTest t = new VisitAgentTest();
        long task = t.start(Mode.RECHECK,0);
        t.commit(t.only(t.observe(1000,Kind.KNOCK),Type.NEW),Delivery.BLOCKED);
        Entry failed = t.commit(t.only(t.observe(1250,Kind.DOORBELL),Type.NEW),Delivery.FAILED);
        t.silent(1500,Kind.KNOCK);
        t.silent(6500,Kind.DOORBELL);
        t.silent(10500,Kind.KNOCK);
        check(t.agent.phase()==Phase.BLOCKED && !t.agent.answer(task,failed.id,true,11000) &&
                t.history.snapshot().size()==2,"No retry loop if both channels fail");
        for (boolean quick : new boolean[]{false,true}) {
            t = new VisitAgentTest();
            if (quick) t.engine.setWaitingUntil(60000);
            t.commit(t.only(t.observe(1000,Kind.KNOCK),Type.NEW),Delivery.BLOCKED);
            t.silent(5000,Kind.DOORBELL);
        }
        t = new VisitAgentTest();
        t.start(Mode.AUTO,0);
        t.commit(t.only(t.observe(1000,Kind.KNOCK),Type.NEW),Delivery.BLOCKED);
        t.agent.stop(1100);
        t.start(Mode.AUTO,1200);
        t.silent(5000,Kind.DOORBELL);
    }

    private void identityAndHistory() {
        long task = start(Mode.AUTO,0);
        Entry previous = event(1000,Kind.KNOCK,Type.NEW);
        Action latest = only(observe(20000,Kind.KNOCK),Type.NEW);
        Entry current = engine.record(latest,1020000,Delivery.REQUESTED);
        agent.recorded(latest,previous,20000);
        check(agent.visits()==1 && agent.linkedId()==previous.id &&
                agent.trail().size()==2,"Do not pair a valid action with a different pending entry");
        agent.recorded(latest,current,20000);
        agent.recorded(latest,current,20000);
        check(agent.visits()==2 && agent.linkedId()==current.id,"Duplicate callbacks are idempotent");
        agent.feedback(history.feedback(previous.id,Feedback.FALSE_ALARM),20500);
        check(agent.linkedId()==current.id && !agent.answer(task,previous.id,true,20600),"Ignore obsolete ID");
        history.feedback(current.id,Feedback.ACK);
        agent.tick(21000);
        check(agent.seen() && !agent.answer(task,current.id,true,19999),"Restore ACK, reject stale time");
        history.feedback(current.id,Feedback.TOO_FREQUENT);
        agent.tick(22000);
        check(agent.phase()==Phase.LISTENING && !agent.hasMemory(),"Reconcile a second feedback after ACK");
    }

    private void expiryAndReplacement() {
        long old = start(Mode.AUTO,1000);
        check(!engine.isWaiting(999) && agent.remaining(1000)==300000,"Exclusive pre-start boundary");
        Entry e = event(298000,Kind.KNOCK,Type.NEW);
        check(agent.remaining(300999)==1 && !agent.answer(old,e.id,true,301000) &&
                agent.phase()==Phase.EXPIRED && !agent.vote(old,false),"Exact deadline closes task");
        long fresh = start(Mode.AUTO,301000);
        check(fresh!=old && !agent.answer(old,e.id,true,301001),"New task never adopts old evidence");
        silent(305000,Kind.KNOCK);
        long replacement = engine.startWait(310000,601000,EventEngine.FollowUp.NONE);
        agent.tick(310001);
        check(agent.phase()==Phase.STOPPED && engine.waitId()==replacement && engine.isWaiting(310001),
                "An old task cannot stop a replacement with the same deadline");
        check(!agent.start(agent.draft(Goal.GUEST,30,Mode.AUTO),310002),"Never displace an existing wait");
    }

    private void boundaries() {
        invalid(()->agent.draft(null,1,Mode.AUTO));
        invalid(()->agent.draft(Goal.GUEST,5,null));
        invalid(()->agent.draft(Goal.FAMILY,0,Mode.AUTO));
        invalid(()->agent.draft(Goal.DELIVERY,121,Mode.ONCE));
        invalid(()->engine.startWait(-1,10,EventEngine.FollowUp.NONE));
        invalid(()->engine.startWait(10,10,EventEngine.FollowUp.NONE));
        invalid(()->engine.startWait(10,11,null));
        Plan preview = agent.draft(Goal.FAMILY,120,Mode.ONCE);
        check(agent.phase()==Phase.IDLE && !agent.start(null,0) && !agent.start(preview,-1) &&
                !agent.start(preview,Long.MAX_VALUE),"No activation on preview or invalid time");
        check(agent.start(preview,1000) && !agent.start(preview,1001),"Only one active task");
        List<String> snapshot = agent.trail();
        try { snapshot.clear(); throw new AssertionError("Mutable trail"); }
        catch (UnsupportedOperationException expected) { /* Read-only snapshot. */ }
        for (int i=1; i<=8; i++) {
            long at = 20000L*i;
            Entry e = event(at,Kind.KNOCK,Type.NEW);
            check(agent.answer(agent.token(),e.id,false,at+100),"Resume while still waiting");
        }
        check(snapshot.size()==1 && agent.trail().size()==6 && agent.trail().get(5).equals(agent.latest()),
                "Bounded trail and detached snapshot");
        agent.clear(200000);
        check(agent.plan()==null && agent.phase()==Phase.IDLE && !agent.active() && !agent.hasMemory() &&
                agent.trail().isEmpty() && !agent.seen() && !agent.voted() && agent.token()==0 &&
                agent.linkedId()==-1 && agent.visits()==0 && agent.repeats()==0,"Clear all task state");
    }

    /** Same timeline for each mode. At 5 s there is only another knock, at 9 s a doorbell. */
    private void practice() {
        for (Mode mode : Mode.values()) {
            Plan plan = agent.draft(Goal.GUEST,5,mode);
            VisitPractice demo = new VisitPractice(plan,agent.memory(),policy);
            VisitAgent coach = demo.coach();
            demo.acknowledge();
            check(demo.step()==0 && !coach.seen() && coach.phase()==Phase.LISTENING,
                    "No preview acknowledgement without evidence");
            demo.advance();
            long id = coach.linkedId();
            check(id>0 && coach.visits()==1 && coach.repeats()==0 && coach.phase()==Phase.CHECK,
                    "All modes issue an initial preview reminder");
            demo.advance();
            check(coach.repeats()==(mode==Mode.RECHECK ? 1 : 0),"Second knock in " + mode);
            demo.advance();
            check(coach.repeats()==(mode==Mode.ONCE ? 0 : 1) && coach.visits()==1 &&
                    coach.linkedId()==id,"Doorbell corroborates AUTO without a second repeat in " + mode);
            List<String> beforeAlarm = coach.trail();
            demo.advance();
            check(demo.summary().contains("闹钟") && coach.phase()==Phase.CHECK &&
                    coach.linkedId()==id && beforeAlarm.equals(coach.trail()),"Independent preview alarm");
            String last = demo.summary();
            demo.advance();
            check(demo.step()==4 && last.equals(demo.summary()),"No extra preview actions");
        }
        Plan repeat = agent.draft(Goal.FAMILY,5,Mode.RECHECK);
        VisitPractice ack = new VisitPractice(repeat,agent.memory(),policy);
        ack.advance();
        ack.acknowledge();
        ack.advance();
        ack.advance();
        check(ack.coach().seen() && ack.coach().repeats()==0 && ack.coach().phase()==Phase.CHECK,
                "Preview ACK stops repeats without confirming arrival");
        policy.setLessFrequent(policy.getScene(),Kind.KNOCK,true);
        VisitPractice quiet = new VisitPractice(repeat,agent.memory(),policy);
        policy.setLessFrequent(policy.getScene(),Kind.KNOCK,false);
        quiet.advance();
        quiet.advance();
        quiet.advance();
        check(quiet.coach().visits()==1 && quiet.coach().repeats()==0,
                "Preview snapshots the scene's reduced reminders even in RECHECK");

        VisitPreferences prefs = new VisitPreferences();
        prefs.vote(Goal.GUEST,true);
        prefs.vote(Goal.GUEST,true);
        VisitAgent planner = new VisitAgent(engine,history,prefs);
        Plan learned = planner.draft(Goal.GUEST,5,Mode.AUTO);
        invalid(()->new VisitPractice(learned,agent.memory(),policy));
        VisitPractice matched = new VisitPractice(learned,planner.memory(),policy);
        matched.advance();
        matched.advance();
        check(matched.coach().plan().personalized() && matched.coach().repeats()==1,
                "Preview honors the learned preference with matching memory");
        check(history.snapshot().isEmpty() && !engine.isWaiting(16000) && !agent.hasMemory() &&
                !planner.active() && planner.draft(Goal.GUEST,5,Mode.AUTO).votes==2,
                "No live events, tasks or votes from practice");
    }

    public static void main(String[] args) {
        checks = 0;
        new VisitAgentTest().practice();
        timing();
        qualityGate();
        new VisitAgentTest().feedbackAndLearning();
        new VisitAgentTest().correctionAndRecovery();
        new VisitAgentTest().uncertainAndBlocked();
        deliveryFailures();
        new VisitAgentTest().identityAndHistory();
        new VisitAgentTest().expiryAndReplacement();
        new VisitAgentTest().boundaries();
        System.out.println("Visit agent passed " + checks + " checks");
    }
}
