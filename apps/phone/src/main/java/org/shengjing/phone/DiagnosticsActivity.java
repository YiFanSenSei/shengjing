package org.shengjing.phone;

import android.content.*;
import android.os.*;
import android.widget.*;
import org.shengjing.core.Policy;
public final class DiagnosticsActivity extends PhoneScreen {
    private TextView diagnostics, delayed, access, sessionSummary, performance;
    private String version;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        heading(layout,"诊断与测试工具",28);
        try {
            version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;
        } catch(android.content.pm.PackageManager.NameNotFoundException e) {
            version="未知";
        }
        button(layout,"现场演示与锁屏核对",()->go(FieldDemoActivity.class));
        LinearLayout recognition=card();
        heading(recognition,"识别选项",22);
        toggle(recognition,"居家声音增强模式（试验）",app.policy.isEnhanced(),(button,on)->{
            app.policy.setEnhanced(on);
            app.saveSettings();
        });
        text(recognition,"较轻的声音也可能触发提醒，误报可能增多。",17);
        toggle(recognition,"门铃与敲门多窗口识别（试验）",app.policy.isTemporal(),(button,on)->{
            app.policy.setTemporal(on);
            app.saveSettings();
        });
        text(recognition,"同时打开两个选项可分析门铃的音调变化。遇到难以区分的机械铃声会先显示“铃声待确认”。",17);
        LinearLayout session=card();
        heading(session,"最近一次监听",22);
        sessionSummary=text(session,"",18);
        heading(session,"连续监听表现",20);
        performance=text(session,"",17);
        text(session,"P95 表示 95% 的推理窗口在该时间内进入处理，含过期窗口。未推理和队列丢弃的窗口单独计数，不计通知和手表耗时。CPU 时间覆盖整个应用，电量变化包含其他应用及亮屏，约每 30 秒更新。",15);
        diagnostics=text(layout,"",16);
        access=text(layout,"",16);
        delayed=text(layout,"",16);
        text(layout,"设备连通测试（下列按钮不代表识别成功）",16);
        for(Policy.Kind k:Policy.Kind.values()) button(layout,"发送模拟"+k.title,()-> {
            if(!notificationsOrSetup()) return;
            Alerts.show(this,app.policy.simulate(k,SystemClock.elapsedRealtime()));
        });
        button(layout,"10 秒后发送模拟敲门（锁屏测试）",()-> {
            if(notificationsOrSetup()) app.delayedTest.schedule();
        });
        button(layout,"取消延迟测试",()->app.delayedTest.cancel());
        text(layout,"锁屏测试：点击延迟按钮后手动锁屏，观察手表。测试会短暂保持处理器运行，最多 20 秒，不点亮屏幕；不代表长期后台监听已通过。",14);
        button(layout,"确认最近一次提醒",()->sendBroadcast(new Intent(this,FeedbackReceiver.class).setAction("ACK").putExtra("id",app.latestId)));
        button(layout,"最近一次是误报",()->sendBroadcast(new Intent(this,FeedbackReceiver.class).setAction("FALSE_ALARM").putExtra("id",app.latestId)));
        button(layout,"声音模型与素材署名",() -> credits("声音模型与素材署名","credits.txt"));
        button(layout,"端侧推理组件许可",() -> credits("LiteRT 1.4.2 · 开源许可","LiteRT-LICENSE.txt"));
        button(layout,"返回首页",this::finish);
    }
    private void credits(String title, String asset) {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                getAssets().open(asset), java.nio.charset.StandardCharsets.UTF_8))) {
            String text = reader.lines().collect(java.util.stream.Collectors.joining("\n"));
            new android.app.AlertDialog.Builder(this).setTitle(title)
                    .setMessage(text).setPositiveButton("关闭", null).show();
        } catch (java.io.IOException missing) {
            Toast.makeText(this, "无法读取许可说明，请重新安装完整版。", Toast.LENGTH_LONG).show();
        }
    }
    private boolean notificationsOrSetup(){
        if(notifications())return true;
        go(SetupActivity.class);return false;
    }
    @Override protected void onResume(){app.diagnosticsVisible=true;super.onResume();}
    @Override protected void onPause(){app.diagnosticsVisible=false;super.onPause();}
    @Override void refresh(){
        show(sessionSummary,app.sessionReport.summary(SystemClock.elapsedRealtime()));
        show(performance, app.sessionReport.performance());
        long age=(SystemClock.elapsedRealtime()-app.diagnosticsUpdatedAt)/1000;
        show(diagnostics,app.status+"\n"+app.diagnostics+(app.listening && age>=3?"\n采集诊断已 "+age+" 秒未更新":""));
        show(delayed,app.delayedTest.status+"\n"+app.lastFeedback);
        StringBuilder report=new StringBuilder("版本 ").append(version);
        for(Policy.Kind k:Policy.Kind.values()){
            String channel=TouchSignals.resolve(this,Alerts.channel(k,app.policy.getScene()));
            android.app.NotificationChannel config=getSystemService(android.app.NotificationManager.class).getNotificationChannel(channel);
            report.append("\n").append(k.title).append("：").append(!Alerts.available(this,channel)?"系统通知被阻止":
                config!=null && config.shouldVibrate()?"允许振动":"振动关闭");
        }
        if (!Alerts.available(this,"uncertain_ring") || !Alerts.available(this,"ALARM")) {
            report.append("\n待确认铃声通知受阻，请同时检查闹钟和待确认铃声通知。");
        }
        PowerManager power=getSystemService(PowerManager.class);
        report.append("\n电池优化：").append(power.isIgnoringBatteryOptimizations(getPackageName())?"已豁免":"受系统优化");
        report.append("\n系统省电模式").append(power.isPowerSaveMode() ? "已开启" : "已关闭");
        show(access,report.toString());
    }
}
