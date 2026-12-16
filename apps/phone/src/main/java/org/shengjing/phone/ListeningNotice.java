package org.shengjing.phone;

import android.app.Notification;
import android.app.NotificationManager;
import android.os.SystemClock;

/** Runs on the main thread. Only a change of state updates the foreground notification. */
final class ListeningNotice {
    static final int INPUT_ID=5;
    private final App app;
    private final NotificationManager manager;
    private boolean warned;
    private long lastWarning=-1;
    private String previous="";

    ListeningNotice(App app){
        this.app=app;
        manager=app.getSystemService(NotificationManager.class);
    }

    void clear(){
        warned=false;
        try { manager.cancel(INPUT_ID); }
        catch(RuntimeException unavailable){ /* A disabled channel must not interrupt listening. */ }
    }

    // Poll Android channel and vibration settings less often during uneventful listening.
    // Local state changes, a lost input and fresh audio still update the notice immediately.
    int nextCheckMs(long now){
        if(app.sessionReport.windows==0 || app.sessionReport.sinceLastWindow(now)>ListeningMeter.EXPIRY_MS
                || app.sessionReport.recovering() || app.blankInput || app.policy.isQuiet()
                || app.home.count()>0 || app.assistant.active() || app.events.isWaiting(now))return 2000;
        return 5000;
    }

    void refresh(){
        if(!app.listening)return;
        try {
            long now=SystemClock.elapsedRealtime();
            ListeningHealth health=new ListeningHealth(app);
            boolean suggest=health.headline.isEmpty() && app.tip(now)!=null;
            String state=health.headline+"|"+health.detail+"|"+suggest+"|"+(app.sessionReport.windows==0);
            if(!health.notify || health.statusBlocked)previous="";
            else if(!state.equals(previous)){
                manager.notify(Alerts.SERVICE_ID,Alerts.listening(app,suggest,health));
                previous=state;
            }

            // Never bypass a paused, muted or disabled alert route. An episode is announced
            // once even when the user swipes it away. Do not notify for ordinary quiet rooms.
            if(!health.blank || health.noDelivery() || health.stopBlocked || !health.mic){
                if(warned)clear();
                return;
            }
            if(warned || (lastWarning>=0 && now-lastWarning<60_000L))return;
            String detail="持续收到空白音频，请检查麦克风。恢复输入后会自动继续。";
            Notification warning=new Notification.Builder(app,Alerts.INTERRUPTED)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("声境暂时收不到声音").setContentText(detail)
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                    .setContentIntent(Alerts.open(app)).setAutoCancel(true).build();
            manager.notify(INPUT_ID,warning);
            lastWarning=now;
            warned=true;
        } catch(RuntimeException unavailable){ /* Retry the next health read; never stop the recorder. */ }
    }
}
