package org.shengjing.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.VisitIntent.Mode;

public final class PlanReviewTest {
    private static int checks;
    private static void check(boolean ok,String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }
    private static Item item(Goal g) { return new Item(g,30,false,Mode.AUTO); }
    private static final Item family=item(Goal.FAMILY), delivery=item(Goal.DELIVERY);
    private static final Item visit=item(Goal.VISIT), clock=item(Goal.CLOCK);
    private static final String example=PlanReview.EXAMPLE, follow=PlanReview.FOLLOW;
    private static final List<Item> pair=Arrays.asList(family,delivery);

    private static HomeAgent.Plan propose(HomePractice session,String input,Item... items) {
        SceneAdvisor.Tip cue=session.scenes.current(session.now());
        return new PlanReview(session.home,cue,input,session.now())
                .review(session.home,cue,session.now(),input,Arrays.asList(items));
    }

    public static void main(String[] args) {
        HomePractice p=new HomePractice();
        String scope="一会儿有人送外卖，帮我留意一刻钟，同一次来访提醒一回就好";
        HomeRequest parsed=HomeRequest.parse(scope);
        check(parsed.understood && parsed.items.size()==1,"single upcoming delivery works offline");
        check(propose(p,scope,new Item(Goal.DELIVERY,15,true,Mode.ONCE))!=null,"one cue per visit");
        check(propose(p,scope,new Item(Goal.DELIVERY,15,true,Mode.AUTO))==null,"no lost preference");
        check(propose(p,scope,new Item(Goal.DELIVERY,15,true,Mode.RECHECK))==null,"no extra cue");
        check(propose(p,scope,new Item(Goal.DELIVERY,30,true,Mode.ONCE))==null,"no duration drift");
        check(propose(p,scope,new Item(Goal.VISIT,15,true,Mode.ONCE))==null,"not an extra visit");
        check(HomeRequest.parse("老伴一会儿进门，麻烦替我留意半个小时").understood,"upcoming family");
        for(String s:new String[]{"一会儿有人送外卖，别帮我留意一刻钟","等家人和外卖，帮我留意十分钟",
                "老伴一会儿进门，帮我留意半小时后","一会儿有人送快递，帮我留意一刻钟，顺便开门",
                "一会儿有人送外卖，帮我留意一刻钟，同一次来访提醒一回就好，再提醒一次"})
            check(!HomeRequest.parse(s).understood,"no partial instruction");
        for (String s:new String[]{"","  ","a\nb","\u202eb","Ａ＠Ｂ","帮我开门","https"+"://example.org",
                "帮我定个闹钟","等快递并取消任务","等快递１２３４５６７","我明天等家人","等快递 1-2-3-4-5-6-7",
                "等家人再发给别人","等家人，帮我关火","等家人，帮我支付","等快递"+"啊".repeat(160)})
            check(!PlanReview.issue(s).isEmpty(),"block unsuitable sentence");
        check(propose(p,example,family,delivery)!=null,"requested two");
        check(propose(p,example,delivery,family)!=null,"order free");
        check(propose(p,example,family)==null,"no silent omission");
        check(propose(p,example,clock,delivery)==null,"no substitution");
        check(propose(p,example,family,delivery,visit)==null,"no extra");
        check(propose(p,example,family,family)==null,"no duplicate");
        String cooking="我在做饭，等家人半小时，快递来了只提醒一次";
        Item halfHour=new Item(Goal.FAMILY,30,true,Mode.AUTO);
        Item once=new Item(Goal.DELIVERY,30,false,Mode.ONCE);
        check(propose(p,cooking,halfHour,once)!=null,"spoken context with separate parameters");
        check(propose(p,cooking,once,halfHour)!=null,"order alone cannot change per-goal bindings");
        check(propose(p,cooking,new Item(Goal.FAMILY,30,true,Mode.ONCE),delivery)==null,"preference on wrong visitor");
        check(propose(p,cooking,family,once)==null,"half hour is explicit, not a default");
        check(propose(p,cooking,halfHour,delivery)==null,"dropped reminder preference");
        check(propose(p,cooking,halfHour,new Item(Goal.DELIVERY,30,true,Mode.ONCE))==null,"copied half hour");
        check(propose(p,"我正在洗澡，等快递20分钟，等家人10分钟",
                new Item(Goal.FAMILY,20,true,Mode.AUTO),new Item(Goal.DELIVERY,10,true,Mode.AUTO))==null,
                "context does not authorize swapping two durations");
        for (Goal g:Goal.values()) for (Mode m:Mode.values()) for (int n=1;n<=120;n++) {
            if (g==Goal.CLOCK && m!=Mode.AUTO) continue;
            check(propose(p,example,new Item(g,n,true,m),delivery)==null,"no invented duration");
        }
        check(propose(p,"我正做饭，女儿快到了，帮我留意半小时",new Item(Goal.FAMILY,30,true,Mode.AUTO))!=null,"duration");
        check(propose(p,"我正做饭，女儿快到了，帮我留意半小时",family)==null,"no time omission");
        check(propose(p,"等家人和快递20分钟",family,new Item(Goal.DELIVERY,20,true,Mode.AUTO))==null,"ambiguous");
        check(propose(p,"等家人半小时，留意闹钟15分钟",new Item(Goal.FAMILY,30,true,Mode.AUTO),
                new Item(Goal.CLOCK,15,true,Mode.AUTO))!=null,"same as explicit local");
        check(propose(p,"等家人半小时，留意闹钟15分钟",new Item(Goal.CLOCK,30,true,Mode.AUTO),
                new Item(Goal.FAMILY,15,true,Mode.AUTO))==null,"no swapped duration");
        check(propose(p,follow,visit)==null,"no evidence");
        check(p.home.count()==0,"no side effects");
        p.hear(Policy.Kind.KNOCK); p.hear(Policy.Kind.DOORBELL);
        SceneAdvisor.Tip tip=p.scenes.current(p.now());
        check(tip!=null,"fixture");
        PlanReview r=new PlanReview(p.home,tip,follow,p.now());
        check(r.scene.equals("DOOR"),"selective scene");
        check(new PlanReview(p.home,tip,example,p.now()).scene.equals("NONE"),"omit unrelated sound");
        check(propose(p,follow,visit)!=null,"grounded door");
        check(propose(p,follow,family)==null,"no identity from door");
        check(propose(p,follow,clock)==null,"no wrong type");
        check(!r.current(p.home,null,p.now()),"withdrawn tip");
        check(!r.current(new HomePractice().home,tip,p.now()),"different owner");
        check(!r.current(p.home,tip,p.now()-1),"clock reversed");
        check(!r.current(p.home,tip,p.now()+60000),"expired");
        check(p.start(Collections.singletonList(family)),"seed");
        check(!r.current(p.home,tip,p.now()),"same screen changed");
        PlanReview another=new PlanReview(p.home,null,example,p.now());
        check(another.active.equals(Collections.singletonList(Goal.FAMILY)),"minimum context");
        check(propose(p,example,delivery)!=null,"additional task");
        check(propose(p,example,family,delivery)==null,"no duplicate of active");
        p.home.clear(p.now());
        check(!another.current(p.home,null,p.now()),"history wipe invalidates proposals");
        check(r.review(p.home,tip,p.now(),example,pair)==null,"late reply");
        System.out.println("Plan review checks passed: "+checks);
        TaskFollowUpTest.main(args);
    }
}
