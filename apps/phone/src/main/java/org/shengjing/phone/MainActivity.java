package org.shengjing.phone;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.view.Gravity;
import android.widget.ImageButton;
import android.graphics.Typeface;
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
import org.shengjing.core.HomeAgent;
import org.shengjing.core.ListeningConditions.Hint;
import org.shengjing.core.Policy;

public final class MainActivity extends PhoneScreen {
    private Button assistant,houseButton;
    private TextView homeStatus, placementText;
    private Button pendingList, hidePlacement, checkInput;
    private TextView status, mode, latest, watch, waitTitle, waitHint;
    private Button listen, history, setup, recovery, quiet, detail, acknowledge, waitAction, notificationsHelp;
    private final EnumMap<Policy.Kind,Button> channelHelp=new EnumMap<>(Policy.Kind.class);
    private long displayedRevision=-1;
    private long displayedId=-1;
    private boolean showingWait;
    private long displayedWaitId;
    private SoundLens lens;
    private LinearLayout recent,arrival,house,priority,usual,placement;
    private TextView scene, deliveryHint, latestMeta, recentTitle;
    private boolean pendingReminder, promotedHouse;
    private final java.util.function.DoubleConsumer onLevel=dbfs->lens.level(dbfs);
    private Boolean wasListening, wasEnabled;

    @Override protected void onResume(){
        displayedRevision=-1; // Recheck age after returning from the lock screen.
        super.onResume();
        app.levelListener=onLevel;
        lens.invalidate();
    }

    @Override protected void onPause(){
        if(app.levelListener==onLevel)app.levelListener=null;
        lens.rest();
        super.onPause();
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        buildHeader();
        priority=stack();
        buildMonitor();
        usual=stack();
        house=card(usual);
        homeStatus=heading(house,"",20);
        homeStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        houseButton=button(house,"家庭助手 · 安排任务",()->go(HomeActivity.class));
        primary(houseButton);
        recent=card(usual);
        recentTitle=titled(recent,"最近提醒",22,R.drawable.ic_history);
        latest=text(recent,"",19);
        latestMeta=text(recent,"",16);
        latest.setCompoundDrawablePadding(dp(10));
        latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        acknowledge=button(recent,"已看到",()->sendBroadcast(new Intent(this,FeedbackReceiver.class)
            .setAction("ACK").putExtra("id",displayedId)));
        primary(acknowledge);
        pendingList=button(recent,"查看待反馈提醒",()->startActivity(
                new Intent(this,HistoryActivity.class).putExtra(HistoryActivity.PENDING_ONLY,true)));
        detail=button(recent,"查看这条提醒",()->startActivity(new Intent(this,HistoryActivity.class)
            .putExtra("eventId",displayedId)));
        history=button(recent,"查看提醒记录与反馈",()->go(HistoryActivity.class));

        linkStyle(history,0);
        arrival=card();
        waitTitle=titled(arrival,"等人来访",22,R.drawable.ic_door);
        waitHint=text(arrival,"",17);
        assistant=button(arrival,"来访助手",()->go(VisitActivity.class));
        primary(assistant);
        waitAction=button(arrival,"等候 30 分钟",this::toggleWait);
        LinearLayout devices=card();
        heading(devices,"我的设备与声音",22);
        watch=text(devices,"",17);
        setup=button(devices,"设置权限与手表",()->go(SetupActivity.class));
        linkStyle(setup,R.drawable.ic_watch);
        navigation(devices,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        navigation(devices,"学习家里的声音",R.drawable.ic_sound,SoundLearningActivity.class);
        navigation(devices,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
        text(layout,"声音在本机处理，不保存录音。请勿将声境用于紧急报警。",16);
        button(layout,"隐私与数据管理",this::privacy);
        button(layout,"诊断与测试工具",()->go(DiagnosticsActivity.class));
    }

    private LinearLayout stack(){
        LinearLayout group=new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        layout.addView(group,new LinearLayout.LayoutParams(-1,-2));
        return group;
    }

    // Keep the real sound above any simultaneous suggestion, including at 200% font size.
    private void arrangeCards(){
        place(recent,pendingReminder?priority:usual,pendingReminder);
        place(house,promotedHouse?priority:usual,!promotedHouse);
    }

    private void place(LinearLayout card,LinearLayout target,boolean first){
        if(card.getParent()==target)return;
        ((LinearLayout)card.getParent()).removeView(card);
        target.addView(card,first?0:target.getChildCount());
    }

    private void privacy(){
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(8),dp(20),dp(12));
        scroll.addView(body);
        heading(body,"麦克风与通知",20);
        text(body,"监听时在本机识别声音，锁屏后也可能继续收音。暂停提醒仍在收音，请在首页点“停止监听”关闭麦克风。",17);
        text(body,"手机通知可同步到手表。连接辅助设备时，通过蓝牙交换声音分数和数据新鲜度，不传录音。可在“连接辅助设备”里断开。",17);
        button(body,"管理系统权限",()->systemSettings(false));
        heading(body,"本机保存的数据",20);
        text(body,"保留最近 100 条提醒。在记录页点“清空全部提醒记录”也会删除反馈、家庭习惯和来访偏好，并结束助手任务。",17);
        button(body,"管理提醒记录",()->go(HistoryActivity.class));
        text(body,"你确认记住的家庭习惯可在“家庭助手”逐类忘记。保存过的声音特征需在“学习家里的声音”中单独删除。",17);
        text(body,"常用组合学习默认关闭。开启后只在本机保留最近 12 次主动安排的居家组合和时长，可撤回、清空或关闭。",17);
        button(body,"管理声音特征",()->go(SoundLearningActivity.class));
        heading(body,"家庭计划",20);
        if(BuildConfig.CLOUD_PLANS){
            text(body,"检查团队邀请码时，只向你填写的服务发送邀请码，不发送任务，不调用模型。",17);
            text(body,"默认在本机规划。每次点“同意并发送这一次”，才会将核对的原句、任务类别和场景线索发给所选服务。真实模式会转交 DeepSeek。不上传录音、提醒记录或家庭习惯。",17);
            text(body,"发送前可点“返回本机规划”取消。已经发出的内容无法撤回。下次仍需单独同意。",17);
            if(PhonePair.enabled()) text(body,"在“家庭助手”点“忘记电脑配对”可移除临时连接信息。",17);
        } else text(body,"此版本只在本机规划，不联网发送任务。",17);
        button(body,"查看家庭助手与习惯",()->go(HomeActivity.class));
        new android.app.AlertDialog.Builder(this).setTitle("隐私与数据管理").setView(scroll)
                .setPositiveButton("关闭",null).show();
    }

    private TextView titled(LinearLayout parent,String title,int size,int icon) {
        TextView label=heading(parent,title,size);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0);
        label.setCompoundDrawablePadding(dp(10));
        return label;
    }

    private void buildHeader(){
        LinearLayout bar=new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        layout.addView(bar,new LinearLayout.LayoutParams(-1,-2));
        TextView name=titled(bar,"声境",28,R.drawable.ic_sound);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        scene=text(bar,"",16);
        scene.setTextColor(BLUE);
        scene.setPadding(dp(8),dp(5),dp(13),dp(5));
        if(largeType())scene.setVisibility(View.GONE);
        ImageButton settings=new ImageButton(this);
        settings.setContentDescription("场景与提醒设置");
        settings.setImageResource(R.drawable.ic_tune);
        settings.setBackground(Glass.control(this,Glass.SHEET,25));
        settings.setOnClickListener(v->go(OptionsActivity.class));
        bar.addView(settings,new LinearLayout.LayoutParams(dp(48),dp(48)));
    }

    private void buildMonitor(){
        lens=new SoundLens(this,layout);
        LinearLayout monitor=new LinearLayout(this);
        monitor.setOrientation(LinearLayout.VERTICAL);
        monitor.setGravity(Gravity.CENTER_HORIZONTAL);
        monitor.setPadding(dp(4),0,dp(4),dp(10));
        layout.addView(monitor,new LinearLayout.LayoutParams(-1,-2));
        status=heading(monitor,"",27);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0,0,0,0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        mode=text(monitor,"",17);
        mode.setGravity(Gravity.CENTER);
        deliveryHint=text(monitor,"",16);
        deliveryHint.setGravity(Gravity.CENTER);
        listen=button(monitor,"开始监听",this::toggleListening);
        primary(listen);
        type(listen,21);
        listen.setElevation(dp(3));
        listen.setLayoutParams(new LinearLayout.LayoutParams(
                largeType() || getResources().getConfiguration().screenWidthDp<340?-1:dp(254),-2));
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
        placement=card();
        placementText=text(placement,"",18);
        placementText.setTextColor(WARNING);
        placementText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hidePlacement=button(placement,"收起这次建议",()->{
            app.conditions.hidePlacement();
            refresh();
        });
        checkInput=button(placement,"检查麦克风设置",()->go(SetupActivity.class));
        placement.setVisibility(View.GONE);
    }

    @Override void refresh(){
        if(wasListening==null || wasListening!=app.listening){
            wasListening=app.listening;
            listen.setBackground(Glass.control(this,app.listening?Glass.STOP:Glass.PRIMARY,30));
        }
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
        boolean running=app.listening && app.status.startsWith("正在本机监听") && !stalled;
        show(status,stalled?"监听已中断":running?(app.policy.isQuiet()?"提醒已暂停":"正在监听"):app.status);
        status.setTextColor(stalled || app.policy.isQuiet()?WARNING:INK);
        lens.state(running,app.policy.isQuiet());
        show(scene,app.policy.getScene().title);
        String prefix=largeType()?app.policy.getScene().title+"\n":"";
        show(mode,prefix+(enabled>0?names.toString():"未选择关注声音")+link);
        show(deliveryHint,delivery);
        deliveryHint.setVisibility(delivery.isEmpty()?View.GONE:View.VISIBLE);
        deliveryHint.setTextColor(stalled || (app.listening && !delivery.isEmpty())?WARNING:MUTED);
        updateWait(visitorSounds.toString(),mic && notify,stalled);
        updatePlacement(running && !app.policy.isQuiet() && mic && enabled>0);
        long confirmed=app.store.watchConfirmedAt();
        String lastTest=confirmed==0?"手表同步待测试":"上次确认手表收到提醒 "+date(confirmed);
        show(watch,(mic && notify?"手机权限已开启":"手机权限待设置")+"\n"+lastTest);
        show(setup,mic && notify && confirmed>0?"检查权限与手表":"设置权限与手表");
        // Keep a finger-down confirmation tied to the item the person actually saw.
        if(!acknowledge.isPressed() && !detail.isPressed() && !pendingList.isPressed()
                && !history.isPressed() && !houseButton.isPressed()){
            if(displayedRevision!=app.historyRevision) updateRecent();
            arrangeCards();
        }
    }

    private void updatePlacement(boolean active){
        Hint hint=active?app.conditions.current(SystemClock.elapsedRealtime()):Hint.NONE;
        placement.setVisibility(hint==Hint.NONE?View.GONE:View.VISIBLE);
        if(hint==Hint.NONE)return;
        boolean zero=hint==Hint.NO_SIGNAL;
        hidePlacement.setVisibility(zero?View.GONE:View.VISIBLE);
        checkInput.setVisibility(zero?View.VISIBLE:View.GONE);
        boolean door=app.policy.isEnabled(Policy.Kind.KNOCK) || app.policy.isEnabled(Policy.Kind.DOORBELL);
        boolean clock=app.policy.isEnabled(Policy.Kind.ALARM);
        String target="想听的声源";
        if(door && (!clock || app.events.isWaiting(SystemClock.elapsedRealtime())))target="门口";
        else if(clock && (!door || app.home.count()>0))target="闹钟";
        show(placementText,zero?"手机连续收到空白音频，请检查麦克风开关和其他应用是否占用。":
                "周围声音持续较响，轻声可能被盖住。试着把手机放近"+target+"，远离背景声。");
    }

    private void updateWait(String sounds,boolean permissions,boolean stalled){
        long remaining=app.waitRemainingMs();
        boolean active=remaining>0;
        long now=SystemClock.elapsedRealtime();
        var tip=app.tip(now);
        HomeAgent.Guidance guide=app.home.guidance();
        String summary=guide.summary;
        String label=app.home.count()>0 ? "查看家庭任务" : "家庭助手 · 安排任务";
        if (guide.step==HomeAgent.Step.REVIEW) label="核对家庭任务";
        else if (guide.step==HomeAgent.Step.BLOCKED) label="查看受阻的任务";
        else if (guide.step==HomeAgent.Step.EXTEND) label="查看到期安排";
        else if (guide.step==HomeAgent.Step.RECHECK_SOUND) label="查看声音建议";
        else if (tip!=null) {
            summary=(app.home.count()>0 ? summary+"\n" : "")+tip.title;
            label="查看家庭建议";
        }
        boolean promote=guide.step!=HomeAgent.Step.WAIT || tip!=null;
        if (!promote && permissions && !stalled && app.listening && app.home.count()>0) {
            var usual=app.usual(now);
            if (usual!=null) {
                summary=summary+"\n"+usual.title;
                label="核对常用组合";
                promote=true;
            }
        }
        if(promotedHouse!=promote) {
            promotedHouse=promote;
            house.setBackground(new Glass.Surface(this,promote?Glass.ACCENT:Glass.SHEET,26));
        }
        show(homeStatus,summary);
        show(houseButton,label);
        arrival.setVisibility(app.home.doorCount()>0 ? View.GONE : View.VISIBLE);
        if (app.home.doorCount()>0) return;
        if (waitAction.isPressed()) return;
        displayedWaitId=app.events.waitId();
        if(active!=showingWait)
            arrival.setBackground(new Glass.Surface(this,active?Glass.ACCENT:Glass.SHEET,26));
        showingWait=active;
        String reason="";
        if(!app.listening)reason="请先开始监听，再开启来访等候。";
        else if(!permissions)reason="请在设备设置中允许麦克风和通知。";
        else if(app.policy.isQuiet())reason="提醒已暂停，恢复后才能收到来访提醒。";
        else if(stalled)reason="请先恢复声音处理。";
        else if(sounds.isEmpty())reason="请先开启敲门或门铃提醒和对应的系统通知。";
        boolean planned = app.assistant.active();
        show(assistant,planned ? (app.assistant.phase()==org.shengjing.core.VisitAgent.Phase.BLOCKED ? "检查来访通知" :
                app.assistant.linkedId()>0 ? "查看来访并确认" : "查看等候进展") : "来访助手 · 帮我安排");
        show(waitTitle,active?"等候中 · 剩余 "+((remaining+59999)/60000)+" 分钟":"等人来访");
        show(waitHint,reason.isEmpty()?"关注"+sounds+"。若你未确认，又听到来访声，最多补提醒一次。":reason);
        if (planned) {
            show(waitTitle,org.shengjing.core.VisitAgent.title(app.assistant.plan().goal) + " · 剩余 "
                    + ((remaining+59999)/60000) + " 分钟");
            if (reason.isEmpty()) show(waitHint,app.assistant.latest());
        }
        waitHint.setTextColor(active && !reason.isEmpty()?WARNING:MUTED);
        show(waitAction,active?"结束等候":"等候 30 分钟");
        waitAction.setEnabled(active || reason.isEmpty());
        if(wasEnabled==null || wasEnabled!=waitAction.isEnabled()){
            wasEnabled=waitAction.isEnabled();
            waitAction.setBackground(Glass.control(this,wasEnabled?Glass.CONTROL:Glass.DISABLED,23));
        }
    }

    private void toggleWait(){
        // A tap on “end” during the final second must not start a new half hour.
        if (app.home.doorCount()==0 && displayedWaitId==app.events.waitId()) {
            if(showingWait)app.endWait();
            else if(waitAction.isEnabled())app.beginWait();
        }
        refresh();
    }

    private void updateRecent(){
        displayedRevision=app.historyRevision;
        // A test or an ACK of a different sound must not hide an unanswered real
        // reminder. Only bring back recent items. Older ones stay in the filtered list.
        long now=System.currentTimeMillis();
        EventHistory.Entry e=app.history.find(app.latestId);
        EventHistory.Entry next=null;
        int unanswered=0;
        for(EventHistory.Entry entry:app.history.snapshot()){
            if(entry.simulated || entry.feedback!=EventHistory.Feedback.PENDING)continue;
            unanswered++;
            if(entry.time<=now && now-entry.time<=5*60_000L)next=entry;
        }
        if(next!=null)e=next;
        displayedId=e==null?-1:e.id;
        detail.setVisibility(e==null?View.GONE:View.VISIBLE);
        boolean pending=next!=null;
        pendingReminder=pending;
        pendingList.setVisibility(unanswered>(pending?1:0)?View.VISIBLE:View.GONE);
        show(pendingList,"待反馈的真实提醒（"+unanswered+" 条）");
        recentTitle.setVisibility(pending?View.GONE:View.VISIBLE);
        latest.setCompoundDrawablesRelativeWithIntrinsicBounds(pending?R.drawable.ic_bell:0,0,0,0);
        if(android.os.Build.VERSION.SDK_INT>=28)latest.setAccessibilityHeading(pending);
        acknowledge.setVisibility(pending?View.VISIBLE:View.GONE);
        recent.setBackground(new Glass.Surface(this,pending?Glass.ACCENT:Glass.SHEET,26));
        type(latest,e==null?17:pending?27:22);
        latest.setTextColor(e==null?MUTED:e.uncertainRing?WARNING:INK);
        latest.setTypeface(Typeface.DEFAULT,pending?Typeface.BOLD:Typeface.NORMAL);
        show(latest,e==null?"还没有提醒记录":(e.simulated?"测试提醒 · ":"")+e.title());
        latestMeta.setVisibility(e==null?View.GONE:View.VISIBLE);
        show(latestMeta,e==null?"":date(e.time)+" · "+HistoryActivity.deliveryText(e.delivery)+
                (pending?"":" · "+HistoryActivity.feedbackText(e.feedback)));
        int count=0;
        for(Policy.Scene scene:Policy.Scene.values())for(Policy.Kind kind:Policy.Kind.values())
            if(kind!=Policy.Kind.ALARM && !app.policy.isLessFrequent(scene,kind) && app.frequentReports(scene,kind)>=App.REPORTS_NEEDED)count++;
        show(history,count==0?"查看提醒记录与反馈":"查看提醒记录与反馈（"+count+" 条建议）");
    }
    static String date(long time){return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time));}
}
