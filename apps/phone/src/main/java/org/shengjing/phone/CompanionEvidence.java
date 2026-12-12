package org.shengjing.phone;

import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;

/** Session-only metadata, shared between main and Bluetooth threads. Never performs I/O. */
final class CompanionEvidence {
    private static final int SLOTS = 192, RECEIPT_MS = 30000; // 30 s / 180 ms, plus margin
    private static final Policy.Kind[] KINDS = Policy.Kind.values();
    private final boolean enabled;
    private long accepted, assisted, lastPairAt = -1, sourceAt = -1, seenAt = -1;
    private String source = "", seen = "";
    private int lastSerial, matched;
    private final long[] alertId = new long[3], alertAt = new long[3];
    private final int[] alertSerial = new int[3];
    private final Receipt[] pending = new Receipt[3];
    private final long[] pendingAt = new long[3];
    private final long[] sentAt = new long[SLOTS];
    private final int[] serials = new int[SLOTS], eligible = new int[SLOTS];

    CompanionEvidence(boolean enabled) { this.enabled = enabled; }

    synchronized void beginFrame() { matched = 0; }

    /** Compare pre-fusion scores only. Similarity is not loudness or distance. */
    synchronized boolean pair(int serial, long now, float[] local, float[] remote) {
        if (serial <= lastSerial) return false;
        if (!recent(now, lastPairAt, 500)) sourceAt = -1;
        accepted++;
        lastPairAt = now;
        lastSerial = serial;
        matched = 0;
        int best = -1;
        float strength = 0;
        boolean lifted = false;
        for (int i = 0; i < 3; i++) {
            float here = local[i], there = remote[i];
            if (!(here >= .15f && here <= 1 && there >= .15f && there <= 1)) continue;
            if (there >= .65f) {
                matched |= 1 << i;
                if (there > here) lifted = true;
            }
            if (Math.max(here, there) >= .65f && here + there > strength) {
                best = i;
                strength = here + there;
            }
        }
        if (lifted) assisted++;
        if (best >= 0) {
            float difference = remote[best] - local[best];
            sourceAt = now;
            source = KINDS[best].title + " · " + (Math.abs(difference) < .15f ? "两端识别分数接近" :
                    difference > 0 ? "辅助设备识别分数更高" : "随身手机识别分数更高")
                    + "\n随身手机 " + Math.round(local[best] * 1000) + " / 1000，辅助设备 "
                    + Math.round(remote[best] * 1000) + " / 1000";
        }
        return true;
    }

    private static boolean recent(long now, long at, int limit) {
        return at >= 0 && now >= at && now - at <= limit;
    }

    synchronized String summary(long now, boolean sending) {
        if (sending) return recent(now, seenAt, RECEIPT_MS) ? seen : "";
        String counters = "共核对 " + accepted + " 个窗口，辅助增强 " + assisted + " 个";
        if (!recent(now, lastPairAt, 500)) return "暂无新鲜的双端结果，仅依靠本机判断。\n" + counters;
        return (recent(now, sourceAt, 8000) ? "近 8 秒内 · " + source :
                "暂时没有两端都听到的明显声音。") + "\n" + counters;
    }

    // A real, definite local notification requested on a corroborated frame only.
    synchronized void alert(EventHistory.Entry entry, long now) {
        if (!enabled || entry.simulated || entry.uncertainRing ||
                entry.delivery != EventHistory.Delivery.REQUESTED || !recent(now, lastPairAt, 500)) return;
        int i = entry.kind.ordinal();
        if ((matched & 1 << i) == 0) return;
        alertId[i] = entry.id;
        alertSerial[i] = lastSerial;
        alertAt[i] = now;
        matched &= ~(1 << i);
    }

    synchronized void feedback(EventHistory.Entry entry, long now) {
        if (!enabled || entry.simulated || entry.uncertainRing ||
                entry.feedback != EventHistory.Feedback.ACK ||
                entry.delivery != EventHistory.Delivery.REQUESTED) return;
        int i = entry.kind.ordinal();
        if (alertId[i] != entry.id || !recent(now, alertAt[i], RECEIPT_MS)) return;
        alertId[i] = 0;
        pendingAt[i] = alertAt[i];
        pending[i] = new Receipt(alertSerial[i], i);
    }

    synchronized Receipt poll(long now) {
        for (int i = 0; i < pending.length; i++) {
            if (pending[i] == null) continue;
            Receipt result = pending[i];
            pending[i] = null;
            if (recent(now, pendingAt[i], RECEIPT_MS)) return result;
        }
        return null;
    }

    /** Auxiliary keeps only a short-lived bit mask for strong scores it actually sent. */
    synchronized void sent(int serial, long now, float[] scores) {
        int slot = serial % SLOTS;
        serials[slot] = serial;
        sentAt[slot] = now;
        eligible[slot] = 0;
        for (int i = 0; i < 3; i++) {
            if (scores[i] <= 1 && Math.round(scores[i] * 1000) >= 650) eligible[slot] |= 1 << i;
        }
    }

    synchronized boolean receive(Receipt ack, long now) {
        if (ack.serial <= 0 || ack.kind < 0 || ack.kind >= 3) return false;
        int slot = ack.serial % SLOTS;
        int bit = 1 << ack.kind;
        if (serials[slot] != ack.serial || !recent(now, sentAt[slot], RECEIPT_MS) ||
                (eligible[slot] & bit) == 0) return false;
        eligible[slot] &= ~bit;
        seenAt = now;
        seen = "随身手机发来「已看到」 · " + KINDS[ack.kind].title
                + "\n仅表示对方已确认手机提醒，本机记录与提醒保持不变。";
        return true;
    }

    static final class Receipt {
        final int serial, kind;
        Receipt(int serial, int kind) { this.serial = serial; this.kind = kind; }
    }
}
