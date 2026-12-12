package org.shengjing.core;

import java.util.List;
import org.shengjing.core.HomeRequest.Item;
import static org.shengjing.core.HomeRequest.Goal.*;
import static org.shengjing.core.VisitIntent.Mode.*;

/** Development utterances only. Do not count these as independent evaluation data. */
public final class HomeRequestTest {
    private static int tested;
    private static final StringBuilder errors = new StringBuilder();

    private static void check(boolean ok, String description) {
        tested++;
        if (!ok) errors.append("\n").append(description);
    }

    private static Item task(HomeRequest.Goal goal, int duration) {
        return new Item(goal,duration == 0 ? 30 : duration,duration != 0,AUTO);
    }

    private static void ok(String text, Item... expected) {
        HomeRequest x = HomeRequest.parse(text);
        boolean right = x.understood && x.items.size()==expected.length;
        for (int i=0;right && i<expected.length;i++) {
            Item a = x.items.get(i), b = expected[i];
            right = a.goal==b.goal && a.minutes==b.minutes && a.specifiedDuration==b.specifiedDuration && a.mode==b.mode;
        }
        check(right && !x.hint.isEmpty() && !x.hint.contains(text),"Expected draft: "+text+" => "+x.hint);
    }

    private static void reject(String... inputs) {
        for (String s : inputs) {
            HomeRequest x = HomeRequest.parse(s);
            check(!x.understood && !x.hint.isEmpty() && x.items.isEmpty(),"Unexpected draft: "+s);
        }
    }

    private static void plans() {
        ok("等快递或外卖，留意闹钟或计时器",task(DELIVERY,0),task(CLOCK,0));
        ok("等妈妈，留意已有的厨房定时器十分钟",task(FAMILY,0),task(CLOCK,10));
        ok("等家人半小时，同时留意厨房计时器20分钟",task(FAMILY,30),task(CLOCK,20));
        ok("等快递20分钟，再帮我留意闹钟半小时",task(DELIVERY,20),task(CLOCK,30));
        ok("等家人半小时，也等快递20分钟",task(FAMILY,30),task(DELIVERY,20));
        ok("等外卖，留意闹钟",task(DELIVERY,0),task(CLOCK,0));
        ok("等家人半小时，别反复提醒；留意闹钟20分钟",new Item(FAMILY,30,true,ONCE),task(CLOCK,20));
        ok("等家人和快递",task(FAMILY,0),task(DELIVERY,0));
        ok("等快递20分钟，等家人半小时，留意闹钟15分钟",task(DELIVERY,20),task(FAMILY,30),task(CLOCK,15));
        ok("等家人、快递和客人",task(FAMILY,0),task(DELIVERY,0),task(GUEST,0));
        ok("留意门口，听厨房闹钟一刻钟",task(VISIT,0),task(CLOCK,15));
        ok("请帮我等女儿回家一小时；留意计时器响声四十五分钟。",task(FAMILY,60),task(CLOCK,45));
        ok("接下来十五分钟留意闹铃",task(CLOCK,15));
        ok("半小时内留意闹钟，二十分钟内等客人",task(CLOCK,30),task(GUEST,20));
        ok("闹钟响时提醒我",task(CLOCK,0));
        ok("闹钟响了就通知我，等妈妈回来半小时",task(CLOCK,0),task(FAMILY,30));
        ok("等爸爸 １０ 分钟\n听厨房计时器 １５ 分钟",task(FAMILY,10),task(CLOCK,15));
        ok("留意厨房的定时器两小时",task(CLOCK,120));
        ok("给我等访客两个小时，帮我留意客厅闹钟的声音",task(GUEST,120),task(CLOCK,0));
        ok("等朋友一百二十分钟，听闹钟1分钟",task(GUEST,120),task(CLOCK,1));
        ok("等家人回来一小时，没看到再提醒我；等快递十分钟，别反复提醒",
                new Item(FAMILY,60,true,RECHECK),new Item(DELIVERY,10,true,ONCE));
        ok("等外卖，没确认请再提醒一次；留意厨房的闹钟20分钟",new Item(DELIVERY,30,false,RECHECK),task(CLOCK,20));
        ok("等快递一刻钟，等维修师傅半小时",task(DELIVERY,15),task(GUEST,30));
        ok("等我哥回来，留意卧室的闹钟一小时",task(FAMILY,0),task(CLOCK,60));
        ok("我等家人半小时，留意已有的闹钟20分钟",task(FAMILY,30),task(CLOCK,20));
        ok("我在做饭，等家人半小时，快递来了只提醒一次",task(FAMILY,30),new Item(DELIVERY,30,false,ONCE));
        ok("我正在厨房洗碗，等家人半小时，快递来了只提醒一次，留意厨房计时器15分钟",
                task(FAMILY,30),new Item(DELIVERY,30,false,ONCE),task(CLOCK,15));
        ok("我戴着耳机，等外卖20分钟，没回应再提醒一次，留意闹钟15分钟",
                new Item(DELIVERY,20,true,RECHECK),task(CLOCK,15));
        ok("我听不太清楚。等家人半小时，等朋友十分钟",task(FAMILY,30),task(GUEST,10));
        ok("同时等快递和家人",task(DELIVERY,0),task(FAMILY,0));
        ok("帮我同时留意门口和厨房定时器",task(VISIT,0),task(CLOCK,0));
        ok("等快递15分钟并留意定时器10分钟",task(DELIVERY,15),task(CLOCK,10));
        ok("等我家人半小时，同时留意厨房已有的计时器45分钟",task(FAMILY,30),task(CLOCK,45));
        ok("等家人半小时，门响了就通知我；留意闹钟",task(FAMILY,30),task(CLOCK,0));
        ok("等一个人，叫我一下就好",new Item(VISIT,30,false,ONCE));
        ok("等家人和外卖",task(FAMILY,0),task(DELIVERY,0));
        ok("等闹钟半个小时，等快递一刻钟",task(CLOCK,30),task(DELIVERY,15));
        ok("帮我留意闹钟，等老朋友二十分钟",task(CLOCK,0),task(GUEST,20));
        ok("等我妈妈十分钟，等快递20分钟，留意闹铃半小时",task(FAMILY,10),task(DELIVERY,20),task(CLOCK,30));
    }

    private static void invalid() {
        reject("我在做饭，等家人和快递20分钟","我在做饭，先去开门，等快递20分钟","我在洗澡，别等家人，等客人",
                "我在做饭20分钟，等家人","我在做饭，帮我定个闹钟","我去洗个澡，等家人，等客人，等快递，听闹钟");
        reject(null,"", "  ","。","等".repeat(181),"等家人，，留意闹钟","，等家人","等朋友；","等客人和","等外卖，顺便",
                "等我女儿，看看门铃","留意闹钟好吗", "等家人，等家人","等快递和外卖","等朋友、邻居","等女儿和儿子","留意门口，等家人","等外卖，留意敲门声",
                "等家人，等快递，等客人，听厨房闹钟","留意闹钟，留意厨房计时器","等妈妈，等爸爸，听闹钟",
                "等家人和快递，只提醒一次","等家人和快递20分钟","等家人一小时和快递","等家人，别反复提醒和朋友","等家人或者等外卖",
                "等家人半小时，留意闹钟20分钟后","半小时后留意闹钟","等妈妈，明天留意计时器",
                "等家人20到30分钟，听闹钟","等家人0分钟","留意计时器-20分钟","留意闹钟1.5小时","留意闹钟两个半小时",
                "留意闹钟121分钟","留意闹钟0分钟","留意闹钟半小时一刻钟","留意闹钟几分钟","留意闹钟20秒",
                "留意闹钟，没看到再提醒","留意闹钟，别反复提醒","帮我设个20分钟闹钟","设定计时器30分钟",
                "20分钟后提醒我","开始计时十分钟","倒计时30分钟","等快递20分钟，再定一个闹钟","开个闹铃",
                "等妈妈，顺便拍照","等快递20分钟，同时查一下快递位置","听计时器响，帮我关火","等妈妈，自动开锁",
                "等家人，确认来人身份","等家人，记下谁来了","等快递，把门打开","等家人，来人请录像","等朋友，打电话给他",
                "等外卖20分钟，提醒我吃药","等爸爸，提个醒喝水","等外卖，播首歌","等客人，安排旅行","等客人，开空调",
                "等家人关灯","留意闹钟帮我买东西","等妈妈，顺便关掉炉子","帮我听闹钟然后报警","留意厨房计时器，关闭煤气",
                "等家人再去买菜","等门铃还要录下来","等家人半小时，关掉提醒","别等快递，留意闹钟","我没在等女儿",
                "闹钟响了吗","留意闹钟，今天会下雨吗","闹钟","快递","等朋友，帮我留意闹钟，取消上一个","等家人；给我发消息");
    }

    public static void main(String[] args) {
        tested=0;errors.setLength(0);
        plans();
        invalid();
        String[] clauses={"等家人30分钟","等快递20分钟","等客人一刻钟","留意闹钟十分钟"};
        Item[] expected={task(FAMILY,30),task(DELIVERY,20),task(GUEST,15),task(CLOCK,10)};
        for (int a=0;a<4;a++) for(int b=0;b<4;b++) if (a!=b) {
            ok(clauses[a]+"，"+clauses[b],expected[a],expected[b]);
            reject(clauses[a]+"，开灯，"+clauses[b]);
            for (int c=0;c<4;c++) if(c!=a && c!=b)
                ok(clauses[a]+"；"+clauses[b]+"，同时"+clauses[c],expected[a],expected[b],expected[c]);
        }
        List<Item> draft = HomeRequest.parse("等快递").items;
        try { draft.clear(); check(false,"Mutable task draft"); }
        catch (UnsupportedOperationException immutable) { check(true,""); }
        if (errors.length()!=0) throw new AssertionError(errors.toString());
        System.out.println("Household requests passed: "+tested);
    }
}
