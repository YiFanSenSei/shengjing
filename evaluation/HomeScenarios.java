import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;
import org.shengjing.core.*;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Closed, synthetic exercises. Each branch runs the actual policy and task lifecycle. */
public final class HomeScenarios {
    private static final PrintWriter OUT = new PrintWriter(System.out,true,StandardCharsets.UTF_8);
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine events = new EventEngine(policy,history);
    private final SceneAdvisor scenes = new SceneAdvisor(history);
    private final RoutineMemory memory = new RoutineMemory();
    private final HomeAgent home = new HomeAgent(events,history,memory);
    private long now;
    private int requests;

    private HomeScenarios() {
        policy.setEnhanced(true);
        policy.setTemporal(true);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Unexpected household replay result");
    }

    private Plan draft(String text) {
        HomeRequest request = HomeRequest.parse(text);
        require(request.understood);
        Plan plan = home.draft(request.items);
        require(plan!=null && home.valid(plan));
        return plan;
    }

    private void sound(long at,Kind k) {
        now = at;
        require(home.tick(at));
        float[] scores = new float[3];
        scores[k.ordinal()] = .94f;
        var frame = events.observe(at,scores,false,scores[1]);
        scenes.evidence(at,k,scores[k.ordinal()]);
        for (var action : frame.actions) {
            var entry = events.record(action,1000000 + at,EventHistory.Delivery.REQUESTED);
            require(entry!=null);
            requests++;
            home.recorded(action,entry,at);
            scenes.recorded(action,entry,at);
        }
        scenes.current(now);
    }

    private Task task(Goal goal) {
        for (var t:home.tasks()) if (t.goal()==goal && t.active()) return t;
        throw new IllegalStateException("Missing goal");
    }

    private long answer(Goal goal,boolean yes) {
        Task t = task(goal);
        require(home.answer(t.id,t.event(),yes,++now));
        return t.id;
    }

    private void row(String key,String time,String event,String headline,String detail,Plan plan,String next) {
        var items = new StringJoiner("|");
        if (plan!=null) {
            for (var c:plan.add) items.add(HomeAgent.title(c.goal)+"/"+c.minutes+"/DRAFT");
        } else for (var t:home.tasks()) {
            items.add(HomeAgent.title(t.goal())+"/"+t.choice.minutes+"/"+t.state().name());
        }
        OUT.println(String.join("\t",key,time,event,headline,detail,items.toString(),
                Integer.toString(home.count()),Integer.toString(requests),
                Integer.toString(memory.count(Goal.DELIVERY)),next));
    }

    private void concurrent(Goal arrival) {
        String input="等家人半小时，等快递20分钟，留意厨房计时器15分钟";
        Plan p = draft(input);
        require(p.add.size()==3 && home.count()==0);
        row("a","开始前", "输入一句话","“"+input+"”","先核对三项计划。手机只听已有设备的响声，不会新设闹钟。",p,"确认并开始/a1");
        require(home.start(p,0));
        row("a1","第 0 秒","同时开始",home.focus(),"两项来访共用一条声音线索。厨房计时器响起时，单独提醒。",null,"模拟敲门/a2");
        sound(1000,Kind.KNOCK);
        require(requests==1 && home.candidates(task(Goal.FAMILY).event())==2);
        row("a2","第 1 秒","敲门","两件事，只提醒一次",home.focus(),null,"再响起闹钟/a3");
        sound(7000,Kind.ALARM);
        require(requests==2 && home.pending(true)!=null && home.pending(false)!=null);
        row("a3","第 7 秒","闹钟响起","先核对闹钟，门口记录仍在",home.focus(),null,"确认计时器已响/a4");
        answer(Goal.CLOCK,true);
        require(home.count()==2 && home.pending(false)!=null);
        row("a4","第 7 秒","已核对闹钟","刚才来的是谁？","敲门声无法说明来人身份。请模拟你亲自确认后的选择。",null,
                "家人到了/a5f|快递到了/a5d|都不是/a5n");
        answer(arrival==null?Goal.FAMILY:arrival,arrival!=null);
        require(home.count()==(arrival==null?2:1) && home.pending(false)==null);
        String suffix = arrival==null?"n":arrival==Goal.FAMILY?"f":"d";
        row("a5"+suffix,"第 7 秒","处理来访",home.latest().split(" · ")[1],
                arrival==null?"两项都继续等。没有把这次敲门当成到达。":"只结束你确认的那一项。另一件事仍在等新的声音。",
                null,"快进到第 20 分钟/a6"+suffix);
        now=1200000;
        require(home.tick(now) && !home.has(Goal.DELIVERY) && home.has(Goal.FAMILY)==(arrival!=Goal.FAMILY));
        row("a6"+suffix,"第 20 分钟","独立计时",home.count()==0?"本次等候已结束":"还在等家人",
                (arrival==Goal.DELIVERY?"快递已经确认过。":"快递等候已到时，不能推断快递来过。")+
                (home.count()>0?"家人的等候还有 10 分钟。":"没有自动续时。"),null,"");
    }

    private void proactive(boolean accept) {
        row("b","开始前","普通监听","没有事先安排等候","只模拟两次相隔 4 秒的声音，观察助手什么时候才会给建议。",null,"模拟敲门/b1");
        sound(1000,Kind.KNOCK);
        require(scenes.current(now)==null && requests==1);
        row("b1","第 1 秒","敲门","一条线索，暂不建议","已有普通敲门提醒。仅凭一次声音，助手不会替你开始任务。",null,"4 秒后按门铃/b2");
        sound(5000,Kind.DOORBELL);
        var tip=scenes.current(now);
        require(tip!=null && tip.type==SceneAdvisor.Type.DOOR && home.count()==0 && requests==1);
        row("b2","第 5 秒","又听到门铃",tip.title,tip.reason,null,"先看计划/b3|暂不需要/bx");
        if (accept) {
            Plan p=draft("留意门口");
            row("b3","第 5 秒","建议草稿","是否开始新的等候？","先前敲门和门铃只用于给出建议。打开草稿后，仍要你确认。",
                    p,"确认开始/b4|暂不需要/bx");
            require(scenes.current(now).id==tip.id && home.start(p,++now));
            require(home.pending(false)==null && home.count()==1);
            row("b4","第 5 秒","已确认","开始留意门口","之前的声音不会充当新任务的来访证据。",null,"模拟新一次敲门/b5");
            sound(22000,Kind.KNOCK);
            require(home.pending(false)!=null);
            row("b5","第 22 秒","新一次敲门","这次需要你核对",home.latest(),null,"");
        } else {
            require(scenes.dismiss(tip.id,now));
            row("bx","第 5 秒","已婉拒","这次不开始等候","10 分钟内不再给出同类建议。普通声音提醒仍然工作。",null,"再次敲门并按铃/by");
            sound(22000,Kind.KNOCK);
            sound(26000,Kind.DOORBELL);
            require(scenes.current(now)==null && home.count()==0 && requests==2);
            row("by","第 26 秒","再次听到两种声音","安静地尊重这次选择","新增一次普通敲门提醒，没有重复建议，也没有启动任务。",null,"");
        }
    }

    private void habits(boolean manual) {
        row("c","最初","输入「等快递」","还没有偏好记录",memory.explain(Goal.DELIVERY),draft("等快递"),
                "模拟首次完成并记住/c1");
        for (int i=1;i<=3;i++) {
            long at=i*60000L;
            Plan p=draft("等快递20分钟，别反复提醒");
            require(home.start(p,at));
            sound(at+1000,Kind.KNOCK);
            long id=answer(Goal.DELIVERY,true);
            require(home.remember(id,false));
            Plan next=draft("等快递");
            var choice=next.add.get(0);
            require(choice.learnedMode==(i==3) && choice.learnedTime==(i==3) && choice.minutes==(i==3?20:30));
            row("c"+i,"第 "+i+" 次","确认后主动记住",i==3?"下次建议 20 分钟，只提醒一次":"自动建议暂时不变",
                    memory.explain(Goal.DELIVERY),next,i==3?"采用建议/c4s|本次改为 45 分钟并允许补提醒/c4m":
                    "再完成一次并记住/c"+(i+1));
        }
        String suffix=manual?"m":"s";
        Plan p=draft(manual?"等快递45分钟，没看到再提醒我":"等快递");
        require(p.shared==(manual?Mode.RECHECK:Mode.ONCE) && home.start(p,++now));
        row("c4"+suffix,"新的一次","确认新计划",manual?"本次按手动选择执行":"本次采用习惯建议",HomeAgent.policy(p.shared)+"。",null,"模拟敲门，4 秒后又按铃/c5"+suffix);
        int initial=requests;
        sound(now+20000,Kind.KNOCK);
        sound(now+4000,Kind.DOORBELL);
        require(requests-initial==(manual?2:1) && memory.count(Goal.DELIVERY)==3);
        row("c5"+suffix,"新的一次","两种声音相隔 4 秒",manual?"本次补提醒一次":"本次没有补提醒",
                "这一轮共请求 "+(requests-initial)+" 次提醒。未再次选择记住，原有偏好不变。",null,"");
    }

    public static void main(String[] args) {
        for (Goal goal:new Goal[]{Goal.FAMILY,Goal.DELIVERY,null}) new HomeScenarios().concurrent(goal);
        for(boolean choice:new boolean[]{true,false}) {
            new HomeScenarios().proactive(choice);
            new HomeScenarios().habits(choice);
        }
    }
}
