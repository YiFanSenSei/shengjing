package org.shengjing.phone;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

public final class HistoryActivity extends PhoneScreen {
    static final String PENDING_ONLY="pendingOnly";
    private LinearLayout records;
    private long shownRevision=-1, shownVisit=-1;
    private long homeRevision=-1;
    private boolean pendingOnly;
    private static final int BATCH=12;
    private int limit=BATCH;
    @Override void refresh(){
        app.tickAgents(android.os.SystemClock.elapsedRealtime());
        if(homeRevision!=app.home.revision() || shownRevision!=app.historyRevision || shownVisit!=app.assistant.linkedId()) render();
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(getIntent().hasExtra("eventId")){
            heading(layout,"这条提醒",28);
            records=new LinearLayout(this);records.setOrientation(LinearLayout.VERTICAL);layout.addView(records);
            button(layout,"查看全部提醒记录",()->{go(HistoryActivity.class);finish();});
            button(layout,"返回监听页面",this::returnHome);
            render();
            return;
        }
        heading(layout,"提醒记录",28);
        text(layout,"最近 100 条提醒保存在这台设备上。",17);
        pendingOnly=state==null ? getIntent().getBooleanExtra(PENDING_ONLY,false) : state.getBoolean(PENDING_ONLY);
        android.widget.CheckBox filter=new android.widget.CheckBox(this);
        filter.setText("只看待反馈的真实提醒");
        filter.setTextColor(INK);
        filter.setButtonTintList(android.content.res.ColorStateList.valueOf(BLUE));
        filter.setSingleLine(false);
        type(filter,19,52);
        filter.setChecked(pendingOnly);layout.addView(filter);
        var clear=button(layout,"清空全部提醒记录",()->new AlertDialog.Builder(this).setTitle("清空本机提醒记录？")
            .setMessage("将删除记录、反馈、家庭习惯和来访偏好，结束助手任务并撤回对应通知。清空后无法恢复。")
            .setNegativeButton("取消",null).setPositiveButton("清空",(dialog,which)->{app.clearHistory();render();}).show());
        clear.setTextColor(WARNING);
        clear.setBackground(Glass.control(this,Glass.ROW,14));
        clear.setVisibility(pendingOnly ? android.view.View.GONE : android.view.View.VISIBLE);
        if(state!=null)limit=Math.max(BATCH,state.getInt("visibleItems",BATCH));
        filter.setOnCheckedChangeListener((v,checked)->{
            limit=BATCH;
            pendingOnly=checked;
            clear.setVisibility(checked ? android.view.View.GONE : android.view.View.VISIBLE);
            render();
            revealContent(records);
        });
        records=new LinearLayout(this);
        records.setOrientation(LinearLayout.VERTICAL);
        layout.addView(records,layout.indexOfChild(clear));
        button(layout,"返回监听页面",this::returnHome);
        render();
    }
    private void render() {
        homeRevision=app.home.revision();
        records.removeAllViews();shownRevision=app.historyRevision;shownVisit=app.assistant.linkedId();
        if(getIntent().hasExtra("eventId")){
            EventHistory.Entry selected=app.history.find(getIntent().getLongExtra("eventId",-1));
            if(selected==null)text(records,"这条提醒已清空或已超过最近 100 条的保留范围。",18);
            else renderEntry(selected);
            return;
        }
        List<EventHistory.Entry> entries=app.history.snapshot();
        if(!pendingOnly)renderPreferences();
        if(entries.isEmpty()) { text(records,"暂无记录。开始监听或发送一次模拟提醒后，会显示在这里。",18);return; }
        renderBatch(entries,entries.size()-1,limit);
    }
    private void renderBatch(List<EventHistory.Entry> entries,int from,int count){
        int drawn=0;
        for(int i=from;i>=0;i--) {
            EventHistory.Entry e=entries.get(i);
            if(pendingOnly && (e.simulated || e.feedback!=EventHistory.Feedback.PENDING))continue;
            if(drawn==count){
                int next=i;
                // Additional pages append in place. Refresh first if a new event arrived
                // while the user was reading, so stale actions never reappear.
                android.widget.Button more=button(records,"查看更多提醒",()->{
                    limit+=BATCH;
                    if(shownRevision!=app.historyRevision || homeRevision!=app.home.revision()
                            || shownVisit!=app.assistant.linkedId()){
                        render();
                        return;
                    }
                    int last=records.getChildCount()-1;
                    records.removeViewAt(last);
                    renderBatch(entries,next,BATCH);
                    revealContent(records.getChildAt(last));
                });
                more.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_history,0,0,0);
                return;
            }
            renderEntry(e);
            drawn++;
        }
        if(drawn==0)text(records,"当前没有待反馈的真实提醒。",18);
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putBoolean(PENDING_ONLY,pendingOnly);
        state.putInt("visibleItems",limit);
    }
    private void returnHome(){
        startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
    private void renderEntry(EventHistory.Entry e){
        DateFormat dates=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.MEDIUM);
        LinearLayout item=card(records);
        int icon=e.uncertainRing?R.drawable.ic_sound:switch(e.kind){
            case KNOCK -> R.drawable.ic_door;
            case DOORBELL -> R.drawable.ic_bell;
            case ALARM -> R.drawable.ic_helper_clock;
        };
        AssistantUi.labelled(this,heading(item,(e.simulated?"测试提醒 · ":"")+e.title()+" · "+e.scene.title,22),icon);
        text(item,dates.format(new Date(e.time))+"\n"+
            deliveryText(e.delivery)+" · "+feedbackText(e.feedback),18);
        if(e.review!=EventHistory.RingReview.NONE) text(item,"本人核对 · "+e.review.title,19);
        if(!getIntent().hasExtra("eventId") && (e.canReviewRing() || app.home.linked(e.id))) {
            button(item,e.canReviewRing() ? "核对这条铃声" : "查看这次任务提醒",()->
                    startActivity(new Intent(this,HistoryActivity.class).putExtra("eventId",e.id)));
        }
        if(!e.simulated && getIntent().hasExtra("eventId")){
            if(e.basis != EventHistory.Basis.UNKNOWN) text(item,e.basis.explanation,18);
            else if(e.uncertainRing)text(item,"听到了相似的铃声，可能是门铃或闹钟。",18);
            if(e.delivery==EventHistory.Delivery.REQUESTED)
                text(item,"已向手机系统请求通知，手表是否收到请在腕上核对。",17);
            if(e.canReviewRing()) RingReviewPanel.show(this,item,e,false,choice->{
                if(!app.reviewRing(e,choice))
                    android.widget.Toast.makeText(this,"提醒已变化，请重新核对。",android.widget.Toast.LENGTH_SHORT).show();
                render();
                scroller.scrollTo(0,0);
            });
            if (app.home.linked(e.id)) button(item,"核对家庭任务",() ->
                    startActivity(new Intent(this,HomeActivity.class).putExtra("homeEvent",e.id)));
            if (app.assistant.linkedId() == e.id) {
                button(item,"处理这次等候",() -> startActivity(new Intent(this,VisitActivity.class)
                        .putExtra("visitId",e.id)));
            }
            if (e.review==EventHistory.RingReview.DOORBELL) {
                text(item,"这次只核对了提醒，没有保存录音。想让手机记住自家门铃，可在“门铃快速学习”中重新按两次门铃。",17);
                button(item,"去学习自家门铃",()->go(SoundLearningActivity.class));
            } else if (e.kind==Policy.Kind.DOORBELL && e.basis==EventHistory.Basis.PERSONAL &&
                    e.feedback==EventHistory.Feedback.FALSE_ALARM) {
                text(item,"标记误报不会修改示例。可暂停个人门铃或检查已保存的示例。",17);
                button(item,"管理门铃示例",()->go(SoundLearningActivity.class));
            }
            button(item,"查看识别信息",()->new AlertDialog.Builder(this)
                .setTitle("声音识别信息")
                .setMessage((e.uncertainRing?"铃声":e.kind.title)+"综合判定分数 "+
                    String.format(Locale.ROOT,"%.3f",e.score)+"。分数用于辅助判断，不能代表正确率。")
                .setPositiveButton("关闭",null).show());
        }
        if(e.feedback==EventHistory.Feedback.PENDING) {
            primary(button(item,"已看到",()->feedback(e.id,"ACK")));
            button(item,"声音认错了",()->feedback(e.id,"FALSE_ALARM"));
        }
        if (!e.simulated && !e.uncertainRing && e.delivery == EventHistory.Delivery.REQUESTED &&
            (e.feedback == EventHistory.Feedback.PENDING || e.feedback == EventHistory.Feedback.ACK)) {
            button(item,"声音认对了，但提醒太频繁",()->feedback(e.id,"TOO_FREQUENT"));
        }
        if(e.delivery==EventHistory.Delivery.BLOCKED || getIntent().hasExtra("eventId")){
            button(item,"检查这类声音的通知设置",()->channelSettings(Alerts.channel(e.kind,e.scene)));
            if(e.uncertainRing)button(item,"检查待确认铃声通知",()->channelSettings("uncertain_ring"));
        }
    }
    static String deliveryText(EventHistory.Delivery value) {
        switch(value) { case BLOCKED:return "通知被系统设置阻止";case FAILED:return "通知发送失败";default:return "已请求通知"; }
    }
    static String feedbackText(EventHistory.Feedback value) {
        switch(value) {
            case ACK:return "已确认";
            case FALSE_ALARM:return "已标记误报";
            case TOO_FREQUENT:return "提醒太频繁";
            case ACK_TOO_FREQUENT:return "已确认，提醒太频繁";
            default:return "尚未反馈";
        }
    }
    private void renderPreferences() {
        for (Policy.Scene scene : Policy.Scene.values()) {
            for (Policy.Kind kind : Policy.Kind.values()) {
                if (kind == Policy.Kind.ALARM) continue;
                boolean active = app.policy.isLessFrequent(scene, kind);
                int count = app.frequentReports(scene, kind);
                if (!active && count < App.REPORTS_NEEDED) continue;
                long previous = app.policy.preferredBaseCooldown(scene, kind) / 1000;
                long extended = Policy.extendedCooldown(scene, kind) / 1000;
                String label = scene.title + " · " + kind.title;
                text(records, label, 20);
                if (active) {
                    text(records, "已按你的选择，将重复提醒间隔设为 " + extended + " 秒。", 16);
                    button(records, "恢复 " + previous + " 秒", () -> {app.chooseInterval(scene,kind,false);render();});
                } else {
                    text(records, "你对 " + count + " 条提醒反馈了“太频繁”。当前间隔 " + previous +
                        " 秒，可延长到 " + extended + " 秒。间隔内的新事件也可能被略过。", 16);
                    button(records, "采用 " + extended + " 秒间隔", () -> {app.chooseInterval(scene,kind,true);render();});
                    button(records, "保留当前间隔", () -> {app.chooseInterval(scene,kind,false);render();});
                }
            }
        }
    }
    private void feedback(long id,String action) {
        sendBroadcast(new Intent(this,FeedbackReceiver.class).setAction(action).putExtra("id",id));
    }
}
