package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;

/** Latest run only. Lifecycle and completed-window updates are delivered on the main thread. */
final class ListeningSession {
    enum State {
        NONE("尚无监听记录"), RUNNING("正在监听"), STOPPED("已手动停止"),
        INTERRUPTED("上次监听中断。请检查电池设置，再点开始监听。"),
        PERMISSION("无法使用麦克风。请在设备引导中开启权限，再开始监听。"),
        MODEL("离线模型加载失败。请重新打开应用后再试。"),
        MICROPHONE("麦克风启动失败。请检查麦克风开关和占用情况，再开始监听。"),
        SILENCED("系统已将麦克风静音。请检查麦克风开关和其他录音应用，再开始监听。"),
        INPUT("音频输入中断。请检查麦克风开关和其他录音应用，再开始监听。"),
        INFERENCE("声音处理停止。请重新开始监听。"),
        FOREGROUND("监听服务启动失败。请回到首页，检查权限后再试。");

        final String title;
        State(String title) { this.title = title; }
        boolean needsAttention() { return this != NONE && this != RUNNING && this != STOPPED; }
    }

    private final SharedPreferences prefs;
    private final BatteryManager battery;
    final ListeningMeter meter = new ListeningMeter();
    private String previousMetrics;
    private int initialCharge;
    private long initialCpu;
    State state;
    long windows, lastWindowMs, largestGapMs, elapsedMs;
    private long startedAt, savedAt;
    private long retryAt=-1;
    private int attempt;
    private boolean startup, failedStart, awaitingSignal;

    ListeningSession(Context context) {
        prefs = context.getSharedPreferences("listening_session", Context.MODE_PRIVATE);
        battery = context.getSystemService(BatteryManager.class);
        previousMetrics = prefs.getString("metrics", "");
        state = State.valueOf(prefs.getString("state", State.NONE.name()));
        windows = prefs.getLong("windows", 0);
        lastWindowMs = prefs.getLong("lastWindowMs", 0);
        largestGapMs = prefs.getLong("largestGapMs", 0);
        elapsedMs = prefs.getLong("elapsedMs", 0);
        if (state == State.RUNNING) {
            // A new process cannot know when the previous one ended.
            state = State.INTERRUPTED;
            save();
        }
    }

    void begin(long now) {
        startedAt = savedAt = now;
        retryAt=-1;
        startup=true;
        awaitingSignal=false;
        previousMetrics = "";
        meter.reset();
        initialCpu = cpuTime();
        initialCharge = charge();
        elapsedMs = windows = lastWindowMs = largestGapMs = 0;
        state = State.RUNNING;
        save();
    }

    void measured(long inferenceMs, long lagMs, long now) {
        if (state != State.RUNNING) return;
        meter.measure(inferenceMs, lagMs);
        if (lagMs > ListeningMeter.EXPIRY_MS && now - savedAt >= 30000) {
            elapsedMs = now - startedAt;
            savedAt = now;
            save();
        }
    }

    void completedWindow(long now) {
        completedWindow(now,true);
    }

    // Regular all-zero windows count toward throughput. They must not make an unproven
    // input look ready on startup or clear an existing interruption before audio returns.
    void completedWindow(long now,boolean signal) {
        if (state != State.RUNNING) return;
        awaitingSignal=!signal && (awaitingSignal || windows==0 || sinceLastWindow(now)>=CaptureReader.STALL_MS);
        long offset = now - startedAt;
        if (windows > 0) {
            largestGapMs = Math.max(largestGapMs, offset - lastWindowMs);
            if (offset - lastWindowMs > ListeningMeter.GAP_MS) meter.gaps++;
        }
        windows++;
        lastWindowMs = elapsedMs = offset;
        if (windows == 1 || now - savedAt >= 30000) {
            savedAt = now;
            save();
        }
    }

    void finish(State result, long now) {
        if (state != State.RUNNING) return;
        endRecovery(now);
        elapsedMs = now - startedAt;
        state = result;
        save();
    }

    boolean recovering(){return retryAt>=0;}
    boolean awaitingSignal(){return state==State.RUNNING && awaitingSignal;}

    void retry(State reason,int number,long at){
        if(state!=State.RUNNING)return;
        if(!recovering())retryAt=at;
        failedStart=reason==State.MICROPHONE;
        attempt=number;
        meter.retries++;
        savedAt=at;
        elapsedMs=at-startedAt;
        save();
    }

    String recoveryDetail(){
        if(!recovering())return "";
        return (failedStart?"麦克风未启动。":"收音中断。")+"第 "+attempt+" 次重试，期间可能漏掉声音。";
    }

    private void endRecovery(long now){
        if(!recovering())return;
        meter.recoveryMs+=Math.max(0,now-retryAt);
        retryAt=-1;
    }

    // Successful construction, stale queued results and digital silence do not establish recovery.
    boolean inputReady(long now){
        if(state!=State.RUNNING)return false;
        boolean first=startup;
        startup=false;
        if(!recovering())return first;
        meter.recovered++;
        endRecovery(now);
        savedAt=now;
        elapsedMs=now-startedAt;
        save();
        return true;
    }

    long sinceLastWindow(long now) {
        return now - startedAt - lastWindowMs;
    }

    private String currentStatus(long now) {
        if(state!=State.RUNNING)return state.title;
        if(recovering())return "正在恢复收音。"+recoveryDetail();
        if(sinceLastWindow(now)>=CaptureReader.STALL_MS)return "声音处理已中断";
        if(windows==0 || awaitingSignal)return "正在等待声音输入";
        return state.title;
    }

    String summary(long now) {
        if (state == State.NONE) return state.title;
        String duration = state == State.RUNNING ? "已启动 " : state == State.INTERRUPTED ? "最近记录到 " : "本次历时 ";
        long elapsed = state == State.RUNNING ? now - startedAt : elapsedMs;
        String gap = windows < 2 ? "尚无两次处理结果" : largestGapMs + " 毫秒";
        return currentStatus(now) + "\n" + duration + elapsed / 60000 + " 分 " + elapsed / 1000 % 60 + " 秒"
            + " · 已处理 " + windows + " 个声音窗口"
            + (windows == 0 ? "" : "\n最后一个窗口在启动后 " + lastWindowMs / 1000 + " 秒")
            + "\n相邻处理结果最长间隔：" + gap;
    }

    String performance() {
        return previousMetrics.isEmpty() ? meter.summary() : previousMetrics;
    }

    private static long cpuTime() {
        try { return android.os.Process.getElapsedCpuTime(); }
        catch (RuntimeException unavailable) { return -1; }
    }

    private int charge() {
        if (battery == null) return -1;
        try {
            int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (level < 0 || level > 100) return -1;
            meter.charging |= battery.isCharging();
            return level;
        } catch (RuntimeException unavailable) { return -1; }
    }

    private void save() {
        if (meter.frames + meter.paused + meter.zero > 0) {
            long cpu = cpuTime();
            int level = charge();
            if (initialCpu >= 0 && cpu >= initialCpu) meter.cpuMs = cpu - initialCpu;
            meter.batteryKnown = level >= 0 && initialCharge >= 0;
            if (meter.batteryKnown) meter.batteryChange = level - initialCharge;
        }
        prefs.edit().putString("state", state.name()).putLong("windows", windows)
            .putLong("lastWindowMs", lastWindowMs).putLong("largestGapMs", largestGapMs)
            .putString("metrics", performance()).putLong("elapsedMs", elapsedMs).apply();
    }
}
