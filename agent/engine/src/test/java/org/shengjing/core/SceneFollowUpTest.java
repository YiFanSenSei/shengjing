package org.shengjing.core;

import java.util.ArrayList;
import java.util.List;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.SceneAdvisor.Type;
import org.shengjing.core.VisitIntent.Mode;

public final class SceneFollowUpTest {
    private static int checks;
    private static void check(boolean ok,String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
    private static Item item(Goal goal) { return new Item(goal,30,false,Mode.AUTO); }

    private static void combined(int mask) {
        HomePractice p=new HomePractice();
        List<Item> items=new ArrayList<>();
        for (Goal g:Goal.values()) if ((mask & (1<<g.ordinal()))!=0) items.add(item(g));
        if (!items.isEmpty() && !p.start(items)) return; // Incompatible or too many ongoing tasks.
        p.hear(Kind.KNOCK);
        p.hear(Kind.ALARM);
        var cue=p.scenes.current(p.now());
        check(cue!=null && cue.type==Type.BOTH,"exercise must use independent real event decisions");
        long revision=p.home.revision();
        int before=p.home.count();
        boolean needDoor=p.home.doorCount()==0, needClock=!p.home.has(Goal.CLOCK);
        var snapshot=new SceneFollowUp(p.home,cue,-1,p.now());
        check(p.home.count()==before && p.home.revision()==revision,"preview is read only");
        check(snapshot.current(p.home,cue,-1,p.now()),"fresh context");
        if (before==HomeAgent.LIMIT || (!needDoor && !needClock)) {
            check(snapshot.plan==null && !snapshot.explanation.isEmpty(),"no duplicate or partial plan");
            return;
        }
        check(snapshot.plan!=null && snapshot.plan.needsDoor==needDoor &&
                snapshot.plan.needsClock==needClock,"only uncovered categories");
        check(snapshot.plan.add.size()==(needDoor?1:0)+(needClock?1:0),"only one item per channel");
        for (var choice:snapshot.plan.add) {
            check(choice.goal==Goal.VISIT || choice.goal==Goal.CLOCK,"no guessed visitor identity");
            check(!choice.requested.specifiedDuration && choice.requested.mode==Mode.AUTO,"no invented parameters");
        }
        check(p.home.start(snapshot.plan,p.now()),"manual confirmation");
        check(!snapshot.current(p.home,cue,-1,p.now()),"consumed proposal cannot be reused");
        check(p.home.doorCount()>0 && p.home.has(Goal.CLOCK),"coverage after confirmation");
        check(needDoor==(p.home.pending(false)==null) && needClock==(p.home.pending(true)==null),
                "new goals cannot absorb events that predate them");
    }

    public static void main(String[] args) {
        checks=0;
        for (String s:new String[]{PlanReview.FOLLOW,"留意刚才的声音","请帮我继续关注刚刚的动静！",
                "刚才的声音，帮我继续留意一下","替我留意一下方才的声音吧。"})
            check(SceneFollowUp.matches(s),"explicit reference");
        for (String s:new String[]{null,"","刚才的动静","不要继续留意刚才的动静","留意刚才的动静20分钟",
                "留意刚才的动静，顺便开门","留意刚才的声音和快递","看看刚才是谁","听一下刚才的声音",
                "留意刚才的声音\n联系家人"})
            check(!SceneFollowUp.matches(s),"no substring or guessed request");
        for (int mask=0;mask<(1<<Goal.values().length);mask++) combined(mask);
        HomePractice p=new HomePractice();
        check(new SceneFollowUp(p.home,null,-1,0).plan==null,"without evidence");
        p.hear(Kind.KNOCK);p.hear(Kind.DOORBELL);
        var door=p.scenes.current(p.now());
        var snapshot=new SceneFollowUp(p.home,door,-1,p.now());
        check(snapshot.plan.needsDoor && !snapshot.plan.needsClock,"door evidence");
        check(new SceneFollowUp(p.home,door,71,p.now()).plan==null,"other wait covers door");
        check(!snapshot.current(p.home,door,71,p.now()),"new wait invalidates the draft");
        check(!snapshot.current(new HomePractice().home,door,-1,p.now()),"separate exercise");
        check(!snapshot.current(p.home,door,-1,p.now()-1),"no backwards time");
        p.hear(Kind.ALARM);
        var both=p.scenes.current(p.now());
        check(both.type==Type.BOTH && !snapshot.current(p.home,both,-1,p.now()),"new cue");
        snapshot=new SceneFollowUp(p.home,both,71,p.now());
        check(!snapshot.plan.needsDoor && snapshot.plan.needsClock,"separate visit only adds clock");
        check(!snapshot.current(p.home,both,72,p.now()),"replaced visit");
        p.advanceMinute();
        check(!snapshot.current(p.home,p.scenes.current(p.now()),71,p.now()),"expired cue");
        System.out.println("Local scene follow-up checks passed: "+checks);
    }
}
