package org.shengjing.phone;

import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Personal preferences and device state. Never implies that an alert was delivered. */
public final class PersonalActivity extends PhoneScreen {
    private TextView profile,watch;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        heading(layout,"我的",28);
        LinearLayout access=card();
        access.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        profile=heading(access,"",23);
        text(access,"选择适合你的字号和节奏，也可以请家人当面协助。",18);
        primary(button(access,"显示模式与振动练习",()->go(AccessActivity.class)));
        navigation(access,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        LinearLayout devices=card();
        heading(devices,"提醒与设备",22);
        watch=text(devices,"",17);
        navigation(devices,"检查权限与手表",R.drawable.ic_watch,SetupActivity.class);
        navigation(devices,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
        navigation(devices,"来访预约",R.drawable.ic_door,AppointmentActivity.class);
        navigation(devices,"近七天提醒回顾",R.drawable.ic_history,WeeklyActivity.class);
        navigation(devices,"刚才没提醒？",R.drawable.ic_bell,MissedActivity.class);
        navigation(devices,"提醒记录与反馈",R.drawable.ic_history,HistoryActivity.class);
        LinearLayout data=card();
        heading(data,"数据与帮助",22);
        text(data,"声音在本机处理，不保存录音。声境不能替代紧急报警设备。",17);
        button(data,"隐私与数据管理",this::privacy);
        button(data,"诊断与测试工具",()->go(DiagnosticsActivity.class));
    }
    @Override void refresh(){
        show(profile,(elder && hearing?"长辈模式＋醒目提醒":elder?"长辈模式":hearing?"听障模式":"标准模式")+(night?" · 深色":" · 浅色"));
        long confirmed=app.store.watchConfirmedAt();
        show(watch,(microphone() && notifications()?"手机权限已开启":"手机权限待设置")+
                (confirmed>0?"\n上次确认手表收到提醒 "+MainActivity.date(confirmed):"\n手表同步待测试"));
    }
}
