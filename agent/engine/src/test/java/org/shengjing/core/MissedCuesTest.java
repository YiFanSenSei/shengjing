package org.shengjing.core;

import static org.shengjing.core.MissedCues.Cause.*;
import static org.shengjing.core.Policy.Kind.*;
import org.shengjing.core.EventHistory.Delivery;

public final class MissedCuesTest {
    private static EventHistory.Entry event(Policy.Kind kind,EventHistory.Delivery state,boolean test,boolean uncertain){
        return new EventHistory.Entry(1,2,kind,Policy.Scene.HOME,.85f,test,state,EventHistory.Feedback.PENDING,uncertain);
    }
    private static void expect(MissedCues.Cause cause,MissedCues.Finding result){
        if(cause!=result.cause())throw new AssertionError(cause+" vs "+result);
    }
    public static void main(String[] args){
        MissedCues c=new MissedCues();
        String[] below={"below_threshold","below_threshold","below_threshold"};
        float[] scores={.26f,Float.NaN,.07f};
        expect(EMPTY,c.inspect(0,KNOCK));
        c.observe(0,scores,below,-55,25);
        expect(WEAK,c.inspect(50,KNOCK));
        expect(INCONCLUSIVE,c.inspect(50,DOORBELL));
        c.observe(250,scores,new String[]{"same_event","cooldown","same_event"},-48,1140);
        expect(GROUPED,c.inspect(1500,KNOCK));
        expect(INCONCLUSIVE,c.inspect(1500,DOORBELL));
        if(!c.inspect(1500,KNOCK).delayed())throw new AssertionError();
        c.delivery(1500,event(KNOCK,Delivery.REQUESTED,true,false));
        expect(GROUPED,c.inspect(1520,KNOCK));
        c.delivery(1520,event(KNOCK,Delivery.BLOCKED,false,false));
        expect(MissedCues.Cause.BLOCKED,c.inspect(1520,KNOCK));
        c.delivery(1690,event(KNOCK,Delivery.FAILED,false,false));
        expect(MissedCues.Cause.FAILED,c.inspect(1690,KNOCK));
        c.observe(1720,scores,new String[]{"cooldown","invalid_event","below_threshold"},-41,10);
        expect(INTERVAL,c.inspect(1720,KNOCK));
        c.delivery(1900,event(ALARM,Delivery.REQUESTED,false,false));
        expect(OTHER_RING,c.inspect(1900,DOORBELL));
        c.delivery(2000,event(ALARM,Delivery.REQUESTED,false,true));
        expect(AMBIGUOUS,c.inspect(2000,DOORBELL));
        expect(AMBIGUOUS,c.inspect(2000,ALARM));
        c.delivery(2100,event(DOORBELL,Delivery.REQUESTED,false,false));
        expect(MissedCues.Cause.REQUESTED,c.inspect(2100,DOORBELL));
        expect(EMPTY,c.inspect(32101,DOORBELL));
        c.clear();
        for(long at=0;at<=5000;at+=250)c.observe(at,new float[3],below,Double.NEGATIVE_INFINITY,33);
        expect(NO_INPUT,c.inspect(5000,KNOCK));
        expect(INTERRUPTED,c.inspect(8000,KNOCK));
        c.observe(8050,new float[3],below,Double.NEGATIVE_INFINITY,30);
        expect(INCONCLUSIVE,c.inspect(8050,KNOCK));
        c.clear();
        expect(EMPTY,c.inspect(8050,KNOCK));
        c.expired(8100);
        if(!c.inspect(8150,KNOCK).delayed() || c.inspect(38101,KNOCK).delayed())throw new AssertionError();
        System.out.println("Missed cue windows, delivery and expiry passed");
    }
}
