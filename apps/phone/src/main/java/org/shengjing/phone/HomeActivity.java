package org.shengjing.phone;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeAgent.Choice;
import org.shengjing.core.HomeAgent.Guidance;
import org.shengjing.core.HomeAgent.NextStep;
import org.shengjing.core.HomeAgent.Plan;
import org.shengjing.core.HomeAgent.State;
import org.shengjing.core.HomeAgent.Step;
import org.shengjing.core.HomeAgent.Task;
import org.shengjing.core.HomePractice;
import org.shengjing.core.HouseholdHabits.Suggestion;
import org.shengjing.core.PlanReview;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.HomeRequest.Item;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.RoutineMemory;
import org.shengjing.core.SceneAdvisor;
import org.shengjing.core.SceneFollowUp;
import org.shengjing.core.VisitIntent.Mode;

/** Live and practice sessions have distinct policy, history, habit and task instances. */
public final class HomeActivity extends PhoneScreen {
    // These are ordinary local requests. Keep their wording visible until a task is edited.
    private static final String[] COMBINATIONS={
        "留意门口半小时，听已有的闹钟15分钟",
        "等外卖20分钟，没确认请再提醒一次，留意厨房计时器10分钟",
        "等快递15分钟，等维修师傅半小时",
        "等家人半小时，别反复提醒，留意闹钟20分钟",
        "等快递20分钟，等家人半小时，留意闹钟15分钟"
    };
    private String combination;
    private HomePractice demo;
    boolean assisted=BuildConfig.CLOUD_PLANS;
    private AppFiling service;
    java.util.function.Supplier<PlanWire> wireFactory=PlanWire::new;
    java.util.concurrent.Executor plannerExecutor=job->new Thread(job,"household-plan").start();
    private PlanPanel panel;
    private LinearLayout pairTools;
    private PlanReview assistedDraft;
    private long draftChecked;
    private PlanProvider draftProvider;
    private SceneFollowUp inputScene, localFollowUp;
    private final CombinationControls controls=new CombinationControls(this);
    private TaskAdjustmentPanel adjustment;
    private Suggestion routineDraft;
    private boolean mutedPractice;
    private boolean exampleDraft;
    private HomeAgent agent;
    private LinearLayout content, suggestions;
    private EditText input;
    private TextView issue, banner, composeError;
    private Button start, fix;
    private Button localAction;
    private AlertDialog extension;
    private Plan draft;
    private long source=-1, fromEvent=-1;
    private boolean adding;
    private String shown="", tipKey="", message="";
    private final List<TextView> times=new ArrayList<>();
    private final List<Task> clocks=new ArrayList<>();
    // A receipt lives only for the board reached through the current successful tap.
    private Goal receipt;

    private long now() { return demo==null ? SystemClock.elapsedRealtime() : demo.now(); }
    private RoutineMemory habits() { return demo==null ? app.routines : demo.memory; }
    private SceneAdvisor advisor() { return demo==null ? app.scenes : demo.scenes; }
    private EventHistory history() { return demo==null ? app.history : demo.history; }
    private static String name(Task t) { return HomeAgent.title(t.goal()); }
    private static Item item(Goal goal) { return new Item(goal,30,false,Mode.AUTO); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        service=AppFiling.read(this);
        agent=app.home;
        fromEvent=getIntent().getLongExtra("homeEvent",-1);
        composeShortcut(getIntent());
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        banner=heading(layout,"家庭助手",28);
        suggestions=new LinearLayout(this);
        suggestions.setOrientation(LinearLayout.VERTICAL);
        layout.addView(suggestions);
        content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        layout.addView(content);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        composeShortcut(intent);
    }

    private void composeShortcut(Intent intent) {
        if (!intent.getBooleanExtra("composeHome",false) || intent.hasExtra("homeEvent") ||
                demo!=null || draft!=null || panel!=null || adjustment!=null ||
                (input!=null && input.length()>0)) return;
        app.tickAgents(now());
        if (agent.count()>0) return;
        intent.removeExtra("composeHome");
        setIntent(intent);
        fromEvent=-1;
        adding=!agent.tasks().isEmpty();
        message=shown=tipKey="";
    }

    // Stale callbacks, including exercise buttons with the same small numeric task IDs,
    // must not act on a different session or on a detached panel.
    @Override Button button(LinearLayout parent,String label,Runnable action) {
        HomeAgent owner=agent;
        return super.button(parent,label,()->{
            if (owner!=null) {
                if (owner!=agent) return;
                View node=parent;
                while (node!=layout && node.getParent() instanceof View v) node=v;
                if (node!=layout) return;
            }
            action.run();
        });
    }

    private void rebuild() {
        shown=tipKey="";
        refresh();
        scroller.scrollTo(0,0);
        for (int i=0;i<content.getChildCount();i++) {
            View target=content.getChildAt(i);
            if (target.getVisibility()!=View.VISIBLE) continue;
            AssistantUi.reveal(this,target);
            break;
        }
    }
    private void discardPanel() {
        if (panel!=null) panel.close();
        panel=null;
    }
    void leavePanel(PlanPanel owner,String why) {
        if (panel!=owner) return;
        discardPanel();
        if (input!=null) input.setEnabled(true);
        updatePairTools();
        android.widget.Toast.makeText(this,why,android.widget.Toast.LENGTH_SHORT).show();
        scroller.scrollTo(0,0);
    }
    void tryLocal(PlanPanel owner) {
        if (owner==null || panel!=owner || demo!=null || draft!=null || input==null || composeError==null) return;
        if (!owner.valid()) {
            leavePanel(owner,"情况已变化，请重新核对。");
            return;
        }
        discardPanel();
        input.setEnabled(true);
        updatePairTools();
        scroller.scrollTo(0,0);
        if (localAction!=null) localAction.performClick();
    }
    boolean currentReview(PlanReview review) {
        long at=now();
        if (demo!=null || !assisted) return false;
        app.tickAgents(at);
        return review.current(agent,tip(at),at);
    }
    Plan checkReply(PlanReview review,String sentence,List<Item> items) {
        long at=now();
        return review.review(agent,tip(at),at,sentence,items);
    }
    void acceptReview(PlanPanel owner,PlanReview review,Plan plan,PlanProvider provider) {
        if (panel!=owner || !owner.valid() || !agent.valid(plan)) return;
        discardPanel();
        input.setText("");
        assistedDraft=review;
        draftChecked=now();
        draftProvider=provider;
        draft=plan; source=-1; message="";
        rebuild();
    }

    private void dashboard() {
        dashboard("");
    }

    private void dashboard(String notice) {
        discardPanel();
        adjustment=null;
        routineDraft=null;
        inputScene=localFollowUp=null;
        assistedDraft=null; exampleDraft=false;
        adding=false; draft=null; source=fromEvent=-1;
        message=notice;
        rebuild();
    }

    private SceneAdvisor.Tip tip(long at) {
        if (demo==null) return app.tip(at);
        SceneAdvisor.Tip t=advisor().current(at);
        if (t==null || t.type==SceneAdvisor.Type.UNCERTAIN) return t;
        if (agent.count()>=HomeAgent.LIMIT) return null;
        return ((t.type!=SceneAdvisor.Type.CLOCK && agent.doorCount()==0) ||
                (t.type!=SceneAdvisor.Type.DOOR && !agent.has(Goal.CLOCK))) ? t : null;
    }
    private Plan suggested(long id) {
        if (demo==null) return app.proposal(id,now());
        var t=tip(now());
        if (t==null || t.id!=id) return null;
        List<Item> items=new ArrayList<>();
        if (t.type!=SceneAdvisor.Type.CLOCK && agent.doorCount()==0) items.add(item(Goal.VISIT));
        if (t.type!=SceneAdvisor.Type.DOOR && !agent.has(Goal.CLOCK)) items.add(item(Goal.CLOCK));
        return agent.draft(items);
    }

    private SceneAdvisor.Tip recent(long at) {
        return demo==null ? app.recentCue(at) : demo.scenes.current(at);
    }

    private long otherVisit(long at) {
        return demo==null && agent.doorCount()==0 && app.events.isWaiting(at) ? app.events.waitId() : -1;
    }

    private SceneFollowUp snapshot() {
        long at=now();
        if (demo==null) app.tickAgents(at);
        else agent.tick(at);
        return new SceneFollowUp(agent,recent(at),otherVisit(at),at);
    }

    private boolean current(SceneFollowUp context,long at) {
        return context.current(agent,recent(at),otherVisit(at),at);
    }

    boolean canEditHabits() {
        if (demo!=null || adjustment!=null || panel!=null || draft!=null || isFinishing() || isDestroyed()) return false;
        if (input==null || input.length()==0) return true;
        android.widget.Toast.makeText(this,"请先处理输入框里的内容。",android.widget.Toast.LENGTH_SHORT).show();
        return false;
    }
    void habitsChanged() { rebuild(); }

    private Suggestion usual(long at) {
        if (demo==null) return app.usual(at);
        return mutedPractice || recent(at)!=null ? null : demo.habits.suggest(agent);
    }
    private boolean current(Suggestion suggestion,long at) {
        return suggestion.current(agent) && usual(at)!=null;
    }
    private void offerRoutine(Suggestion next) {
        LinearLayout box=card(suggestions);
        box.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        heading(box,agent.count()>0 ? "要补上常一起做的事吗？" : "要用常用组合吗？",21);
        text(box,next.title,19);
        text(box,(demo==null ? "" : "演练数据。")+next.explanation,17);
        primary(button(box,"先核对常用组合",()->{
            if (input!=null && input.length()!=0) return;
            long at=now();
            if (demo==null) app.tickAgents(at); else agent.tick(at);
            if (current(next,at)) {
                routineDraft=next;
                draft=next.plan;
                message="";
            }
            rebuild();
        }));
        button(box,demo==null ? "组合建议暂停 30 分钟" : "本轮收起组合建议",()->{
            if ((input!=null && input.length()!=0) || !current(next,now())) return;
            pauseRoutine();
            rebuild();
        });
    }

    private void pauseRoutine() {
        if (demo==null) app.quietHabitsUntil=now()+1_800_000L;
        else mutedPractice=true;
    }

    private void cancelSuggestion() {
        if (routineDraft!=null && current(routineDraft,now())) pauseRoutine();
        else if (source>0) advisor().dismiss(source,now());
    }

    void openAdjustment(HomeAgent owner,HomeAgent.Adjustment change) {
        if (owner!=agent || panel!=null || input==null || draft!=null) return;
        input.setText("");
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
        adding=false;
        fromEvent=-1;
        message="只在本机调整。请核对对象和新的等候时间。";
        adjustment=new TaskAdjustmentPanel(this,agent,change,this::now);
        rebuild();
    }

    void finishAdjustment(TaskAdjustmentPanel editor,HomeAgent.Adjustment change) {
        if (editor!=adjustment) return;
        if (change==null) { dashboard();return; }
        long at=now();
        if (demo==null) app.tickAgents(at); else agent.tick(at);
        boolean applied=editor.current(agent,at) && agent.apply(change,at);
        if (applied && demo==null) app.fieldRound.markChanged();
        adjustment=null;
        message=applied ? "已调整「"+name(change.task)+"」，其他任务的结束时间不变。" :
                "任务或提醒已有变化，未应用刚才的调整。";
        rebuild();
    }

    private void follow(TextView error) {
        long at=now();
        if (demo==null) app.tickAgents(at);
        else agent.tick(at);
        if (inputScene==null || !current(inputScene,at)) {
            inputScene=snapshot();
            show(error,"输入期间任务或声音线索已变化。请再点一次「"+localAction.getText()+"」，按当前线索核对。");
        } else if (inputScene.plan==null) {
            show(error,inputScene.explanation);
        } else {
            localFollowUp=inputScene;
            draft=localFollowUp.plan;
            source=-1;
            message="";
            input.setText("");
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
            rebuild();
            return;
        }
        error.setVisibility(View.VISIBLE);
    }

    @Override void refresh() {
        long at=now();
        if (demo==null) app.tickAgents(at);
        else agent.tick(at);
        if (panel!=null && !panel.valid()) leavePanel(panel,"任务或线索已变化，请重新核对。");
        SceneAdvisor.Tip t=tip(at);
        if (adjustment!=null && !adjustment.current(agent,at)) {
            adjustment=null;
            message="任务、提醒或时间已变化，请重新调整。";
            shown="";
        }
        if (draft!=null && (!agent.valid(draft) || (assistedDraft!=null && !assistedDraft.unchanged(agent,t,at)) ||
                (routineDraft!=null && !current(routineDraft,at)) ||
                (localFollowUp!=null && !current(localFollowUp,at)) ||
                (source>0 && (t==null || t.id!=source)))) {
            draft=null; source=-1; adding=false; assistedDraft=null; exampleDraft=false;
            localFollowUp=null; routineDraft=null;
            message="刚才的建议已失效或任务已变化，没有开始新任务。";
            shown="";
        }
        boolean onBoard=panel==null && draft==null && !adding && adjustment==null;
        NextStep undo=onBoard ? agent.reversible() : null;
        NextStep next=undo!=null ? undo : onBoard ? agent.nextStep() : null;
        if (next!=null && ((fromEvent>0 && !next.task.accepts(fromEvent)) ||
                (undo==null && !canOffer(next)))) next=null;
        boolean eligible=onBoard && fromEvent<0 && next==null;
        boolean offer=eligible && t!=null;
        // After the last task ends, show its outcome. Wait for "安排新的家庭任务"
        // before proposing another round of the same combination.
        boolean betweenRounds=agent.count()==0 && !agent.tasks().isEmpty();
        boolean newRound=betweenRounds && adding && panel==null && draft==null && adjustment==null;
        Suggestion usual=t==null && ((eligible && !betweenRounds) || newRound) ? usual(at) : null;
        String tipId=offer ? t.id+"/"+agent.revision()+"/"+otherVisit(at) :
                usual==null ? "-" : "habit/"+agent.revision()+"/"+usual.title+"/"+usual.explanation;
        if (!tipKey.equals(tipId)) {
            tipKey=tipId;
            suggestions.removeAllViews();
            if (offer) offer(t);
            else if (usual!=null) offerRoutine(usual);
        }
        boolean stale=fromEvent>0 && !agent.linked(fromEvent);
        Guidance guide=agent.guidance();
        // Crossing the last-minute boundary can change the decision without any new sound.
        String key=(demo==null?"live/"+app.habits.revision()+"/"+(at<app.quietHabitsUntil)+"/"+
                (agent.needsReview() || agent.unclassified()>0 ? app.historyRevision : 0):"demo")+
                "/"+agent.revision()+"/"+stale+"/"+guide.step+"/"+guide.reason+"/"+reread(at)+
                "/"+(next==null ? "-" : next.task.id+"/"+next.extraMinutes+"/"+next.reason);
        boolean reviewFirst=guide.step==Step.REVIEW || guide.step==Step.BLOCKED || guide.optional() || agent.unclassified()>0;
        if (reviewFirst!=(layout.indexOfChild(suggestions)>layout.indexOfChild(content))) {
            // Keep the option to add an uncovered sound, but don't put it ahead of an existing task.
            layout.removeView(suggestions);
            layout.addView(suggestions,layout.indexOfChild(content)+(reviewFirst ? 1 : 0));
        }
        if (!key.equals(shown) && (input==null || shown.isEmpty() || stale ||
                (panel==null && input.length()==0 && !input.hasFocus()))) {
            shown=key;
            closeExtension();
            controls.close();
            discardPanel();
            pairTools=null;
            content.removeAllViews();
            issue=composeError=null; start=fix=localAction=null; input=null; inputScene=null;
            suggestions.setVisibility(View.VISIBLE);
            if (draft==null) combination=null;
            times.clear(); clocks.clear();
            show(banner,demo==null?"家庭助手":"家庭助手 · 演练");
            if (!message.isEmpty()) text(content,message,17).setTextColor(WARNING);
            if (stale) {
                text(content,"原提醒已处理、已过期或被更新。",18);
                button(content,"查看当前任务",this::dashboard);
            } else if (adjustment!=null) adjustment.render(content);
            else if (draft!=null) preview();
            else if (adding) compose(true);
            else {
                boolean showReview=receipt!=null || agent.needsReview() || agent.unclassified()>0;
                if (demo!=null && !showReview) practiceControls();
                if (agent.tasks().isEmpty()) compose(false);
                else {
                    board(guide,next,undo!=null);
                    if (demo!=null && showReview) practiceControls();
                    if (demo==null) { if (assisted) pairControls(content); practiceButton(content); }
                }
                memory();
                if (demo==null) controls.render(content,at);
            }
        }
        if (adjustment!=null) adjustment.update(at);
        for (int i=0;i<times.size();i++) {
            Task task=clocks.get(i);
            show(times.get(i),name(task)+" · 余 "+task.remaining(at)+" 分钟");
        }
        if (issue!=null) {
            String warning=demo!=null ? "" : draft!=null ? app.homeIssue(draft) : app.activeIssue();
            show(issue,warning);
            issue.setVisibility(warning.isEmpty()?View.GONE:View.VISIBLE);
            if (start!=null) {
                start.setEnabled(reread(at) || warning.isEmpty());
            }
            fix.setVisibility(warning.isEmpty()?View.GONE:View.VISIBLE);
            show(fix,fixLabel());
        }
    }

    private void offer(SceneAdvisor.Tip tip) {
        LinearLayout box=card(suggestions);
        box.setBackground(new Glass.Surface(this,Glass.ACCENT,26));
        String title=tip.title;
        if (tip.type==SceneAdvisor.Type.BOTH) {
            if (agent.doorCount()>0 || otherVisit(now())>=0) title="正在留意门口，要再留意闹钟吗？";
            else if (agent.has(Goal.CLOCK)) title="正在留意闹钟，要再留意门口吗？";
        }
        TextView h=heading(box,title,21);
        h.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        text(box,tip.reason,17);
        if (tip.type==SceneAdvisor.Type.UNCERTAIN) {
            if (demo==null) primary(button(box,"去学习家里的声音",() -> {
                if (input!=null && input.length()!=0) return;
                if (advisor().dismiss(tip.id,now())) go(SoundLearningActivity.class);
                rebuild();
            }));
        } else {
            primary(button(box,"看看建议的计划",() -> {
                if (input!=null && input.length()!=0) return;
                Plan next=suggested(tip.id);
                if (next!=null) { draft=next; source=tip.id; message=""; }
                rebuild();
            }));
        }
        button(box,"这类建议暂停 10 分钟",() -> {
            if (input!=null && input.length()!=0) return;
            advisor().dismiss(tip.id,now());
            rebuild();
        });
    }

    private void practiceButton(LinearLayout p) {
        Button practice=button(p,"不接设备，先演练",() -> {
            demo=new HomePractice();
            mutedPractice=false;
            agent=demo.home;
            dashboard();
        });
        practice.setBackground(Glass.control(this,Glass.ROW,16));
        type(practice,17,48);
    }

    private void compose(boolean extra) {
        // Compose and shortcuts are separate groups, but consent must hide both together.
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        content.addView(form,new LinearLayout.LayoutParams(-1,-2));
        boolean full=agent.count()>=HomeAgent.LIMIT;
        boolean cloud=assisted && demo==null && !full;
        boolean direct=cloud && service.direct();
        TextView question=AssistantUi.prompt(this,form,full?"要调整哪件事？":extra?
                "还想让我留意什么？":"今天想让我留意什么？",
                agent.count()>0?"可以说「再等她二十分钟」。有多项来访时，请点选要调整的那项。":
                "最多三件事，确认后再开始。");
        LinearLayout box=card(form);
        box.setPadding(dp(14),dp(10),dp(14),dp(10));
        input=new EditText(this);
        input.setId(View.generateViewId());
        question.setLabelFor(input.getId());
        input.setHint(full ? "再等十分钟" : "等家人半小时，留意闹钟20分钟");
        fieldStyle(input);
        type(input,18,60);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
                InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setHorizontallyScrolling(false);
        input.setMaxLines(5);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        LinearLayout.LayoutParams editorSpace=new LinearLayout.LayoutParams(-1,-2);
        editorSpace.setMargins(0,dp(4),0,dp(7));
        box.addView(input,editorSpace);
        TextView error=text(box,"",17);
        composeError=error;
        error.setTextColor(WARNING);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        TaskChangeControls changes=new TaskChangeControls(this,agent,box,error,this::now);
        EditText editor=input;
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {}
            @Override public void afterTextChanged(Editable value) {
                if (input!=editor) return;
                if (value.length()==0) inputScene=null;
                else if (inputScene==null) inputScene=snapshot();
                changes.typed(value.length()==0);
                suggestions.setVisibility(value.length()==0 ? View.VISIBLE : View.GONE);
                error.setVisibility(View.GONE);
            }
        });
        if (direct) {
            text(box,"点下方发送，本句、任务类别和相关声音线索会经知更转给 DeepSeek。请隐去个人信息。不发录音，计划由你确认。",16);
            primary(button(box,"发送给 DeepSeek 规划",()->cloudPlan(form,error)));
        }
        Button prepare=localAction=button(box,direct ? "仅用本机规划" : "生成家庭计划",() -> {
            if (panel!=null || input==null || draft!=null) return;
            String text=input.getText().toString();
            if (SceneFollowUp.matches(text)) { follow(error);return; }
            if (!changes.handle(text)) prepareLocal(text,error);
        });
        if (!direct) primary(prepare);
        input.setOnEditorActionListener((v,a,e)-> {
            if (a!=EditorInfo.IME_ACTION_DONE) return false;
            prepare.performClick();return true;
        });
        if (cloud && !direct) {
            pairControls(form);
            text(form,"默认在本机处理。长句有困难时，可先核对内容，再选择是否发送。",16);
            button(form,"试试云端规划",()->cloudPlan(form,error));
        } else if (!cloud) {
            TextView local=text(box,"本机处理 · 用称呼就好，无需姓名地址",16);
            local.setGravity(android.view.Gravity.CENTER);
        }
        if (extra) button(form,"返回任务",this::dashboard);
        LinearLayout shortcuts=card(form);
        heading(shortcuts,full ? "调整说明" : "快捷安排",20);
        if (demo==null && agent.count()+2<=HomeAgent.LIMIT) combinations(shortcuts,error);
        if (agent.count()==0) {
            shortcut(shortcuts,"等家人 ＋ 留意闹钟",Arrays.asList(item(Goal.FAMILY),item(Goal.CLOCK)),error,null);
            shortcut(shortcuts,"等家人 ＋ 等快递",Arrays.asList(item(Goal.FAMILY),item(Goal.DELIVERY)),error,null);
        }
        for (Goal g:Goal.values()) {
            List<Item> one=Collections.singletonList(item(g));
            if (agent.draft(one)!=null) shortcut(shortcuts,HomeAgent.title(g),one,error,null);
        }
        if (!direct) text(shortcuts,"有近期线索时，可写「继续留意刚才的动静」。",16);
        text(shortcuts,"谁到了由你确认。这里只听已有的闹钟，不能设闹钟或控制设备。",16);
        if(!extra && demo==null)practiceButton(form);
    }

    private void shortcut(LinearLayout parent,String label,List<Item> items,TextView error,String phrase) {
        if (parent.getChildAt(parent.getChildCount()-1) instanceof Button)
            AssistantUi.separator(this,parent);
        Button choice=button(parent,label,()->{
            if (panel!=null || input==null || draft!=null || parent.getVisibility()!=View.VISIBLE) return;
            if (input.length()>0) {
                show(error,"已保留你写的话。点「"+localAction.getText()+"」，或清空输入框后再点选。");
                error.setVisibility(View.VISIBLE);
                scroller.scrollTo(0,0);
                return;
            }
            prepare(items,error,phrase);
        });
        AssistantUi.row(this,choice,items.size()==1?AssistantUi.icon(items.get(0).goal):R.drawable.ic_helper_spark,false);
    }

    private void combinations(LinearLayout box,TextView error) {
        LinearLayout options=new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setVisibility(View.GONE);
        for (String phrase:COMBINATIONS) {
            HomeRequest req=HomeRequest.parse(phrase);
            if (req.understood && agent.draft(req.items)!=null)
                shortcut(options,phrase,req.items,error,phrase);
        }
        if (options.getChildCount()==0) return;
        String open="不用打字，选常用组合";
        class Picker implements TextWatcher {
            final Button toggle=button(box,open,this::toggle);
            void toggle() {
                if (panel!=null || input==null || input.length()!=0) return;
                boolean expand=options.getVisibility()!=View.VISIBLE;
                options.setVisibility(expand ? View.VISIBLE : View.GONE);
                if (expand) AssistantUi.reveal(HomeActivity.this,options);
                show(toggle,expand ? "收起常用组合" : open);
                disclosure(toggle,expand);
            }
            @Override public void afterTextChanged(Editable text) {
                options.setVisibility(View.GONE);
                show(toggle,open);
                disclosure(toggle,false);
                toggle.setVisibility(text.length()==0 ? View.VISIBLE : View.GONE);
            }
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {}
        }
        Picker picker=new Picker();
        linkStyle(picker.toggle,R.drawable.ic_helper_spark);
        disclosure(picker.toggle,false);
        picker.toggle.setTextColor(BLUE);
        picker.toggle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        input.addTextChangedListener(picker);
        box.addView(options,new LinearLayout.LayoutParams(-1,-2));
    }

    private void cloudPlan(LinearLayout box,TextView error) {
        if (panel!=null || input==null || demo!=null || draft!=null || !assisted) return;
        String text=input.getText().toString().trim();
        String issueText=PlanReview.issue(text);
        if (!issueText.isEmpty() || !PlanWire.validText(text)) {
            show(error,issueText.isEmpty() ? "请简化描述，移除个人信息。" :
                    issueText.replace("生成家庭计划",localAction.getText()));
            error.setVisibility(View.VISIBLE);
            return;
        }
        showReview(box,text,!service.direct() && PhonePair.enabled() ? PhonePair.read(this) : null);
    }

    private void showReview(LinearLayout box,String text,PhonePair pair) {
        if (panel!=null || demo!=null || draft!=null || input==null || !assisted) return;
        long at=now();
        app.tickAgents(at);
        if (agent.count()>=HomeAgent.LIMIT) { dashboard();return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
        input.setEnabled(false);
        panel=new PlanPanel(this,box,text,new PlanReview(agent,tip(at),text,at),pair,service);
        if (service.direct()) panel.sendOnce();
        refresh();
    }

    private void pairControls(LinearLayout parent) {
        if (service.direct() || !PhonePair.enabled()) return;
        pairTools=new LinearLayout(this);
        pairTools.setOrientation(LinearLayout.VERTICAL);
        parent.addView(pairTools);
        updatePairTools();
    }

    private void updatePairTools() {
        if (service.direct() || !PhonePair.enabled() || pairTools==null || panel!=null || demo!=null || !assisted) return;
        pairTools.removeAllViews();
        LinearLayout p=pairTools;
        PhonePair pair=PhonePair.read(this);
        if (pair!=null) {
            boolean mock=pair.provider==PlanProvider.MOCK;
            String link=pair.origin.startsWith("https://127.0.0.1:") ? "USB" : "家庭网络";
            heading(p,link+(mock ? " · 电脑演练" : " · 电脑连接 "+pair.provider.label),19);
            String until=android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(pair.expires*1000L));
            String note=switch (pair.provider) {
                case MOCK -> "只支持固定示例，不调用模型。";
                case CAMPUS -> "每次确认发送后才会使用校内模型服务。";
                case DEEPSEEK -> "确认发送后按模型用量计费。";
            };
            text(p,"已保存临时配对，有效至 "+until+"。请保持电脑服务运行。"+note,16);
            if (mock && input!=null) button(p,"用示例试连电脑",()->{
                if (!pair.current(this)) { updatePairTools();return; }
                showReview((LinearLayout)p.getParent(),PlanReview.EXAMPLE,pair);
            });
        } else if (new java.io.File(getFilesDir(),"phone-session.json").exists()) {
            text(p,"电脑配对已过期或无法读取。请忘记后重新配对。",16).setTextColor(WARNING);
        } else {
            button(p,"检查电脑配对",()->{
                updatePairTools();
                if (PhonePair.read(this)==null)
                    android.widget.Toast.makeText(this,"请先用数据线连接电脑，运行手机服务。",android.widget.Toast.LENGTH_LONG).show();
            });
            return;
        }
        button(p,"忘记电脑配对",()->{
            if (panel!=null) return;
            PhonePair.forget(this);
            updatePairTools();
        });
    }

    private void prepareLocal(String text,TextView error) {
        HomeRequest req=HomeRequest.parse(text).missing(agent.activeGoals());
        if (req.understood) prepare(req.items,error,null);
        else { show(error,req.hint); error.setVisibility(View.VISIBLE); }
    }

    void prepare(List<Item> items,TextView error,String phrase) {
        if (panel!=null) return;
        Plan p=agent.draft(items);
        if (p==null) {
            show(error,"目标重复或任务已满。一般来访与具体来访请分开安排。");
            error.setVisibility(View.VISIBLE);return;
        }
        if (input!=null) {
            input.setText("");
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(),0);
        }
        assistedDraft=null; exampleDraft=false;
        combination=phrase;
        draft=p; source=-1; message="";
        rebuild();
    }
    private void change(Plan expected,Choice target,Item replacement) {
        if (draft!=expected || !agent.valid(expected)) return;
        combination=null;
        List<Item> list=new ArrayList<>();
        for (Choice c:expected.add) {
            if (c!=target) list.add(c.requested);
            else if (replacement!=null) list.add(replacement);
        }
        if (list.isEmpty()) cancelSuggestion();
        draft=agent.draft(list);
        if (draft==null) { assistedDraft=null; exampleDraft=false; localFollowUp=null; routineDraft=null; source=-1; }
        rebuild();
    }
    private void edit(Plan plan,Choice c) {
        String[] options=c.goal==Goal.CLOCK ? new String[]{"修改时长","移除此项"} :
                new String[]{"修改时长","自动安排","只提醒一次","允许补一次","移除此项"};
        new AlertDialog.Builder(this).setTitle(HomeAgent.title(c.goal)).setItems(options,(d,i)->{
            if (i==0) {
                int[] values={5,10,15,20,30,45,60,90,120};
                String[] labels=new String[values.length];
                for (int j=0;j<values.length;j++) labels[j]=values[j]+" 分钟";
                new AlertDialog.Builder(this).setTitle("从现在起留意多久？").setItems(labels,(dialog,k)->
                    change(plan,c,c.requested.withMinutes(values[k]))).show();
            } else if (i==options.length-1) change(plan,c,null);
            else change(plan,c,c.requested.withMode(i==1 ? Mode.AUTO : i==2 ? Mode.ONCE : Mode.RECHECK));
        }).show();
    }

    private String fixLabel() {
        if (draft!=null && draft.needsDoor && app.events.isWaiting(now()) && app.home.doorCount()==0)
            return "查看原有等候";
        if (app.policy.isQuiet()) return "恢复提醒设置";
        if (!app.listening) return "先开始监听";
        return "检查设置";
    }
    private void prompt(LinearLayout box) {
        if (demo!=null) return;
        issue=text(box,"",17); issue.setTextColor(WARNING);
        fix=button(box,"检查设置",()->{
            if (draft!=null && draft.needsDoor && app.events.isWaiting(now()) && app.home.doorCount()==0)
                go(VisitActivity.class);
            else if (app.policy.isQuiet()) go(OptionsActivity.class);
            else if (!app.listening) toggleListening();
            else if (!microphone() || !notifications()) go(SetupActivity.class);
            else if ((draft==null ? agent.has(Goal.CLOCK) : draft.needsClock) && !app.clockAvailable()) {
                if (app.policy.isEnabled(Kind.ALARM)) channelSettings(Alerts.channel(Kind.ALARM,app.policy.getScene()));
                else go(OptionsActivity.class);
            } else if ((draft==null ? agent.doorCount()>0 : draft.needsDoor) && !app.canDeliverVisit()) {
                if (app.policy.isEnabled(Kind.KNOCK)) channelSettings(Alerts.channel(Kind.KNOCK,app.policy.getScene()));
                else if (app.policy.isEnabled(Kind.DOORBELL)) channelSettings(Alerts.channel(Kind.DOORBELL,app.policy.getScene()));
                else go(OptionsActivity.class);
            } else go(DiagnosticsActivity.class);
        });
    }

    private boolean reread(long at) {
        return assistedDraft!=null && at-draftChecked>=60_000L;
    }

    /** Edit one local draft through the existing policy. Never echo free text or start a timer. */
    private void durationChoices(LinearLayout box,Plan plan,Choice choice){
        boolean vertical=largeType() || elder || app.store.visual("readable") ||
                getResources().getConfiguration().screenWidthDp<355 ||
                getResources().getConfiguration().fontScale>1.1f;
        LinearLayout replies=new LinearLayout(this);
        replies.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        box.addView(replies,new LinearLayout.LayoutParams(-1,-2));
        for(int minutes:new int[]{10,30,60}){
            boolean chosen=choice.minutes==minutes;
            Button reply=button(replies,minutes+" 分钟",()->{
                if(!chosen)change(plan,choice,choice.requested.withMinutes(minutes));
            });
            reply.setSelected(chosen);
            reply.setTypeface(android.graphics.Typeface.DEFAULT,chosen?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL);
            reply.setBackground(Glass.control(this,chosen?Glass.CONTROL:Glass.FIELD,24));
            reply.setTextColor(chosen?BLUE:muted);
            if(chosen){
                reply.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_helper_check,0,0,0);
                reply.setCompoundDrawablePadding(dp(2));
            }
            reply.setPadding(dp(4),dp(7),dp(4),dp(7));
            type(reply,16,48);
            var lp=new LinearLayout.LayoutParams(vertical?-1:0,-2,vertical?0:1);
            lp.setMargins(dp(2),dp(4),dp(2),dp(4));
            reply.setLayoutParams(lp);
        }
    }

    private void preview() {
        Plan p=draft;
        boolean manual=routineDraft==null && localFollowUp==null && source<0 && assistedDraft==null && !exampleDraft;
        boolean flexible=manual && combination==null && p.add.size()==1;
        // Only fixed local combinations and public examples can appear as a user bubble.
        if(exampleDraft)AssistantUi.quote(this,content,PlanReview.EXAMPLE);
        else if(combination!=null)AssistantUi.quote(this,content,combination);
        if(manual){
            String reply=flexible?"要留意多久？":p.add.size()==1?"这样安排可以吗？":
                    "分成"+(p.add.size()==2?"两":"三")+"件事，可以吗？";
            AssistantUi.prompt(this,content,reply,"");
        }
        LinearLayout box=card(content);
        TextView sourceLabel=heading(box,routineDraft!=null ? "常用组合 · 请核对" : localFollowUp!=null ? "本机建议 · 根据刚才的声音" :
                exampleDraft ? "长句演练 · 核对两项安排" : assistedDraft!=null ?
                "云端建议 · 请逐项核对" : source>0 ? "根据刚才的声音建议" : "确认这次安排",17);
        sourceLabel.setTextColor(BLUE);
        mark(sourceLabel,R.drawable.ic_helper_spark);
        if(!manual && !largeType())heading(box,"这样安排可以吗？",24);
        if(exampleDraft)text(box,"本机固定示例，未联网。",17);
        if(combination!=null)text(box,"本机组合 · 可逐项修改",17);
        if (assistedDraft!=null) text(box,draftProvider.label+"给出了草稿，本机已检查任务范围。可修改或取消，确认前不会执行。",17);
        if (agent.count()>0) {
            for (Goal goal:agent.activeGoals()) text(box,"继续原计划 · "+HomeAgent.title(goal)+"，结束时间不变。",17);
            heading(box,"这次只新增",19);
        }
        if (localFollowUp!=null) text(box,localFollowUp.explanation,18);
        if (routineDraft!=null) text(box,(demo==null ? "" : "演练数据。")+routineDraft.explanation,17);
        if (manual && demo==null && app.habits.enabled() && p.add.size()>1 &&
                app.policy.getScene()==org.shengjing.core.Policy.Scene.HOME)
            text(box,"组合学习已开启。确认开始后，本机会记住这组任务和时长。",16);
        if (source>0 || localFollowUp!=null)
            text(box,"只留意确认后新发生的声音。之前的提醒请在记录里核对。",17);
        // A common visitor policy belongs once below the task list. Distinct
        // per-task rules must still be visible before the user starts anything.
        boolean commonPolicy=p.visitors>1 && p.add.stream().filter(c->c.goal!=Goal.CLOCK)
                .allMatch(c->c.mode==p.shared);
        for (Choice c:p.add) {
            AssistantUi.line(this,box);
            AssistantUi.labelled(this,heading(box,HomeAgent.title(c.goal)+" · "+c.minutes+" 分钟",19),
                    AssistantUi.icon(c.goal));
            if(flexible)durationChoices(box,p,c);
            if (c.learnedTime || c.learnedMode) text(box,habits().explain(c.goal,c.learnedTime,c.learnedMode),16);
            if (!c.requested.specifiedDuration && !c.learnedTime) text(box,"没写时长，建议先留意 30 分钟。",16);
            if (c.goal!=Goal.CLOCK && !commonPolicy) text(box,HomeAgent.policy(c.mode)+"。",17);
        }
        AssistantUi.line(this,box);
        if (p.needsDoor && p.visitors>1) {
            text(box,"来访共用一条提醒，来人由你确认。",17);
            text(box,commonPolicy ? HomeAgent.policy(p.shared)+"。" :
                    "同时等候时，"+HomeAgent.policy(p.shared)+"。",16);
        }
        if (p.needsClock) text(box,"只留意已有闹钟或计时器的响声，不设闹钟，也不会到期响铃。",16);
        if (p.needsDoor && demo==null) {
            text(box, SoundDetector.VISIT_HINT, 16);
            for (Kind kind:new Kind[]{Kind.KNOCK,Kind.DOORBELL}) {
                if (!app.policy.isEnabled(kind) || !Alerts.available(this,Alerts.channel(kind,app.policy.getScene())))
                    text(box,kind.title+"通知未开启。",16).setTextColor(WARNING);
                else if (app.policy.isLessFrequent(app.policy.getScene(),kind))
                    text(box,kind.title+"减少提醒设置优先。",16);
            }
        }
        prompt(box);
        boolean expired=reread(now());
        if (expired) text(box,"核对已超过一分钟。草稿还在，请重新核对后再确认，无需再次联网。",17);
        start=button(box,expired ? "重新核对草稿" : demo==null ? "确认并开始" : "确认模拟任务",()->{
            if (draft!=p) return;
            if (localFollowUp!=null) {
                long at=now();
                if (demo==null) app.tickAgents(at);
                else agent.tick(at);
                if (!current(localFollowUp,at)) { rebuild();return; }
            }
            if (assistedDraft!=null) {
                long at=now();
                app.tickAgents(at);
                if (!assistedDraft.unchanged(agent,tip(at),at) || !agent.valid(p)) { rebuild();return; }
                // Refresh only the display window. The original send permission stays spent.
                if (expired || reread(at)) {
                    if (expired) draftChecked=at;
                    rebuild();
                    return;
                }
            }
            if (source>0 && suggested(source)==null) { rebuild();return; }
            if (routineDraft!=null) {
                long at=now();
                if (demo==null) app.tickAgents(at); else agent.tick(at);
                if (!current(routineDraft,at)) { rebuild();return; }
            }
            boolean ok=demo==null ? app.startHome(p,manual) : agent.start(p,now());
            if (ok) {
                if (source>0) advisor().dismiss(source,now());
                if (localFollowUp!=null) advisor().dismiss(localFollowUp.tipId(),now());
                dashboard();
            } else rebuild();
        });
        primary(start);
        for (Choice c:p.add) AssistantUi.row(this,button(box,"修改 · "+HomeAgent.title(c.goal),
                ()->edit(p,c)),AssistantUi.icon(c.goal),false);
        if (combination!=null) button(box,"改写这句话",()->{
            if (draft!=p || !agent.valid(p)) return;
            String phrase=combination;
            draft=null;
            rebuild();
            if (input!=null) {
                input.setText(phrase);
                input.setSelection(input.length());
            }
        });
        if (routineDraft!=null)
            text(box,demo==null ? "取消后，组合建议暂停 30 分钟，可手动恢复。" : "取消后，本轮收起组合建议。",16);
        else if (source>0) text(box,"取消后，这类声音建议暂停 10 分钟。普通提醒照常。",16);
        AssistantUi.quiet(this,button(box,"取消这份计划",()->{
            cancelSuggestion();
            dashboard();
        }));
        text(content,"每项单独计时，超时自动结束。原有的普通提醒不变。",16);
    }

    private void closeExtension() {
        if (extension!=null) extension.dismiss();
        extension=null;
    }
    private void guidance(LinearLayout header,Guidance guide) {
        heading(header,guide.summary,21).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!guide.reason.isEmpty()) text(header,guide.reason,17);
        if (!guide.optional()) return;
        HomeAgent owner=agent;
        if (guide.step==Step.EXTEND) {
            String duration=HomeAgent.EXTRA_MINUTES+" 分钟";
            button(header,"再等 "+duration,()->extension=new AlertDialog.Builder(this)
                    .setTitle("延长「"+name(guide.task)+"」？")
                    .setMessage("只把这项的结束时间推迟 "+duration+"。其他任务和下次的时长不变。")
                    .setNegativeButton("先不改",null)
                    .setPositiveButton("确认延长",(dialog,which)->{
                        if (dialog!=extension || owner!=agent || isFinishing() || isDestroyed()) return;
                        extension=null;
                        boolean ok=(demo!=null || app.activeIssue().isEmpty()) && agent.extend(guide,now());
                        if (ok && demo==null) app.fieldRound.markChanged();
                        if (!ok) message="当前情况已变化，请重新核对。没有延长任务。";
                        rebuild();
                    }).show());
        } else if (demo==null) {
            button(header,"核对家里的声音",()->{
                if (agent.dismiss(guide,now())) go(SoundLearningActivity.class);
                rebuild();
            });
        }
        button(header,guide.step==Step.EXTEND ? "这轮不再建议延长" : "这轮不再建议核对声音",()->{
            agent.dismiss(guide,now());
            rebuild();
        });
    }

    private enum Decision { ACCEPT, DECLINE, UNDO }

    private boolean canOffer(NextStep step) {
        return demo!=null || HomeNextStepCard.canOffer(app,step);
    }

    private void decide(NextStep step,Decision decision) {
        long at=now();
        if (demo==null) app.tickAgents(at); else agent.tick(at);
        boolean ok=switch (decision) {
            case ACCEPT -> canOffer(step) && agent.accept(step,at);
            case DECLINE -> agent.decline(step,at);
            case UNDO -> agent.undo(step,at);
        };
        if (ok && decision!=Decision.DECLINE && demo==null) app.fieldRound.markChanged();
        message=!ok ? "情况已变化，未应用刚才的选择。" : switch (decision) {
            case ACCEPT -> "";
            case DECLINE -> "本轮已收起这类建议。提醒照常。";
            case UNDO -> "已撤销这次调整，其他任务不变。";
        };
        rebuild();
    }

    private void reviewNext(NextStep step) {
        HomeAgent owner=agent;
        extension=new AlertDialog.Builder(this)
                .setTitle(HomeNextStepCard.question(step))
                .setMessage(HomeNextStepCard.effect(step))
                .setNegativeButton("本轮不再提示",(dialog,which)->{
                    if (dialog!=extension || owner!=agent || isFinishing() || isDestroyed()) return;
                    extension=null;
                    decide(step,Decision.DECLINE);
                })
                .setPositiveButton("确认这次调整",(dialog,which)->{
                    if (dialog!=extension || owner!=agent || isFinishing() || isDestroyed()) return;
                    extension=null;
                    decide(step,Decision.ACCEPT);
                }).show();
    }

    private void board(Guidance guide,NextStep next,boolean undo) {
        // A second sound awaiting review always takes precedence over a success receipt.
        if (receipt!=null && !agent.needsReview() && agent.unclassified()<=0 &&
                (guide.step==Step.WAIT || agent.count()==0)) {
            LinearLayout success=card(content);
            AssistantUi.confirmation(this,success,receipt);
            if (agent.count()>0)
                text(success,"其他任务按原定时间继续。",17).setGravity(android.view.Gravity.CENTER);
        }
        if (agent.count()>0) {
            // A single fresh event already contains the sound, time and available actions.
            // Keep explicit priority and seen-state guidance for multi-event or deferred reviews.
            boolean directCheck=guide.step==Step.REVIEW && guide.reason.isEmpty();
            LinearLayout header=directCheck ? content : card(content);
            if (!directCheck) guidance(header,guide);
            prompt(header);
            if (guide.step==Step.REVIEW) {
                boolean first=agent.candidates(fromEvent)>0 ?
                        agent.reviewEvents(true).contains(fromEvent) : guide.task.clock();
                check(first);
                if (agent.pending(!first)!=null) check(!first);
            }
            if (next!=null) HomeNextStepCard.render(this,content,next,undo,()->{
                if (undo) decide(next,Decision.UNDO);
                else reviewNext(next);
            },()->decide(next,Decision.DECLINE));
            EventHistory.Entry ring=history().find(agent.unclassified());
            if (ring!=null) {
                HomeAgent owner=agent;
                LinearLayout box=card(content);
                text(box,heardAt(ring)+" · "+ring.title(),18);
                RingReviewPanel.show(this,box,ring,demo!=null,choice->{
                    if (owner!=agent) return;
                    boolean ok=demo==null ? app.reviewRing(ring,choice) : agent.reviewRing(ring,choice,now());
                    if (!ok) android.widget.Toast.makeText(this,"提醒已变化，请重新核对。",android.widget.Toast.LENGTH_SHORT).show();
                    if (ok && agent.linked(ring.id)) { fromEvent=ring.id; rebuild(); }
                    else dashboard();
                });
            }
            for (Task t:agent.tasks()) if (t.active()) {
                LinearLayout tile=card(content);
                TextView time=heading(tile,"",19);
                AssistantUi.labelled(this,time,AssistantUi.icon(t.goal()));
                times.add(time);
                clocks.add(t);
                if (t.blockedEvent()>0) {
                    text(tile,"听到了可能的声音，但通知未发出。",17).setTextColor(WARNING);
                    EventHistory.Entry e=history().find(t.blockedEvent());
                    if (e!=null && demo==null) button(tile,"检查此类通知",()->channelSettings(Alerts.channel(e.kind,e.scene)));
                } else if (t.state()==State.CHECK) {
                    text(tile,t.seen() ? "已看到，等你核对。" : "等待核对。",17);
                } else text(tile,t.clock() ? "留意已有设备的铃声。" : HomeAgent.policy(agent.shared())+"。",17);
                LinearLayout actions=taskActions(tile,t.goal());
                Button adjust=button(actions,"调整 · "+name(t),()->{
                    if (!t.active() || !agent.tasks().contains(t)) { rebuild();return; }
                    fromEvent=-1;
                    message="";
                    adjustment=new TaskAdjustmentPanel(this,agent,t,this::now);
                    rebuild();
                });
                Button stop=button(actions,"停止 · "+name(t),()->{
                    if (demo==null) app.stopHome(t.id);else agent.stop(t.id,now());
                    dashboard();
                });
                AssistantUi.quiet(this,stop);
                if (actions!=tile) {
                    splitAction(adjust,true);
                    splitAction(stop,false);
                }
            }
            button(content,agent.count()<HomeAgent.LIMIT ? "再加一项任务" : "用一句话调整",()->{
                adding=true;fromEvent=-1;rebuild();
            });
        } else primary(button(content,"安排新的家庭任务",()->{adding=true;fromEvent=-1;rebuild();}));
        List<Task> tasks=agent.tasks();
        for (int i=tasks.size()-1;i>=0;i--) {
            Task t=tasks.get(i);
            if (t.active()) continue;
            LinearLayout box=card(content);
            AssistantUi.labelled(this,heading(box,name(t)+" · "+(t.state()==State.DONE ? "已确认" :
                    t.state()==State.EXPIRED ? "已到期" : "已停止"),20),AssistantUi.icon(t.goal()));
            if (t.state()!=State.DONE) continue;
            if (t.learned()) { text(box,"已记下选择。"+habits().explain(t.goal()),17);continue; }
            text(box,"下次也用 "+t.rememberMinutes()+" 分钟吗？不选就不学习。",17);
            if (t.clock()) button(box,"记住这个时长",()->remember(t,false));
            else {
                button(box,"记住时长 · 只提醒一次",()->remember(t,false));
                button(box,"记住时长 · 允许补一次",()->remember(t,true));
            }
        }
        LinearLayout log=card(content);
        heading(log,"刚才的判断",20);
        List<String> lines=agent.trail();
        for (int j=lines.size()-1;j>=0;j--) text(log,lines.get(j),17);
        text(log,"声音只能提供线索。提醒已请求也不能证明手表已收到。",16);
    }

    private LinearLayout taskActions(LinearLayout tile,Goal goal) {
        // At large type, keep both native controls full width including their task names.
        int minWidth=goal==Goal.CLOCK ? 500 : goal==Goal.DELIVERY ? 424 : 384;
        if (elder || app.store.visual("readable") || getResources().getConfiguration().fontScale>1.05f ||
                getResources().getConfiguration().screenWidthDp<minWidth) return tile;
        LinearLayout actions=new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        tile.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        return actions;
    }

    private void splitAction(Button action,boolean leading) {
        type(action,16,52);
        action.setPadding(dp(4),dp(9),dp(4),dp(9));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-2,1f);
        params.setMargins(leading?0:dp(4),dp(6),leading?dp(4):0,dp(3));
        action.setLayoutParams(params);
    }

    private String heardAt(EventHistory.Entry event) {
        if (demo!=null) return "演练第 "+(event.time/1000)+" 秒";
        return java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(new java.util.Date(event.time));
    }
    private void check(boolean alarm) {
        List<Long> events=agent.reviewEvents(alarm);
        if (events.isEmpty()) return;
        int index=Math.max(0,events.indexOf(fromEvent));
        long id=events.get(index);
        EventHistory.Entry event=history().find(id);
        if (event==null) return;
        LinearLayout box=card(content);
        Kind displayed=event.uncertainRing && !alarm ? Kind.DOORBELL : event.kind;
        String title=event.uncertainRing ? "已核对为"+event.review.title : "可能听到"+event.title();
        String time=heardAt(event)+" · "+event.scene.title+
                (events.size()>1 ? " · 第 "+(events.size()-index)+" 条，共 "+events.size()+" 条" : "");
        AssistantUi.alert(this,box,displayed,title,time);
        heading(box,alarm ? "是要等的闹钟吗？" : "是哪一项来访？",21);
        if (event.uncertainRing) text(box,"最初判断为"+event.title()+"，本人核对为"+event.review.title+"。",17);
        else if (!event.basis.explanation.isEmpty()) text(box,event.basis.explanation,16);
        if (!alarm && agent.candidates(id)>1) text(box,"只结束你选中的任务，其他任务继续。",16);
        String kind=alarm?"闹钟":"门口";
        if (index+1<events.size()) button(box,"较早的"+kind+"提醒",()->{fromEvent=events.get(index+1);rebuild();});
        if (index>0) button(box,"较新的"+kind+"提醒",()->{fromEvent=events.get(index-1);rebuild();});
        if (event.delivery!=EventHistory.Delivery.REQUESTED) text(box,"补提醒失败，仍可回应首次提醒。",17);
        long first=-1;
        for (Task t:agent.tasks()) if (t.accepts(id)) {
            if (first<0) first=t.id;
            String answer=alarm ? "是的，已处理" : t.goal()==Goal.VISIT ? "已确认来访" : name(t).substring(1)+"到了";
            AssistantUi.row(this,button(box,answer,()->answer(t.id,id,true)),AssistantUi.icon(t.goal()),true);
        }
        long candidate=first;
        button(box,"都不符合，继续留意",()->answer(candidate,id,false));
        if (event.feedback==EventHistory.Feedback.PENDING) {
            button(box,"已看到，稍后确认",()->feedback(id,EventHistory.Feedback.ACK));
            AssistantUi.quiet(this,button(box,"声音认错了",()->feedback(id,EventHistory.Feedback.FALSE_ALARM)));
        }
    }
    private void feedback(long id,EventHistory.Feedback value) {
        if (agent.linked(id)) {
            if (demo!=null) demo.respond(id,value);
            else new FeedbackReceiver().onReceive(app,new Intent().setAction(value.name()).putExtra("id",id));
        }
        dashboard();
    }
    private void answer(long task,long event,boolean yes) {
        boolean accepted=demo==null ? app.answerHome(task,event,yes) : agent.answer(task,event,yes,now());
        if (accepted && yes) {
            for (Task t:agent.tasks()) if (t.id==task && t.state()==State.DONE) receipt=t.goal();
        }
        try {
            dashboard(accepted ? "" : "提醒已变化，请重新核对。");
        } finally {
            receipt=null;
        }
    }
    private void remember(Task task,boolean recheck) {
        if (agent.remember(task.id,recheck) && demo==null) app.store.saveRoutines(app.routines);
        rebuild();
    }
    private void memory() {
        RoutineMemory memory=habits();
        if (!memory.hasMemory()) return;
        LinearLayout p=card(content);
        heading(p,"我的家庭习惯",21);
        text(p,"每类只在本机记住最近 8 次主动选择。忘记后不影响进行中的任务。",16);
        for (Goal g:Goal.values()) if (memory.count(g)>0) {
            text(p,HomeAgent.title(g)+" · "+memory.explain(g),17);
            button(p,"忘记 · "+HomeAgent.title(g),()->new AlertDialog.Builder(this)
                    .setTitle("忘记这类家庭习惯？").setNegativeButton("取消",null)
                    .setPositiveButton("忘记",(d,i)->{
                        memory.forget(g);
                        if (memory==app.routines) app.store.saveRoutines(memory);
                        rebuild();
                    }).show());
        }
    }

    private void practiceReview(boolean visits) {
        if (input!=null && input.length()!=0) return;
        if (demo.practiceReview(visits)) dashboard();
    }
    private void practiceControls() {
        LinearLayout box=card(content);
        TextView count=heading(box,"模拟声音 · "+demo.notices()+" 次提醒",20);
        text(box,app.listening ? "真实监听仍在后台运行，系统提醒来自真实声音。练习只改变这里的模拟任务。" :
                "只用模拟事件。练习不会启动监听或发通知。离开练习后丢弃模拟习惯。",16);
        TextView status=text(box,demo.last(),18);
        if (demo.now()==0 && agent.tasks().isEmpty()) {
            button(box,"演练先后两次来访",()->practiceReview(true));
            button(box,"模拟待确认铃声",()->practiceReview(false));
            button(box,"演练提醒快到期",()->{
                if (input!=null && input.length()!=0) return;
                if (HomeNextStepCard.practice(demo))
                    dashboard("模拟了三次等家人 10 分钟的选择。这次只等 2 分钟，同时等快递。");
            });
        }
        if (agent.count()==0 && !demo.habits.enabled()) button(box,"演练常用组合建议",()->{
            if (input!=null && input.length()!=0) return;
            if (demo.practiceRoutine()) dashboard();
        });
        if (agent.count()==0) button(box,"体验长句规划示例",()->{
            String sample=PlanReview.EXAMPLE;
            long at=now();
            PlanReview request=new PlanReview(agent,null,sample,at);
            draft=request.review(agent,null,at,sample,Arrays.asList(item(Goal.FAMILY),item(Goal.DELIVERY)));
            if (draft!=null) { exampleDraft=true; source=-1; message=""; rebuild(); }
        });
        Runnable updated=()->{
            if (input==null || input.length()==0) { rebuild();return; }
            // Simulated frames, like live frames, must not replace the user's typed reference.
            show(count,"模拟声音 · "+demo.notices()+" 次提醒");
            show(status,demo.last());
            refresh();
        };
        for (Kind kind:Kind.values()) button(box,"模拟"+kind.title,()->{demo.hear(kind);updated.run();});
        button(box,"快进一分钟",()->{demo.advanceMinute();updated.run();});
        button(box,"退出演练",()->{
            demo=null;
            agent=app.home;
            dashboard();
        });
    }

    @Override protected void onResume() {
        if (draft!=null || input==null) shown=tipKey="";
        super.onResume();
        updatePairTools();
    }
    @Override protected void onPause() {
        closeExtension();
        controls.close();
        if (adjustment!=null) { adjustment=null;shown=""; }
        if (routineDraft!=null) { routineDraft=null;draft=null;shown=""; }
        if (panel!=null) {
            discardPanel();
            if (input!=null) input.setEnabled(true);
        }
        if (input!=null) input.setText("");
        super.onPause();
    }
}
