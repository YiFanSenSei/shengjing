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

    private static String run(String[] row) {
        HomePractice p=new HomePractice();
        if (!row[0].isEmpty()) {
            List<Item> tasks=new ArrayList<>();
            for (String name:row[0].split(",")) tasks.add(new Item(Goal.valueOf(name),30,false,Mode.AUTO));
            if (!p.start(tasks)) throw new IllegalArgumentException("invalid fixture");
        }
        if (!row[1].equals("NONE")) {
            p.hear(Kind.KNOCK);
            p.hear(row[1].equals("BOTH") ? Kind.ALARM : Kind.DOORBELL);
        }
        long now=p.now();
        String text=row[2];
        HomeAgent.Plan local=p.home.draft(HomeRequest.parse(text).items);
        SceneAdvisor.Tip cue=p.scenes.current(now);
        List<Item> items=new ArrayList<>();
        if (!row[3].isEmpty()) for (String encoded:row[3].split(",")) {
            String[] value=encoded.split(":");
            int n=Integer.parseInt(value[1]);
            items.add(new Item(Goal.valueOf(value[0]),n==0 ? 30 : n,n>0,Mode.valueOf(value[2])));
        }
        HomeAgent.Plan checked=null;
        String block=PlanReview.issue(text);
        if (block.isEmpty()) {
            PlanReview consent=new PlanReview(p.home,cue,text,now);
            if (!consent.scene.equals(row[1])) throw new AssertionError("scene mismatch");
            checked=consent.review(p.home,cue,now,text,items);
        }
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
        return goals(local)+"\t"+goals(checked)+"\t"+detail;
    }

    public static void main(String[] args) throws Exception {
        try (var input=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))) {
            for (String line;(line=input.readLine())!=null;) System.out.println(run(line.split("\t",-1)));
        }
    }
}
