package org.shengjing.core;

import org.shengjing.core.EventEngine.Action;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.SceneAdvisor.Tip;
import org.shengjing.core.SceneAdvisor.Type;

/** Real frame decisions and history mutation with artificial acoustic scores. */
public final class SceneAdvisorTest {
    private static int checks;
    private final Policy policy = new Policy();
    private final EventHistory history = new EventHistory();
    private final EventEngine engine = new EventEngine(policy,history);
    private final SceneAdvisor advisor = new SceneAdvisor(history);
    private Action action;
    private Entry last;

    private SceneAdvisorTest() {
        policy.setTemporal(true);
        policy.setEnhanced(true);
    }

    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private Tip frame(long at, float knock, float bell, float clock, boolean conflict, Delivery outcome) {
        float[] scores={knock,bell,clock};
        var f=engine.observe(at,scores,false,bell,conflict);
        for (Kind k:Kind.values()) {
            String reason=f.reasons[k.ordinal()];
            if (!"disabled".equals(reason) && !"quiet_mode".equals(reason) && !"invalid_event".equals(reason))
                advisor.evidence(at,k,scores[k.ordinal()]);
        }
        for (Action a : f.actions) {
            action=a;
            last=engine.record(a,100000+at,outcome);
            check(last!=null,"Engine must commit before advice");
            advisor.recorded(action,last,at);
        }
        return advisor.current(at);
    }

    private Tip at(long at,Kind k) {
        return frame(at,k==Kind.KNOCK?.94f:0,k==Kind.DOORBELL?.94f:0,k==Kind.ALARM?.94f:0,
                false,Delivery.REQUESTED);
    }

    private Tip unsure(long at) {
        return frame(at,0,0,.93f,true,Delivery.REQUESTED);
    }

    private void type(Tip tip,Type expected) {
        check(tip!=null && tip.type==expected,"Expected "+expected);
        check(tip.id>0 && tip.eventId==last.id && !tip.title.isEmpty() && !tip.reason.isEmpty(),
                "Tip refers to the most recent real event");
    }

    private static void independentDoorEvents() {
        for (Kind k:new Kind[]{Kind.KNOCK,Kind.DOORBELL}) {
            for (int gap:new int[]{4000,14999,15000,20001,59999,60000,60001}) {
                var t=new SceneAdvisorTest();
                t.at(1000,k);
                long first=t.last.id;
                Tip tip=t.at(1000+gap,k);
                if (gap<Policy.COOLDOWN_MS || gap>60000) check(tip==null,"Same door gap "+gap);
                else {
                    t.type(tip,Type.DOOR);
                    check(tip.reason.contains("独立提醒") && t.last.id!=first,"Two separate alerts");
                    t.history.feedback(first,Feedback.FALSE_ALARM);
                    check(t.advisor.current(1001+gap)==null,"Withdraw when first evidence is corrected");
                }
            }
            var t=new SceneAdvisorTest();
            t.at(1000,k);
            check(t.at(21001,Kind.ALARM)==null,"Longer door memory must not widen mixed-sound window");
            t=new SceneAdvisorTest();
            t.at(1000,k);
            t.history.feedback(t.last.id,Feedback.ACK);
            check(t.at(31000,k)==null,"No suggestion based on a handled reminder");
            t=new SceneAdvisorTest();
            t.at(1000,k);
            check(t.frame(31000,k==Kind.KNOCK?.94f:0,k==Kind.DOORBELL?.94f:0,0,false,
                    Delivery.BLOCKED)==null,"Unsent alerts cannot prompt continuation");
        }
    }

    private static void doors() {
        for (Kind first:new Kind[]{Kind.KNOCK,Kind.DOORBELL}) {
            Kind other=first==Kind.KNOCK?Kind.DOORBELL:Kind.KNOCK;
            for (int gap:new int[]{250,1000,2500,2501,5000,12000,12001,15000}) {
                var t=new SceneAdvisorTest();
                check(t.at(1000,first)==null,"One event cannot suggest a task");
                Tip pair=t.at(1000+gap,other);
                if (gap<=2500 || gap>12000) check(pair==null,"Door gap");
                else {
                    t.type(pair,Type.DOOR);
                    check(t.history.snapshot().size()==1,"A second notification is unnecessary");
                    check(t.last.feedback==Feedback.PENDING,"Reading does not acknowledge a sound");
                    check(t.advisor.current(1000+gap+59999)==pair,"Stable display ID");
                    check(t.advisor.current(1000+gap+60000)==null,"Tip expires");
                    check(t.advisor.current(1000+gap+50000)==null,"Rewind cannot revive a tip");
                }
            }
        }
        var t=new SceneAdvisorTest();
        for (long ms=1000;ms<=12000;ms+=250)
            check(t.at(ms,ms<5000?Kind.KNOCK:Kind.DOORBELL)==null,"Overlapping frames are one onset");
        check(t.at(16000,Kind.KNOCK)==null,"No old pairing across timeout");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        check(t.at(5000,Kind.KNOCK)==null,"A second knock alone does not establish a scene");
        check(t.frame(9000,0,.70f,0,false,Delivery.REQUESTED)==null,"Weak second evidence");
        check(t.frame(12000,0,0,0,false,Delivery.REQUESTED)==null,"No timer-generated suggestion");
    }

    private static SceneAdvisorTest soft(long between) {
        var t=new SceneAdvisorTest();
        check(t.frame(1000,.66f,0,0,false,Delivery.REQUESTED)==null,"Real lower-scoring first knock");
        check(t.at(1250,Kind.KNOCK)==null,"First peak does not make a scene");
        check(t.at(1250+between,Kind.KNOCK)==null,"Adjacent peaks still represent one knock");
        return t;
    }

    private static void strengthening() {
        for(int interval:new int[]{124,125,250,375,376,800}) {
            var t=soft(interval);
            Tip tip=t.at(5000,Kind.DOORBELL);
            if (interval>=125 && interval<=375) {
                t.type(tip,Type.DOOR);
                check(t.history.snapshot().size()==1,"Two peaks do not generate notifications");
            } else check(tip==null,"Require adjacent peaks within one second");
        }
        var t=soft(250);
        check(t.at(6000,Kind.ALARM)==null,"Promoted knock cannot anchor a mixed alert");
        t=soft(250);
        check(t.frame(6000,0,.71f,0,false,Delivery.REQUESTED)==null,"Require a strong bell");
        t=soft(250);
        t.history.feedback(t.last.id,Feedback.ACK);
        check(t.at(6000,Kind.DOORBELL)==null,"Revoke a promoted anchor on acknowledgement");
        t=new SceneAdvisorTest();
        t.frame(1000,.66f,0,0,false,Delivery.REQUESTED);
        t.at(1250,Kind.KNOCK);
        check(t.at(6000,Kind.DOORBELL)==null,"One high window is insufficient");
        t=new SceneAdvisorTest();
        t.frame(1000,.66f,0,0,false,Delivery.REQUESTED);
        t.at(2000,Kind.KNOCK);
        t.at(2250,Kind.KNOCK);
        check(t.at(6000,Kind.DOORBELL)==null,"Both peaks must be within the first second");
        t=new SceneAdvisorTest();
        t.frame(1000,.66f,0,0,false,Delivery.FAILED);
        t.at(1250,Kind.KNOCK);
        t.at(1500,Kind.KNOCK);
        check(t.at(6000,Kind.DOORBELL)==null,"Failed first notification cannot be promoted");
        t=new SceneAdvisorTest();
        t.frame(1000,.66f,0,0,false,Delivery.REQUESTED);
        t.at(1250,Kind.KNOCK);
        t.frame(1500,.92f,.91f,0,false,Delivery.REQUESTED);
        check(t.at(6000,Kind.DOORBELL)==null,"No mixed evidence promotion");
    }

    private static void rings() {
        for (int gap : new int[]{250,3000,14999,15000,17000,60000,60001}) {
            for (boolean unsure:new boolean[]{false,true}) {
                var t=new SceneAdvisorTest();
                check((unsure?t.unsure(1000):t.at(1000,Kind.ALARM))==null,"Single ring");
                Tip tip=unsure?t.unsure(1000+gap):t.at(1000+gap,Kind.ALARM);
                if (gap<15000 || gap>60000) check(tip==null,"Need separate recent committed episodes");
                else {
                    t.type(tip,unsure?Type.UNCERTAIN:Type.CLOCK);
                    check(t.history.snapshot().size()==2,"Two separate event IDs");
                    Entry first=t.history.snapshot().get(0);
                    t.history.feedback(first.id,Feedback.ACK);
                    check(t.advisor.current(1000+gap)==null,"Either handled ring retracts the suggestion");
                }
            }
        }
        var t=new SceneAdvisorTest();
        t.unsure(1000);
        check(t.at(2000,Kind.DOORBELL)==null,"Correction does not imply a second sound");
        check(t.history.snapshot().size()==1 && t.last.kind==Kind.DOORBELL,"Corrected in place");
        t=new SceneAdvisorTest();
        t.unsure(1000);
        check(t.at(17000,Kind.ALARM)==null,"Do not pool uncertain and clear episodes");
        t=new SceneAdvisorTest();
        t.unsure(1000);
        Tip uncertain=t.unsure(17000);
        t.type(uncertain,Type.UNCERTAIN);
        check(new SceneFollowUp(new HomePractice().home,uncertain,-1,17000).plan==null,
                "uncertain ringing cannot support a follow-up");
        check(t.at(18000,Kind.DOORBELL)==null,"Disambiguation retracts an obsolete learning suggestion");
        t=new SceneAdvisorTest();
        for (int i=0;i<160;i++) check(t.at(1000+250L*i,Kind.ALARM)==null,"Sustained sound is one episode");
    }

    private static void both() {
        for (Kind first : new Kind[]{Kind.KNOCK,Kind.DOORBELL,Kind.ALARM}) {
            Kind second=first==Kind.ALARM?Kind.KNOCK:Kind.ALARM;
            for (int gap:new int[]{250,2500,2501,7000,20000,20001}) {
                var t=new SceneAdvisorTest();
                t.at(1000,first);
                Tip tip=t.at(1000+gap,second);
                if (gap>2500 && gap<=20000) t.type(tip,Type.BOTH);
                else check(tip==null,"Independent onset and recency required");
            }
        }
        var t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        Tip door=t.at(5000,Kind.DOORBELL);
        t.type(door,Type.DOOR);
        Tip both=t.at(9000,Kind.ALARM);
        t.type(both,Type.BOTH);
        check(!t.advisor.dismiss(door.id,9001),"Old button cannot dismiss upgraded tip");
        check(t.advisor.current(9002)==both,"BOTH retained");
        t.history.feedback(t.history.snapshot().get(0).id,Feedback.FALSE_ALARM);
        check(t.advisor.current(9003)==null,"Either invalid source retracts a combined tip");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        check(t.unsure(9000)==null,"Cannot treat an ambiguous ring as a second task");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        check(t.frame(5000,0,.9f,.9f,false,Delivery.REQUESTED)==null,"Competing source in one frame");
        t=new SceneAdvisorTest();
        check(t.frame(1000,.94f,0,.94f,false,Delivery.REQUESTED)==null,"Two alerts but one frame");
        check(t.at(5000,Kind.DOORBELL)==null,"Mixed frame cannot anchor a future tip");
    }

    private static void guards() {
        for (Feedback feedback : new Feedback[]{Feedback.ACK,Feedback.FALSE_ALARM,Feedback.TOO_FREQUENT}) {
            var t=new SceneAdvisorTest();
            t.at(1000,Kind.KNOCK);
            t.type(t.at(5000,Kind.DOORBELL),Type.DOOR);
            t.history.feedback(t.last.id,feedback);
            check(t.advisor.current(5001)==null,"Revoke on feedback");
            check(t.at(9000,Kind.DOORBELL)==null,"Do not revive a handled event");
        }
        for (Delivery outcome : new Delivery[]{Delivery.BLOCKED,Delivery.FAILED}) {
            var t=new SceneAdvisorTest();
            t.frame(1000,.99f,0,0,false,outcome);
            check(t.at(5000,Kind.DOORBELL)==null,"Unsent event cannot anchor a tip");
            t=new SceneAdvisorTest();
            t.at(1000,Kind.KNOCK);
            check(t.frame(5000,0,0,.9f,false,outcome)==null,"Do not promote failed delivery");
        }
        var t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.history.clear();
        check(t.at(5000,Kind.DOORBELL)==null,"Clear removes anchor");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.policy.setEnabled(Kind.DOORBELL,false);
        check(t.at(5000,Kind.DOORBELL)==null,"Disabled evidence");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.policy.setQuiet(true);
        check(t.at(5000,Kind.DOORBELL)==null,"Quiet mode");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.advisor.evidence(5000,Kind.DOORBELL,Float.NaN);
        t.advisor.evidence(5000,Kind.DOORBELL,1.1f);
        t.advisor.evidence(5000,Kind.DOORBELL,Float.POSITIVE_INFINITY);
        t.advisor.evidence(5000,null,.95f);
        check(t.advisor.current(10000)==null,"Reject invalid scores");
        t.advisor.evidence(5000,Kind.DOORBELL,.95f);
        check(t.advisor.current(10001)==null,"Reject backlogged evidence");
        t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.advisor.reset();
        t.advisor.recorded(t.action,t.last,1000);
        check(t.at(5000,Kind.DOORBELL)==null,"Reset breaks old evidence even on replay");
    }

    private static void dismissal() {
        var t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        Tip first=t.at(5000,Kind.DOORBELL);
        check(t.advisor.dismiss(first.id,5001),"Dismiss current tip");
        check(!t.advisor.dismiss(first.id,5002),"Dismiss only once");
        t.at(21000,Kind.KNOCK);
        check(t.at(25000,Kind.DOORBELL)==null,"Ten-minute per-type cooldown");
        t.type(t.at(29000,Kind.ALARM),Type.BOTH);
        check(t.advisor.current(90000)==null,"Combined tip expires");
        t.at(601001,Kind.KNOCK);
        Tip later=t.at(605001,Kind.DOORBELL);
        t.type(later,Type.DOOR);
        check(later.id!=first.id,"New ID after cooldown");
        t.advisor.reset();
        t.at(701000,Kind.KNOCK);
        Tip fresh=t.at(705000,Kind.DOORBELL);
        check(fresh!=null && fresh.id!=later.id,"Reset cannot reuse a live button ID");
    }

    private static void provenance() {
        for (int test=0;test<5;test++) {
            var t=new SceneAdvisorTest();
            Action a=t.engine.observe(1000,new float[]{.91f,0,0},false,0).actions.get(0);
            Entry e=test==0?t.history.add(a.alert,1000,Delivery.REQUESTED):
                    t.engine.record(a,1000,Delivery.REQUESTED);
            if (test==1) e=t.history.add(t.policy.simulate(Kind.KNOCK,1000),1001,Delivery.REQUESTED);
            if (test==2) e=new Entry(e.id,e.time,e.kind,e.scene,e.score,false,e.delivery,e.feedback);
            t.advisor.recorded(a,e,test==3?999:test==4?3000:1000);
            check(t.at(5000,Kind.DOORBELL)==null,"Uncommitted, simulated, copied, future or stale callback");
        }
        var t=new SceneAdvisorTest();
        t.at(1000,Kind.KNOCK);
        t.type(t.at(5000,Kind.DOORBELL),Type.DOOR);
        for(int i=0;i<EventHistory.LIMIT;i++)
            t.history.add(t.policy.simulate(Kind.ALARM,i),10000+i,Delivery.REQUESTED);
        check(t.advisor.current(5000)==null,"Evicted anchor retracts suggestion");
    }

    public static void main(String[] args) {
        checks=0;
        doors();
        independentDoorEvents();
        strengthening();
        rings();
        both();
        guards();
        dismissal();
        provenance();
        System.out.println("Scene suggestions passed "+checks+" checks");
        SceneFollowUpTest.main(args);
    }
}
