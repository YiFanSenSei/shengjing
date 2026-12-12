package org.shengjing.core;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.SceneAdvisor.Tip;
import org.shengjing.core.SceneAdvisor.Type;
import org.shengjing.core.VisitIntent.Mode;

/** One explicit local reference to recent events. Never stores typed text or starts a task. */
public final class SceneFollowUp {
    private static final String VERB="(?:请)?(?:帮我|替我)?(?:继续|再)?(?:留意|关注)(?:一下)?";
    private static final String SOUND="(?:刚才|刚刚|方才)(?:的)?(?:动静|声音)";
    private static final Pattern EXACT=Pattern.compile("(?:"+VERB+SOUND+"|"+SOUND+",?"+VERB+")(?:吧)?[。!]?");

    /** Whole phrases only. Never drop another request, a duration, a negation or an unknown suffix. */
    public static boolean matches(String text) {
        return text!=null && text.length()<=160 && EXACT.matcher(
                Normalizer.normalize(text,Normalizer.Form.NFKC).replaceAll("\\p{Zs}","")).matches();
    }

    private final HomeAgent owner;
    private final long revision, at, visit;
    private final Tip cue;
    public final HomeAgent.Plan plan;
    public final String explanation;

    /** Snapshot at the start of typing. A separate visit assistant can already cover the door. */
    public SceneFollowUp(HomeAgent owner,Tip cue,long visit,long now) {
        this.owner=owner;
        this.cue=cue;
        this.visit=visit;
        revision=owner.revision();
        at=now;
        if (cue==null || cue.type==Type.UNCERTAIN) {
            plan=null;
            explanation=cue==null ? "没有可用的近期线索，可能已过期。请直接说要留意门口还是闹钟。" :
                    "刚才的铃声还没分清。请直接选门口或闹钟。";
            return;
        }
        boolean door=cue.type!=Type.CLOCK, clock=cue.type!=Type.DOOR;
        boolean keepDoor=door && (owner.doorCount()>0 || visit>=0);
        boolean keepClock=clock && owner.has(Goal.CLOCK);
        List<Item> add=new ArrayList<>();
        if (door && !keepDoor) add.add(new Item(Goal.VISIT,30,false,Mode.AUTO));
        if (clock && !keepClock) add.add(new Item(Goal.CLOCK,30,false,Mode.AUTO));
        plan=owner.draft(add);
        if (add.isEmpty()) explanation="刚才的声音已在留意中，没有重复添加，也没有延长时间。";
        else if (plan==null) explanation="任务已满或目标冲突，请先查看现有任务。";
        else if (keepDoor) explanation="已经在留意门口，只需新增闹钟。原来的等候时间不变。";
        else if (keepClock) explanation="已经在留意闹钟，只需新增门口。原来的等候时间不变。";
        else explanation=cue.reason;
    }

    public boolean current(HomeAgent agent,Tip latest,long waiting,long now) {
        return agent==owner && owner.revision()==revision && cue==latest && waiting==visit &&
                now>=at && now-at<60_000 && (plan==null || owner.valid(plan));
    }

    public long tipId() { return cue==null ? -1 : cue.id; }
}
