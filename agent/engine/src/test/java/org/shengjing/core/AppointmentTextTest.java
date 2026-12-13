package org.shengjing.core;

import java.time.*;
import static org.shengjing.core.AppointmentText.*;

public final class AppointmentTextTest {
    private static final ZoneId Z=ZoneId.of("Asia/Shanghai");
    private static final LocalDate D=LocalDate.of(2026,12,13);
    private static final long NOW=resolve(D,LocalTime.of(8,15),Z);
    private static int checks;
    private static void check(boolean ok,String why){
        checks++;
        if(!ok)throw new AssertionError(why);
    }
    public static void main(String[] args){
        checks=0;
        Draft a=parse("您好，预计下午三点半左右上门维修。",D);
        long at=resolve(D,LocalTime.of(15,30),Z);
        check(a!=null && a.kind()==Kind.REPAIR && !a.change() && a.target(NOW,0,Z)==at,"repair");
        Draft late=parse("路上堵车，可能需要推迟半小时。",D);
        check(late!=null && late.change() && late.kind()==null && late.target(NOW,at,Z)==at+1_800_000,"delay");
        check(late.target(NOW,0,Z)<0,"missing appointment");
        check(parse("快递提前十分钟",D).delta()==-10,"earlier");
        check(parse("延迟一个小时三十分钟",D).delta()==90,"compound");
        check(parse("快递明天下午３：１５送到",D).target(NOW,0,Z)==at+85_500_000,"full width");
        check(parse("妈妈明晚七点半到家",D).time().getHour()==19,"evening");
        check(parse("快递明天上午十点一刻到",D).time().equals(LocalTime.of(10,15)),"quarter");
        check(parse("家人12月14日 18:00 回来",D).kind()==Kind.FAMILY,"numeric month");
        check(parse("外卖2026-12-14 18:00到",D).day().equals(D.plusDays(1)),"year");
        check(parse("改到下午四点",D).target(NOW,at+86_400_000L,Z)==at+88_200_000L,"keep date");
        check(parse("后天中午12点",D).kind()==null,"pick category");
        check(!future(NOW,parse("今天06:20",D).target(NOW,0,Z)),"do not advance old text");
        check(!future(NOW,at+31L*86_400_000),"bound future");
        for(String bad:new String[]{"","   ","下午三点或四点","维修、快递明天下午三点","上午三点到五点",
                "明天改后天下午三点","取消下午四点的维修","上周下午两点","2026-02-29 10:30",
                "明早九点和明晚七点","半小时后上门","预约明天中午15:00","25:55","18:77","下午三点推迟五分钟",
                "15:00:15","预约三点","大后天上午八点","10:05—10:20","延后5小时","延迟十分钟，提前20分钟",
                "昨天15:00上门","周一下午三点到","快递15:00？","下午三点\u202e到","快递15:00"+"哈".repeat(320)})
            check(parse(bad,D)==null,"unsafe parse "+bad);
        var ny=ZoneId.of("America/New_York");
        check(resolve(LocalDate.of(2026,3,8),LocalTime.of(2,30),ny)<0,"nonexistent hour");
        check(resolve(LocalDate.of(2026,11,1),LocalTime.of(1,30),ny)<0,"ambiguous hour");
        for(int h=0;h<24;h++)for(int m=0;m<60;m++){
            String time=LocalTime.of(h,m).toString();
            Draft d=parse("配送今天"+time,D);
            check(d!=null && d.kind()==Kind.PARCEL && d.time().toString().equals(time),"clock "+time);
        }
        System.out.println("Appointment text and clock checks passed: "+checks);
    }
}
