package org.shengjing.phone;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Arrays;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.EventEngine;
import org.shengjing.core.RingAdvisor;
import org.shengjing.core.EventHistory.Basis;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.Policy;
import org.shengjing.phone.ListeningSession.State;

public final class ListeningService extends Service {
    private volatile boolean running;
    private boolean stopRequested;
    private Thread worker;
    private long session;
    private App app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile DeliveryBatch batch=new DeliveryBatch();
    private final AudioDiagnostics diagnostics=new AudioDiagnostics();
    // Each recorder owns its own drain. A queued callback cannot drain a replacement recorder.
    private final class DeliveryBatch implements Runnable {
        private final CaptureInbox inbox=new CaptureInbox();
        void close(){ inbox.close();main.removeCallbacks(this); }
        @Override public void run(){
            // Bound the time spent in one UI callback even if capture keeps producing.
            for(int i=0;i<CaptureInbox.LIMIT;i++){
                CaptureInbox.Delivery next=inbox.poll();
                if(next==null)return;
                CaptureInbox.Window window=next.window();
                if(this!=batch || !active(session) || window.revision()!=app.policy.evidenceRevision())continue;
                if(next.discarded()>0){
                    app.sessionReport.meter.discarded+=next.discarded();
                    app.fieldRound.markChanged();
                    if(!app.policy.isQuiet())app.clues.expired(SystemClock.elapsedRealtime());
                }
                handleFrame(window.result(),window.at(),diagnostics,window.dbfs(),window.inferenceMs());
            }
            if(active(session) && this==batch)main.post(this);
        }
    }
    private ListeningNotice notice;
    // Keep the locked-screen state current even if the capture worker stops posting frames.
    private final Runnable healthCheck=new Runnable(){
        @Override public void run(){
            if(!active(session))return;
            long now=SystemClock.elapsedRealtime();
            app.checkPause(now);
            if(app.sessionReport.recovering() || app.stalled(now))app.tickAgents(now);
            notice.refresh();
            main.postDelayed(this,notice.nextCheckMs(now));
        }
    };
    @Override public void onCreate(){super.onCreate();app=(App)getApplication();}
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        String action=intent==null?null:intent.getAction();
        if("RESUME_ALERTS".equals(action) || "PAUSE_ALERTS".equals(action)){
            if(active(session) && intent.hasExtra("session") && session==intent.getLongExtra("session",-1)
                    && app.pauseRevision==intent.getLongExtra("pauseRevision",-1))
                app.setQuiet("PAUSE_ALERTS".equals(action));
            if(worker==null)stopSelf(startId);
            return START_NOT_STICKY;
        }
        if("STOP".equals(action)) {
            if(active(session) && intent.hasExtra("session") && intent.getLongExtra("session",-1)==session){
                stopRequested=true;stopWorker();stopSelf();
            }else if(worker==null)stopSelf(startId);
            return START_NOT_STICKY;
        }
        // Only a non-null, actionless request from the app may begin a session.
        if(intent==null || action!=null || stopRequested || (flags&(START_FLAG_REDELIVERY|START_FLAG_RETRY))!=0){
            if(worker==null)stopSelf(startId);
            return START_NOT_STICKY;
        }
        if(worker!=null) return START_NOT_STICKY;
        session=++app.audioSession;
        Alerts.clearInterruption(this);
        app.clues.clear();
        app.sounds.melody.restart(SystemClock.elapsedRealtime());
        app.sessionReport.begin(SystemClock.elapsedRealtime());
        app.resetInput();
        notice=new ListeningNotice(app);
        notice.clear();
        try {
            if(Build.VERSION.SDK_INT>=30) startForeground(Alerts.SERVICE_ID,Alerts.listening(this),ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(Alerts.SERVICE_ID,Alerts.listening(this));
            running=true;app.listening=true;app.events.reset();app.scenes.reset();app.status="正在加载离线模型…";
            app.refreshOngoing=notice::refresh;
            main.postDelayed(healthCheck,notice.nextCheckMs(SystemClock.elapsedRealtime()));
            app.diagnostics="正在准备模型和音频输入…";app.diagnosticsUpdatedAt=SystemClock.elapsedRealtime();
            long token=session;
            worker=new Thread(()->listen(token),"shengjing-audio");worker.start();
        } catch(RuntimeException e) { recordFailure(State.FOREGROUND);stopSelf(); }
        return START_NOT_STICKY;
    }
    private boolean active(long token) { return running && app.listening && app.audioSession==token; }
    private void recordFailure(State cause) {
        app.sessionReport.finish(cause,SystemClock.elapsedRealtime());
        if(!stopRequested)Alerts.interruption(this,cause);
        app.status=cause.title;
        app.diagnostics=cause.title;
    }
    private State inputAccess(){
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            return State.PERMISSION;
        if(getSystemService(AudioManager.class).isMicrophoneMute())return State.SILENCED;
        return null;
    }

    private void listen(long token){
        State failure=State.PERMISSION;
        try {
            if(!active(token))return;
            failure=inputAccess();
            if(failure!=null || !active(token))return;
            failure=State.MODEL;
            try(SoundDetector detector=new SoundDetector(getAssets())){
                if(!active(token))return;
                failure=State.INPUT;
                failure=new Reader(token,detector).run();
            }
        } catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            failure=State.INTERRUPTED;
        } catch(SecurityException denied){
            failure=State.PERMISSION;
        } catch(Exception | LinkageError error){
            // Keep the current stage; never retry inference or leak platform exception details.
        } finally {
            batch.close();
            final State reason=failure==null?State.INTERRUPTED:failure;
            main.post(()->{
                if(!active(token))return;
                stopWorker();
                recordFailure(reason);
                app.listening=false;
                stopSelf();
            });
        }
    }

    private final class Reader extends CaptureReader {
        private final long token;
        private final SoundDetector detector;
        Reader(long token,SoundDetector detector){ this.token=token;this.detector=detector; }
        @Override boolean active(){ return ListeningService.this.active(token); }
        @Override State access(){ return inputAccess(); }
        @Override Input open(){ return new PhoneMicrophone(ListeningService.this); }
        @Override long revision(){ return app.policy.evidenceRevision(); }
        @Override void resetEvidence(){ detector.restartEvidence(); }
        @Override void progress(String detail){
            main.post(()->{
                if(active()){app.diagnostics=detail;app.diagnosticsUpdatedAt=SystemClock.elapsedRealtime();}
            });
        }
        @Override void retry(State reason,int number,long at){
            batch.close();
            batch=new DeliveryBatch();
            main.post(()->{if(active())recovering(reason,number,at);});
        }
        @Override boolean window(float[] samples,long revision,long sampleAt){
            final double dbfs=AudioDiagnostics.rmsDbfs(samples);
            long started=SystemClock.elapsedRealtime();
            boolean quiet=app.policy.isQuiet();
            boolean probe=app.fieldRound.collectingWindows();
            boolean lesson=app.sounds.capturing() || app.sounds.melody.capturing();
            SoundDetector.Skip skip=SoundDetector.skip(dbfs,quiet,lesson,probe);
            SoundDetector.Result frame;
            if(skip==SoundDetector.Skip.NONE){
                frame=detector.infer(samples,probe,sampleAt,
                        app.policy.isTemporal() && app.policy.isEnhanced() && !quiet, app.events.bellFocus(sampleAt));
            }else{
                // Continue input health, deadlines and levels, without thresholding faint sounds.
                detector.restartEvidence();
                frame=detector.heartbeat(skip);
            }
            long inferenceMs = SystemClock.elapsedRealtime() - started;
            DeliveryBatch target=batch;
            if(active() && target.inbox.offer(new CaptureInbox.Window(revision,sampleAt,dbfs,inferenceMs,frame)))
                main.post(target);
            return Double.isFinite(dbfs);
        }
    }

    void recovering(State reason,int number,long at){
        app.sessionReport.retry(reason,number,at);
        app.fieldRound.markChanged();
        app.conditions.reset();
        app.combineAfter=app.history.sequence();
        app.scenes.reset();
        app.sounds.melody.restart(at);
        app.clues.expired(at);
        app.status="正在恢复收音";
        app.diagnostics=app.sessionReport.recoveryDetail();
        app.diagnosticsUpdatedAt=at;
        if(notice!=null)notice.refresh();
    }

    void handleFrame(SoundDetector.Result frame, long at, AudioDiagnostics diagnostics,
                             double dbfs, long inferenceMs) {
        long now = SystemClock.elapsedRealtime();
        long lag = now - at;
        boolean paused=app.policy.isQuiet();
        app.checkPause(now);
        // This frame was captured while paused; it must not become the first alert on resume.
        if(paused && !app.policy.isQuiet())return;
        switch(frame.skip) {
            case NONE -> app.sessionReport.measured(inferenceMs, lag, now);
            case PAUSED -> app.sessionReport.meter.paused++;
            case ZERO -> app.sessionReport.meter.zero++;
        }
        if (lag > ListeningMeter.EXPIRY_MS) {
            if (!app.policy.isQuiet()) app.clues.expired(now);
            app.fieldRound.markChanged();
            app.diagnostics = "处理积压，已跳过过期声音。";
            app.diagnosticsUpdatedAt = now;
            return;
        }
        boolean interrupted=app.stalled(now) || app.sessionReport.awaitingSignal();
        boolean signal=Double.isFinite(dbfs);
        app.sessionReport.completedWindow(at,signal);
        app.observeInput(at,dbfs);
        if(signal && (app.sessionReport.inputReady(now) || interrupted)){
            app.status="正在本机监听：敲门 / 门铃 / 闹钟";
            if(notice!=null)notice.refresh();
        }else if(!signal && !interrupted && app.sessionReport.awaitingSignal() && notice!=null){
            notice.refresh();
        }
        app.tickAgents(SystemClock.elapsedRealtime());
        if(app.levelListener!=null)app.levelListener.accept(dbfs);
        app.featuresAvailable = frame.embedding != null || frame.featuresReady;
        if(dbfs==Double.NEGATIVE_INFINITY || app.blankInput){
            // Suppress the whole frame, including its model scores. A field round with a
            // skipped observation must not be counted as a continuous, comparable run.
            app.fieldRound.markChanged();
            if(!app.policy.isQuiet())app.clues.observe(at,new float[3],new String[3],dbfs,lag);
            app.diagnostics="收到空白音频，等待恢复输入。";
            app.diagnosticsUpdatedAt=now;
            return;
        }
        if(frame.skip==SoundDetector.Skip.PAUSED){
            app.diagnostics="提醒已暂停，正在检查输入。恢复提醒后继续识别。";
            app.diagnosticsUpdatedAt=now;
            return;
        }
        float[] scores = Arrays.copyOf(frame.raw, 3);
        Basis[] basis = {Basis.LOCAL, Basis.LOCAL, Basis.LOCAL};
        if (app.policy.isEnhanced() && app.featuresAvailable) {
            if (frame.projection != null) frame.projection.enhance(scores);
            else AcousticModel.enhance(scores, frame.embedding);
            for (int i = 0; i < scores.length; i++) {
                if (scores[i] > frame.raw[i]) basis[i] = Basis.TRANSFER;
            }
        }
        boolean ringMode = app.policy.isTemporal() && app.policy.isEnhanced() && !app.policy.isQuiet();
        Policy.Kind personal = app.sounds.observe(at, frame.raw, frame.embedding,
                ringMode && app.policy.isEnabled(Policy.Kind.DOORBELL) ? frame.pitches : null, scores, frame.ring);
        if (personal != null && !app.policy.isEnabled(personal)) personal=null;
        boolean suppressKnock = ringMode && frame.suppressKnock && personal != Policy.Kind.KNOCK;
        if (suppressKnock) scores[0] = 0;
        if (ringMode && frame.ring == RingAdvisor.Advice.ROOM_CLOCK && personal == null &&
                app.policy.isEnabled(Policy.Kind.ALARM) && frame.ring.apply(scores)) {
            basis[2] = Basis.ROOM_CLOCK;
        } else if (ringMode && frame.ring.supportsBell() && app.policy.isEnabled(Policy.Kind.DOORBELL) &&
                personal != Policy.Kind.ALARM &&
                frame.ring.apply(scores)) {
            basis[1] = switch (frame.ring) {
                case TWO_NOTES -> Basis.TWO_NOTES;
                case MECHANICAL -> Basis.MECHANICAL;
                case SPECIALIST -> Basis.SPECIALIST;
                case SPECTRUM -> Basis.SPECTRUM;
                case ROOM_BELL -> Basis.ROOM_BELL;
                default -> Basis.LONG_CHIME;
            };
        } else if (personal == null && frame.ring == RingAdvisor.Advice.NONE &&
                app.events.acceptsBellFocus(frame.visitCandidate, at, now) &&
                scores[0] < Policy.ENHANCED_THRESHOLD && scores[2] < Policy.ENHANCED_THRESHOLD &&
                RingAdvisor.Advice.ROOM_BELL.apply(scores)) {
            basis[1] = Basis.VISIT_BELL;
        }
        if (personal != null) {
            int index = personal.ordinal();
            if (scores[index] < Policy.THRESHOLD || personal == Policy.Kind.ALARM) {
                scores[index] = Math.max(scores[index], Policy.THRESHOLD);
                basis[index] = app.sounds.melodyHit() ? Basis.MELODY : Basis.PERSONAL;
            }
        }
        if (!app.policy.isQuiet() && app.companion.active()) {
            float[] shared = scores.clone();
            if (personal == Policy.Kind.ALARM) shared[Policy.Kind.DOORBELL.ordinal()] = 0;
            for (Policy.Kind kind : Policy.Kind.values()) {
                if (!app.policy.isEnabled(kind)) shared[kind.ordinal()] = 0;
            }
            boolean received = app.companion.exchange(at, shared);
            boolean reinforced = false;
            for (Policy.Kind kind : Policy.Kind.values()) {
                int i = kind.ordinal();
                if (app.policy.isEnabled(kind) && shared[i] > scores[i]) {
                    scores[i] = shared[i];
                    basis[i] = Basis.AUXILIARY;
                    reinforced = true;
                }
            }
            if (received) app.fieldRound.recordCompanion(reinforced);
        }
        boolean conflict = ringMode && frame.ring == RingAdvisor.Advice.CONFLICT && personal != Policy.Kind.ALARM;
        EventEngine.Frame result = app.events.observe(at, scores, frame.pair && !suppressKnock,
                Math.max(scores[1], frame.raw[5]), conflict, personal);
        if (!app.policy.isQuiet()) {
            for (Policy.Kind kind : Policy.Kind.values()) {
                int index=kind.ordinal();
                if (scores[index]<.75f) continue;
                String reason=result.reasons[index];
                if (!app.policy.isEnabled(kind) || "invalid_event".equals(reason) ||
                        "disabled".equals(reason) || "quiet_mode".equals(reason) ||
                        (personal==Policy.Kind.ALARM && kind==Policy.Kind.DOORBELL) ||
                        (conflict && kind==Policy.Kind.ALARM)) continue;
                if (Alerts.available(this,Alerts.channel(kind,app.policy.getScene())))
                    app.scenes.evidence(at,kind,scores[index]);
            }
        }
        for (EventEngine.Action action : result.actions) {
            int index = action.alert.kind.ordinal();
            Basis explanation = switch (result.reasons[index]) {
                case "impact_pair" -> Basis.TWO_IMPACTS;
                case "temporal_event" -> Basis.ACROSS_WINDOWS;
                default -> basis[index];
            };
            Alerts.show(this, action, explanation);
        }
        app.fieldRound.recordWindow(at, scores, result.reasons, frame.probe);
        if (!app.policy.isQuiet()) app.clues.observe(at, scores, result.reasons, dbfs, lag);
        if(!app.diagnosticsVisible && diagnostics.frames()>0 && result.actions.isEmpty()
                && now-app.diagnosticsUpdatedAt<2000){
            diagnostics.recordScores(scores);
            return;
        }
        app.diagnostics = diagnostics.updateLevel(dbfs, scores, result.reasons, frame.topLabel, frame.topScore,
                inferenceMs, app.policy.isEnhanced()) + "\n采集至判定 " + lag + " ms"
                + (app.featuresAvailable ? "" : "\n正在使用基础识别，声音学习暂不可用")
                + (personal == null ? "" : app.sounds.melodyHit() ? "\n匹配本机门铃旋律" : "\n匹配本机示例 · " + personal.title)
                + (app.policy.isTemporal() ? "\n门铃与敲门多窗口识别已开启" : "");
        app.diagnosticsUpdatedAt = SystemClock.elapsedRealtime();
    }

    private void stopWorker(){
        running=false;
        if(worker!=null)worker.interrupt();
        batch.close();
        main.removeCallbacks(healthCheck);
    }
    @Override public void onDestroy() {
        stopWorker();
        if(app.audioSession==session) {
            app.refreshOngoing=null;
            if(notice!=null)notice.clear();
            app.clues.clear();
            app.fieldRound.finish(app.history,"监听已结束");
            app.sessionReport.finish(stopRequested?State.STOPPED:State.INTERRUPTED,SystemClock.elapsedRealtime());
            app.endWait();
            app.home.stopGroup(true,SystemClock.elapsedRealtime());
            app.scenes.reset();
            app.resetInput();
            app.sounds.cancel();
            app.companion.stop();
            app.featuresAvailable = false;
            ++app.audioSession;app.listening=false;
            app.endSessionPause();
            if(app.sessionReport.state.needsAttention()) app.status=app.sessionReport.state.title;
            else if(app.status.startsWith("正在"))app.status="已停止监听";
        }
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
