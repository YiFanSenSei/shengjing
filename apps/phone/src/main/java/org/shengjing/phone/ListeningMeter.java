package org.shengjing.phone;

import java.util.Arrays;

/** Main-thread aggregates. Fixed cost at any session length, no audio or labels. */
final class ListeningMeter {
    static final int HOP_MS = 250, GAP_MS = 650, EXPIRY_MS = 1000;
    private final long[] latency = new long[EXPIRY_MS + 2];
    long frames, inferenceTotal, inferenceMax, lagMax, slow, expired, gaps;
    long paused, zero, discarded;
    long retries, recovered, recoveryMs;
    long cpuMs = -1;
    int batteryChange;
    boolean batteryKnown, charging;

    // A zero read means nothing is ready. Sleep only part of the remaining audio
    // duration, with the original short poll near the end of the 4,000 sample hop.
    static int idleDelayMs(int unfilledSamples) {
        return Math.max(25, Math.min(125, unfilledSamples / 16 - 15));
    }

    void reset() {
        Arrays.fill(latency, 0);
        frames = inferenceTotal = inferenceMax = lagMax = slow = expired = gaps = 0;
        paused = zero = discarded = 0;
        retries = recovered = recoveryMs = 0;
        batteryKnown = charging = false;
        batteryChange = 0;
        cpuMs = -1;
    }

    void measure(long inferenceMs, long lagMs) {
        frames++;
        inferenceTotal += inferenceMs;
        inferenceMax = Math.max(inferenceMax, inferenceMs);
        lagMax = Math.max(lagMax, lagMs);
        latency[(int)Math.max(0, Math.min(lagMs, EXPIRY_MS + 1))]++;
        if (lagMs > HOP_MS) slow++;
        if (lagMs > EXPIRY_MS) expired++;
    }

    int p95() {
        long remaining = frames - frames / 20;
        for (int i = 0; i < latency.length; i++) {
            remaining -= latency[i];
            if (remaining <= 0) return i;
        }
        return EXPIRY_MS + 1;
    }

    String summary() {
        if (frames + paused + zero + discarded + retries == 0) return "有识别结果后将显示耗时与停顿。";
        StringBuilder text = new StringBuilder();
        if(retries>0)text.append("收音重试 ").append(retries).append(" 次，恢复输入 ").append(recovered)
                .append(" 次，已结束的恢复过程共 ").append(recoveryMs).append(" 毫秒。\n");
        if (expired > 0 || discarded > 0) text.append("部分声音因积压未判定。请关闭高负载应用后复测。\n");
        else if (gaps > 0) text.append("处理结果曾有间隔。切换设置、重新填充音频或系统调度都可能造成间隔。\n");
        text.append("推理 ").append(frames).append(" 次，暂停省略 ").append(paused)
                .append(" 次，全零省略 ").append(zero).append(" 次，队列丢弃 ").append(discarded).append(" 次");
        if (frames > 0) {
            int limit = p95();
            text.append("\n推理平均 ").append(Math.round((double)inferenceTotal / frames))
                .append(" 毫秒，最长 ").append(inferenceMax).append(" 毫秒")
                .append("\n采集至处理 P95 ").append(limit > EXPIRY_MS ? ">1000" : limit)
                .append(" 毫秒，最长 ").append(lagMax).append(" 毫秒")
                .append("\n超过 250 毫秒 ").append(slow).append(" 次，其中过期跳过 ").append(expired).append(" 次");
        }
        text.append("\n相邻有效窗口间隔超过 650 毫秒 ").append(gaps).append(" 次");
        if (cpuMs >= 0) text.append("\n应用进程累计 CPU 时间 ").append(cpuMs).append(" 毫秒");
        if (batteryKnown) text.append("\n整机电量变化 ").append(batteryChange > 0 ? "+" : "")
                .append(batteryChange).append(" 个百分点").append(charging ? "（检测到充电）" : "");
        return text.toString();
    }
}
