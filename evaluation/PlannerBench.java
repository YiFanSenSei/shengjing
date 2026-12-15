package org.shengjing.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Replay synthetic planning fixtures through the production phone rules, never starting the returned plan. */
public final class PlannerBench {
    private static String goals(HomeAgent.Plan plan) {
        StringJoiner list=new StringJoiner(",");
        if (plan!=null) for (HomeAgent.Choice c:plan.add) list.add(c.goal.name());
        return list.toString();
    }

    private static String parameters(HomeAgent.Plan plan) {
        StringJoiner values=new StringJoiner(",");
        if (plan!=null) for (HomeAgent.Choice c:plan.add)
            values.add(c.goal.name()+":"+(c.requested.specifiedDuration ? c.minutes : 0)+":"+c.mode.name());
        return values.toString();
    }

    // Build actual advice, including two ambiguous rings, rather than trusting the test's scene label.
    private final Policy policy=new Policy();
    private final EventHistory history=new EventHistory();
    private final EventEngine events=new EventEngine(policy,history);
    private final SceneAdvisor scenes=new SceneAdvisor(history);
    private final HomeAgent home=new HomeAgent(events,history,new RoutineMemory());
    private long now;

    private void hear(Kind kind,long at,boolean uncertain) {
        now=at;
        home.tick(now);
        float[] scores=new float[3];
        scores[kind.ordinal()]=.95f;
        EventEngine.Frame frame=events.observe(now,scores,false,scores[1],uncertain);
        scenes.evidence(now,kind,.95f);
        for (EventEngine.Action action:frame.actions) {
            var entry=events.record(action,now,EventHistory.Delivery.REQUESTED);
            home.recorded(action,entry,now);
            scenes.recorded(action,entry,now);
        }
        scenes.current(now);
    }

    private String run(String[] row,boolean details) {
        policy.setEnhanced(true);
        policy.setTemporal(true);
        if (!row[0].isEmpty()) {
            List<Item> tasks=new ArrayList<>();
            // For a door-only cue, suppress repeat delivery: a repeat replaces the
            // original event and therefore invalidates the two-sound suggestion.
            for (String name:row[0].split(",")) {
                Goal goal=Goal.valueOf(name);
                Mode mode=goal!=Goal.CLOCK && row[1].equals("DOOR") ? Mode.ONCE : Mode.AUTO;
                tasks.add(new Item(goal,30,false,mode));
            }
            if (!home.start(home.draft(tasks),0)) throw new IllegalArgumentException("invalid fixture");
        }
        if (row[1].equals("CLOCK") || row[1].equals("UNCERTAIN")) {
            boolean uncertain=row[1].equals("UNCERTAIN");
            hear(Kind.ALARM,1000,uncertain);
            hear(Kind.ALARM,21000,uncertain);
        } else if (!row[1].equals("NONE")) {
            hear(Kind.KNOCK,4000,false);
            if (row[1].equals("BOTH")) hear(Kind.ALARM,12000,false);
            else hear(Kind.DOORBELL,8000,false);
        }
        String text=row[2];
        SceneAdvisor.Tip cue=scenes.current(now);
        long before=home.revision();
        HomeAgent.Plan local=SceneFollowUp.matches(text) ? new SceneFollowUp(home,cue,-1,now).plan
                : home.draft(HomeRequest.parse(text).missing(home.activeGoals()).items);
        List<Item> items=new ArrayList<>();
        if (!row[3].isEmpty()) for (String encoded:row[3].split(",")) {
            String[] value=encoded.split(":");
            int n=Integer.parseInt(value[1]);
            items.add(new Item(Goal.valueOf(value[0]),n==0 ? 30 : n,n>0,Mode.valueOf(value[2])));
        }
        HomeAgent.Plan checked=null;
        String block=PlanReview.issue(text);
        if (block.isEmpty()) {
            PlanReview consent=new PlanReview(home,cue,text,now);
            if (!consent.scene.equals(row[1]))
                throw new AssertionError("scene mismatch: "+row[1]+" for "+row[0]+" became "+consent.scene);
            checked=consent.review(home,cue,now,text,items);
        }
        if (home.revision()!=before) throw new AssertionError("review changed active tasks");
        StringJoiner detail=new StringJoiner("。");
        if (checked!=null) {
            for (HomeAgent.Choice c:checked.add) {
                detail.add(HomeAgent.title(c.goal)+" "+c.minutes+" 分钟"+(c.requested.specifiedDuration?"":"（本机默认）"));
            }
            if (checked.needsDoor) detail.add(HomeAgent.policy(checked.shared));
            detail.add("等待本人确认，尚未执行");
        } else if (!block.isEmpty()) detail.add(block);
        else if (!items.isEmpty()) detail.add("结果与原句、当前任务或声音线索不符，本机已拒绝");
        else detail.add("没有可采用的计划，可用本机按钮逐项安排");
        return goals(local)+"\t"+goals(checked)+"\t"+detail
                +(details ? "\t"+parameters(checked)+"\t"+parameters(local) : "");
    }

    public static void main(String[] args) throws Exception {
        boolean details=args.length==1 && args[0].equals("--details");
        try (var input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))) {
            for (String line;(line=input.readLine())!=null;)
                System.out.println(new PlannerBench().run(line.split("\t",-1),details));
        }
    }
}
