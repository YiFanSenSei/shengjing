package org.shengjing.phone;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.DateFormat;
import java.util.Date;
import java.util.EnumMap;
import java.util.StringJoiner;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

public final class MainActivity extends PhoneScreen {
    private TextView status, mode, latest, watch, waitTitle, waitHint;
    private Button listen, history, setup, recovery, quiet, detail, acknowledge, waitAction, notificationsHelp;
    private final EnumMap<Policy.Kind,Button> channelHelp=new EnumMap<>(Policy.Kind.class);
    private long displayedRevision=-1;
    private long displayedId=-1;
    private boolean showingWait;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        titled(layout,"声境",30,R.drawable.ic_sound);
        buildMonitor();
        LinearLayout arrival=card();
        waitTitle=titled(arrival,"等人来访",22,R.drawable.ic_door);
        waitHint=text(arrival,"",17);
        waitAction=button(arrival,"等候 30 分钟",this::toggleWait);
        LinearLayout recent=card();
        titled(recent,"最近提醒",22,R.drawable.ic_history);
        latest=text(recent,"",19);
        latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        acknowledge=button(recent,"已看到",()->sendBroadcast(new Intent(this,FeedbackReceiver.class)
            .setAction("ACK").putExtra("id",displayedId)));
        primary(acknowledge);
        detail=button(recent,"查看这条提醒",()->startActivity(new Intent(this,HistoryActivity.class)
            .putExtra("eventId",displayedId)));
        history=button(recent,"查看提醒记录与反馈",()->go(HistoryActivity.class));

        LinearLayout devices=card();
        heading(devices,"我的设备与声音",22);
        watch=text(devices,"",17);
        setup=button(devices,"设置权限与手表",()->go(SetupActivity.class));
        navigation(devices,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        navigation(devices,"学习家里的声音",R.drawable.ic_sound,SoundLearningActivity.class);
        navigation(devices,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
        text(layout,"声音在本机处理，不保存录音。请勿将声境用于紧急报警。",16);
        button(layout,"诊断与测试工具",()->go(DiagnosticsActivity.class));
    }

    private TextView titled(LinearLayout parent,String title,int size,int icon) {
        TextView label=heading(parent,title,size);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0);
        label.setCompoundDrawablePadding(dp(10));
        return label;
    }

    private void buildMonitor(){
        LinearLayout monitor=card();
        monitor.setBackground(shape(GREEN,22));
        status=heading(monitor,"",26);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setTextColor(WHITE);
        mode=text(monitor,"",18);
        mode.setTextColor(WHITE);
        listen=button(monitor,"开始监听",this::toggleListening);
        listen.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        listen.setTextSize(21);
        listen.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3315584b),shape(0xffb9f5db,14),null));
        quiet=button(monitor,"暂停真实提醒",()->{app.setQuiet(!app.policy.isQuiet());refresh();});
        recovery=button(monitor,"检查设备设置",()->go(SetupActivity.class));
        notificationsHelp=button(monitor,"开启手机通知",()->go(SetupActivity.class));
        for(Policy.Kind kind:Policy.Kind.values()){
            channelHelp.put(kind,button(monitor,"",()->{
                String id=Alerts.channel(kind,app.policy.getScene());
                if(getSystemService(NotificationManager.class).getNotificationChannel(id)==null)systemSettings(true);
                else channelSettings(id);
            }));
        }
    }

    @Override void refresh(){
        show(status,app.status.startsWith("正在本机监听")?"正在监听":app.status);
        show(listen,app.listening?"停止监听":"开始监听");
        quiet.setVisibility(app.listening || app.policy.isQuiet()?View.VISIBLE:View.GONE);
        show(quiet,app.policy.isQuiet()?"恢复真实提醒":"暂停真实提醒");
        recovery.setVisibility(app.sessionReport.state.needsAttention()?View.VISIBLE:View.GONE);
        boolean notify=notifications();
        boolean mic=microphone();
        notificationsHelp.setVisibility(!notify && mic?View.VISIBLE:View.GONE);
        NotificationManager manager=getSystemService(NotificationManager.class);
        int enabled=0, available=0;
        StringJoiner names=new StringJoiner("、");
        StringJoiner visitorSounds=new StringJoiner("、");
        for(Policy.Kind kind:Policy.Kind.values()){
            Button fix=channelHelp.get(kind);
            if(!app.policy.isEnabled(kind)){
                fix.setVisibility(View.GONE);
                continue;
            }
            enabled++;
            names.add(kind.title);
            if(!notify){
                fix.setVisibility(View.GONE);
                continue;
            }
            NotificationChannel channel=manager.getNotificationChannel(Alerts.channel(kind,app.policy.getScene()));
            boolean open=channel!=null && channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
            if(open){
                available++;
                if(kind!=Policy.Kind.ALARM)visitorSounds.add(kind.title);
            }
            if(!open || !channel.shouldVibrate()){
                show(fix,kind.title+(open?"手机通知未启用振动，去设置":"通知已关闭，去设置"));
                fix.setVisibility(View.VISIBLE);
            }else fix.setVisibility(View.GONE);
        }
        String delivery="";
        if(app.policy.isQuiet())delivery=app.listening?"提醒已暂停，仍在收音":"提醒已暂停";
        else if(enabled==0)delivery="请在场景与提醒设置中选择声音";
        else if(!mic || !notify)delivery="开始前需要麦克风和通知权限";
        else if(available==0)delivery="声音通知被阻止";
        else if(available<enabled)delivery="部分声音通知被阻止";
        long age=app.sessionReport.sinceLastWindow(SystemClock.elapsedRealtime());
        boolean stalled=app.listening && app.status.startsWith("正在本机监听") && age>=5000;
        if(stalled)delivery="声音处理暂时中断，请检查诊断信息";
        String link=app.companion.active()?"\n"+app.companion.status():"";
        show(mode,app.policy.getScene().title+(enabled>0?"  ·  "+names:"")+(delivery.isEmpty()?"":"\n"+delivery)+link);
        updateWait(visitorSounds.toString(),mic && notify,stalled);
        long confirmed=app.store.watchConfirmedAt();
        String lastTest=confirmed==0?"手表同步待测试":"上次确认手表收到提醒 "+date(confirmed);
        show(watch,(mic && notify?"手机权限已开启":"手机权限待设置")+"\n"+lastTest);
        show(setup,mic && notify && confirmed>0?"检查权限与手表":"设置权限与手表");
        if(displayedRevision!=app.historyRevision)updateRecent();
    }

    private void updateWait(String sounds,boolean permissions,boolean stalled){
        long remaining=app.waitRemainingMs();
        boolean active=remaining>0;
        showingWait=active;
        String reason="";
        if(!app.listening)reason="请先开始监听，再开启来访等候。";
        else if(!permissions)reason="请在设备设置中允许麦克风和通知。";
        else if(app.policy.isQuiet())reason="提醒已暂停，恢复后才能收到来访提醒。";
        else if(stalled)reason="请先恢复声音处理。";
        else if(sounds.isEmpty())reason="请先开启敲门或门铃提醒和对应的系统通知。";
        show(waitTitle,active?"等候中 · 剩余 "+((remaining+59999)/60000)+" 分钟":"等人来访");
        show(waitHint,reason.isEmpty()?"关注"+sounds+"。若你未确认，又听到来访声，最多补提醒一次。":reason);
        waitHint.setTextColor(active && !reason.isEmpty()?WARNING:MUTED);
        show(waitAction,active?"结束等候":"等候 30 分钟");
        waitAction.setEnabled(active || reason.isEmpty());
        waitAction.setTextColor(waitAction.isEnabled()?GREEN:MUTED);
    }

    private void toggleWait(){
        // A tap on “end” during the final second must not start a new half hour.
        if(showingWait)app.endWait();
        else if(waitAction.isEnabled())app.beginWait();
        refresh();
    }

    private void updateRecent(){
        displayedRevision=app.historyRevision;
        displayedId=app.latestId;
        EventHistory.Entry e=app.history.find(displayedId);
        detail.setVisibility(e==null?View.GONE:View.VISIBLE);
        boolean pending=e!=null && !e.simulated && e.feedback==EventHistory.Feedback.PENDING;
        acknowledge.setVisibility(pending?View.VISIBLE:View.GONE);
        show(latest,e==null?"还没有提醒记录":(e.simulated?"测试提醒 · ":"")+e.title()+"\n"+date(e.time)+" · "+
            HistoryActivity.deliveryText(e.delivery)+" · "+HistoryActivity.feedbackText(e.feedback));
        int count=0;
        for(Policy.Scene scene:Policy.Scene.values())for(Policy.Kind kind:Policy.Kind.values())
            if(kind!=Policy.Kind.ALARM && !app.policy.isLessFrequent(scene,kind) && app.frequentReports(scene,kind)>=App.REPORTS_NEEDED)count++;
        show(history,count==0?"查看提醒记录与反馈":"查看提醒记录与反馈（"+count+" 条建议）");
    }
    static String date(long time){return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time));}
}
