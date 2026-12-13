package org.shengjing.core;

import java.util.List;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;

/** A separate household, not a second capture stream. Owned by the exercise page. */
public final class HomePractice {
    private final Policy policy = new Policy();
    public final EventHistory history = new EventHistory();
    public final RoutineMemory memory = new RoutineMemory();
    public final HouseholdHabits habits = new HouseholdHabits();
    private final EventEngine events = new EventEngine(policy,history);
    public final HomeAgent home = new HomeAgent(events,history,memory);
    public final SceneAdvisor scenes = new SceneAdvisor(history);
    private long time;
    private int notices;
    private String last = "可以先模拟敲门，再模拟门铃。";
    public HomePractice() {
        policy.setEnhanced(true);
        policy.setTemporal(true);
    }

    public long now() { return time; }
    public int notices() { return notices; }
    public String last() { return last; }
    public boolean start(List<Item> choices) { return home.start(home.draft(choices),time); }

    /** Three explicitly simulated prior choices and one waiting task in an isolated household. */
    public boolean practiceRoutine() {
        if (home.count()!=0 || habits.enabled()) return false;
        var pair=HomeRequest.parse("等家人半小时，留意闹钟15分钟");
        var one=HomeRequest.parse("等家人半小时");
        if (!pair.understood || !one.understood) return false;
        var bundle=home.draft(pair.items);
        if (bundle==null || !start(one.items)) return false;
        habits.setEnabled(true);
        for (int i=0;i<3;i++) habits.record(bundle);
        last="模拟了 3 次一起等家人和听闹钟。这次只选了等家人。";
        return true;
    }

    public void hear(Kind kind) {
        time+=kind==Kind.ALARM ? 8000 : 4000;
        home.tick(time);
        float[] scores=new float[3];
        scores[kind.ordinal()]=.95f;
        EventEngine.Frame frame=events.observe(time,scores,false,scores[1]);
        scenes.evidence(time,kind,scores[kind.ordinal()]);
        last="第 "+time/1000+" 秒 · "+kind.title;
        record(frame);
    }

    /** Two independent door events, or one conflicting sound. Reuse real policy and history. */
    public boolean practiceReview(boolean visits) {
        if (time!=0 || !home.tasks().isEmpty()) return false;
        var plan=HomeRequest.parse("等快递20分钟，等家人半小时，留意闹钟15分钟");
        if (!plan.understood || !start(plan.items)) return false;
        if (visits) {
            hear(Kind.DOORBELL);
            advanceMinute();
            hear(Kind.KNOCK);
            last="门铃后一分钟又有人敲门。试着分别核对两条来访。";
        } else {
            time=1000;
            home.tick(time);
            last="第 1 秒 · 铃声待确认";
            record(events.observe(time,new float[]{0,.21f,.62f},false,.21f,true,null));
        }
        return true;
    }

    private void record(EventEngine.Frame frame) {
        if (frame.actions.isEmpty()) last+="，没有新提醒。";
        for (EventEngine.Action a:frame.actions) {
            EventHistory.Entry e=events.record(a,time,EventHistory.Delivery.REQUESTED);
            home.recorded(a,e,time);
            scenes.recorded(a,e,time);
            if (a.type!=EventEngine.Type.UPDATE) notices++;
            last+=a.type==EventEngine.Type.REPEAT ? "，补提醒一次。" :
                    a.type==EventEngine.Type.UPDATE ? "，更新判断。" : "，首次提醒。";
        }
        scenes.current(time);
    }

    public void advanceMinute() {
        time+=60000;
        home.tick(time);
        scenes.current(time);
        last="已快进一分钟。";
    }

    public void respond(long id,EventHistory.Feedback value) {
        history.feedback(id,value);
        home.tick(time);
    }
}
