package org.shengjing.phone;

import android.app.Application;
import android.os.SystemClock;
import org.shengjing.core.EventEngine;
import org.shengjing.core.VisitAgent;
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
    PersonalSounds sounds;
    final CompanionLink companion = new CompanionLink();
    boolean featuresAvailable;
    long historyRevision;
    public volatile boolean listening=false;
    public volatile String status="尚未开始监听";
    public volatile String lastEvent="暂无事件";
    public volatile String lastFeedback="暂无反馈";
    public volatile long latestId=-1;
    public final DelayedTestReminder delayedTest=new DelayedTestReminder(this);
    public volatile long audioSession=java.util.UUID.randomUUID().getMostSignificantBits();
    public volatile long diagnosticsUpdatedAt;
    // Main thread, only while the monitor is on screen. Never persist levels or audio.
    java.util.function.DoubleConsumer levelListener;
    public volatile String diagnostics="尚无采集数据，请开始监听";
    @Override public void onCreate() {
        super.onCreate();store=new LocalStore(this);store.restoreSettings(policy);history=store.loadHistory();
        events = new EventEngine(policy, history);
        assistant = new VisitAgent(events,history,store.visitPreferences());
        sounds = new PersonalSounds(this);
        sessionReport=new ListeningSession(this);
        fieldRound=new FieldRound(this);
        fieldRound.finish(history,"应用重新打开，上一轮中断");
        if(sessionReport.state.needsAttention())status=sessionReport.state.title;
        java.util.List<EventHistory.Entry> entries=history.snapshot();
        if(!entries.isEmpty()) latestId=entries.get(entries.size()-1).id;
        Alerts.channels(this);
    }
    boolean canDeliverVisit() {
        for (Policy.Kind kind : new Policy.Kind[]{Policy.Kind.KNOCK,Policy.Kind.DOORBELL}) {
            if (policy.isEnabled(kind) && Alerts.available(this,Alerts.channel(kind,policy.getScene()))) return true;
        }
        return false;
    }

    String waitIssue() {
        if (policy.isQuiet()) return "请先恢复真实提醒。";
        if (!listening) return "请先开启本机监听。";
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return "请先允许麦克风权限。";
        if (!canDeliverVisit()) return "请开启敲门或门铃提醒，并允许对应的系统通知。";
        if (sessionReport.windows == 0) return "正在等第一段声音数据。";
        if (sessionReport.sinceLastWindow(SystemClock.elapsedRealtime()) >= 5000) return "声音处理已中断，请检查监听。";
        return "";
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
        if (!listening || policy.isQuiet() ||
                (!policy.isEnabled(Policy.Kind.KNOCK) && !policy.isEnabled(Policy.Kind.DOORBELL))) return;
        events.setWaitingUntil(SystemClock.elapsedRealtime() + 30 * 60_000L);
        fieldRound.markChanged();
    }

    void endWait() {
        if (events.waitingUntil() == 0) return;
        assistant.stop(SystemClock.elapsedRealtime());
        events.setWaitingUntil(0);
        fieldRound.markChanged();
    }

    long waitRemainingMs() {
        long now = SystemClock.elapsedRealtime();
        assistant.tick(now);
        return Math.max(0, events.waitingUntil() - now);
    }

    void saveSettings() {
        if (policy.isQuiet() || (!policy.isEnabled(Policy.Kind.KNOCK) && !policy.isEnabled(Policy.Kind.DOORBELL))) {
            endWait();
        }
        if (companion.active()) companion.stop();
        store.saveSettings(policy);
        fieldRound.settingsUpdated(policy);
    }
    void setQuiet(boolean value) {
        if(policy.isQuiet()==value)return;
        policy.setQuiet(value);
        saveSettings();
        if(listening && (android.os.Build.VERSION.SDK_INT<33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)){
            getSystemService(android.app.NotificationManager.class).notify(Alerts.SERVICE_ID,Alerts.listening(this));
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
        fieldRound.clear();
        assistant.clear(SystemClock.elapsedRealtime());
        store.saveVisitPreferences(assistant);
        for(EventHistory.Entry e:history.snapshot()) Alerts.cancel(this,e.id);
        history.clear();saveHistory();latestId=-1;lastEvent="暂无事件";lastFeedback="本机提醒记录已清空";
    }
}
