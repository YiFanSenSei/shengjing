package org.shengjing.core;

import java.util.List;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;

/** A separate household, not a second capture stream. Owned by the exercise page. */
public final class HomePractice {
    private final Policy policy = new Policy();
    public final EventHistory history = new EventHistory();
    public final RoutineMemory memory = new RoutineMemory();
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

    public void hear(Kind kind) {
        time+=kind==Kind.ALARM ? 8000 : 4000;
        home.tick(time);
        float[] scores=new float[3];
        scores[kind.ordinal()]=.95f;
        EventEngine.Frame frame=events.observe(time,scores,false,scores[1]);
        scenes.evidence(time,kind,scores[kind.ordinal()]);
        last="第 "+time/1000+" 秒 · "+kind.title;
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
