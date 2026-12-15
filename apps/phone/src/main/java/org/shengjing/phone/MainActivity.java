package org.shengjing.phone;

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
    private Button chooseSounds,ringHelp,interruptionHelp,statusHelp,accessStart;
    private ImageButton settings;
    private TextView pauseNotice;
    private final EnumMap<Policy.Kind,Button> channelHelp=new EnumMap<>(Policy.Kind.class);
    private long displayedRevision=-1;
    private long refreshRecentAt=Long.MAX_VALUE;
    java.util.function.LongSupplier wallTime=System::currentTimeMillis;
    private Button timed;
    private long displayedId=-1;
    private boolean showingWait;
    private long displayedWaitId;
    private SoundLens lens;
    private LinearLayout recent,arrival,house,priority,usual,placement,shortcuts;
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
        navigation(house,"来访预约",R.drawable.ic_door,AppointmentActivity.class);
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
        navigation(recent,"刚才没提醒？",R.drawable.ic_bell,MissedActivity.class);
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
        navigation(devices,"显示模式与振动练习",R.drawable.ic_watch,AccessActivity.class);
        navigation(devices,"场景与提醒设置",R.drawable.ic_tune,OptionsActivity.class);
        shortcuts=new LinearLayout(this);
        shortcuts.setOrientation(LinearLayout.VERTICAL);
        devices.addView(shortcuts,new LinearLayout.LayoutParams(-1,-2));
        navigation(shortcuts,"学习家里的声音",R.drawable.ic_sound,SoundLearningActivity.class);
        navigation(shortcuts,"连接辅助设备",R.drawable.ic_devices,CompanionActivity.class);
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
        settings=new ImageButton(this);
        settings.setContentDescription("场景与提醒设置");
        settings.setImageResource(R.drawable.ic_tune);
        if(night)settings.setImageTintList(android.content.res.ColorStateList.valueOf(BLUE));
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
        deliveryHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        listen=button(monitor,"开始监听",this::toggleListening);
        primary(listen);
        type(listen,21);
        listen.setElevation(dp(3));
        listen.setLayoutParams(new LinearLayout.LayoutParams(
                largeType() || getResources().getConfiguration().screenWidthDp<340?-1:dp(254),-2));
        accessStart=button(monitor,"大字、听障模式与家人协助",()->go(AccessActivity.class));
        quiet=button(monitor,"暂停真实提醒",()->{app.setQuiet(!app.policy.isQuiet());refresh();});
        timed=button(monitor,"限时暂停",this::choosePause);
        pauseNotice=text(monitor,"",16);
        recovery=button(monitor,"检查设备设置",()->go(SetupActivity.class));
        notificationsHelp=button(monitor,"开启手机通知",()->go(SetupActivity.class));
        chooseSounds=button(monitor,"选择要提醒的声音",()->go(OptionsActivity.class));
        for(Policy.Kind kind:Policy.Kind.values()){
            channelHelp.put(kind,button(monitor,"",()->{
                String id=Alerts.channel(kind,app.policy.getScene());
                fixChannel(TouchSignals.resolve(this,id));
            }));
        }
        ringHelp=button(monitor,"开启待确认铃声通知",()->fixChannel(Alerts.UNCERTAIN));
        interruptionHelp=button(monitor,"开启监听中断通知",()->fixChannel(Alerts.INTERRUPTED));
        statusHelp=button(monitor,"开启监听状态通知",()->fixChannel(Alerts.STATUS));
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

    private void fixChannel(String id){
        if(getSystemService(NotificationManager.class).getNotificationChannel(id)==null)systemSettings(true);
        else channelSettings(id);
    }
    private void choosePause(){
        long active=app.audioSession;
        new android.app.AlertDialog.Builder(this).setTitle("暂时不接收声音提醒")
            .setMessage("仍在收音，等候和任务按原时间到期。恢复后只提醒新的声音。辅助连接会断开。停止监听会结束任务和暂停计时。")
            .setPositiveButton("暂停 10 分钟",(d,i)->pause(active,10))
            .setNeutralButton("暂停 30 分钟",(d,i)->pause(active,30))
            .setNegativeButton("取消",null).show();
    }
    private void pause(long active,int minutes){
        if(app.audioSession==active)app.pauseFor(minutes);
        refresh();
    }
    @Override void refresh(){
        app.checkPause(SystemClock.elapsedRealtime());
        timed.setVisibility(app.listening && !app.policy.isQuiet()?View.VISIBLE:View.GONE);
        shortcuts.setVisibility(elder?View.GONE:View.VISIBLE);
        lens.setVisibility(elder?View.GONE:View.VISIBLE);
        if(wasListening==null || wasListening!=app.listening){
            wasListening=app.listening;
            listen.setBackground(Glass.control(this,app.listening?Glass.STOP:Glass.PRIMARY,30));
        }
        show(listen,app.listening?"停止监听":"开始监听");
        quiet.setVisibility(app.listening || app.policy.isQuiet()?View.VISIBLE:View.GONE);
        show(quiet,app.policy.isQuiet()?"恢复真实提醒":"暂停真实提醒");
        recovery.setVisibility(app.sessionReport.state.needsAttention()?View.VISIBLE:View.GONE);
        ListeningHealth health=new ListeningHealth(app);
        boolean notify=health.notify,mic=health.mic;
        accessStart.setVisibility(!app.listening && (!mic || !notify) && !elder && !hearing?View.VISIBLE:View.GONE);
        int target=dp(elder || largeType()?60:48);
        if(settings.getLayoutParams().width!=target)
            settings.setLayoutParams(new LinearLayout.LayoutParams(target,target));
        chooseSounds.setVisibility(health.enabled.isEmpty()?View.VISIBLE:View.GONE);
        ringHelp.setVisibility(health.ringBlocked?View.VISIBLE:View.GONE);
        interruptionHelp.setVisibility(health.stopBlocked?View.VISIBLE:View.GONE);
        statusHelp.setVisibility(health.statusBlocked?View.VISIBLE:View.GONE);
        notificationsHelp.setVisibility(!notify && mic?View.VISIBLE:View.GONE);
        StringJoiner names=new StringJoiner("、");
        StringJoiner visitorSounds=new StringJoiner("、");
        for(Policy.Kind kind:Policy.Kind.values()){
            Button fix=channelHelp.get(kind);
            if(!health.enabled.contains(kind)){
                fix.setVisibility(View.GONE);
                continue;
            }
            names.add(kind.title);
            if(!notify){
                fix.setVisibility(View.GONE);
                continue;
            }
            boolean open=health.available(kind);
            if(open && kind!=Policy.Kind.ALARM)visitorSounds.add(kind.title);
            if(!health.tactile.contains(kind)){
                show(fix,kind.title+(open?"振动可能受限，去设置":"通知已关闭，去设置"));
                fix.setVisibility(View.VISIBLE);
            }else fix.setVisibility(View.GONE);
        }
        String delivery=!app.listening && (!mic || !notify) && !health.quiet?
                "开始前需要麦克风和通知权限":health.detail;
        String link=app.companion.active()?"\n"+app.companion.status():"";
        boolean warning=app.listening && !health.headline.isEmpty();
        boolean running=app.listening && mic && app.sessionReport.windows>0 && !health.stalled && !health.blank;
        show(status,warning?health.headline:running?"正在监听":app.listening?"正在准备监听":app.status);
        status.setTextColor(warning?WARNING:INK);
        lens.state(running,health.quiet);
        show(scene,app.policy.getScene().title);
        String prefix=largeType()?app.policy.getScene().title+"\n":"";
        show(mode,prefix+(health.enabled.isEmpty()?"未选择关注声音":names.toString())+link);
        show(deliveryHint,delivery);
        deliveryHint.setVisibility(delivery.isEmpty()?View.GONE:View.VISIBLE);
        deliveryHint.setTextColor(warning?WARNING:muted);
        updateWait(visitorSounds.toString(),mic && notify,health.stalled || health.blank);
        boolean linked=app.companion.active();
        boolean busy=app.home.count()>0 || app.events.isWaiting(SystemClock.elapsedRealtime());
        pauseNotice.setVisibility(app.listening && !health.quiet?View.VISIBLE:View.GONE);
        show(pauseNotice,"暂停仍收音。"+(busy?"任务按原时间到期，停止监听会结束任务。":"")+
                (linked?"暂停会断开辅助连接。":""));
        updatePlacement((health.blank || (running && !health.enabled.isEmpty())) && !health.quiet && mic);
        show(watch,(mic && notify?"手机权限已开启":"手机权限待设置")+"\n"+WatchCheck.summary(app));
        show(setup,mic && notify?"检查权限与手表":"设置权限与手表");
        // Keep a finger-down confirmation tied to the item the person actually saw.
        if(!acknowledge.isPressed() && !detail.isPressed() && !pendingList.isPressed()
                && !history.isPressed() && !houseButton.isPressed()){
            if(displayedRevision!=app.historyRevision || wallTime.getAsLong()>=refreshRecentAt) updateRecent();
            arrangeCards();
        }
    }

    private void updatePlacement(boolean active){
        Hint hint=active?(app.blankInput?Hint.NO_SIGNAL:app.conditions.current(SystemClock.elapsedRealtime())):Hint.NONE;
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
        show(placementText,zero?"有声音输入后会自动恢复，正在等候的任务仍按原时间到期。":
                "周围声音持续较响，轻声可能被盖住。试着把手机放近"+target+"，远离背景声。");
    }

    private void updateWait(String sounds,boolean permissions,boolean stalled){
        long remaining=app.waitRemainingMs();
        boolean active=remaining>0;
        long now=SystemClock.elapsedRealtime();
        var tip=app.tip(now);
        HomeAgent.Guidance guide=app.home.guidance();
        String summary=guide.summary;
        String problem=app.activeIssue();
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
        show(homeStatus,problem.isEmpty()?summary:problem);
        show(houseButton,label);
        arrival.setVisibility(app.home.doorCount()>0 || (elder && !active && !app.assistant.active()) ? View.GONE : View.VISIBLE);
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
        else if(stalled)reason=app.blankInput?"收不到声音，请检查麦克风。":"请先恢复声音处理。";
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
        waitHint.setTextColor(active && !reason.isEmpty()?WARNING:muted);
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
        long now=wallTime.getAsLong();
        EventHistory.Entry e=app.history.find(app.latestId);
        EventHistory.Entry next=null;
        int unanswered=0;
        for(EventHistory.Entry entry:app.history.snapshot()){
            if(entry.simulated || entry.feedback!=EventHistory.Feedback.PENDING)continue;
            unanswered++;
            if(entry.time<=now && now-entry.time<=5*60_000L)next=entry;
        }
        if(next!=null)e=next;
        refreshRecentAt=next==null?Long.MAX_VALUE:next.time+5*60_000L+1;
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
        type(latest,e==null?17:pending?(hearing && !largeType()?34:27):22);
        if(hearing && pending){
            latest.setCompoundDrawablesRelativeWithIntrinsicBounds(
                e.kind==Policy.Kind.KNOCK?R.drawable.ic_door:e.kind==Policy.Kind.ALARM && !e.uncertainRing?
                R.drawable.ic_watch:R.drawable.ic_bell,0,0,0);
            latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        }else latest.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        latest.setTextColor(e==null?muted:e.uncertainRing?WARNING:INK);
        latest.setTypeface(Typeface.DEFAULT,pending?Typeface.BOLD:Typeface.NORMAL);
        show(latest,hearing && pending && !e.uncertainRing ? "请留意 · "+e.title() : e==null?"还没有提醒记录":(e.simulated?"测试提醒 · ":"")+e.title());
        latestMeta.setVisibility(e==null?View.GONE:View.VISIBLE);
        show(latestMeta,e==null?"":date(e.time)+" · "+HistoryActivity.deliveryText(e.delivery)+
                (pending?"":" · "+HistoryActivity.feedbackText(e.feedback))+
                (e.review==EventHistory.RingReview.NONE?"":"\n本人核对 · "+e.review.title));
        int count=0;
        for(Policy.Scene scene:Policy.Scene.values())for(Policy.Kind kind:Policy.Kind.values())
            if(kind!=Policy.Kind.ALARM && !app.policy.isLessFrequent(scene,kind) && app.frequentReports(scene,kind)>=App.REPORTS_NEEDED)count++;
        show(history,count==0?"查看提醒记录与反馈":"查看提醒记录与反馈（"+count+" 条建议）");
    }
    static String date(long time){return DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(time));}
}
