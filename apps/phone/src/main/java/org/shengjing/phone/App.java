package org.shengjing.phone;

import android.app.Application;
import android.os.SystemClock;
import org.shengjing.core.EventEngine;
import org.shengjing.core.VisitAgent;
import org.shengjing.core.HomeAgent;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.RoutineMemory;
import org.shengjing.core.HouseholdHabits;
import org.shengjing.core.SceneAdvisor;
import org.shengjing.core.ListeningConditions;
import org.shengjing.core.VisitIntent.Mode;
import org.shengjing.core.Policy;
import org.shengjing.core.EventHistory;

public final class App extends Application {
    static final int REPORTS_NEEDED = 2;
    public final Policy policy=new Policy();
    LocalStore store;
    ListeningSession sessionReport;
    FieldRound fieldRound;
    EventHistory history;
    EventEngine events;
    VisitAgent assistant;
    HomeAgent home;
    RoutineMemory routines;
    HouseholdHabits habits;
    long quietHabitsUntil;
    SceneAdvisor scenes;
    final ListeningConditions conditions=new ListeningConditions();
    boolean blankInput;
    long combineAfter;
    Runnable refreshOngoing;
    final org.shengjing.core.MissedCues clues=new org.shengjing.core.MissedCues();
    PersonalSounds sounds;
    final CompanionLink companion = new CompanionLink();
    boolean featuresAvailable;
    long historyRevision;
    private long quietUntil;
    // A delayed lock-screen control must not undo a newer pause within this session.
    long pauseRevision;
    private final android.os.Handler timers=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable resumeIfDue=()->checkPause(SystemClock.elapsedRealtime());
    public volatile boolean listening=false;
    public volatile String status="尚未开始监听";
    public volatile String lastEvent="暂无事件";
    public volatile String lastFeedback="暂无反馈";
    public volatile long latestId=-1;
    public final DelayedTestReminder delayedTest=new DelayedTestReminder(this);
    final WatchCheck watchCheck=new WatchCheck();
    public volatile long audioSession=java.util.UUID.randomUUID().getMostSignificantBits();
    public volatile long diagnosticsUpdatedAt;
    boolean diagnosticsVisible;
    // Main thread, only while the monitor is on screen. Never persist levels or audio.
    java.util.function.DoubleConsumer levelListener;
    public volatile String diagnostics="尚无采集数据，请开始监听";
    @Override public void onCreate() {
        super.onCreate();store=new LocalStore(this);store.restoreSettings(policy);history=store.loadHistory();
        events = new EventEngine(policy, history);
        assistant = new VisitAgent(events,history,store.visitPreferences());
        routines=store.routines();
        habits=store.habits();
        home=new HomeAgent(events,history,routines);
        scenes=new SceneAdvisor(history);
        sounds = new PersonalSounds(this);
        sessionReport=new ListeningSession(this);
        fieldRound=new FieldRound(this);
        fieldRound.finish(history,"应用重新打开，上一轮中断");
        if(sessionReport.state.needsAttention())status=sessionReport.state.title;
        java.util.List<EventHistory.Entry> entries=history.snapshot();
        if(!entries.isEmpty()) latestId=entries.get(entries.size()-1).id;
        Alerts.channels(this);
        AppointmentReceiver.restore(this);
    }
    boolean canDeliverVisit() {
        for (Policy.Kind kind : new Policy.Kind[]{Policy.Kind.KNOCK,Policy.Kind.DOORBELL}) {
            if (policy.isEnabled(kind) && Alerts.available(this,Alerts.channel(kind,policy.getScene()))) return true;
        }
        return false;
    }

    boolean clockAvailable() {
        return policy.isEnabled(Policy.Kind.ALARM) && Alerts.available(this,Alerts.channel(Policy.Kind.ALARM,policy.getScene()));
    }
    void tickAgents(long now) {
        assistant.tick(now);
        home.tick(now);
    }
    boolean stalled(long now) {
        return listening && sessionReport.state==ListeningSession.State.RUNNING &&
                sessionReport.sinceLastWindow(now)>=5000;
    }
    void resetInput(){
        conditions.reset();
        blankInput=false;
        combineAfter=history.sequence();
    }

    // The raw stream can keep producing perfectly punctual windows containing only zeroes.
    // A stale clock, opening a settings page or a pause must never imply recovery.
    void observeInput(long at,double dbfs){
        if(policy.isQuiet() && dbfs!=Double.NEGATIVE_INFINITY)conditions.reset();
        else conditions.observe(at,dbfs);
        boolean next=conditions.current(at)==ListeningConditions.Hint.NO_SIGNAL ||
                (blankInput && !(Double.isFinite(dbfs) && dbfs<=0));
        if(next==blankInput)return;
        blankInput=next;
        combineAfter=history.sequence();
        events.reset();
        scenes.reset();
        fieldRound.markChanged();
        if(refreshOngoing!=null)refreshOngoing.run();
    }
    String waitIssue() { return listeningIssue(true,false); }
    private String listeningIssue(boolean door,boolean alarm) {
        if (!listening) return policy.isQuiet()?"请先恢复真实提醒。":"请先开启本机监听。";
        String blocked=new ListeningHealth(this).taskBlock(door,alarm);
        if(!blocked.isEmpty())return blocked;
        if (sessionReport.windows == 0) return "正在等第一段声音数据。";
        return "";
    }

    String homeIssue(HomeAgent.Plan plan) {
        long now=SystemClock.elapsedRealtime();
        tickAgents(now);
        if (!home.valid(plan)) return "任务或偏好已变化，请重新核对。";
        if (plan.needsDoor && home.doorCount()==0 && events.isWaiting(now))
            return "原有等候仍在运行。请先结束原等候，或只加闹钟任务。";
        return listeningIssue(plan.needsDoor,plan.needsClock);
    }

    String activeIssue() {
        if(home.count()==0)return "";
        String issue=listeningIssue(home.doorCount()>0,home.has(Goal.CLOCK));
        return issue.isEmpty() ? "" : issue+"任务仍按原时间到期。";
    }

    boolean startHome(HomeAgent.Plan plan) {
        return startHome(plan,true);
    }

    boolean startHome(HomeAgent.Plan plan,boolean manual) {
        if (!homeIssue(plan).isEmpty() || !home.start(plan,SystemClock.elapsedRealtime())) return false;
        if (manual && policy.getScene()==Policy.Scene.HOME && habits.record(plan))
            store.saveHabits(habits);
        fieldRound.markChanged();
        return true;
    }

    // A past pattern never outranks a current observation or an outstanding task.
    // This is a display hint only. Use the normal permission checks at confirmation.
    HouseholdHabits.Suggestion usual(long now) {
        if (!habits.enabled() || blankInput || stalled(now) || now<quietHabitsUntil || policy.getScene()!=Policy.Scene.HOME ||
                policy.isQuiet() || recentCue(now)!=null || (home.count()>0 && !activeIssue().isEmpty()))
            return null;
        HouseholdHabits.Suggestion next=habits.suggest(home);
        if (next==null || (next.plan.needsDoor && home.doorCount()==0 && events.isWaiting(now))) return null;
        if (listening && ((next.plan.needsClock && !clockAvailable()) ||
                (next.plan.needsDoor && !canDeliverVisit()))) return null;
        return next;
    }

    boolean answerHome(long task,long event,boolean yes) {
        if (!home.answer(task,event,yes,SystemClock.elapsedRealtime())) return false;
        saveHistory();
        Alerts.cancel(this,event);
        if (yes) fieldRound.markChanged();
        return true;
    }

    boolean reviewRing(EventHistory.Entry expected,EventHistory.RingReview answer) {
        long now=SystemClock.elapsedRealtime();
        tickAgents(now);
        if(!home.reviewRing(expected,answer,now))return false;
        saveHistory();
        Alerts.cancel(this,expected.id);
        return true;
    }

    void stopHome(long task) {
        if (home.stop(task,SystemClock.elapsedRealtime())) fieldRound.markChanged();
    }

    // Keep a valid cue visible to an explicit local question even when every goal is
    // already covered. Only actionable suggestions belong on the dashboard.
    SceneAdvisor.Tip recentCue(long now) {
        if (!listening || blankInput || policy.isQuiet() || sessionReport.windows==0 ||
                sessionReport.sinceLastWindow(now)>=5000) return null;
        return scenes.current(now);
    }

    SceneAdvisor.Tip tip(long now) {
        SceneAdvisor.Tip tip=recentCue(now);
        if (tip==null || tip.type==SceneAdvisor.Type.UNCERTAIN) return tip;
        if (home.count()>=HomeAgent.LIMIT) return null;
        return canSuggestDoor(tip,now) || canSuggestClock(tip) ? tip : null;
    }

    private boolean canSuggestDoor(SceneAdvisor.Tip tip,long now) {
        return (tip.type==SceneAdvisor.Type.BOTH || tip.type==SceneAdvisor.Type.DOOR)
                && !events.isWaiting(now) && canDeliverVisit();
    }
    private boolean canSuggestClock(SceneAdvisor.Tip tip) {
        return (tip.type==SceneAdvisor.Type.BOTH || tip.type==SceneAdvisor.Type.CLOCK)
                && !home.has(Goal.CLOCK) && clockAvailable();
    }

    HomeAgent.Plan proposal(long id,long now) {
        tickAgents(now);
        SceneAdvisor.Tip tip=tip(now);
        if (tip==null || tip.id!=id) return null;
        java.util.List<HomeRequest.Item> items=new java.util.ArrayList<>();
        if (canSuggestDoor(tip,now)) items.add(new HomeRequest.Item(Goal.VISIT,30,false,Mode.AUTO));
        if (canSuggestClock(tip)) items.add(new HomeRequest.Item(Goal.CLOCK,30,false,Mode.AUTO));
        return home.draft(items);
    }

    boolean startPlan(VisitAgent.Plan draft) {
        if (!waitIssue().isEmpty() || !assistant.start(draft,SystemClock.elapsedRealtime())) return false;
        fieldRound.markChanged();
        return true;
    }

    boolean answerVisit(long token, long id, boolean arrived) {
        if (!assistant.answer(token,id,arrived,SystemClock.elapsedRealtime())) return false;
        saveHistory();
        Alerts.cancel(this,id);
        if (arrived) fieldRound.markChanged();
        return true;
    }

    void beginWait() {
        if (waitRemainingMs() > 0) return;
        if (!listening || !new ListeningHealth(this).taskBlock(true,false).isEmpty()) return;
        events.setWaitingUntil(SystemClock.elapsedRealtime() + 30 * 60_000L);
        fieldRound.markChanged();
    }

    void endWait() {
        if (events.waitingUntil() == 0) return;
        home.stopGroup(false,SystemClock.elapsedRealtime());
        assistant.stop(SystemClock.elapsedRealtime());
        events.setWaitingUntil(0);
        fieldRound.markChanged();
    }

    long waitRemainingMs() {
        long now = SystemClock.elapsedRealtime();
        tickAgents(now);
        return Math.max(0, events.waitingUntil() - now);
    }

    void saveSettings() {
        clues.clear();
        scenes.reset();
        // A disabled channel is a delivery problem, not a request to end existing tasks.
        tickAgents(SystemClock.elapsedRealtime());
        if (companion.active()) companion.stop();
        store.saveSettings(policy,quietUntil>0);
        fieldRound.settingsUpdated(policy);
        if(refreshOngoing!=null)refreshOngoing.run();
    }
    boolean pauseFor(int minutes){
        if(!listening || policy.isQuiet() || (minutes!=10 && minutes!=30))return false;
        quietUntil=SystemClock.elapsedRealtime()+minutes*60_000L;
        changeQuiet(true);
        timers.postDelayed(resumeIfDue,minutes*60_000L);
        return true;
    }
    String pauseLabel(){
        if(quietUntil==0)return "";
        long remaining=Math.max(0,quietUntil-SystemClock.elapsedRealtime());
        return android.text.format.DateFormat.getTimeFormat(this).format(
                new java.util.Date(System.currentTimeMillis()+remaining))+" 恢复提醒";
    }
    void checkPause(long now){
        if(quietUntil>0 && now>=quietUntil){
            tickAgents(now);
            setQuiet(false);
        }
    }
    void endSessionPause(){
        if(quietUntil>0)setQuiet(false);
    }
    void setQuiet(boolean value) {
        if(policy.isQuiet()==value)return;
        timers.removeCallbacks(resumeIfDue);
        quietUntil=0;
        changeQuiet(value);
    }
    private void changeQuiet(boolean value){
        pauseRevision++;
        policy.setQuiet(value);
        // Discard pre-pause sound tracks, not the wait token, deadlines or user feedback.
        combineAfter=history.sequence();
        events.reset();
        saveSettings();
        if(listening && refreshOngoing==null && (android.os.Build.VERSION.SDK_INT<33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)){
            try{getSystemService(android.app.NotificationManager.class).notify(Alerts.SERVICE_ID,Alerts.listening(this));}
            catch(RuntimeException unavailable){ /* Permission may change during a session. */ }
        }
    }
    void saveHistory() { store.saveHistory(history);historyRevision++; }
    int frequentReports(Policy.Scene scene, Policy.Kind kind) {
        return history.frequentReports(scene, kind, store.consideredThrough(scene, kind));
    }
    boolean chooseInterval(Policy.Scene scene, Policy.Kind kind, boolean extend) {
        if (kind == Policy.Kind.ALARM || (extend && frequentReports(scene, kind) < REPORTS_NEEDED)) return false;
        store.recordChoice(scene, kind, extend, history.sequence());
        policy.setLessFrequent(scene, kind, extend);
        fieldRound.settingsUpdated(policy);
        historyRevision++;
        return true;
    }
    void clearHistory() {
        watchCheck.invalidate();
        delayedTest.cancel();
        clues.clear();
        fieldRound.clear();
        assistant.clear(SystemClock.elapsedRealtime());
        home.clear(SystemClock.elapsedRealtime());
        scenes.reset();
        quietHabitsUntil=0;
        habits.clear();
        store.saveHabits(habits);
        store.saveRoutines(routines);
        store.saveVisitPreferences(assistant);
        for(EventHistory.Entry e:history.snapshot()) Alerts.cancel(this,e.id);
        history.clear();saveHistory();latestId=-1;lastEvent="暂无事件";lastFeedback="本机提醒记录已清空";
    }
}
