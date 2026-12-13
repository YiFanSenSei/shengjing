package org.shengjing.core;

import java.util.Arrays;
import java.util.List;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.EventHistory.RingReview;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.Policy.Kind;

/** Regression cases for out-of-order arrivals, ambiguous rings and human corrections. */
public final class HomeReviewTest {
    private static int checks;
    private static void check(boolean value,String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static Task task(HomeAgent home,Goal goal) {
        for (Task t:home.tasks()) if (t.active() && t.goal()==goal) return t;
        throw new AssertionError(goal);
    }
    private static void arrivals(boolean reverse,boolean replace) {
        HomePractice h=new HomePractice();
        HomeAgent a=h.home;
        check(h.practiceReview(true) && h.notices()==2,"Simulate two independent visits");
        Task parcel=task(a,Goal.DELIVERY), family=task(a,Goal.FAMILY);
        List<Entry> entries=h.history.snapshot();
        long old=entries.get(0).id, recent=entries.get(1).id;
        check(a.reviewEvents(false).equals(Arrays.asList(recent,old)),"Unique visits, newest first");
        check(a.candidates(old)==2 && a.candidates(recent)==2 && a.linked(old),"Prior task retained");
        long first=reverse?recent:old, second=reverse?old:recent;
        h.respond(second,Feedback.ACK);
        check(a.answer(parcel.id,first,true,h.now()),"User identifies a delivery");
        check(a.count()==2 && a.candidates(second)==1 && a.pending(false)==family &&
                family.seen() && family.event()==second,"Earlier or later candidate remains");
        check(!a.linked(first) && !a.answer(family.id,first,true,h.now()),"Consumed once");
        check(!a.answer(parcel.id,second,true,h.now()),"Cannot give a second answer to a closed task");
        if (replace) {
            check(a.stop(family.id,h.now()),"Stop one goal");
            check(h.start(HomeRequest.parse("等家人半小时").items),"Replace same kind");
            check(!a.linked(second) && !a.answer(task(a,Goal.FAMILY).id,second,true,h.now()),
                    "A replacement never adopts an earlier event");
        } else {
            check(a.answer(family.id,second,true,h.now()) && a.count()==1 && a.has(Goal.CLOCK),
                    "Independent second confirmation");
        }
        check(h.notices()==2 && h.history.snapshot().size()==2 && !h.memory.hasMemory(),
                "No re-notification, no implicit learning");
    }
    private static void ring(RingReview value,boolean ack) {
        HomePractice h=new HomePractice();
        HomeAgent a=h.home;
        check(h.practiceReview(false),"Simulate uncertainty");
        Entry e=h.history.snapshot().get(0);
        check(a.unclassified()==e.id && !a.linked(e.id) && !a.needsReview(),"No default goal");
        if (ack) {
            h.respond(e.id,Feedback.ACK);
            check(!a.reviewRing(e,value,h.now()),"Old identity is invalid");
            e=h.history.find(e.id);
        }
        check(!a.reviewRing(e,RingReview.NONE,h.now()),"Cannot erase previous answer");
        check(a.reviewRing(e,value,h.now()),"Accept one personal label");
        Entry updated=h.history.find(e.id);
        check(updated.review==value && updated.feedback==Feedback.ACK && updated.time==e.time &&
                updated.kind==e.kind && updated.score==e.score && updated.uncertainRing &&
                updated.basis==e.basis && a.count()==3,"Preserve original machine decision");
        check(!a.reviewRing(e,RingReview.ALARM,h.now()),"Stale control cannot change a label");
        if (value==RingReview.OTHER) {
            check(!a.linked(e.id) && !a.needsReview() && !updated.canReviewRing(),"Other sound");
        } else if (value==RingReview.UNSURE) {
            check(!a.needsReview() && a.unclassified()<0 && updated.canReviewRing(),"Defer review");
            check(a.reviewRing(updated,RingReview.ALARM,h.now()) && a.candidates(e.id)==1,
                    "Later clarification only reuses the original tasks");
        } else {
            boolean alarm=value==RingReview.ALARM;
            check(a.candidates(e.id)==(alarm?1:2) && a.pending(!alarm)==null,"Only matching tasks");
            check(!a.answer(task(a,alarm?Goal.FAMILY:Goal.CLOCK).id,e.id,true,h.now()),"No cross-category answers");
            check(a.answer(task(a,alarm?Goal.CLOCK:Goal.FAMILY).id,e.id,true,h.now()) &&
                    a.count()==2 && !a.linked(e.id),"Task requires separate confirmation");
            check(!a.reviewRing(updated,RingReview.OTHER,h.now()),"Final answer is immutable");
        }
        check(h.notices()==1 && h.history.snapshot().size()==1 && !h.memory.hasMemory(),
                "No synthetic event or learning");
    }
    private static void invalidated() {
        for(int mode=0;mode<5;mode++) {
            HomePractice h=new HomePractice();
            check(h.practiceReview(false),"Setup");
            Entry e=h.history.snapshot().get(0);
            switch(mode) {
                case 0 -> h.respond(e.id,Feedback.FALSE_ALARM);
                case 1 -> h.history.clear();
                case 2 -> h.history.delivery(e.id,Delivery.FAILED);
                case 3 -> h.history.delivery(e.id,Delivery.BLOCKED);
                case 4 -> h.respond(e.id,Feedback.TOO_FREQUENT);
            }
            check(!h.home.reviewRing(h.history.find(e.id),RingReview.DOORBELL,h.now()) &&
                    !h.home.linked(e.id) && h.home.unclassified()<0,"A withdrawn record cannot bind");
        }
        HomePractice h=new HomePractice();
        h.practiceReview(false);
        Entry e=h.history.snapshot().get(0);
        check(h.home.reviewRing(e,RingReview.ALARM,1_000_000L) && !h.home.linked(e.id) &&
                !h.home.has(Goal.CLOCK),"Past deadline saves only the human label");
        h=new HomePractice();
        h.practiceReview(false);
        e=h.history.snapshot().get(0);
        h.home.stopGroup(false,h.now());
        h.start(HomeRequest.parse("等家人半小时").items);
        check(h.home.reviewRing(e,RingReview.DOORBELL,h.now()) && !h.home.linked(e.id),
                "A new arrival goal must not acquire an old human label");
    }
    private static void evict() {
        HomePractice h=new HomePractice();
        h.practiceReview(true);
        long first=h.history.snapshot().get(0).id;
        h.respond(first,Feedback.FALSE_ALARM);
        check(!h.home.linked(first) && h.home.reviewEvents(false).size()==1,"Remove older false alarm");
        Policy p=new Policy();
        for(int i=0;i<EventHistory.LIMIT;i++) h.history.add(p.simulate(Kind.KNOCK,i+1),i+1,Delivery.REQUESTED);
        h.home.tick(h.now());
        check(h.home.reviewEvents(false).isEmpty() && h.home.count()==3,"History limit discards links only");
    }
    public static void main(String[] args) {
        for (boolean reverse:new boolean[]{true,false})
            for (boolean replace:new boolean[]{true,false}) arrivals(reverse,replace);
        for (RingReview answer:RingReview.values()) if (answer!=RingReview.NONE) {
            ring(answer,false);
            ring(answer,true);
        }
        invalidated();
        evict();
        System.out.println("Home event review passed "+checks+" checks");
    }
}
