package org.shengjing.core;

import java.util.EnumMap;
import java.util.Objects;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy.Kind;

/**
 * Read-only evidence for one optional on-screen suggestion. On the phone main thread,
 * submit all eligible scores for one capture time, then its committed actions, then
 * read current(). There is deliberately no listener, notification or execution method.
 */
public final class SceneAdvisor {
    public enum Type { DOOR, CLOCK, BOTH, UNCERTAIN }

    public static final class Tip {
        public final long id, eventId;
        public final Type type;
        public final String title, reason;
        private final long at;
        private final Entry first, latest;

        private Tip(long id, Type type, long at, Entry first, Entry latest, String title, String reason) {
            this.id = id;
            this.type = type;
            this.at = at;
            this.first = first;
            this.latest = latest;
            this.eventId = latest.id;
            this.title = title;
            this.reason = reason;
        }
    }

    private static final long DOOR_MS = 12_000, BOTH_MS = 20_000, PAIR_MS = 60_000;
    private static final long DISPLAY_MS = 60_000, DISMISS_MS = 600_000;
    private static final long MAX_LAG_MS = 1_500;
    private static final float STRONG = .75f;

    private final EventHistory history;
    private final EnumMap<Type,Long> dismissed = new EnumMap<>(Type.class);
    private long serial, ignoreThrough;
    private long capture = -1, lastStrong = -1, lastRead = -1;
    // Hold the current frame until all categories and both possible actions are known.
    private int mask;
    private boolean sealed, blocked;
    private Entry committed, softKnock;
    private long softAt, highKnockAt;
    private Entry door, ring;
    private long doorAt, ringAt;
    private Tip tip;

    public SceneAdvisor(EventHistory history) {
        this.history = Objects.requireNonNull(history);
        reset();
    }

    /** Clear all transient context. Old card IDs must not name new cards. */
    public void reset() {
        capture = lastStrong = lastRead = -1;
        door = ring = committed = softKnock = null;
        tip = null;
        mask = 0;
        sealed = blocked = false;
        ignoreThrough = history.sequence();
        dismissed.clear();
    }

    private boolean select(long at) {
        if (at < 0 || at < capture || (lastRead > at && lastRead - at > MAX_LAG_MS)) return false;
        if (at > capture) {
            seal();
            capture = at;
            committed = null;
            mask = 0;
            sealed = blocked = false;
        }
        return !sealed;
    }

    /** Include deduplicated windows, but never disabled, paused or invalid input. */
    public void evidence(long now, Kind kind, float score) {
        if (kind != null && score >= STRONG && score <= 1 && select(now)) mask |= 1 << kind.ordinal();
    }

    /** Must run after the actual outcome of requesting the phone notification is known. */
    public void recorded(EventEngine.Action action, Entry entry, long now) {
        if (action == null || entry == null || entry.simulated || entry.id <= ignoreThrough ||
                history.find(entry.id) != entry || !action.recordedAs(entry)) return;
        long at = action.alert.detectedAt;
        if (at < 0 || now < at || now - at > MAX_LAG_MS || !select(at)) return;
        if (entry.feedback != Feedback.PENDING || entry.delivery != Delivery.REQUESTED ||
                action.alert.score != entry.score ||
                action.alert.uncertainRing != entry.uncertainRing || action.alert.scene != entry.scene) {
            blocked = true;
            return;
        }
        if (entry.score < STRONG) {
            // Enhanced detection can post the first knock before the peak arrives.
            // Keep that actual notification only as a possible door-specific anchor.
            if (!blocked && mask == 0 && action.type == EventEngine.Type.NEW && entry.kind == Kind.KNOCK) {
                softKnock = entry;
                softAt = at;
                highKnockAt = -1;
            }
            blocked = true;
            return;
        }
        if (committed != null && committed != entry) blocked = true;
        committed = entry;
        mask |= 1 << entry.kind.ordinal();
    }

    private boolean usable(Entry e) {
        // Feedback, correction, failure and eviction all replace or remove the original object.
        return e != null && history.find(e.id) == e;
    }

    private void prune(long now) {
        if (tip != null && (now - tip.at >= DISPLAY_MS || !usable(tip.first) || !usable(tip.latest)))
            tip = null;
        if (door != null && (now - doorAt > PAIR_MS || !usable(door))) door = null;
        if (ring != null && (now - ringAt > PAIR_MS || !usable(ring))) ring = null;
    }

    private void offer(Type type, Entry first, Entry latest, String title, String reason) {
        Long declined = dismissed.get(type);
        if (declined != null && capture - declined < DISMISS_MS) return;
        // Never renew a visible suggestion on each hop. A second independent task can
        // upgrade a single-task suggestion, with a new ID to reject stale button taps.
        if (tip != null && (type != Type.BOTH || tip.type == Type.BOTH)) return;
        if (first.scene != latest.scene) return;
        tip = new Tip(++serial,type,capture,first,latest,title,reason);
    }

    private void strengthenKnock() {
        if (softKnock == null) return;
        if (capture == softAt) {
            if (mask != 0) softKnock = null;
            return;
        }
        if (blocked || committed != null || mask != (1 << Kind.KNOCK.ordinal()) ||
                capture-softAt > 1000 || !usable(softKnock)) {
            softKnock = null;
            return;
        }
        if (highKnockAt >= 0 && capture-highKnockAt >= 125 && capture-highKnockAt <= 375) {
            door = softKnock;
            doorAt = softAt;
            softKnock = null;
        } else highKnockAt = capture;
    }

    private void seal() {
        if (capture < 0 || sealed) return;
        sealed = true;
        prune(capture);
        boolean separate = lastStrong < 0 || capture - lastStrong > Policy.SILENCE_GAP_MS;
        if (mask != 0) lastStrong = capture;
        strengthenKnock();
        if (blocked || Integer.bitCount(mask) != 1 || (committed != null && !usable(committed))) {
            door = ring = null;
            return;
        }
        if (!separate) return;
        Kind kind = Kind.values()[Integer.numberOfTrailingZeros(mask)];
        if (kind != Kind.ALARM) {
            if (committed != null && ring != null && !ring.uncertainRing && capture-ringAt <= BOTH_MS) {
                both(ring,committed);
            } else if (door != null && door.kind != kind && capture-doorAt <= DOOR_MS) {
                // A single visit typically has only one history ID. A second strong
                // onset may have been deduplicated by EventEngine, not a second visit.
                offer(Type.DOOR,door,committed == null ? door : committed,
                        "要继续留意门口吗？","先听到可能的" + door.kind.title + "，随后又像" +
                        kind.title + "。可以安排一段来访等候。");
            }
            // Same sound, separate visits. Never promote a repeated window, a
            // correction, or the optional second notification for one event.
            if (committed != null && door != null && door.kind == kind && door.id != committed.id &&
                    capture-doorAt >= Policy.COOLDOWN_MS && capture-doorAt <= PAIR_MS &&
                    independent(door) && independent(committed)) {
                offer(Type.DOOR,door,committed,"要继续留意门口吗？",
                        "一分钟内有两次独立提醒都像"+kind.title+"。可以继续留意门口，由你判断是谁来了。");
            }
            if (committed != null) {
                door = committed;
                doorAt = capture;
            }
            return;
        }
        if (committed == null) return;
        if (door != null && door.score >= STRONG && !committed.uncertainRing && capture-doorAt <= BOTH_MS) {
            both(door,committed);
        } else if (ring != null && ring.id != committed.id && capture-ringAt >= Policy.COOLDOWN_MS &&
                ring.uncertainRing == committed.uncertainRing) {
            if (committed.uncertainRing) {
                offer(Type.UNCERTAIN,ring,committed,"要教我认家里的铃声吗？",
                        "有两次铃声没分清门铃还是闹钟。可以分别学习，之后再试认。");
            } else {
                offer(Type.CLOCK,ring,committed,"要继续留意闹钟声吗？",
                        "一分钟内有两次独立提醒都像闹钟。可以设置一段时间，留意下一次响声。");
            }
        }
        ring = committed;
        ringAt = capture;
    }

    private static boolean independent(Entry e) {
        return e.score>=STRONG && !e.uncertainRing && e.basis!=EventHistory.Basis.REPEATED &&
                e.basis!=EventHistory.Basis.REVISED;
    }

    private void both(Entry first, Entry latest) {
        offer(Type.BOTH,first,latest,"要同时留意门口和闹钟吗？",
                "先后有两条不同的提醒，分别像" + first.kind.title + "和" + latest.kind.title +
                "。可以分开核对，处理一件不影响另一件。");
    }

    /** No wall-time access. Returning the card has no side effects on notification history. */
    public Tip current(long now) {
        if (now < 0 || now < lastRead || now < capture) return null;
        lastRead = now;
        seal();
        prune(now);
        return tip;
    }

    public boolean dismiss(long id, long now) {
        Tip shown = current(now);
        if (shown == null || shown.id != id) return false;
        dismissed.put(shown.type,now);
        tip = null;
        door = ring = softKnock = null;
        return true;
    }
}
