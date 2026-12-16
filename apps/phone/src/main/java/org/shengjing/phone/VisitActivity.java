package org.shengjing.phone;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;
import org.shengjing.core.VisitAgent;
import org.shengjing.core.VisitAgent.Phase;
import org.shengjing.core.VisitAgent.Plan;
import org.shengjing.core.VisitIntent;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;
import org.shengjing.core.VisitPractice;

/** No free text enters an Intent, stored state or notification. Only a reviewed plan can run. */
public final class VisitActivity extends PhoneScreen {
    private VisitAgent agent;
    private LinearLayout body;
    private EditText input;
    private TextView notice, timer;
    private Button start, setup;
    private Plan draft;
    private VisitPractice demo;
    private long fromNotification, dismissed;
    private String rendered = "";
    private boolean unnamedTime;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        agent = app.assistant;
        fromNotification = getIntent().getLongExtra("visitId",-1);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        heading(layout,"来访助手",28);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        layout.addView(body);
    }

    private static void visible(View view, boolean show) {
        view.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void rebuild() {
        rendered = "";
        refresh();
        scroller.scrollTo(0,0);
    }

    @Override void refresh() {
        long now = SystemClock.elapsedRealtime();
        long remaining = agent.remaining(now);
        boolean other = !agent.active() && app.events.isWaiting(now);
        String key = agent.token()+"/"+agent.phase()+"/"+agent.linkedId()+"/"+agent.seen()+"/"+
                agent.voted()+"/"+agent.hasMemory()+"/"+other+"/"+(agent.active() ? app.historyRevision+"/"+agent.latest() : "");
        if (!key.equals(rendered)) {
            rendered = key;
            body.removeAllViews();
            input = null;
            timer = notice = null;
            start = setup = null;
            if (fromNotification > 0 && agent.linkedId() != fromNotification) {
                text(body,"原提醒已处理、已到期或已有更新。",18);
                button(body,"查看当前状态",() -> { fromNotification = -1; rebuild(); });
            } else if (agent.active()) {
                active();
            } else if (other && app.home.doorCount()>0) {
                text(body,"家庭助手正在留意门口，可在原任务中添加等候。",18);
                primary(button(body,"查看家庭任务",() -> go(HomeActivity.class)));
            } else if (other) {
                text(body,"正在快速等候。先结束快速等候，再制定新计划。",18);
                button(body,"结束快速等候",() -> { app.endWait(); rebuild(); });
            } else if (demo != null) {
                practice();
            } else if (draft != null) {
                preview();
            } else if (agent.plan() != null && dismissed != agent.token()) {
                recap();
            } else compose();
        }
        if (timer != null) show(timer,VisitAgent.title(agent.plan().goal)+" · 剩余 "+((remaining+59999)/60000)+" 分钟");
        if (notice != null) {
            String issue = app.waitIssue();
            show(notice,issue);
            visible(notice,!issue.isEmpty());
            if (start != null) {
                start.setEnabled(issue.isEmpty());
                start.setAlpha(start.isEnabled() ? 1f : .55f);
            }
            visible(setup,!issue.isEmpty());
            show(setup,!app.listening && !app.policy.isQuiet() ? "先开始监听" : "检查提醒设置");
        }
    }

    private void status(LinearLayout panel) {
        notice = text(panel,"",17);
        notice.setTextColor(WARNING);
        setup = button(panel,"先开始监听",() -> {
            if (app.policy.isQuiet() || (!app.policy.isEnabled(Policy.Kind.KNOCK) &&
                    !app.policy.isEnabled(Policy.Kind.DOORBELL))) go(OptionsActivity.class);
            else if (!app.listening) toggleListening();
            else if (!app.canDeliverVisit() || !microphone()) go(SetupActivity.class);
            else go(DiagnosticsActivity.class);
        });
    }

    private void compose() {
        LinearLayout box = card(body);
        heading(box,"这次在等谁？",22);
        text(box,"写一句话，或直接选择下方的大按钮。",17);
        input = new EditText(this);
        input.setHint("等家人半小时");
        input.setTextSize(19);
        input.setTextColor(INK);
        input.setHintTextColor(muted);
        input.setPadding(dp(12),dp(12),dp(12),dp(12));
        input.setMinHeight(dp(60));
        input.setBackground(new Glass.Surface(this,Glass.ROW,18));
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHorizontallyScrolling(false);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setMaxLines(4);
        box.addView(input,new LinearLayout.LayoutParams(-1,-2));
        TextView error = text(box,"",17);
        error.setTextColor(WARNING);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        visible(error,false);
        Button prepare = button(box,"帮我安排",() -> {
            VisitIntent request = VisitIntent.parse(input.getText().toString());
            if (request.understood) {
                prepare(request.goal,request.minutes,request.mode,!request.specifiedDuration);
            } else {
                show(error,request.hint);
                visible(error,true);
            }
        });
        primary(prepare);
        input.setOnEditorActionListener((v,action,event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            prepare.performClick();
            return true;
        });
        text(box,"从现在起等 1 至 120 分钟。原句只在本机解析，无需填写姓名或地址。",16);
        LinearLayout shortcuts = card(body);
        heading(shortcuts,"直接选一项",20);
        for (Goal g : Goal.values()) button(shortcuts,VisitAgent.title(g),() -> prepare(g,30,Mode.AUTO,true));
        text(shortcuts,"先看计划，确认后才开始。声境只判断来访声，不能辨认门外的人。",17);
        memory();
    }

    private void prepare(Goal goal, int minutes, Mode mode, boolean suggested) {
        if (input != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
            input.setText("");
        }
        draft = agent.draft(goal,minutes,mode);
        unnamedTime = suggested;
        rebuild();
    }

    private String coverage() {
        StringBuilder result = new StringBuilder();
        for (Policy.Kind kind : new Policy.Kind[]{Policy.Kind.KNOCK,Policy.Kind.DOORBELL}) {
            if (!app.policy.isEnabled(kind) || !Alerts.available(this,Alerts.channel(kind,app.policy.getScene())))
                result.append(kind.title).append("通知未开启。");
            else if (app.policy.isLessFrequent(app.policy.getScene(),kind))
                result.append(kind.title).append("已设为减少提醒，优先按此设置执行。");
        }
        return result.toString();
    }

    private void preview() {
        Plan shown = draft;
        LinearLayout p = card(body);
        p.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        heading(p,VisitAgent.title(shown.goal)+" · "+shown.minutes+" 分钟",23);
        if (unnamedTime) text(p,"建议先等 30 分钟，随时可以修改。",17);
        text(p,"①  留意已开启的来访声，识别后提醒你。",18);
        text(p,"②  "+shown.strategy()+"。",18);
        text(p,"③  你确认到了或时间用完，结束等候。",18);
        if (demo == null) text(p,SoundDetector.VISIT_HINT,17);
        text(p,shown.reason()+(shown.effective == Mode.ONCE ? "" : "每次来访最多补一次。")+"不会自动续时。",16);
        String coverage = coverage();
        if (!coverage.isEmpty()) text(p,coverage,17).setTextColor(WARNING);
        status(p);
        start = button(p,"确认并开始等候",() -> {
            if (draft != shown) return;
            if (!coverage.equals(coverage())) {
                prepare(shown.goal,shown.minutes,shown.requested,unnamedTime);
                return;
            }
            if (app.startPlan(shown)) {
                draft = null;
                rebuild();
            } else prepare(shown.goal,shown.minutes,shown.requested,unnamedTime);
        });
        primary(start);
        button(p,"先演练一次",() -> {
            draft = agent.draft(shown.goal,shown.minutes,shown.requested);
            demo = new VisitPractice(draft,agent.memory(),app.policy);
            rebuild();
        });
        LinearLayout controls = card(body);
        heading(controls,"调整计划",20);
        button(controls,"修改时长",() -> {
            int[] choices = {5,10,15,30,45,60,90,120};
            String[] labels = new String[choices.length];
            for (int i=0;i<choices.length;i++) labels[i]=choices[i]+" 分钟";
            new AlertDialog.Builder(this).setTitle("从现在起等多久？").setItems(labels,(d,i) ->
                    prepare(shown.goal,choices[i],shown.requested,false)).show();
        });
        button(controls,"修改提醒方式",() -> {
            String[] labels = {"由助手安排","同一次来访只提醒一次","未确认又响时，允许补一次"};
            Mode[] choices = {Mode.AUTO,Mode.ONCE,Mode.RECHECK};
            new AlertDialog.Builder(this).setTitle("提醒方式").setItems(labels,(d,i) ->
                    prepare(shown.goal,shown.minutes,choices[i],unnamedTime)).show();
        });
        button(controls,"重新填写",() -> { draft = null; rebuild(); });
        text(controls,"结束等候后，普通监听和其他声音的提醒保持原样。",16);
    }

    private void practice() {
        LinearLayout p = card(body);
        heading(p,"演练 · "+VisitAgent.title(draft.goal),23);
        text(p,"使用模拟事件。不启动麦克风、不发真实通知，也不改变偏好。",17);
        text(p,demo.summary(),21).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (demo.step() < 4) {
            primary(button(p,demo.next(),() -> { demo.advance(); rebuild(); }));
            if (demo.coach().phase() == Phase.CHECK && !demo.coach().seen())
                button(p,"模拟已看到",() -> { demo.acknowledge(); rebuild(); });
        }
        button(p,"返回计划",() -> { demo = null; rebuild(); });
        text(p,draft.strategy()+"。演练沿用应用内的类别和减少提醒设置，不测试系统通知或手表。",16);
    }

    private void active() {
        draft = null;
        demo = null;
        long task = agent.token(), id = agent.linkedId();
        LinearLayout p = card(body);
        timer = heading(p,"",22);
        if (agent.phase() == Phase.CHECK) {
            p.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
            EventHistory.Entry e = app.history.find(id);
            text(p,"可能听到了"+e.title()+"。是你等的来访吗？",20);
            if (e.delivery != EventHistory.Delivery.REQUESTED)
                text(p,"补提醒未发出，仍可确认首次提醒。",17).setTextColor(WARNING);
            if (e.basis != EventHistory.Basis.UNKNOWN) text(p,e.basis.explanation,17);
            primary(button(p,"到了，结束等候",() -> answer(task,id,true)));
            button(p,"是其他来访，继续等",() -> answer(task,id,false));
            if (!agent.seen()) button(p,"声音认错了，继续等",() -> {
                if (task==agent.token() && agent.linkedId()==id) {
                    sendBroadcast(new Intent(this,FeedbackReceiver.class).setAction("FALSE_ALARM").putExtra("id",id));
                    fromNotification = -1;
                }
            });
        } else if (agent.phase() == Phase.BLOCKED) {
            text(p,"听到来访声，但手机通知未能发出。",19);
            EventHistory.Entry blocked = app.history.find(id);
            button(p,"检查这类声音的通知",() -> channelSettings(Alerts.channel(blocked.kind,blocked.scene)));
        } else text(p,"正在等你要等的来访。听到敲门或门铃，我会提醒你核对。",18);
        status(p);
        button(p,"结束等候",() -> {
            if (agent.token()==task && agent.active()) app.endWait();
            fromNotification = -1;
            rebuild();
        });
        LinearLayout reason = card(body);
        heading(reason,"这次怎么提醒",20);
        text(reason,agent.plan().strategy()+"。"+agent.plan().reason(),17);
        String limit = coverage();
        if (!limit.isEmpty()) text(reason,limit,17).setTextColor(WARNING);
        trace();
    }

    private void answer(long task, long id, boolean arrived) {
        app.answerVisit(task,id,arrived);
        fromNotification = -1;
        rebuild();
    }

    private void trace() {
        LinearLayout p = card(body);
        heading(p,"本次进展",20);
        java.util.List<String> rows=agent.trail();
        for (int i=rows.size()-1; i>=0; i--) text(p,rows.get(i),17);
        text(p,"通知请求不代表手机已振动或手表已收到。",16);
    }

    private void recap() {
        long task = agent.token();
        Plan past = agent.plan();
        LinearLayout p = card(body);
        heading(p,agent.phase()==Phase.ARRIVED ? "你等的来访已到" :
                agent.phase()==Phase.EXPIRED ? "等候时间到了" : "本次等候已结束",23);
        text(p,VisitAgent.title(past.goal)+" · "+agent.visits()+" 条来访记录 · "+agent.repeats()+" 次补提醒请求",18);
        if (agent.phase()==Phase.ARRIVED) {
            if (!agent.voted()) {
                text(p,"下次同类等候，你更希望怎样提醒？不选就不学习。",17);
                button(p,"下次少打扰",() -> remember(task,false));
                button(p,"下次可以再提醒",() -> remember(task,true));
            } else if (agent.hasMemory()) {
                Plan next = agent.draft(past.goal,past.minutes,Mode.AUTO);
                text(p,"已记下选择。"+(next.personalized() ? "下次建议"+next.strategy()+"。" :
                        "等偏好更明确后再调整建议。"),17);
            }
        } else if (agent.phase()==Phase.EXPIRED) {
            text(p,"没有确认到达，无法判断是否有人来过。普通提醒照常工作。",17);
            button(p,"再等一会儿",() -> prepare(past.goal,past.minutes,past.requested,false));
        }
        primary(button(p,"安排新的等候",() -> { dismissed=task; rebuild(); }));
        trace();
        memory();
    }

    private void remember(long task, boolean recheck) {
        if (agent.vote(task,recheck)) app.store.saveVisitPreferences(agent);
        rebuild();
    }

    private void memory() {
        if (!agent.hasMemory()) return;
        LinearLayout p = card(body);
        heading(p,"我的等候偏好",20);
        for (Goal goal : Goal.values()) {
            Plan next = agent.draft(goal,30,Mode.AUTO);
            if (next.votes == 0) continue;
            text(p,VisitAgent.title(goal)+" · 最近 "+next.votes+" 次选择中，"+next.inFavor+" 次希望补提醒。"
                    +(next.personalized() ? "下次建议"+next.strategy()+"。" : "暂不调整。"),17);
        }
        text(p,"每类仅在本机记住最近 4 次主动选择。清除后从头学习。",16);
        button(p,"清除等候偏好",() -> new AlertDialog.Builder(this).setTitle("清除所有等候偏好？")
                .setMessage("会删除你主动选择的补提醒偏好，保留普通提醒记录。")
                .setNegativeButton("取消",null).setPositiveButton("清除",(dialog,which) -> {
                    agent.forgetPreferences();
                    app.store.saveVisitPreferences(agent);
                    rebuild();
                }).show());
    }

    @Override protected void onResume() {
        if (draft != null || agent.active()) rendered = "";
        super.onResume();
    }

    @Override protected void onPause() {
        if (input != null) input.setText("");
        super.onPause();
    }
}
