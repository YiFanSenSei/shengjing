package org.shengjing.phone;

import android.app.*;
import android.content.*;
import org.shengjing.core.Policy;
import org.shengjing.core.EventHistory;
import org.shengjing.core.EventEngine;

final class Alerts {
    static final int SERVICE_ID=1;
    private static final int INTERRUPTED_ID=4;
    static final String INTERRUPTED="listening_interrupted";
    static final String STATUS="listening";
    static final String UNCERTAIN="uncertain_ring";
    static void clearInterruption(Context c){
        try{c.getSystemService(NotificationManager.class).cancel(INTERRUPTED_ID);}
        catch(RuntimeException unavailable){ /* Best effort on restart. */ }
    }
    static void interruption(Context c,ListeningSession.State state){
        if(!state.needsAttention())return;
        try{
            if(!available(c,INTERRUPTED))return;
            Notification note=new Notification.Builder(c,INTERRUPTED)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setContentTitle("声境已停止监听").setContentText(state.title)
                .setStyle(new Notification.BigTextStyle().bigText(state.title))
                .setContentIntent(open(c)).setAutoCancel(true).build();
            c.getSystemService(NotificationManager.class).notify(INTERRUPTED_ID,note);
        }catch(RuntimeException unavailable){ /* Retain the existing local failure state. */ }
    }
    static void channels(Context c) {
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        NotificationChannel service=new NotificationChannel(STATUS,"监听状态",NotificationManager.IMPORTANCE_LOW);
        service.setSound(null,null); service.enableVibration(false); nm.createNotificationChannel(service);
        NotificationChannel outage=new NotificationChannel(INTERRUPTED,"监听中断与输入异常",NotificationManager.IMPORTANCE_DEFAULT);
        outage.setSound(null,null);
        outage.enableVibration(true);
        outage.setVibrationPattern(new long[]{0,120,200,120,200,440});
        nm.createNotificationChannel(outage);
        for(Policy.Kind k:Policy.Kind.values()) {
            NotificationChannel channel=new NotificationChannel(k.name(),k.title+"提醒",NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(null,null); channel.enableVibration(true);
            channel.setVibrationPattern(TouchSignals.Signal.valueOf(k.name()).pattern(false));
            nm.createNotificationChannel(channel);
        }
        NotificationChannel ring=new NotificationChannel(UNCERTAIN,Policy.UNCERTAIN_TITLE,NotificationManager.IMPORTANCE_HIGH);
        ring.setSound(null,null);ring.enableVibration(true);ring.setVibrationPattern(new long[]{0,300});
        nm.createNotificationChannel(ring);
        NotificationChannel study=new NotificationChannel("study_knock","学习场景敲门提醒",NotificationManager.IMPORTANCE_HIGH);
        study.setSound(null,null);study.enableVibration(true);study.setVibrationPattern(new long[]{0,180});
        nm.createNotificationChannel(study);
    }
    static String channel(Policy.Kind kind,Policy.Scene scene) {
        return kind==Policy.Kind.KNOCK && scene==Policy.Scene.STUDY ? "study_knock" : kind.name();
    }
    static boolean available(Context c,String channel) {
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        if(android.os.Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        NotificationChannel settings=manager.getNotificationChannel(TouchSignals.resolve(c,channel));
        return manager.areNotificationsEnabled() && settings!=null && settings.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    static void cancel(Context c,long id) { c.getSystemService(NotificationManager.class).cancel("event:"+id,100); }
    private static void withdrawStaleRing(App app, long id, EventEngine.Type type) {
        // A failed correction leaves the old ambiguous notification visible. A failed
        // repeat, by contrast, must not remove the original visit reminder.
        if (type != EventEngine.Type.UPDATE) return;
        try { cancel(app, id); }
        catch (RuntimeException unavailable) { app.lastEvent += " · 旧铃声通知未能撤回"; }
    }
    static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    static Intent listeningAction(Context c,String action) {
        App app=(App)c.getApplicationContext();
        Intent intent=new Intent(c,ListeningService.class).setAction(action).putExtra("session",app.audioSession);
        String address="shengjing://listening/"+app.audioSession;
        if("PAUSE_ALERTS".equals(action) || "RESUME_ALERTS".equals(action)){
            // Distinguish PendingIntents too. Updating extras in place would revive an old button.
            intent.putExtra("pauseRevision",app.pauseRevision);
            address+="/"+app.pauseRevision;
        }
        return intent.setData(android.net.Uri.parse(address));
    }
    static Notification listening(Context c) { return listening(c,false); }
    static Notification listening(Context c,boolean suggest) {
        return listening(c,suggest,new ListeningHealth((App)c.getApplicationContext()));
    }
    static Notification listening(Context c,boolean suggest,ListeningHealth health) {
        Intent stop=listeningAction(c,"STOP");
        App app=(App)c.getApplicationContext();
        boolean quiet=app.policy.isQuiet();
        Intent change=listeningAction(c,quiet?"RESUME_ALERTS":"PAUSE_ALERTS");
        boolean preparing=app.sessionReport.windows==0;
        boolean caution=!health.headline.isEmpty();
        suggest=suggest && !caution && !preparing;
        String title=caution?"声境 · "+health.headline:preparing?"声境正在准备监听":"声境正在本机监听";
        String detail=caution?health.detail:preparing?"正在等待第一段声音":
                suggest?"有一条家庭场景建议，点此查看":"停止监听可释放麦克风";
        if(caution && !quiet && (health.noDelivery() || health.blank || health.stalled))
            detail+="任务按原时间到期。";
        PendingIntent target=suggest ? PendingIntent.getActivity(c,0,new Intent(c,HomeActivity.class),
                PendingIntent.FLAG_IMMUTABLE) : open(c);
        return new Notification.Builder(c,STATUS).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title).setContentText(detail)
            .setStyle(new Notification.BigTextStyle().bigText(detail))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(target).setOngoing(true).setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null,quiet?"恢复提醒":"暂停提醒",PendingIntent.getService(c,0,change,
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build())
            .addAction(new Notification.Action.Builder(null,"停止",PendingIntent.getService(c,0,stop,PendingIntent.FLAG_IMMUTABLE)).build()).build();
    }
    static void show(Context c, Policy.Alert alert) {
        show(c, alert, null, EventHistory.Basis.UNKNOWN);
    }
    static void show(Context c, EventEngine.Action action) {
        show(c, action, EventHistory.Basis.LOCAL);
    }
    static void show(Context c, EventEngine.Action action, EventHistory.Basis basis) {
        show(c, action.alert, action, basis);
    }
    private static void outcome(App app, EventEngine.Action action, EventHistory.Entry entry,
                                long at, EventEngine.Type type) {
        if (action != null) {
            app.assistant.recorded(action,entry,at);
            app.home.recorded(action,entry,at);
            if (app.listening && !app.policy.isQuiet()) app.scenes.recorded(action,entry,at);
        }
        app.companion.alert(entry,at);
        app.clues.delivery(at,entry);
        app.fieldRound.record(entry,at,type);
    }
    private static void show(Context c, Policy.Alert alert, EventEngine.Action action, EventHistory.Basis basis) {
        EventEngine.Type type = action == null ? EventEngine.Type.NEW : action.type;
        App app=(App)c.getApplicationContext();
        long at=android.os.SystemClock.elapsedRealtime();
        String channel=channel(alert.kind,alert.scene);
        boolean allowed=available(c,channel);
        if (alert.uncertainRing) {
            channel=UNCERTAIN;
            allowed=allowed && available(c,channel);
        } else channel=TouchSignals.resolve(c,channel);
        EventHistory.Delivery delivery = allowed ? EventHistory.Delivery.REQUESTED : EventHistory.Delivery.BLOCKED;
        EventHistory.Entry entry = action == null ? app.history.add(alert, System.currentTimeMillis(), delivery)
                : app.events.record(action, System.currentTimeMillis(), delivery, basis);
        if (entry == null) return;
        if (action == null) app.policy.feedback(alert.id);
        app.latestId=entry.id;
        app.lastEvent=(alert.simulated?"[模拟] ":"[识别] ")+alert.title()+" · 分数 "+String.format(java.util.Locale.ROOT,"%.2f",alert.score);
        // Remove notifications whose records have been evicted; feedback must always address retained metadata.
        NotificationManager manager=c.getSystemService(NotificationManager.class);
        EventHistory.Entry related=null;
        for(android.service.notification.StatusBarNotification active:manager.getActiveNotifications()) {
            String tag=active.getTag();
            if(tag!=null && tag.startsWith("event:")) {
                try {
                    EventHistory.Entry prior=app.history.find(Long.parseLong(tag.substring(6)));
                    if(prior==null)manager.cancel(tag,active.getId());
                    else if(type==EventEngine.Type.NEW && prior.id!=entry.id && prior.id>app.combineAfter
                            && TouchSignals.pair(alert,prior,entry.time)
                            && (related==null || prior.id>related.id))related=prior;
                }
                catch(NumberFormatException ignored) { /* Ignore unrelated tags. */ }
            }
        }
        if (!allowed) {
            app.lastEvent += " · 通知被系统设置阻止，请检查权限和类别通知";
            withdrawStaleRing(app, entry.id, type);
            app.saveHistory();
            outcome(app,action,entry,at,type);
            return;
        }
        if (type == EventEngine.Type.UPDATE) {
            boolean visible = false;
            for (android.service.notification.StatusBarNotification item : manager.getActiveNotifications()) {
                if (("event:" + entry.id).equals(item.getTag())) visible = true;
            }
            if (!visible) {
                app.saveHistory();
                outcome(app,action,entry,at,type);
                return;
            }
        }
        Intent detail=new Intent(c,HistoryActivity.class).putExtra("eventId",entry.id)
            .setData(android.net.Uri.parse("shengjing://event/"+entry.id));
        // Pair only two live, unanswered household reminders. Each keeps its own feedback ID.
        if(related!=null && TouchSignals.canCombine(app,channel,related))channel=TouchSignals.Signal.BOTH.channel();
        Notification.Builder b=new Notification.Builder(c,channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(alert.uncertainRing ? alert.title() : (alert.simulated?"测试提醒：":"检测到可能的")+alert.title())
            .setContentText(type == EventEngine.Type.REPEAT ? "再次听到来访声，请查看"
                    : type == EventEngine.Type.UPDATE ? "已根据后续声音更新判断"
                    : alert.scene.title+"场景 · 点此查看这条提醒")
            .setContentIntent(PendingIntent.getActivity(c,0,detail,PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(type != EventEngine.Type.REPEAT);
        for(String feedbackAction:new String[]{"ACK","FALSE_ALARM"}) {
            Intent intent=new Intent(c,FeedbackReceiver.class).setAction(feedbackAction).putExtra("id",entry.id)
                .setData(android.net.Uri.parse("shengjing://feedback/"+entry.id+"/"+feedbackAction));
            b.addAction(new Notification.Action.Builder(null,feedbackAction.equals("ACK")?"已看到":"声音认错了",
                PendingIntent.getBroadcast(c,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        app.tickAgents(at);
        if (entry.uncertainRing && action != null &&
                app.events.acceptsBellFocus(action.waitId(), alert.detectedAt, at)) {
            b.setContentText("等候中，请核对门口和闹钟。等候会继续。");
            b.addAction(new Notification.Action.Builder(null,"核对铃声",PendingIntent.getActivity(
                    c,0,detail,PendingIntent.FLAG_IMMUTABLE)).build());
        } else if (app.home.matches(action)) {
            b.setContentText(entry.kind==Policy.Kind.ALARM ? "请核对这次铃声，其他任务继续。" :
                    "门口有动静，请核对本次来访。");
            Intent tasks=new Intent(c,HomeActivity.class).putExtra("homeEvent",entry.id)
                    .setData(android.net.Uri.parse("shengjing://household/"+entry.id));
            b.addAction(new Notification.Action.Builder(null,"核对任务",PendingIntent.getActivity(c,0,tasks,
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build());
        } else if (action != null && app.assistant.active() && app.assistant.token() == action.waitId()
                && !entry.uncertainRing && entry.kind != Policy.Kind.ALARM) {
            b.setContentText(type == EventEngine.Type.REPEAT
                    ? "又听到了来访声。还在等吗？"
                    : "是你等的来访吗？点「查看等候」核对");
            Intent visit = new Intent(c,VisitActivity.class)
                    .setData(android.net.Uri.parse("shengjing://visit/"+entry.id))
                    .putExtra("visitId",entry.id);
            b.addAction(new Notification.Action.Builder(null,"查看等候",PendingIntent.getActivity(c,0,visit,
                    PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        if(related!=null)b.setSubText("门口和闹钟 · 两类提醒待核对");
        app.saveHistory();
        try { manager.notify("event:"+entry.id,100,b.build()); }
        catch(RuntimeException e) {
            app.history.delivery(entry.id,EventHistory.Delivery.FAILED);
            app.lastEvent+=" · 通知发送失败";
            withdrawStaleRing(app, entry.id, type);
            app.saveHistory();
        }
        outcome(app,action,app.history.find(entry.id),at,type);
    }
}
