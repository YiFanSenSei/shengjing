package org.shengjing.core;

import org.shengjing.core.EventEngine.Action;
import org.shengjing.core.EventEngine.Frame;
import org.shengjing.core.EventEngine.Type;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy.Kind;

/** Deterministic whole-window traces, including actions flowing back through the phone's history. */
public final class EventEngineTest {
    private static int checks;
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine engine = new EventEngine(policy, history);

    private EventEngineTest() {
        policy.setTemporal(true);
        policy.setEnhanced(true);
    }

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private Frame sample(long now, float knock, float bell, float alarm) {
        return engine.observe(now, new float[]{knock, bell, alarm}, false, bell);
    }

    private Frame knock(long now) { return sample(now, .7f, 0, 0); }

    private Action only(Frame frame, Type type, Kind kind) {
        check(frame.actions.size() == 1, "expected exactly one action");
        Action action = frame.actions.get(0);
        check(action.type == type && action.alert.kind == kind, "unexpected action or kind");
        return action;
    }

    private Entry record(Action action) {
        Entry entry = engine.record(action, 100000 + action.alert.detectedAt, Delivery.REQUESTED);
        check(entry != null, "expected new or revised entry");
        return entry;
    }

    private void visits() {
        engine.setWaitingUntil(60000);
        Entry first = record(only(knock(0), Type.NEW, Kind.KNOCK));
        check(sample(250, .8f, .9f, 0).actions.isEmpty(), "one knock plus bell is one visit");
        check(knock(1500).actions.isEmpty(), "continuous knock");
        Frame followUp = sample(8000, 0, .9f, 0);
        Action repeat = only(followUp, Type.REPEAT, Kind.DOORBELL);
        check(followUp.reasons[1].equals("visit_repeat"), "field repeat code");
        Entry second = record(repeat);
        check(first.id == second.id && first.time == second.time && history.snapshot().size() == 1,
                "one ID and one original timestamp");
        check(engine.record(repeat, 110000, Delivery.REQUESTED) == null, "idempotent recording");
        check(knock(16000).actions.isEmpty(), "no second follow-up for a recurring burst");
        Entry next = record(only(knock(30000), Type.NEW, Kind.KNOCK));
        check(first.id != next.id, "new visit has a distinct identity");
        check(history.feedback(next.id, Feedback.ACK) != null, "feedback accepted");
        check(knock(38000).actions.isEmpty(), "acknowledgement silences follow-up");
        check(engine.isWaiting(59999) && !engine.isWaiting(60000), "exclusive task deadline");
    }

    private void waitingLimits() {
        engine.setWaitingUntil(8000);
        record(only(knock(0), Type.NEW, Kind.KNOCK));
        check(knock(8000).actions.isEmpty(), "no extra vibration at deadline");
        engine.reset();
        engine.setWaitingUntil(90000);
        record(only(knock(0), Type.NEW, Kind.KNOCK));
        engine.setWaitingUntil(0);
        engine.setWaitingUntil(90000);
        check(knock(8000).actions.isEmpty(), "new wait cannot revive an older visit");
        for (Feedback feedback : new Feedback[]{Feedback.FALSE_ALARM, Feedback.TOO_FREQUENT}) {
            engine.reset();
            Entry entry = record(only(knock(0), Type.NEW, Kind.KNOCK));
            history.feedback(entry.id, feedback);
            check(knock(8000).actions.isEmpty(), "answered visits stay silent");
        }
        engine.reset();
        engine.record(only(knock(0), Type.NEW, Kind.KNOCK), 1000, Delivery.BLOCKED);
        check(knock(8000).actions.isEmpty(), "do not chase a blocked notification");
        engine.reset();
        record(only(knock(0), Type.NEW, Kind.KNOCK));
        history.clear();
        check(knock(8000).actions.isEmpty(), "cleared ID cannot be recreated");
        engine.reset();
        policy.setLessFrequent(Policy.Scene.HOME, Kind.KNOCK, true);
        record(only(knock(0), Type.NEW, Kind.KNOCK));
        check(knock(8000).actions.isEmpty() && knock(25000).actions.isEmpty(),
                "less frequent preference takes priority");
        only(knock(60000), Type.NEW, Kind.KNOCK);
    }

    private Entry unknownRing() {
        sample(0, 0, .1f, 0);
        Action first = only(sample(250, 0, .1f, .8f), Type.NEW, Kind.ALARM);
        check(first.alert.uncertainRing, "two weak bell cues conflict with an alarm");
        return record(first);
    }

    private void ringResolution() {
        Entry first = unknownRing();
        Frame bell = sample(500, 0, .8f, .75f);
        Entry changed = record(only(bell, Type.UPDATE, Kind.DOORBELL));
        check(bell.reasons[1].equals("confirmed_bell") && !changed.uncertainRing &&
                changed.id == first.id && changed.time == first.time, "250 ms correction is silent");
        check(sample(750, 0, .9f, .9f).actions.isEmpty(), "no second alarm from the same bell");
        for (int t = 1000; t <= 1500; t += 250) {
            check(sample(t, 0, 0, .8f).actions.isEmpty(), "corroborate independent alarm");
        }
        Entry independent = record(only(sample(1750, 0, 0, .8f), Type.NEW, Kind.ALARM));
        check(independent.id != first.id && !independent.uncertainRing,
                "sustained alarm after bell remains independent");
        engine.reset();
        Entry pending = unknownRing();
        for (int t = 500; t <= 1000; t += 250) {
            check(sample(t, 0, 0, .8f).actions.isEmpty(), "wait for four clear windows");
        }
        Frame alarm = sample(1250, 0, 0, .8f);
        Entry resolved = record(only(alarm, Type.UPDATE, Kind.ALARM));
        check(alarm.reasons[2].equals("confirmed_alarm") && resolved.id == pending.id &&
                !resolved.uncertainRing, "resolved alarm replaces ambiguous notification");
        engine.reset();
        Entry handled = unknownRing();
        history.feedback(handled.id, Feedback.ACK);
        check(sample(500, 0, .85f, 0).actions.isEmpty(), "do not reopen acknowledged ring");
    }

    private void undeliveredRings() {
        for (Delivery delivery : new Delivery[]{Delivery.BLOCKED, Delivery.FAILED}) {
            engine.reset();
            Entry ring = unknownRing();
            history.delivery(ring.id, delivery);
            Entry bell = record(only(sample(500, 0, .8f, 0), Type.NEW, Kind.DOORBELL));
            check(bell.id != ring.id && !bell.uncertainRing, "blocked ring cannot swallow a bell");
            check(sample(750, 0, .8f, 0).actions.isEmpty(), "new bell still deduplicated");
            engine.reset();
            ring = unknownRing();
            history.delivery(ring.id, delivery);
            for (int t = 500; t <= 1000; t += 250) sample(t, 0, 0, .8f);
            Entry alarm = record(only(sample(1250, 0, 0, .8f), Type.NEW, Kind.ALARM));
            check(alarm.id != ring.id && !alarm.uncertainRing, "clear alarm can use its own channel");
            engine.reset();
            ring = unknownRing();
            history.delivery(ring.id, delivery);
            history.clear();
            check(sample(500, 0, .8f, 0).actions.isEmpty(), "cleared blocked ring stays cleared");
        }
    }

    private void personalClock() {
        sample(0,0,.20f,0);
        Frame match=engine.observe(250,new float[]{0,.20f,.60f},false,.20f,true,Kind.ALARM);
        Entry clock=record(only(match,Type.NEW,Kind.ALARM));
        check(!clock.uncertainRing, "known alarm wins over consecutive weak bell hints");
        check(sample(500,0,.20f,0).actions.isEmpty(),"personal alarm cannot seed next weak bell");
        record(only(sample(750,0,.20f,0),Type.NEW,Kind.DOORBELL));
        engine.reset();
        Entry unresolved=unknownRing();
        Frame known=engine.observe(500,new float[]{0,.96f,.6f},false,.96f,false,Kind.ALARM);
        Entry resolved=record(only(known,Type.UPDATE,Kind.ALARM));
        check(resolved.id==unresolved.id && !resolved.uncertainRing,"resolved in place, no visitor");
        engine.reset();
        Entry handled=unknownRing();
        history.feedback(handled.id,Feedback.ACK);
        check(engine.observe(500,new float[]{0,.25f,.6f},false,.25f,false,Kind.ALARM).actions.isEmpty(),
                "a personal match cannot reopen a confirmed ring");
        engine.reset();
        Frame separate=engine.observe(0,new float[]{.82f,.2f,.6f},false,.2f,false,Kind.ALARM);
        check(separate.actions.size()==2 && separate.actions.get(0).alert.kind==Kind.KNOCK &&
                separate.actions.get(1).alert.kind==Kind.ALARM,"an independent knock still alerts");
        engine.reset();
        policy.setEnabled(Kind.ALARM,false);
        sample(0,0,.20f,0);
        record(only(engine.observe(250,new float[]{0,.20f,.60f},false,.2f,false,Kind.ALARM),
                Type.NEW,Kind.DOORBELL));
        engine.reset();
        policy.setEnabled(Kind.ALARM,true);
        check(engine.observe(0,new float[]{0,0,Float.NaN},false,0,false,Kind.ALARM).actions.isEmpty(),
                "invalid personal score ignored");
    }

    private void evidenceBoundaries() {
        long prior=policy.evidenceRevision();
        policy.setQuiet(false);
        check(prior==policy.evidenceRevision(),"idempotent settings do not restart input");
        policy.setQuiet(true);
        sample(0,0,.2f,0);
        policy.setQuiet(false);
        check(prior!=policy.evidenceRevision(),"brief pause invalidates in-flight windows");
        check(sample(250,0,.2f,0).actions.isEmpty(),"paused evidence cannot complete a bell");
        Entry bell=record(only(sample(500,0,.2f,0),Type.NEW,Kind.DOORBELL));
        policy.setQuiet(true);
        policy.setQuiet(false);
        check(sample(750,0,.90f,0).actions.isEmpty() && history.find(bell.id)!=null,
                "pause preserves an existing visit and its feedback entry");
        engine.reset();
        policy.setQuiet(true);
        sample(0,0,.12f,0);
        sample(250,0,.12f,0);
        policy.setQuiet(false);
        check(!only(sample(500,0,0,.81f),Type.NEW,Kind.ALARM).alert.uncertainRing,
                "discard competing hints accumulated during pause");
        engine.reset();
        sample(0,0,.20f,0);
        policy.setEnabled(Kind.DOORBELL,false);
        sample(250,0,.20f,0);
        policy.setEnabled(Kind.DOORBELL,true);
        check(sample(500,0,.2f,0).actions.isEmpty(),"re-enabled bell needs fresh evidence");
        only(sample(750,0,.2f,0),Type.NEW,Kind.DOORBELL);
        engine.reset();
        sample(0,0,.20f,0);
        policy.setEnhanced(false);
        policy.setEnhanced(true);
        check(sample(250,0,.2f,0).actions.isEmpty(),"no bridging a feature change");
    }

    private void controls() {
        Frame both = sample(0, .8f, 0, .8f);
        check(both.actions.size() == 2, "alarm and knock coexist");
        Entry a = record(both.actions.get(0));
        Entry b = record(both.actions.get(1));
        check(a.id != b.id && a.kind == Kind.KNOCK && b.kind == Kind.ALARM, "independent event IDs");
        check(knock(0).reasons[0].equals("invalid_event"), "duplicate capture ignored");
        check(knock(-1).actions.isEmpty(), "invalid time ignored");
        engine.reset();
        policy.setQuiet(true);
        Frame paused = sample(0, .8f, .8f, .8f);
        check(paused.actions.isEmpty() && paused.reasons[2].equals("quiet_mode"), "pause blocks all actions");
        policy.setQuiet(false);
        policy.setEnabled(Kind.DOORBELL, false);
        Frame disabled = sample(1000, .8f, .8f, Float.NaN);
        only(disabled, Type.NEW, Kind.KNOCK);
        check(disabled.reasons[1].equals("disabled") && disabled.reasons[2].equals("invalid_event"),
                "disabled or invalid category cannot mask another");
        engine.reset();
        check(engine.record(disabled.actions.get(0), 200000, Delivery.REQUESTED) == null,
                "no stale action after a session reset");
        Frame paired = engine.observe(0, new float[]{.02f, 0, 0}, true, 0);
        check(paired.reasons[0].equals("impact_pair"), "paired impact path preserved");
        only(paired, Type.NEW, Kind.KNOCK);
        Frame later = knock(20000);
        check(engine.record(paired.actions.get(0), 200000, Delivery.REQUESTED) == null, "no late dispatch");
        only(later, Type.NEW, Kind.KNOCK);
    }

    public static void main(String[] args) {
        new EventEngineTest().visits();
        new EventEngineTest().waitingLimits();
        new EventEngineTest().ringResolution();
        new EventEngineTest().undeliveredRings();
        new EventEngineTest().controls();
        new EventEngineTest().personalClock();
        new EventEngineTest().evidenceBoundaries();
        System.out.println("Event engine tests passed: " + checks);
    }
}
