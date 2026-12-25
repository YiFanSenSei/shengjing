package org.shengjing.phone;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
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
        contrastControl(access);
        primary(button(access,"显示模式与振动练习",()->go(AccessActivity.class)));
        navigation(access,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        LinearLayout devices=card();
        mark(heading(devices,"提醒与设备",22),R.drawable.ic_watch);
        watch=text(devices,"",17);
        navigation(devices,"检查权限与手表",R.drawable.ic_watch,SetupActivity.class);
        navigation(devices,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
        navigation(devices,"来访预约",R.drawable.ic_door,AppointmentActivity.class);
        navigation(devices,"近七天提醒回顾",R.drawable.ic_history,WeeklyActivity.class);
        navigation(devices,"刚才没提醒？",R.drawable.ic_bell,MissedActivity.class);
        navigation(devices,"提醒记录与反馈",R.drawable.ic_history,HistoryActivity.class);
        LinearLayout data=card();
        mark(heading(data,"数据与帮助",22),R.drawable.ic_devices);
        text(data,"声音在本机处理，不保存录音。知更不能替代紧急报警设备。",17);
        button(data,"隐私与数据管理",this::privacy);
        button(data,"诊断与测试工具",()->go(DiagnosticsActivity.class));
        String number=AppFiling.read(this).number();
        if (!number.isEmpty()) {
            LinearLayout filing=card();
            heading(filing,"应用备案",22);
            text(filing,number,19).setTextIsSelectable(true);
            button(filing,"工信部备案查询",this::openRegistry);
        }
    }
    private void openRegistry(){
        Uri registry=Uri.parse("https://beian.miit.gov.cn/");
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,registry).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            new AlertDialog.Builder(this).setTitle("无法打开浏览器")
                    .setMessage("请在其他浏览器中打开工信部备案查询页面\n"+registry)
                    .setPositiveButton("知道了",null).show();
        }
    }
    @Override void refresh(){
        show(profile,(elder && hearing?"长辈模式＋醒目提醒":elder?"长辈模式":hearing?"听障模式":"标准模式")+(night?" · 夜航深色":" · 晴窗浅色"));
        show(watch,(microphone() && notifications()?"手机权限已开启":"手机权限待设置")+"\n"+WatchCheck.summary(app));
    }
}
