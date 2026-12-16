package org.shengjing.phone;

import android.Manifest;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.*;
import java.util.EnumMap;
import org.shengjing.phone.WatchCheck.Question;
import org.shengjing.core.Policy;

public final class SetupActivity extends PhoneScreen {
    static final String START_REQUEST="requestedListening";
    private TextView permissionStatus, watchStatus;
    private Button micButton, notificationButton;
    private final EnumMap<Question,Button[]> answers=new EnumMap<>(Question.class);
    private TextView result;
    private long testId=-1;
    private boolean recorded;
    private Policy.Kind selected=Policy.Kind.KNOCK;
    private TextView channelStatus;
    private long delayedGeneration=-1;
    private Button cancelDelayed;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null){
            testId=state.getLong("watchTest",-1);
            recorded=state.getBoolean("recorded");
            delayedGeneration=state.getLong("delayedGeneration",-1);
            selected=Policy.Kind.valueOf(state.getString("watchKind","KNOCK"));
        }
        heading(layout,"设置权限与手表",28);
        LinearLayout permissions=card();
        heading(permissions,"手机权限",22);
        permissionStatus=text(permissions,"",18);
        permissionStatus.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        micButton=button(permissions,"允许使用麦克风",()->requestOrSettings(true));
        notificationButton=button(permissions,"允许发送通知",()->requestOrSettings(false));
        if(getIntent().getBooleanExtra(START_REQUEST,false)){
            continueListening=button(permissions,"权限就绪，开始监听",()->{
                if(requestListening())finish();
                else refresh();
            });
            primary(continueListening);
        }
        LinearLayout watch=card();
        TextView watchTitle=heading(watch,"振动与手表",22);
        watchTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_watch,0,0,0);
        watchTitle.setCompoundDrawablePadding(dp(10));
        text(watch,"选择一种声音，按需在系统通知里调节手机振动。手表的振动节奏由手表设置决定。",18);
        RadioGroup sounds=new RadioGroup(this);
        watch.addView(sounds);
        for(Policy.Kind kind:Policy.Kind.values()){
            RadioButton choice=option(sounds,kind.title,selected==kind);
            choice.setOnCheckedChangeListener((v,checked)->{
                if(checked && selected!=kind){
                    if(testId>0 && app.watchCheck.pending(app,selected,testId)!=null)app.watchCheck.invalidate();
                    selected=kind;testId=-1;recorded=false;cancelOwnTimer();refresh();
                }
            });
        }
        channelStatus=text(watch,"",17);
        button(watch,"调整这类声音的系统通知",()->channelSettings(TouchSignals.resolve(this,Alerts.channel(selected,app.policy.getScene()))));
        text(watch,"在 OPPO 健康的手表通知管理中允许同步「"+getApplicationInfo().loadLabel(getPackageManager())+"」，再戴上手表测试。",17);
        primary(button(watch,"发送手表测试提醒",this::sendTest));
        button(watch,"10 秒后发送，可先锁屏",()->{
            if(!notifications()){requestOrSettings(false);return;}
            app.delayedTest.schedule(selected);
            delayedGeneration=app.delayedTest.generation;testId=-1;recorded=false;refresh();
        });
        cancelDelayed=button(watch,"取消待发送的测试",()->{cancelOwnTimer();refresh();});
        watchStatus=text(watch,"",18);
        watchStatus.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        options(watch,Question.SEEN,"我在手表上看到了","手表没有显示通知");
        options(watch,Question.FELT,"手表有振动","没有感到手表振动");
        options(watch,Question.DISTINCT,"能分辨节奏","分不清节奏");
        result=text(watch,"",17);
        text(watch,"每类只保留最近一次手动核对。更换手表或调整振动设置后，请重新测试。",16);
        button(watch,"清除手表核对结果",()->new android.app.AlertDialog.Builder(this)
                .setTitle("清除三类手表核对结果？")
                .setMessage("同时取消尚未发送的测试。提醒记录和手机系统通知设置不变。")
                .setNegativeButton("取消",null)
                .setPositiveButton("清除",(d,i)->{
                    app.delayedTest.cancel();delayedGeneration=-1;testId=-1;recorded=false;
                    app.watchCheck.invalidate();app.store.clearWatch();refresh();
                }).show());
        button(layout,"节奏练习与家人协助",()->go(AccessActivity.class));
        button(layout,"打开系统通知设置",()->systemSettings(true));
        button(layout,"打开应用权限与电池设置",()->systemSettings(false));
        button(layout,"返回首页",this::finish);
    }
    private Button continueListening;
    private void requestOrSettings(boolean mic){
        String permission=mic?Manifest.permission.RECORD_AUDIO:Manifest.permission.POST_NOTIFICATIONS;
        if(!mic && Build.VERSION.SDK_INT<33){systemSettings(true);return;}
        if(!mic && checkSelfPermission(permission)==android.content.pm.PackageManager.PERMISSION_GRANTED){
            systemSettings(true);return;
        }
        if(app.store.asked(permission) && !shouldShowRequestPermissionRationale(permission)){
            systemSettings(!mic);return;
        }
        app.store.markAsked(permission);
        requestPermissions(new String[]{permission},mic?1:2);
    }
    private void sendTest(){
        if(!notifications()){requestOrSettings(false);return;}
        if(app.delayedTest.isPending())app.delayedTest.cancel();
        delayedGeneration=-1;recorded=false;
        Alerts.show(this,app.policy.simulate(selected,SystemClock.elapsedRealtime()));
        testId=app.latestId;
        app.watchCheck.start(app,selected,testId);
        refresh();
    }
    private void cancelOwnTimer(){
        if(delayedGeneration==app.delayedTest.generation && app.delayedTest.isPending())app.delayedTest.cancel();
        delayedGeneration=-1;
    }
    private void options(LinearLayout box,Question step,String yes,String no){
        answers.put(step,new Button[]{button(box,yes,()->answer(step,true)),button(box,no,()->answer(step,false))});
    }
    private void answer(Question step,boolean yes){
        if(app.watchCheck.answer(app,selected,testId,step,yes)){
            WatchCheck.Result r=app.watchCheck.pending(app,selected,testId);
            if(r!=null && r.next()==null) {
                app.watchCheck.invalidate();
                testId=-1;recorded=true;
            }
        }
        refresh();
    }
    static String vibrationDescription(long[] pattern){
        if(pattern==null || pattern.length<2 || pattern.length>12)return "系统设定的振动";
        java.util.StringJoiner rhythm=new java.util.StringJoiner("、");
        // Even indexes are pauses in Android's notification vibration pattern.
        for(int i=1;i<pattern.length;i+=2){
            if(pattern[i]>0)rhythm.add(pattern[i]<300?"短振":"长振");
        }
        return rhythm.length()==0?"系统设定的振动":rhythm.toString();
    }
    private boolean microphoneMuted(){
        try{
            android.media.AudioManager audio=getSystemService(android.media.AudioManager.class);
            return audio!=null && audio.isMicrophoneMute();
        }catch(RuntimeException unavailable){return false;} // The service still checks before recording.
    }
    private String inputHint(boolean muted){
        if(muted)return "\n系统已将麦克风静音。请检查系统麦克风开关和其他录音应用。";
        if(!app.listening)return "";
        if(app.blankInput)return "\n当前收不到声音。请检查系统麦克风开关和其他应用占用。";
        if(app.sessionReport.recovering())return "\n正在恢复收音。"+app.sessionReport.recoveryDetail();
        if(app.stalled(SystemClock.elapsedRealtime()))return "\n声音处理已中断，请返回首页检查监听。";
        if(app.sessionReport.awaitingSignal())return "\n正在等待声音输入。请检查麦克风开关。";
        return "";
    }
    @Override void refresh(){
        boolean mic=microphone(),notify=notifications();
        boolean muted=mic && microphoneMuted();
        String issue=mic?inputHint(muted):"";
        show(permissionStatus,"麦克风权限："+(mic?"已允许":"待开启")+"\n手机通知："+(notify?"已允许":"待开启")+issue);
        micButton.setVisibility(mic?Button.GONE:Button.VISIBLE);
        notificationButton.setVisibility(notify?Button.GONE:Button.VISIBLE);
        if(continueListening!=null)continueListening.setVisibility(mic && notify && !muted && !app.listening?Button.VISIBLE:Button.GONE);
        boolean ownTimer=delayedGeneration==app.delayedTest.generation;
        if(ownTimer && app.delayedTest.sentId!=-1){
            testId=app.delayedTest.sentId;
            delayedGeneration=-1;ownTimer=false;
        }
        cancelDelayed.setVisibility(ownTimer && app.delayedTest.isPending()?Button.VISIBLE:Button.GONE);
        WatchCheck.Result current=app.watchCheck.pending(app,selected,testId);
        Question step=current==null?null:current.next();
        for(Question q:Question.values())for(Button b:answers.get(q))
            b.setVisibility(step==q?Button.VISIBLE:Button.GONE);
        String channel=TouchSignals.resolve(this, Alerts.channel(selected,app.policy.getScene()));
        android.app.NotificationChannel config=getSystemService(android.app.NotificationManager.class).getNotificationChannel(channel);
        String settings=config==null || !Alerts.available(this,channel)?"通知被阻止"
            :!config.shouldVibrate()?"通知已开启，振动已关闭"
            :config.getImportance()<android.app.NotificationManager.IMPORTANCE_DEFAULT?"静默通知，振动可能受限"
            :"手机"+vibrationDescription(config.getVibrationPattern());
        String testOnly=app.policy.isQuiet() || !app.policy.isEnabled(selected)?"\n可单独发送测试。当前未开启这类声音的真实提醒。":"";
        show(channelStatus,app.policy.getScene().title+" · "+selected.title+"："+settings+testOnly);
        if(ownTimer)show(watchStatus,app.delayedTest.status);
        else if(step!=null)show(watchStatus,"本次测试 · "+selected.title+" · 请在发送后 1 分钟内核对。\n"+switch(step){
            case SEEN -> "手表上看到了这条测试通知吗？";
            case FELT -> "刚才手表有振动吗？请与手机振动分开判断。";
            case DISTINCT -> "只凭手表上的振动，能分辨是哪一类声音吗？";
        });
        else if(testId!=-1)show(watchStatus,"测试已过期、通知受阻或设置有变化。请检查后再发送。");
        else if(recorded && app.store.watch(selected)!=null)show(watchStatus,"已记录本次"+selected.title+"核对结果。可选择另一类声音继续测试。");
        else show(watchStatus,"请只根据手表上的实际情况核对。");
        show(result,WatchCheck.detail(app,selected));
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putLong("watchTest",testId);state.putString("watchKind",selected.name());
        state.putLong("delayedGeneration",delayedGeneration);
        state.putBoolean("recorded",recorded);
    }
}
