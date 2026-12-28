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
        LinearLayout access=group();
        profile=heading(access,"",20);
        profile.setPadding(0,dp(12),0,dp(10));
        contrastControl(access);
        settingsRow(access,"显示模式与振动练习",R.drawable.ic_sound,0xff00796f,()->go(AccessActivity.class));
        settingsRow(access,"场景与提醒设置",R.drawable.ic_tune,0xff58616d,()->go(OptionsActivity.class));

        section("提醒与设备");
        LinearLayout devices=group();
        settingsRow(devices,"检查权限与手表",R.drawable.ic_watch,0xff34353a,()->go(SetupActivity.class));
        settingsRow(devices,"连接辅助设备",R.drawable.ic_devices,0xff2568c9,()->go(CompanionActivity.class));
        watch=text(layout,"",16);
        watch.setPadding(dp(12),0,dp(12),dp(5));

        section("来访与记录");
        LinearLayout history=group();
        settingsRow(history,"来访预约",R.drawable.ic_door,0xff00796f,()->go(AppointmentActivity.class));
        settingsRow(history,"近七天提醒回顾",R.drawable.ic_history,0xff6956b4,()->go(WeeklyActivity.class));
        settingsRow(history,"刚才没提醒？",R.drawable.ic_bell,0xffb94b12,()->go(MissedActivity.class));
        settingsRow(history,"提醒记录与反馈",R.drawable.ic_assist,0xff2568c9,()->go(HistoryActivity.class));

        section("数据与帮助");
        LinearLayout data=group();
        settingsRow(data,"隐私与数据管理",R.drawable.ic_person,0xff00796f,this::privacy);
        settingsRow(data,"诊断与测试工具",R.drawable.ic_tune,0xff58616d,()->go(DiagnosticsActivity.class));
        text(layout,"声音在本机处理，不保存录音。知更不能替代紧急报警设备。",16)
                .setPadding(dp(12),0,dp(12),dp(6));
        String number=AppFiling.read(this).number();
        if (!number.isEmpty()) {
            LinearLayout filing=card();
            heading(filing,"应用备案",22);
            text(filing,number,19).setTextIsSelectable(true);
            button(filing,"工信部备案查询",this::openRegistry);
        }
    }
    private LinearLayout group(){
        LinearLayout box=card();
        box.setPadding(box.getPaddingLeft(),dp(2),box.getPaddingRight(),dp(2));
        return box;
    }
    private void section(String title){
        TextView label=heading(layout,title,17);
        label.setTextColor(muted);
        label.setPadding(dp(12),dp(12),0,0);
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
        String mode=elder && hearing?"长辈模式＋醒目提醒":elder?"长辈模式":hearing?"听障模式":"标准模式";
        show(profile,mode+(largeType()?"\n":" · ")+(night?"夜航深色":"晴窗浅色"));
        show(watch,(microphone() && notifications()?"手机权限已开启":"手机权限待设置")+"\n"+WatchCheck.summary(app));
    }
}
