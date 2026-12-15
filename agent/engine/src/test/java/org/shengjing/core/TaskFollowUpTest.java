package org.shengjing.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;
import static org.shengjing.core.HomeRequest.Goal.*;

/** Deterministic conversational checks with actual waits, deadlines, feedback and memory. */
public final class TaskFollowUpTest {
    private static int checks;
    private static void check(boolean condition,String reason) {
        checks++;
        if (!condition) throw new AssertionError(reason);
    }
    private static Item item(Goal goal) { return new Item(goal,30,false,Mode.AUTO); }
    private static HomePractice start(Goal... goals) {
        HomePractice p=new HomePractice();
        List<Item> entries=new ArrayList<>();
        for (Goal g:goals) entries.add(item(g));
        check(p.start(entries),"seed");
        return p;
    }

    private static void repeatedGoal() {
        HomePractice p=start(FAMILY);
        HomeAgent agent=p.home;
        Task original=agent.tasks().get(0);
        long end=original.endsAt();
        p.advanceMinute();
        for (String text:new String[]{"等家人和快递","等家人，等快递","等家人，等快递二十分钟","等家人，快递来了只提醒一次"}) {
            HomeRequest delta=HomeRequest.parse(text).missing(agent.activeGoals());
            check(delta.understood && delta.items.size()==1 && delta.items.get(0).goal==DELIVERY,text);
            PlanReview review=new PlanReview(agent,null,text,p.now());
            check(review.review(agent,null,p.now(),text,delta.items)!=null,"delta accepted "+text);
            check(review.review(agent,null,p.now(),text,Collections.singletonList(item(GUEST)))==null,"wrong target");
            check(review.review(agent,null,p.now(),text,Arrays.asList(item(FAMILY),item(DELIVERY)))==null,"duplicate");
        }
        for (String text:new String[]{"等家人","等家人半小时，等快递","等家人，别反复提醒，等快递","留意门口"}) {
            check(!HomeRequest.parse(text).missing(agent.activeGoals()).understood,text);
        }
        check(agent.count()==1 && original.endsAt()==end,"preview has no effect");
        check(p.start(HomeRequest.parse("等家人和快递").missing(agent.activeGoals()).items),"add missing");
        check(agent.count()==2 && agent.tasks().get(0)==original && original.endsAt()==end &&
                agent.tasks().get(1).endsAt()==end+60000,"old task not restarted");
    }

    private static void exactAndAmbiguous() {
        HomePractice p=start(FAMILY,DELIVERY,CLOCK);
        HomeAgent agent=p.home;
        Task family=agent.tasks().get(0), courier=agent.tasks().get(1), clock=agent.tasks().get(2);
        long old=family.endsAt();
        p.advanceMinute();
        for (String text:new String[]{"请把家人的等候延长二十分钟","帮我多等女儿20分钟","家人再等２０分钟。",
                "延长家人的等候时间20分钟","家人，再等二十分钟","再等家人二十分钟"}) {
            TaskFollowUp c=TaskFollowUp.parse(agent,text);
            check(c!=null && c.candidates.equals(Collections.singletonList(family)),text);
            check(c.preview(agent,courier,p.now())==null,text+" wrong person");
            HomeAgent.Adjustment a=c.preview(agent,family,p.now());
            check(a!=null && a.endsAt==old+20*60_000 && a.remaining(p.now())==49,text+" fixed deadline");
        }
        check(agent.tasks().get(0).endsAt()==old && agent.count()==3,"not yet accepted");
        check(TaskFollowUp.parse(agent,"再等十分钟").candidates.size()==3,"no target");
        TaskFollowUp c=TaskFollowUp.parse(agent,"再等她二十分钟");
        check(c.candidates.equals(Arrays.asList(family,courier)),"no gender guess");
        check(c.preview(agent,clock,p.now())==null,"not the clock");
        HomeAgent.Adjustment a=c.preview(agent,family,p.now());
        check(agent.apply(a,p.now()) && !agent.apply(a,p.now()),"at most once");
        check(c.preview(agent,courier,p.now())==null,"no second choice after applying");
        check(courier.endsAt()==old && clock.endsAt()==old && family.totalMinutes()==50,"unrelated deadlines");
        TaskFollowUp less=TaskFollowUp.parse(agent,"把闹钟缩短一刻钟");
        check(agent.apply(less.preview(agent,clock,p.now()),p.now()) && clock.totalMinutes()==15,"specific clock");
        TaskFollowUp once=TaskFollowUp.parse(agent,"把快递改成只提醒一次");
        check(agent.apply(once.preview(agent,courier,p.now()),p.now()),"explicit reminder");
        check(courier.mode()==Mode.ONCE && family.mode()==Mode.AUTO && courier.endsAt()==old,"mode and time");
        TaskFollowUp auto=TaskFollowUp.parse(agent,"快递改为自动安排");
        check(agent.apply(auto.preview(agent,courier,p.now()),p.now()) && courier.mode()==Mode.AUTO,"mode override");
        check(!p.memory.hasMemory(),"not a learning event");
    }

    private static void protectAgainstChangedTasks() {
        HomePractice p=start(FAMILY,CLOCK);
        HomeAgent agent=p.home;
        Task original=agent.tasks().get(0);
        Task clock=agent.tasks().get(1);
        for (String text:new String[]{"再等她一会儿","再等妈妈一会","家人再加几分钟","多等她几分钟","把家人的等候延长一点儿"}) {
            TaskFollowUp c=TaskFollowUp.parse(agent,text);
            check(c.needsTime() && c.candidates.equals(Collections.singletonList(original)),text);
            check(!PlanReview.issue(text).isEmpty(),"ambiguous durations stay local");
            check(c.preview(agent,original,p.now())==null && c.preview(agent,clock,p.now(),10)==null,
                    "no guessed time or wrong task");
            check(c.preview(agent,original,p.now(),5).deltaMinutes==5,"specific positive answer");
            for (int answer:new int[]{-1,0,91,121,Integer.MAX_VALUE})
                check(c.preview(agent,original,p.now(),answer)==null,"invalid answer");
        }
        TaskFollowUp shorter=TaskFollowUp.parse(agent,"闹钟缩短一些");
        check(shorter.preview(agent,clock,p.now(),10).deltaMinutes==-10,"negative sign retained");
        check(shorter.preview(agent,clock,p.now(),30)==null,"cannot eliminate a task");
        TaskFollowUp pronoun=TaskFollowUp.parse(agent,"再等她半小时");
        check(pronoun.preview(agent,original,p.now(),5)==null,"precise instruction cannot be rebound");
        check(pronoun.candidates.equals(Collections.singletonList(original)),"one visit");
        check(pronoun.preview(start(FAMILY).home,original,p.now())==null,"cross session");
        HomeAgent.Adjustment old=pronoun.preview(agent,original,p.now());
        p.hear(Policy.Kind.KNOCK);
        check(shorter.preview(agent,clock,p.now(),10)==null,"stale time choice after event");
        check(!agent.apply(old,p.now()) && pronoun.preview(agent,original,p.now())==null,"state changed");
        long event=original.event();
        TaskFollowUp after=TaskFollowUp.parse(agent,"家人再等十分钟");
        check(agent.apply(after.preview(agent,original,p.now()),p.now()),"after new review");
        check(event>0 && original.accepts(event) && agent.needsReview(),"not an acknowledgement");
        TaskFollowUp stale=TaskFollowUp.parse(agent,"再等她十分钟");
        check(agent.stop(original.id,p.now()) && p.start(Collections.singletonList(item(FAMILY))),"same label again");
        check(stale.preview(agent,original,p.now())==null &&
                stale.preview(agent,agent.tasks().get(2),p.now())==null,"no retargeting");
    }

    private static void refusals() {
        HomePractice p=start(FAMILY,DELIVERY,CLOCK);
        HomeAgent agent=p.home;
        for (String s:new String[]{"等快递，延长家人十分钟","别再等她二十分钟","再等她20分钟后提醒我",
                "再等她二十分钟？","再等她二十分钟再加五分钟","再等她一百二十一分钟","再等她0分钟","再等半小时并开门",
                "等家人和快递延长十分钟","再等姐姐和妹妹10分钟","延长家人的等候时间","把客人延长十分钟","把闹钟改成只提醒一次",
                "再等她五分钟，帮我设闹钟","缩短快递10分钟再发消息","再等张女士半小时","再等她五分钟或者十分钟",
                "再等她一会儿并开门","别再等她一会","再等她十分钟或几分钟","再等她和他一会","再等她一会儿？",
                "同时调整两项","不用再等家人","改为每天","把她推迟半小时","帮我延长家人十分钟并取消外卖"}) {
            TaskFollowUp c=TaskFollowUp.parse(agent,s);
            check(c!=null && c.candidates.isEmpty(),s);
            check(!PlanReview.issue(s).isEmpty(),"local only "+s);
        }
        Task task=agent.tasks().get(0);
        for (String s:new String[]{"家人延长91分钟","家人少等三十分钟","家人改为自动安排"}) {
            TaskFollowUp c=TaskFollowUp.parse(agent,s);
            check(c.preview(agent,task,p.now())==null,"bounds or no effect "+s);
        }
        check(TaskFollowUp.parse(new HomePractice().home,"再等他十分钟").candidates.isEmpty(),"empty waits");
        check(TaskFollowUp.parse(agent,"等家人和快递")==null,"ordinary request");
        check(TaskFollowUp.parse(agent,PlanReview.FOLLOW)==null,"sound request");
        check(!PlanReview.issue("再等她二十分钟").isEmpty(),"pronoun stays local");
        check(agent.count()==3 && task.totalMinutes()==30 && task.mode()==Mode.AUTO,"unchanged");
    }

    private static void explicitChoiceAndSlowReview() {
        HomePractice p=new HomePractice();
        HomeAgent a=p.home;
        for (int i=0;i<3;i++) p.memory.learn(DELIVERY,15,false);
        Item normal=item(DELIVERY);
        HomeAgent.Choice suggested=a.draft(Collections.singletonList(normal)).add.get(0);
        check(suggested.learnedMode && suggested.mode==Mode.ONCE && suggested.minutes==15,"habit");
        Item explicit=normal.withMode(Mode.AUTO);
        HomeAgent.Choice choice=a.draft(Collections.singletonList(explicit)).add.get(0);
        check(choice.learnedTime && !choice.learnedMode && choice.mode==Mode.AUTO,"manual auto overrides habit");
        HomeAgent.Choice edited=a.draft(Collections.singletonList(explicit.withMinutes(40))).add.get(0);
        check(edited.minutes==40 && !edited.learnedMode && edited.mode==Mode.AUTO,"edit preserves explicit auto");
        check(p.memory.mode(DELIVERY)==Mode.ONCE,"no history corruption");
        String s="等快递";
        PlanReview review=new PlanReview(a,null,s,p.now());
        p.advanceMinute();
        check(!review.current(a,null,p.now()) && review.unchanged(a,null,p.now()),"draft still reviewable");
        check(review.review(a,null,p.now(),s,Collections.singletonList(normal))==null,"late callback forbidden");
        check(p.start(Collections.singletonList(item(FAMILY))) && !review.unchanged(a,null,p.now()),"old draft gone");
    }

    private static void askWhereTimeBelongs() {
        List<Goal> none=Collections.emptyList();
        for (String s:new String[]{"等家人和快递20分钟","请帮我等家人跟快递二十分钟","等家人、快递２０分钟。"}) {
            check(!HomeRequest.parse(s).understood,"must ask "+s);
            HomeRequest.TimeQuestion q=HomeRequest.timeQuestion(s,none);
            check(q!=null && q.first==FAMILY && q.second==DELIVERY && q.minutes==20,s);
            for (int mask=1;mask<=3;mask++) {
                List<Item> items=q.assign((mask&1)!=0,(mask&2)!=0);
                for (int i=0;i<2;i++) {
                    boolean selected=(mask&(1<<i))!=0;
                    check(items.get(i).specifiedDuration==selected && items.get(i).minutes==(selected ? 20 : 30),"time selection");
                }
            }
            check(HomeRequest.timeQuestion(s,Collections.singletonList(FAMILY))==null,"active duration may not change");
        }
        for (String s:new String[]{"等家人和快递二十分钟后","等家人和快递二十分钟，开门","别等家人和快递十分钟",
                "等家人和快递十分钟再等五分钟","等家人和快递121分钟","等家人和外卖和客人十分钟",
                "等家人和家人十分钟","等朋友和邻居十分钟","等家人和门口十分钟","等家人半小时，等快递十分钟",
                "等家人和快递二十分钟？","等家人和快递，提醒我一次","等家人和快递二十分钟或半小时"}) {
            check(HomeRequest.timeQuestion(s,none)==null,"not a safe time-only question "+s);
        }
        check(HomeRequest.parse("帮我补上快递").items.get(0).goal==DELIVERY,"add courier");
        check(HomeRequest.parse("再加上厨房的计时器十五分钟").items.get(0).goal==CLOCK,"add clock");
        check(!HomeRequest.parse("补上快递并开门").understood,"never partially add");
    }

    public static void main(String[] args) {
        repeatedGoal();
        exactAndAmbiguous();
        protectAgainstChangedTasks();
        refusals();
        explicitChoiceAndSlowReview();
        askWhereTimeBelongs();
        System.out.println("Task follow-up checks passed: "+checks);
    }
}
