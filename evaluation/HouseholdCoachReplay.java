import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.shengjing.core.EventEngine;
import org.shengjing.core.EventHistory;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeAgent.Adjustment;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomePractice;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HouseholdHabits;
import org.shengjing.core.HouseholdHabits.Suggestion;
import org.shengjing.core.Policy;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.RoutineMemory;
import org.shengjing.core.SceneAdvisor;
import org.shengjing.core.SceneAdvisor.Tip;
import org.shengjing.core.SceneAdvisor.Type;
import org.shengjing.core.VisitIntent.Mode;

/** Scripted decisions and frame scores only. No network, wall clock, files, or real user data. */
public final class HouseholdCoachReplay {
    private static final PrintWriter OUT=new PrintWriter(System.out,true,StandardCharsets.UTF_8);
    private static final String FAMILY="等家人半小时", PARCEL="等快递20分钟", TIMER="留意闹钟15分钟";
    private static final String A=FAMILY+"，"+TIMER, B=PARCEL+"，"+TIMER;
    private HouseholdHabits habits=new HouseholdHabits();
    private final Score combinations=new Score(), cues=new Score();

    private static final class Score {
        private int expected, hits, withheld, quiet;

        void record(boolean wanted,boolean correct,String label) {
            if (wanted) {
                expected++;
                if (correct) hits++;
            } else {
                withheld++;
                if (correct) quiet++;
            }
            if (!correct) OUT.println((wanted ? "建议缺失或内容不符 · " : "应该保持安静 · ")+label);
        }

        boolean report(String name) {
            OUT.printf("%s命中 %d/%d，应沉默且沉默 %d/%d%n",name,hits,expected,quiet,withheld);
            return hits==expected && quiet==withheld;
        }
    }

    private static void check(boolean ok,String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static Plan draft(HomeAgent home,String text) {
        HomeRequest request=HomeRequest.parse(text);
        check(request.understood,"无法解析合成输入 "+text);
        Plan plan=home.draft(request.items);
        check(plan!=null,"无法生成草稿 "+text);
        return plan;
    }

    // A synthetic fresh session for each deliberate choice. Never feed practice or suggested starts back.
    private void choose(String text,boolean stored) {
        EventHistory history=new EventHistory();
        HomeAgent home=new HomeAgent(new EventEngine(new Policy(),history),history,new RoutineMemory());
        Plan plan=draft(home,text);
        check(home.start(plan,0) && habits.record(plan)==stored,"用户确认后才记录符合条件的组合");
        check(home.tick(120*60000L) && home.count()==0 && history.snapshot().isEmpty(),"独立计时无额外提醒");
    }

    private Suggestion expect(HomePractice p,String expected,String label) {
        HomeAgent home=p.home;
        String saved=habits.encode();
        long revision=home.revision(), sequence=p.history.sequence();
        int notices=p.notices();
        Suggestion suggestion=habits.suggest(home);
        check(home.revision()==revision && p.history.sequence()==sequence && p.notices()==notices &&
                habits.encode().equals(saved) && !p.memory.hasMemory(),"只读建议产生了副作用 "+label);
        if (expected==null) combinations.record(false,suggestion==null,label);
        else {
            check(suggestion!=null,"缺少有效组合建议 "+label);
            var wanted=draft(home,expected).add;
            var actual=suggestion.plan.add;
            boolean exact=suggestion.current(home) && actual.size()==wanted.size() &&
                    wanted.stream().allMatch(w->actual.stream().anyMatch(
                            a->a.goal==w.goal && a.minutes==w.minutes && a.mode==w.mode));
            combinations.record(true,exact,label);
        }
        return suggestion;
    }

    private Tip scene(Tip tip,Type expected,String label) {
        cues.record(expected!=null,(tip==null ? null : tip.type)==expected,label);
        return tip;
    }

    private void learn() {
        HomePractice idle=new HomePractice();
        choose(A,false);
        expect(idle,null,"关闭学习");
        habits.setEnabled(true);
        choose(FAMILY,false);
        choose(B,true);
        expect(idle,null,"一次快递组合");
        choose(A,true);
        expect(idle,null,"换为家人组合");
        choose(TIMER+"，"+FAMILY,true);
        expect(idle,null,"两次同组合");
        choose(A,true);
        habits=HouseholdHabits.decode(habits.encode());
        Suggestion proposal=expect(idle,A,"三次确认后从本机恢复");
        check(proposal.support==3 && proposal.total==4 && idle.home.count()==0,"次数真实且未自动执行");
        OUT.println("01  4 次组合选择中，3 次等家人并留意闹钟。恢复后建议保留两项原时长。");
    }

    private void adapt() {
        HomePractice p=new HomePractice();
        HomeAgent home=p.home;
        Suggestion proposal=expect(p,A,"确认前");
        String original=habits.encode();
        check(home.start(proposal.plan,p.now()) && !proposal.current(home),"确认一次后旧建议失效");
        Task family=home.tasks().stream().filter(t->t.goal()==Goal.FAMILY).findFirst().orElseThrow();
        Task timer=home.tasks().stream().filter(Task::clock).findFirst().orElseThrow();
        Adjustment edit=home.adjust(family,-10,Mode.ONCE,p.now());
        check(edit!=null && family.totalMinutes()==30 && home.apply(edit,p.now()) && !home.apply(edit,p.now()) &&
                family.totalMinutes()==20 && home.shared()==Mode.ONCE && timer.totalMinutes()==15,"单项手动调整");
        expect(p,null,"两项都在进行");
        p.hear(Kind.KNOCK);
        scene(p.scenes.current(p.now()),null,"一次敲门");
        p.hear(Kind.DOORBELL);
        scene(p.scenes.current(p.now()),Type.DOOR,"同一来访后续门铃");
        check(p.notices()==1 && home.pending(false)==family,"只提醒一次");
        p.hear(Kind.ALARM);
        scene(p.scenes.current(p.now()),Type.BOTH,"闹钟与门口同时待核对");
        expect(p,null,"有待确认提醒");
        long bell=timer.event(), door=family.event();
        check(bell>0 && door>0 && bell!=door && home.answer(family.id,door,true,p.now()) &&
                home.pending(true)==timer && timer.event()==bell,"确认家人时保留闹钟");
        check(home.answer(timer.id,bell,false,p.now()) && home.count()==1 && timer.active(),"闹钟不符合，继续留意");
        expect(p,null,"不能在本轮重启已完成的家人任务");
        check(p.notices()==2 && p.history.snapshot().size()==2 && habits.encode().equals(original),
                "接纳建议和演练均不能强化习惯");
        OUT.println("02  等家人缩短 10 分钟，来访只提醒一次。3 次声音产生 2 条提醒，确认家人后闹钟继续。");
    }

    private void partial() {
        HomePractice p=new HomePractice();
        HomeAgent home=p.home;
        check(home.start(draft(home,"等家人5分钟"),p.now()),"部分任务开始");
        Task original=home.tasks().get(0);
        Suggestion missing=expect(p,TIMER,"只补闹钟");
        check(home.apply(home.adjust(original,5,Mode.AUTO,p.now()),p.now()) && !missing.current(home) &&
                !home.start(missing.plan,p.now()),"修改令旧草稿失效");
        Suggestion fresh=expect(p,TIMER,"重新核对后仍只补闹钟");
        check(home.start(fresh.plan,p.now()) && original.endsAt()==600000 && home.count()==2,"保留原任务截止时间");
        check(home.stop(original.id,p.now()),"主动停止家人任务");
        expect(p,null,"本轮不再补上已停止的任务");
        HomePractice urgent=new HomePractice();
        check(urgent.home.start(draft(urgent.home,"等家人2分钟"),urgent.now()),"临期样例");
        urgent.advanceMinute();
        check(urgent.home.guidance().step==HomeAgent.Step.EXTEND,"优先处理临期任务");
        expect(urgent,null,"临期时不打断");
        OUT.println("03  只补缺少的闹钟，不延长已有等候。旧草稿失效，已停止和临期任务不受打扰。");
    }

    private void decline() {
        HomePractice p=new HomePractice();
        p.hear(Kind.KNOCK);
        p.hear(Kind.DOORBELL);
        Tip offer=scene(p.scenes.current(p.now()),Type.DOOR,"门口有动静");
        check(offer!=null && p.scenes.dismiss(offer.id,p.now()),"拒绝门口建议");
        p.advanceMinute();
        p.hear(Kind.KNOCK);
        p.hear(Kind.DOORBELL);
        scene(p.scenes.current(p.now()),null,"拒绝后同类建议静默");
        check(p.notices()==2 && p.home.count()==0 && p.history.snapshot().size()==2,"普通提醒仍可用");
        OUT.println("04  婉拒门口建议后，再次来访仍有普通提醒，未启动任务或重复建议。");
    }

    private void independent() {
        EventHistory history=new EventHistory();
        EventEngine events=new EventEngine(new Policy(),history);
        SceneAdvisor advisor=new SceneAdvisor(history);
        long first=-1;
        for (long at:new long[]{1000,31000}) {
            float[] scores=new float[Kind.values().length];
            scores[Kind.KNOCK.ordinal()]=.95f;
            var actions=events.observe(at,scores,false,0).actions;
            check(actions.size()==1,"独立敲门事件");
            var action=actions.get(0);
            var entry=events.record(action,at,EventHistory.Delivery.REQUESTED);
            if (first<0) first=entry.id;
            advisor.evidence(at,Kind.KNOCK,.95f);
            advisor.recorded(action,entry,at);
            scene(advisor.current(at),at==1000 ? null : Type.DOOR,"两次相隔 30 秒的敲门");
        }
        check(history.feedback(first,Feedback.FALSE_ALARM)!=null,"纠正首次提醒");
        scene(advisor.current(31001),null,"撤回失效线索");
        OUT.println("05  两次独立敲门触发建议。首次提醒被标为误报后，建议撤回。");
    }

    private void drift() {
        HomePractice idle=new HomePractice();
        choose(B,true);
        expect(idle,null,"偏好刚变化");
        choose(B,true);
        expect(idle,null,"新组合证据尚不足");
        choose(B,true);
        Suggestion changed=expect(idle,B,"近期选择已稳定");
        check(habits.undo() && !changed.current(idle.home),"撤销使建议失效");
        expect(idle,null,"撤销最新样本");
        check(habits.forget(Goal.DELIVERY) && habits.count()==3,"按目标删除完整样本");
        Suggestion prior=expect(idle,A,"其余样本仍可用");
        check(habits.setEnabled(false) && !prior.current(idle.home) && habits.encode().isEmpty(),"关闭并清空");
        expect(idle,null,"不再使用已关闭记忆");
        OUT.println("06  改等快递后旧建议立即暂停。新选择逐渐稳定，支持撤销、按任务删除及关闭清空。");
    }

    private void run() {
        OUT.println("声境 · 家庭任务合成回放（离线，不用录音或模型）");
        learn();
        adapt();
        partial();
        decline();
        independent();
        drift();
        boolean habitsOk=combinations.report("组合建议"), cuesOk=cues.report("声音线索");
        check(habitsOk && cuesOk,"合成回放与预期不符");
        OUT.println("结果仅针对以上合成决策点，不能推算真实家庭的识别率、建议采纳率或提醒送达率。");
    }

    public static void main(String[] args) { new HouseholdCoachReplay().run(); }
}
