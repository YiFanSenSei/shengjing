package org.shengjing.phone;

import java.util.ArrayDeque;

/**
 * Single capture writer, single UI reader. Keep a short, ordered tail of results
 * only. A delayed UI must not retain unbounded feature vectors or PCM.
 */
final class CaptureInbox {
    static final int LIMIT = 1 + ListeningMeter.EXPIRY_MS / ListeningMeter.HOP_MS;
    record Window(long revision, long at, double dbfs, long inferenceMs, SoundDetector.Result result) {}
    record Delivery(Window window, long discarded) {}

    private final ArrayDeque<Window> pending = new ArrayDeque<>(LIMIT);
    private long discarded;
    private boolean scheduled, closed;

    /** True only for the producer responsible for scheduling the next drain. */
    synchronized boolean offer(Window next) {
        if (closed) return false;
        // A setting change invalidates older results even when it is immediately undone.
        if (!pending.isEmpty() && pending.peek().revision() != next.revision()) {
            pending.clear();
            discarded = 0;
        }
        if (pending.size() == LIMIT) {
            pending.remove();
            discarded++;
        }
        pending.add(next);
        if (scheduled) return false;
        scheduled = true;
        return true;
    }

    synchronized Delivery poll() {
        Window window = pending.poll();
        if (window == null) {
            scheduled = false;
            return null;
        }
        Delivery next = new Delivery(window, discarded);
        discarded = 0;
        return next;
    }

    synchronized void close() {
        closed = true;
        pending.clear();
        discarded = 0;
    }
}
