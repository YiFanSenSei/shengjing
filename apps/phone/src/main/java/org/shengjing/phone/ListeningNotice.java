package org.shengjing.phone;

import android.app.Notification;
import android.app.NotificationManager;
import android.os.SystemClock;

/** Runs on the main thread. Only a change of state updates the foreground notification. */
final class ListeningNotice {
    static final int INPUT_ID=5;
    // Let ordinary short retries settle before asking for help with a stuck worker.
    static final long OUTAGE_MS=20_000L;
    private final App app;
    private final NotificationManager manager;
    private boolean warned, posted;
    private long lastWarning=-1;
    private String previous="";

    ListeningNotice(App app){
        this.app=app;
        manager=app.getSystemService(NotificationManager.class);
    }

    void clear(){
        warned=false;
        withdraw();
    }

    private void withdraw(){
        try { manager.cancel(INPUT_ID);posted=false; }
        catch(RuntimeException unavailable){ /* A disabled channel must not interrupt listening. */ }
    }

    // Poll Android channel and vibration settings less often during uneventful listening.
    // Local state changes, a lost input and fresh audio still update the notice immediately.
    int nextCheckMs(long now){
        if(app.sessionReport.windows==0 || app.sessionReport.sinceLastWindow(now)>ListeningMeter.EXPIRY_MS
                || app.sessionReport.recovering() || app.sessionReport.awaitingSignal() || app.blankInput || app.policy.isQuiet()
                || app.home.count()>0 || app.assistant.active() || app.events.isWaiting(now))return 2000;
        return 5000;
    }

    void refresh(){
        if(!app.listening)return;
        try {
            long now=SystemClock.elapsedRealtime();
            ListeningHealth health=new ListeningHealth(app);
            boolean suggest=health.headline.isEmpty() && app.tip(now)!=null;
            String state=health.headline+"|"+health.detail+"|"+suggest+"|"+(app.sessionReport.windows==0)
                    +"|"+app.pauseRevision;
            if(!health.notify || health.statusBlocked)previous="";
            else if(!state.equals(previous)){
                manager.notify(Alerts.SERVICE_ID,Alerts.listening(app,suggest,health));
                previous=state;
            }

            // Never bypass a paused, muted or disabled alert route. An episode is announced
            // once even when the user swipes it away. Do not notify for ordinary quiet rooms.
            if(!health.blank && !health.stalled){
                if(warned || posted)clear();
                return;
            }
            if(health.noDelivery() || health.stopBlocked || !health.mic){
                if(posted)withdraw();
                return;
            }
            if(warned || (lastWarning>=0 && now-lastWarning<60_000L))return;
            if(!health.blank && app.sessionReport.sinceLastWindow(now)<OUTAGE_MS)return;
            String title=health.blank?"知更暂时收不到声音":"知更长时间未能处理声音";
            String detail=health.blank?"持续收到空白音频，请检查麦克风。恢复输入后会自动继续。":
                    "这段时间可能漏掉提醒。请回到首页检查，若一直未恢复，请停止后重新开始监听。";
            Notification warning=new Notification.Builder(app,Alerts.INTERRUPTED)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(title).setContentText(detail)
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                    .setContentIntent(Alerts.open(app)).setAutoCancel(true).build();
            manager.notify(INPUT_ID,warning);
            lastWarning=now;
            warned=posted=true;
        } catch(RuntimeException unavailable){ /* Retry the next health read; never stop the recorder. */ }
    }
}
