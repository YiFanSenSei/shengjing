package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.CRC32;
import org.shengjing.core.HomeAgent.Choice;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.HouseholdHabits.Suggestion;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Mode;

/** Synthetic choices only. No wall clock, recordings or device required. */
public final class HouseholdHabitsTest {
    private static int checks;
    private static final Item FAMILY=item(Goal.FAMILY,20);
    private static final Item DELIVERY=item(Goal.DELIVERY,10);
    private static final Item CLOCK=item(Goal.CLOCK,15);
    private static final Item LONG_CLOCK=item(Goal.CLOCK,45);

    private static void check(boolean ok,String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static Item item(Goal goal,int minutes) { return new Item(goal,minutes,true,Mode.AUTO); }

    private static Plan confirmed(List<Item> items) {
        HomePractice fixture=new HomePractice();
        Plan plan=fixture.home.draft(items);
        if (!fixture.home.start(plan,fixture.now())) throw new AssertionError("fixture");
        return plan;
    }

    private static Plan confirmed(Item... items) { return confirmed(Arrays.asList(items)); }

    private static HouseholdHabits learn(List<Item> items) {
        HouseholdHabits habits=new HouseholdHabits();
        habits.setEnabled(true);
        List<Item> reordered=new ArrayList<>(items);
        for (int i=0;i<3;i++) {
            check(habits.record(confirmed(reordered)),"learn");
            Collections.rotate(reordered,1);
        }
        return habits;
    }

    private static void consent() {
        HouseholdHabits h=new HouseholdHabits();
        HomeAgent home=new HomePractice().home;
        check(!h.enabled() && !h.hasMemory() && h.encode().isEmpty(),"default off");
        check(!h.record(confirmed(FAMILY,CLOCK)) && !h.undo() && !h.clear(),"off learns nothing");
        check(h.setEnabled(true) && !h.setEnabled(true),"opt in");
        check(!h.record(null) && !h.record(confirmed(CLOCK)) && !h.hasMemory(),"no single goals");
        check(HouseholdHabits.decode(h.encode()).enabled(),"empty enabled round trip");
        for (int i=0;i<2;i++) {
            check(h.record(confirmed(FAMILY,CLOCK)) && h.count()==i+1,"count");
            check(h.suggest(home)==null,"no premature advice");
        }
        h.record(confirmed(CLOCK,FAMILY));
        Suggestion suggestion=h.suggest(home);
        check(suggestion!=null && suggestion.total==3 && suggestion.support==3,"same choices, different order");
        check(suggestion.current(home) && !suggestion.current(new HomePractice().home),"bound to agent");
        check(suggestion.explanation.contains("3 次") && suggestion.title.contains("20 分钟") &&
                suggestion.title.contains("15 分钟"),"visible counts, actual minutes");
        check(home.count()==0 && home.tasks().isEmpty(),"reading advice never executes");
        check(h.undo() && !suggestion.current(home) && h.suggest(home)==null,"undo invalidates");
        h.record(confirmed(FAMILY,CLOCK));
        check(!suggestion.current(home),"restoring same bytes must not resurrect an old offer");
        long rev=h.revision();
        check(!h.forget(null) && !h.forget(Goal.VISIT) && h.revision()==rev,"no-op forget");
        h.record(confirmed(DELIVERY,CLOCK,FAMILY));
        check(h.suggest(home)==null,"change immediately suspends");
        check(h.forget(Goal.DELIVERY) && h.count()==3 && h.suggest(home)!=null,"forget removes whole rows");
        h.clear();
        check(h.enabled() && !h.hasMemory() && !h.clear(),"clear does not toggle consent");
        h.record(confirmed(FAMILY,CLOCK));
        h.setEnabled(false);
        check(!h.hasMemory() && h.encode().isEmpty(),"disable removes choices");
        h.setEnabled(true);
        check(h.count()==0 && h.suggest(home)==null,"no resurrection");
    }

    private static List<Item> items(int mask,int base) {
        List<Item> items=new ArrayList<>();
        for (Goal g:Goal.values()) if ((mask&(1<<g.ordinal()))!=0) items.add(item(g,base+g.ordinal()));
        return items;
    }

    private static void combinations() {
        int supported=0;
        for (int mask=1;mask<32;mask++) {
            List<Item> goals=items(mask,20);
            if (goals.size()<2 || new HomePractice().home.draft(goals)==null) continue;
            supported++;
            HouseholdHabits h=learn(goals);
            for (int active=0;active<32;active++) {
                HomePractice fixture=new HomePractice();
                if (active!=0 && !fixture.start(items(active,40))) continue;
                HomeAgent home=fixture.home;
                List<Task> before=home.tasks();
                Suggestion suggestion=h.suggest(home);
                boolean appropriate=active!=mask && (active&~mask)==0;
                check((suggestion!=null)==appropriate,"only matching subsets "+mask+"/"+active);
                if (suggestion==null) continue;
                int proposed=0;
                for (Choice c:suggestion.plan.add) {
                    proposed|=1<<c.goal.ordinal();
                    check(c.requested.specifiedDuration && c.minutes==20+c.goal.ordinal(),"minutes stay attached");
                }
                check(proposed==(mask&~active),"only missing goals");
                check(suggestion.current(home) && home.start(suggestion.plan,0),"confirmed start");
                check(!suggestion.current(home) && h.suggest(home)==null,"no repeated suggestion");
                for (Task t:before) check(home.tasks().contains(t) && t.active() &&
                        t.remaining(0)==40+t.goal().ordinal(),"existing deadline unchanged");
            }
        }
        check(supported==11,"exercise all supported sets");
    }

    private static void changingConditions() {
        HouseholdHabits h=learn(Arrays.asList(FAMILY,CLOCK));
        HomePractice fixture=new HomePractice();
        HomeAgent home=fixture.home;
        fixture.start(Collections.singletonList(FAMILY));
        Suggestion first=h.suggest(home);
        check(first!=null && first.title.contains("闹钟") && !first.title.contains("家人"),"explain missing only");
        fixture.hear(Kind.KNOCK);
        check(!first.current(home) && h.suggest(home)==null,"review outranks advice");
        Task task=home.pending(false);
        check(home.answer(task.id,task.event(),false,fixture.now()),"review");
        Suggestion next=h.suggest(home);
        check(next!=null && !first.current(home),"recheck changed context");
        check(home.tick(19*60_000L) && !next.current(home) && h.suggest(home)==null,"extension first");

        for (String disposition:Arrays.asList("stop","expire","confirm")) {
            fixture=new HomePractice();
            home=fixture.home;
            fixture.start(Arrays.asList(FAMILY,item(Goal.CLOCK,1)));
            task=home.tasks().get(1);
            switch (disposition) {
                case "stop" -> home.stop(task.id,0);
                case "expire" -> fixture.advanceMinute();
                case "confirm" -> {
                    fixture.hear(Kind.ALARM);
                    check(home.answer(task.id,task.event(),true,fixture.now()),"finish clock");
                }
            }
            check(home.count()==1 && h.suggest(home)==null,"do not restart after "+disposition);
        }
        fixture=new HomePractice();
        home=fixture.home;
        fixture.start(Arrays.asList(FAMILY,CLOCK));
        home.stop(home.tasks().get(1).id,0);
        for (int i=0;i<6;i++) {
            check(fixture.start(Collections.singletonList(DELIVERY)),"start another visitor");
            List<Task> tasks=home.tasks();
            home.stop(tasks.get(tasks.size()-1).id,0);
        }
        check(home.count()==1 && h.suggest(home)==null,"incomplete round history is not new consent");

        fixture=new HomePractice();
        home=fixture.home;
        for (int i=0;i<3;i++) fixture.memory.learn(Goal.FAMILY,90,true);
        next=h.suggest(home);
        Choice visitor=next.plan.add.get(0);
        check(visitor.minutes==20 && visitor.mode==Mode.RECHECK,"combo time, independent personal mode");
        fixture.memory.clear();
        check(!next.current(home),"single-task preferences changed");
    }

    private static void histories() {
        HomeAgent home=new HomePractice().home;
        Plan[] choices={confirmed(FAMILY,CLOCK),confirmed(FAMILY,LONG_CLOCK)};
        // Exhaust all 12-decision histories with competing durations. The earlier
        // prefix is deliberately contradictory and must not influence the result.
        for (int bits=0;bits<4096;bits++) {
            HouseholdHabits h=new HouseholdHabits();
            h.setEnabled(true);
            h.record(confirmed(DELIVERY,CLOCK));
            int latest=bits&1, votes=0, weighted=0;
            for (int age=11;age>=0;age--) {
                int pick=(bits>>age)&1;
                h.record(choices[pick]);
                if (pick==latest) { votes++; weighted+=12-age; }
            }
            String encoded=h.encode();
            check(h.count()==12 && encoded.length()<=144,"rolling bound");
            HouseholdHabits restored=HouseholdHabits.decode(encoded);
            check(restored.encode().equals(encoded) && !restored.forget(Goal.DELIVERY),"round trip");
            boolean stable=((bits>>1)&1)==latest && weighted>=52;
            Suggestion offer=restored.suggest(home);
            check(stable==(offer!=null),"weighted stability "+bits);
            if (offer!=null) check(offer.support==votes && offer.total==12 &&
                    offer.plan.add.get(1).minutes==(latest==1 ? 45 : 15),"never invent a duration");
        }
    }

    private static String signed(String body) {
        CRC32 crc=new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return body+"."+Long.toHexString(crc.getValue());
    }
    private static void damaged() {
        String raw=learn(Arrays.asList(FAMILY,CLOCK)).encode();
        for (int i=0;i<raw.length();i++) {
            String mutation=raw.substring(0,i)+(raw.charAt(i)=='1'?'2':'1')+raw.substring(i+1);
            check(!HouseholdHabits.decode(mutation).enabled(),"bad checksum or version");
        }
        for (String body:Arrays.asList("","hh2","hh1.","hh1.1e000000","hh1.1E0000000f","hh1.1e0000000g",
                "hh1.1e00000000","hh1.7900000001","hh1.1e1e1e001e","hh1.1e00001e00","hh1.1e001e1e1e",
                "hh1"+".1e00000001".repeat(13))) {
            HouseholdHabits h=HouseholdHabits.decode(signed(body));
            check(!h.enabled() && !h.hasMemory(),"reject impossible or noncanonical rows");
        }
        check(!HouseholdHabits.decode(null).enabled(),"missing entry");
        HouseholdHabits extremes=learn(Arrays.asList(item(Goal.VISIT,1),item(Goal.CLOCK,120)));
        check(HouseholdHabits.decode(extremes.encode()).count()==3,"valid boundaries");
    }

    public static void main(String[] args) {
        checks=0;
        consent();
        combinations();
        changingConditions();
        histories();
        damaged();
        System.out.println("Household combinations passed "+checks+" checks including 4096 histories");
    }
}
