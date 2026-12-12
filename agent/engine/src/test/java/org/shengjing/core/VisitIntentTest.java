package org.shengjing.core;

import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

/** Authored development checks. Independent evaluation must exclude these inputs. */
public final class VisitIntentTest {
    private static int checked;

    private static void accept(String request, Goal goal, Mode mode, int minutes) {
        VisitIntent intent = VisitIntent.parse(request);
        checked++;
        if (!intent.understood || intent.goal != goal || intent.mode != mode ||
                intent.specifiedDuration != (minutes != 0) || intent.minutes != (minutes == 0 ? 30 : minutes) ||
                intent.hint.isEmpty() || intent.hint.contains(request))
            throw new AssertionError("Unexpected draft at check " + checked);
    }

    private static void reject(String... requests) {
        for (String request : requests) {
            VisitIntent intent = VisitIntent.parse(request);
            checked++;
            if (intent.understood || intent.goal != Goal.VISIT || intent.mode != Mode.AUTO ||
                    intent.minutes != 30 || intent.specifiedDuration || intent.hint.isEmpty())
                throw new AssertionError("Unexpected acceptance at check " + checked);
        }
    }

    public static void main(String[] args) {
        accept("半小时内等快递，别反复提醒", Goal.DELIVERY,Mode.ONCE,30);
        accept("等家人回来一小时，没看到再提醒我", Goal.FAMILY,Mode.RECHECK,60);
        accept("有客人，帮我留意门口", Goal.GUEST,Mode.AUTO,0);
        accept("等妈妈", Goal.FAMILY,Mode.AUTO,0);
        accept("等外卖1分钟", Goal.DELIVERY,Mode.AUTO,1);
        accept("帮我留意快递３０分钟", Goal.DELIVERY,Mode.AUTO,30);
        accept("等儿子半小时，只提醒我一次", Goal.FAMILY,Mode.ONCE,30);
        accept("朋友上门，帮我看门口一刻钟", Goal.GUEST,Mode.AUTO,15);
        accept("给我等访客两个小时", Goal.GUEST,Mode.AUTO,120);
        accept("等快递一百二十分钟", Goal.DELIVERY,Mode.AUTO,120);
        accept("等快递半小时，多提醒一次", Goal.DELIVERY,Mode.RECHECK,30);
        accept("等外卖，没确认请再提醒一次", Goal.DELIVERY,Mode.RECHECK,0);
        accept("留意快递半个小时", Goal.DELIVERY,Mode.AUTO,30);
        accept("等门铃十五分钟", Goal.VISIT,Mode.AUTO,15);
        accept("帮我留意外卖，未确认时再提醒", Goal.DELIVERY,Mode.RECHECK,0);
        accept("请等家里人回来，别重复提醒我", Goal.FAMILY,Mode.ONCE,0);
        accept("请帮忙注意快递", Goal.DELIVERY,Mode.AUTO,0);
        accept("帮我留意门口的访客半小时", Goal.GUEST,Mode.AUTO,30);
        accept("我在等门铃，持续半个小时", Goal.VISIT,Mode.AUTO,30);
        accept("等来访者", Goal.VISIT,Mode.AUTO,0);
        accept("请帮忙留意敲门声，别重复", Goal.VISIT,Mode.ONCE,0);
        accept("等快递，未确认就再提醒我", Goal.DELIVERY,Mode.RECHECK,0);
        accept("等外卖半小时，没看到就补提醒一次", Goal.DELIVERY,Mode.RECHECK,30);
        accept("我在等快递，一小时内只提醒一次", Goal.DELIVERY,Mode.ONCE,60);
        accept("快递要到了，帮我留意门铃", Goal.DELIVERY,Mode.AUTO,0);
        accept("外卖到了告诉我一声", Goal.DELIVERY,Mode.AUTO,0);
        accept("等快递半小时，没看到再震一次", Goal.DELIVERY,Mode.RECHECK,30);
        accept("等快递，没确认就再提醒一次", Goal.DELIVERY,Mode.RECHECK,0);
        accept("等快递，提示一次就可以", Goal.DELIVERY,Mode.ONCE,0);
        accept("等快递，不用一直提醒", Goal.DELIVERY,Mode.ONCE,0);
        accept("等快递，没看见要再提醒我", Goal.DELIVERY,Mode.RECHECK,0);
        accept("等家人30分钟，别反复振动", Goal.FAMILY,Mode.ONCE,30);
        accept("门口有客人敲门就提示我一次", Goal.GUEST,Mode.ONCE,0);
        accept("等邻居二十分钟，提醒一次", Goal.GUEST,Mode.ONCE,20);
        accept("等外卖半小时，没看到时再提醒一次就行", Goal.DELIVERY,Mode.RECHECK,30);
        accept("等家人一个半小时", Goal.FAMILY,Mode.AUTO,90);
        accept("帮我留意敲门声 1 0 分钟", Goal.VISIT,Mode.AUTO,10);
        accept("帮我等同事1个半钟头，只提醒一次", Goal.GUEST,Mode.ONCE,90);
        accept("家人来了，没确认再敲门时补个提醒", Goal.FAMILY,Mode.RECHECK,0);
        accept("留意门铃，同一趟来访只提醒一次", Goal.VISIT,Mode.ONCE,0);
        reject("我和家人刚刚回来", "我跟妈妈刚跑步回来。", "等家人两个半钟头");
        reject(null, "", " ", "等".repeat(100), "取消等候", "不要等快递", "不是等外卖", "我不等快递了",
                "别提醒我等家人", "给我设一个30分钟后收快递的闹钟", "等快递10到20分钟",
                "等快递1个小时30分", "等家人半小时后开始", "等快递，每十分钟提醒我", "等家人回来，提醒两次",
                "等客人半小时，只提醒一次，再提醒我一次", "等家人半小时，快递也要注意",
                "等家人半小时，看到后别再提醒我", "快递到了吗", "等家人0分钟", "等人来121分钟",
                "等家人两个半小时", "等外卖1.5小时", "等快递三十秒", "等外卖一百二十一分钟",
                "等快递负十五分钟", "等外卖-10分钟", "等家人一半小时", "朋友下午来访", "等家人8点到",
                "等家人今晚", "快递订单查询", "设置手机闹钟", "帮忙开门", "外卖来了给我拍照",
                "连续提醒我有人敲门", "关闭提醒", "等客人或者快递", "等家人回来，提醒我吃药");
        accept("我听力不好，帮我注意门口按铃的人", Goal.VISIT,Mode.AUTO,0);
        accept("听着门铃，我在等包裹，别多次振动", Goal.DELIVERY,Mode.ONCE,0);
        accept("今天朋友要来家里，没看见时又响门铃再通知我一回", Goal.GUEST,Mode.RECHECK,0);
        accept("帮我听门外敲门，第二回敲门也通知我", Goal.VISIT,Mode.RECHECK,0);
        accept("儿子下课要回家，只叫我一回就好", Goal.FAMILY,Mode.ONCE,0);
        reject("等人按铃时把声音录好", "等邻居敲门时替我把门推开", "等孩子来访后解锁门禁",
                "听见来访帮我发微信", "快递按铃后拍一下", "等外卖到了确认身份", "等外卖时帮我签收",
                "过二十分钟开始等门铃", "等家人，请别再通知我了", "给我听门口的声纹", "来访后录像保存");
        accept("等我哥过来，叫我一下就够", Goal.FAMILY,Mode.ONCE,0);
        accept("接下来俩钟头留意门口，等我妹", Goal.FAMILY,Mode.AUTO,120);
        accept("等邻居，没按下确认又有人按铃就补一次", Goal.GUEST,Mode.RECHECK,0);
        accept("快递快到了，每次有人来只提示我一回", Goal.DELIVERY,Mode.ONCE,0);
        accept("我在等外卖，没点确认又敲的话再提示一下", Goal.DELIVERY,Mode.RECHECK,0);
        accept("等一个人，叫我一下就好", Goal.VISIT,Mode.ONCE,0);
        reject("等包裹，看看还有多远", "家人回来时帮我转告他", "等家人，问他在哪里",
                "外卖骑手到哪了", "包裹到了帮我跟快递员说不要敲门", "有人敲门先问对方名字",
                "朋友来了帮我通知他", "客人来访，每次按门铃都提醒我", "等门口的客人几分钟");
        System.out.println("Visitor draft checks passed: " + checked);
    }
}
