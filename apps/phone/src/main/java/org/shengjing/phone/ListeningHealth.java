package org.shengjing.phone;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.SystemClock;
import java.util.EnumSet;
import java.util.StringJoiner;
import org.shengjing.core.Policy.Kind;

/** Readiness of this handset, never a claim about watch delivery or physical vibration. */
final class ListeningHealth {
    final EnumSet<Kind> enabled=EnumSet.noneOf(Kind.class);
    final EnumSet<Kind> open=EnumSet.noneOf(Kind.class);
    final EnumSet<Kind> tactile=EnumSet.noneOf(Kind.class);
    final boolean notify,mic,blank,stalled,quiet,ringBlocked,stopBlocked,statusBlocked;
    final String headline,detail;

    private static boolean permitted(App app,String permission) {
        return app.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    ListeningHealth(App app) {
        NotificationManager manager=app.getSystemService(NotificationManager.class);
        notify=(Build.VERSION.SDK_INT<33 || permitted(app,Manifest.permission.POST_NOTIFICATIONS))
            && manager.areNotificationsEnabled();
        mic=permitted(app,Manifest.permission.RECORD_AUDIO);
        quiet=app.policy.isQuiet();
        blank=app.listening && app.blankInput;
        boolean reconnecting=app.listening && app.sessionReport.recovering() && !blank;
        boolean interrupted=app.stalled(SystemClock.elapsedRealtime());
        boolean waiting=app.listening && app.sessionReport.awaitingSignal() && !blank;
        stalled=reconnecting || interrupted || waiting;
        for(Kind kind:Kind.values()){
            if(!app.policy.isEnabled(kind))continue;
            enabled.add(kind);
            if(!notify)continue;
            String id=Alerts.channel(kind,app.policy.getScene());
            NotificationChannel channel=manager.getNotificationChannel(TouchSignals.resolve(app,id));
            if(channel==null || channel.getImportance()==NotificationManager.IMPORTANCE_NONE)continue;
            open.add(kind);
            if(channel.shouldVibrate() && channel.getImportance()>=NotificationManager.IMPORTANCE_DEFAULT)
                tactile.add(kind);
        }
        ringBlocked=open.contains(Kind.ALARM) && app.policy.isTemporal() && !Alerts.available(app,Alerts.UNCERTAIN);
        stopBlocked=notify && !Alerts.available(app,Alerts.INTERRUPTED);
        statusBlocked=notify && !Alerts.available(app,Alerts.STATUS);
        if(quiet) {
            headline="提醒已暂停";
            String end=app.pauseLabel();
            String input=!app.listening?"":!mic?"麦克风权限已关闭。":reconnecting?"正在恢复收音。":
                    interrupted?"声音处理已中断。":blank?"当前收到空白音频。":
                    waiting || app.sessionReport.windows==0?"正在等待声音输入。":"仍在收音。";
            detail=input+(end.isEmpty()?"需手动恢复。":end+"。")+"任务按原时间到期，暂停期间不补发。";
        } else if(!mic) {
            headline="麦克风不可用";
            detail="请先允许使用麦克风。";
        } else if(reconnecting) {
            headline="正在恢复收音";
            detail=app.sessionReport.recoveryDetail();
        } else if(interrupted) {
            headline="声音处理已中断";
            detail="可能漏掉声音。请检查麦克风占用，若一直未恢复，请停止后重新开始监听。";
        } else if(blank) {
            headline="收不到声音";
            detail="连续收到空白音频。请检查麦克风开关和其他应用占用。";
        } else if(waiting) {
            headline="正在等待声音输入";
            detail="目前只收到空白音频，请检查麦克风开关。";
        } else if(enabled.isEmpty()) {
            headline="仅供声音学习";
            detail="未选择关注声音。请在场景与提醒设置中选择声音。";
        } else if(open.isEmpty()) {
            headline="声音通知被阻止";
            detail=notify?"所有关注声音的通知均被关闭。请检查通知类别。":"请开启手机通知。";
        } else if(open.size()<enabled.size()) {
            headline="部分提醒受阻";
            detail=missing(enabled,open)+"通知已关闭，其他提醒仍可使用。";
        } else if(open.size()>tactile.size()) {
            headline="振动设置待检查";
            detail=missing(open,tactile)+"可能只有文字提示。";
        } else if(ringBlocked || stopBlocked || statusBlocked) {
            headline="部分提示受阻";
            detail=(ringBlocked?"待确认铃声通知已关闭。":"")+(stopBlocked?"监听中断通知已关闭。":"")
                    +(statusBlocked?"监听状态通知已关闭。":"");
        } else if(restricted(app,manager)) {
            headline="系统可能限制振动";
            detail="请检查手机的静音或勿扰模式，并单独测试手表。";
        } else {
            headline="";
            detail="";
        }
    }

    private static boolean restricted(App app,NotificationManager manager){
        int filter=manager.getCurrentInterruptionFilter();
        if(filter==NotificationManager.INTERRUPTION_FILTER_NONE ||
                filter==NotificationManager.INTERRUPTION_FILTER_ALARMS ||
                filter==NotificationManager.INTERRUPTION_FILTER_PRIORITY)return true;
        AudioManager audio=app.getSystemService(AudioManager.class);
        return audio!=null && audio.getRingerMode()==AudioManager.RINGER_MODE_SILENT;
    }

    // Vibration is advisory. Text-only notifications can still reach the user.
    String taskBlock(boolean door,boolean alarm) {
        if(quiet)return "提醒已暂停。"+(mic && !stalled && !blank?"仍在收音。":"")+"请先恢复真实提醒。";
        if(!mic)return "请先允许麦克风权限。";
        if(stalled || blank || open.isEmpty())return headline+"。"+detail;
        if(alarm && !open.contains(Kind.ALARM))return "请先开启闹钟提醒，并允许对应的系统通知。";
        if(door && !open.contains(Kind.KNOCK) && !open.contains(Kind.DOORBELL))
            return "请开启敲门或门铃提醒，并允许对应的系统通知。";
        return "";
    }

    boolean available(Kind kind){ return open.contains(kind); }
    boolean noDelivery(){return open.isEmpty() || quiet;}
    private static String missing(EnumSet<Kind> all,EnumSet<Kind> usable){
        StringJoiner names=new StringJoiner("、");
        for(Kind k:all)if(!usable.contains(k))names.add(k.title);
        return names.toString();
    }
}
