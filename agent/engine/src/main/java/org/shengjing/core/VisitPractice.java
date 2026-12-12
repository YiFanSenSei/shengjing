package org.shengjing.core;

import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Deterministic preview. This instance owns its policy and history and has no I/O. */
public final class VisitPractice {
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine events = new EventEngine(policy,history);
    private final VisitAgent coach;
    private final VisitAgent.Plan plan;
    private int step;
    private long now;
    private String summary = "试一试，看看同一串声音会怎样提醒。";

    public VisitPractice(VisitAgent.Plan preview, String memory, Policy settings) {
        plan = preview;
        policy.setScene(settings.getScene());
        for (Kind k : Kind.values()) {
            policy.setEnabled(k,settings.isEnabled(k));
            if (k != Kind.ALARM)
                policy.setLessFrequent(policy.getScene(),k,settings.isLessFrequent(policy.getScene(),k));
        }
        coach = new VisitAgent(events,history,VisitPreferences.decode(memory));
        if (!coach.start(plan,0)) throw new IllegalArgumentException("Outdated plan");
    }

    public String summary() { return summary; }
    public int step() { return step; }
    public VisitAgent coach() { return coach; }

    public String next() {
        return switch (step) {
            case 0 -> "模拟敲门";
            case 1 -> "4 秒后再敲门";
            case 2 -> "再过 4 秒按门铃";
            case 3 -> "模拟闹钟响起";
            default -> "结束演练";
        };
    }

    public void advance() {
        if (step >= 4) return;
        Kind kind = step < 2 ? Kind.KNOCK : step == 2 ? Kind.DOORBELL : Kind.ALARM;
        now = new long[]{1000,5000,9000,16000}[step++];
        float[] scores = new float[3];
        scores[kind.ordinal()] = .93f;
        EventEngine.Frame frame = events.observe(now,scores,false,0);
        String prefix = "第 " + now/1000 + " 秒 · " + kind.title + "\n";
        if (frame.actions.isEmpty()) {
            String reason;
            if (!policy.isEnabled(kind)) reason = "这个类别已关闭。";
            else if (coach.seen()) reason = "已经点过“已看到”，同一次来访不再补提醒。";
            else if (coach.repeats() > 0) reason = "已经补过一次，不再打扰。";
            else if (plan.effective == Mode.ONCE) reason = "本次选择同一来访只提醒一次。";
            else if (policy.isLessFrequent(policy.getScene(),kind) ||
                    policy.isLessFrequent(policy.getScene(),Kind.KNOCK)) reason = "当前偏好要求减少重复提醒。";
            else reason = "同一种来访声间隔太短，再等等。";
            summary = prefix + "不补提醒。" + reason;
            return;
        }
        for (EventEngine.Action a : frame.actions) {
            Entry e = events.record(a,now,Delivery.REQUESTED);
            coach.recorded(a,e,now);
            summary = prefix + (kind == Kind.ALARM ? "闹钟会独立提醒。它不会结束等候。" :
                    a.type == EventEngine.Type.REPEAT ? "又听到了来访声，会补提醒一次。" :
                    "会发出首次来访提醒。");
        }
    }

    public void acknowledge() {
        Entry e = history.feedback(coach.linkedId(),EventHistory.Feedback.ACK);
        if (e != null) {
            coach.feedback(e,now);
            summary = "模拟已看到。后续不再补提醒，仍需你确认来访者是否到了。";
        }
    }
}
