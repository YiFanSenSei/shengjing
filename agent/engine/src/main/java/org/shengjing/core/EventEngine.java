package org.shengjing.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.shengjing.core.Policy.Evidence;
import org.shengjing.core.Policy.Kind;

/**
 * Processes a complete acoustic window before deciding what to notify. A visit can contain
 * knocks and doorbells. An alarm has an independent lifetime even while a visit is active.
 * Input timestamps, task deadlines and session resets all use the same monotonic clock.
 */
public final class EventEngine {
    private static final long RING_RESOLUTION_MS = 5000;
    private static final long FOLLOW_UP_MS = 4000;
    private static final long RECHECK_WINDOW_MS = 1000;
    private static final long VISIT_BREAK_MS = 10000;
    private static final Kind[] KINDS = Kind.values();

    public enum Type { NEW, UPDATE, REPEAT }
    public enum FollowUp { NONE, CORROBORATED, STANDARD }

    public static final class Action {
        public final Type type;
        public final Policy.Alert alert;
        private final Track track;
        private boolean recorded;
        public long onset() { return track.started; }
        public long waitId() { return track.waitingTask; }
        boolean recordedAs(EventHistory.Entry entry) {
            return recorded && track.historyId == entry.id && alert.kind == entry.kind;
        }

        private Action(Type type, Track track, Kind kind, float score, long now) {
            this.type = type;
            this.track = track;
            this.alert = new Policy.Alert(track.sequence, kind, score, now, false,
                    track.uncertain, track.scene);
        }
    }

    public static final class Frame {
        public final String[] reasons = new String[KINDS.length];
        public final List<Action> actions = new ArrayList<>(2);
    }

    private static final class Track {
        final long sequence;
        final long started;
        final long waitingTask;
        Kind initialKind;
        final Policy.Scene scene;
        long historyId;
        long lastSeen;
        long weakAt = -1;
        Kind weakKind;
        boolean repeated;
        boolean alternateTried;
        boolean uncertain;

        Track(long sequence, long now, long waitingTask, Kind kind, Policy.Scene scene, boolean uncertain) {
            this.sequence = sequence;
            this.started = now;
            this.lastSeen = now;
            this.waitingTask = waitingTask;
            this.initialKind = kind;
            this.scene = scene;
            this.uncertain = uncertain;
        }
    }

    private final Policy policy;
    private final EventHistory history;
    private Track visit;
    private Track alarm;
    private long lastBell = -1;
    private long lastFrame = -1;
    private long sequence;
    private long waitingFrom, waitingUntil;
    private boolean planned;
    private FollowUp followUp = FollowUp.STANDARD;
    private final java.util.EnumSet<Kind> corrected = java.util.EnumSet.noneOf(Kind.class);
    private long task;

    public EventEngine(Policy policy, EventHistory history) {
        this.policy = policy;
        this.history = history;
    }

    public synchronized void reset() {
        policy.resetListeningSession();
        visit = null;
        alarm = null;
        lastBell = -1;
        lastFrame = -1;
    }

    public synchronized void setWaitingUntil(long deadlineMs) {
        if (deadlineMs < 0) throw new IllegalArgumentException("Negative deadline");
        if (waitingUntil != deadlineMs || planned) task++;
        planned = false;
        waitingFrom = 0;
        waitingUntil = deadlineMs;
        followUp = FollowUp.STANDARD;
        corrected.clear();
    }

    /** A new plan, even with an identical deadline, cannot adopt a previous visit. */
    public synchronized long startWait(long now, long deadline, FollowUp mode) {
        if (now < 0 || deadline <= now || mode == null) throw new IllegalArgumentException("Invalid plan");
        planned = true;
        waitingFrom = now;
        waitingUntil = deadline;
        followUp = mode;
        corrected.clear();
        return ++task;
    }

    // A shared household wait may gain or lose individual goals. Keep the acoustic
    // track and its one-repeat limit. Never take ownership of another wait.
    synchronized boolean reviseWait(long token, long since, long until, FollowUp mode) {
        if (!planned || token != task || since < waitingFrom || until <= since || mode == null) return false;
        waitingFrom = since;
        waitingUntil = until;
        followUp = mode;
        return true;
    }

    public synchronized long waitId() { return task; }

    /** After a correction in an adaptive plan, require a different sound for a follow-up. */
    public synchronized void corrected(long plan, Kind kind) {
        if (task == plan && kind != null && kind != Kind.ALARM) corrected.add(kind);
    }

    public synchronized long waitingUntil() { return waitingUntil; }

    public synchronized boolean isWaiting(long now) {
        return now >= waitingFrom && now < waitingUntil;
    }

    /** Only extra visit-specific evidence is gated. Ordinary alerts remain independent. */
    public synchronized long bellFocus(long now) {
        return planned && isWaiting(now) && !corrected.contains(Kind.DOORBELL)
                && policy.isTemporal() && policy.isEnhanced() && policy.isEnabled(Kind.DOORBELL)
                && !policy.isQuiet() ? task : -1;
    }

    /** Confirm the same task still owns this observation when the main queue consumes it. */
    public synchronized boolean acceptsBellFocus(long id, long at, long now) {
        return id >= 0 && now >= at && task == id && isWaiting(at) && bellFocus(now) == id;
    }

    /** Scores are in Policy.Kind order. Ignore stale windows before examining their scores. */
    public synchronized Frame observe(long now, float[] scores, boolean pairedKnock, float bellHint) {
        return observe(now, scores, pairedKnock, bellHint, false);
    }

    public synchronized Frame observe(long now, float[] scores, boolean pairedKnock, float bellHint,
                                      boolean mechanicalConflict) {
        return observe(now, scores, pairedKnock, bellHint, mechanicalConflict, null);
    }

    /** personal is the verified, enabled household match for this frame, never a prior prediction. */
    public synchronized Frame observe(long now, float[] scores, boolean pairedKnock, float bellHint,
                                      boolean mechanicalConflict, Kind personal) {
        if (scores.length != KINDS.length) throw new IllegalArgumentException("Wrong class count");
        Frame frame = new Frame();
        if (now < 0 || now <= lastFrame) {
            Arrays.fill(frame.reasons, "invalid_event");
            return frame;
        }
        lastFrame = now;
        Evidence knock = eligible(frame, Kind.KNOCK, now, scores, pairedKnock, bellHint);
        float alarmScore = scores[Kind.ALARM.ordinal()];
        boolean knownClock = personal == Kind.ALARM && policy.isEnabled(Kind.ALARM) &&
                !policy.isQuiet() && alarmScore >= Policy.THRESHOLD && alarmScore <= 1;
        Evidence bell;
        Evidence ringing;
        if (knownClock) {
            // HomeSounds rejects strong competing raw classes. A weak two-hop bell or
            // transfer score for this same sound must not claim the personal alarm.
            policy.clearRingEvidence();
            frame.reasons[Kind.DOORBELL.ordinal()] = policy.isEnabled(Kind.DOORBELL) ?
                    "personal_alarm" : "disabled";
            bell = null;
            ringing = Evidence.CLEAR_ALARM;
            frame.reasons[Kind.ALARM.ordinal()] = ringing.reason;
        } else {
            bell = eligible(frame, Kind.DOORBELL, now, scores, pairedKnock, bellHint);
            ringing = eligible(frame, Kind.ALARM, now, scores, pairedKnock, bellHint);
        }
        if (mechanicalConflict && policy.isTemporal() && policy.isEnhanced() && ringing == Evidence.DIRECT) {
            ringing = Evidence.UNCERTAIN;
            frame.reasons[Kind.ALARM.ordinal()] = ringing.reason;
        }
        if (bell != null) {
            lastBell = now;
            if (knock != null) frame.reasons[Kind.KNOCK.ordinal()] = "same_event";
            observeVisit(frame, Kind.DOORBELL, scores[Kind.DOORBELL.ordinal()], now);
        } else if (knock != null) {
            observeVisit(frame, Kind.KNOCK, scores[Kind.KNOCK.ordinal()], now);
        }
        if (ringing != null) observeAlarm(frame, ringing, scores[Kind.ALARM.ordinal()], now);
        return frame;
    }

    private Evidence eligible(Frame frame, Kind kind, long now, float[] scores,
                              boolean pairedKnock, float bellHint) {
        int i = kind.ordinal();
        Evidence result = policy.classify(kind, scores[i], now, pairedKnock, bellHint);
        frame.reasons[i] = result.reason;
        return result.actionable() ? result : null;
    }

    private boolean pending(Track track) {
        EventHistory.Entry entry = history.find(track.historyId);
        return entry != null && entry.feedback == EventHistory.Feedback.PENDING &&
                entry.delivery == EventHistory.Delivery.REQUESTED;
    }

    // A blocked ambiguous channel cannot consume evidence on a different, enabled channel.
    // Entries that the user acknowledged or removed must never be resurrected.
    private boolean undeliveredRing(Track track) {
        return track != null && track.uncertain && undelivered(track);
    }

    private boolean undelivered(Track track) {
        EventHistory.Entry entry = history.find(track.historyId);
        return entry != null && entry.feedback == EventHistory.Feedback.PENDING &&
                (entry.delivery == EventHistory.Delivery.BLOCKED || entry.delivery == EventHistory.Delivery.FAILED);
    }

    private boolean canFollowUp(Kind kind, long now) {
        if (followUp == FollowUp.NONE) return false;
        if (followUp == FollowUp.CORROBORATED && kind == visit.initialKind &&
                (now-visit.started < 7000 || corrected.contains(kind))) return false;
        return isWaiting(now) && visit.waitingTask == task && visit.started >= waitingFrom && !visit.repeated &&
                now - visit.started >= FOLLOW_UP_MS && policy.isEnabled(visit.initialKind) &&
                !policy.isLessFrequent(policy.getScene(), visit.initialKind) &&
                !policy.isLessFrequent(policy.getScene(), kind) && pending(visit);
    }

    // A soft first alert is useful. Repeating a soft sound is a different decision:
    // require a direct second score, or two different sounds with a direct first score.
    // Give the next overlapping windows one second to strengthen the SAME new onset.
    private boolean considerFollowUp(Kind kind, float score, long gap, long now) {
        if (gap <= Policy.SILENCE_GAP_MS && (visit.weakAt < 0 || visit.weakKind != kind ||
                now - visit.weakAt > RECHECK_WINDOW_MS)) return false;
        if (!canFollowUp(kind,now)) return false;
        if (followUp != FollowUp.CORROBORATED || score >= Policy.THRESHOLD) return true;
        EventHistory.Entry first = history.find(visit.historyId);
        if (visit.initialKind != kind && first != null && first.score >= Policy.THRESHOLD) return true;
        if (gap > Policy.SILENCE_GAP_MS) {
            visit.weakAt = now;
            visit.weakKind = kind;
        }
        return false;
    }

    synchronized long weakEvidenceAt(long token, long id) {
        return visit != null && visit.waitingTask == token && visit.historyId == id && !visit.repeated
                ? visit.weakAt : -1;
    }

    private void observeVisit(Frame frame, Kind kind, float score, long now) {
        int i = kind.ordinal();
        if (kind == Kind.DOORBELL && undeliveredRing(alarm) && now - alarm.started <= RING_RESOLUTION_MS) {
            alarm = null; // Apply normal visit deduplication before making a new request.
        }
        if (kind == Kind.DOORBELL && alarm != null && alarm.uncertain &&
                now - alarm.started <= RING_RESOLUTION_MS) {
            visit = alarm;
            alarm = null;
            visit.uncertain = false;
            visit.initialKind = Kind.DOORBELL;
            visit.lastSeen = now;
            frame.reasons[i] = "same_event";
            if (pending(visit)) {
                frame.actions.add(new Action(Type.UPDATE, visit, kind, score, now));
                frame.reasons[i] = "confirmed_bell";
            }
            return;
        }
        if (visit != null) {
            long gap = now - visit.lastSeen;
            long age = now - visit.started;
            visit.lastSeen = now;
            long cooldown = policy.cooldown(kind);
            if (isWaiting(now) && followUp != FollowUp.NONE && !policy.isLessFrequent(policy.getScene(), kind)) {
                cooldown = Policy.COOLDOWN_MS;
            }
            if (gap < VISIT_BREAK_MS || age < cooldown) {
                // A failed first request must not consume the other channel. Keep its failure
                // in history and try the other sound once, even for an ONCE plan. Never loop
                // between two blocked channels or retry a failed follow-up.
                if (planned && isWaiting(now) && visit.waitingTask == task && visit.started >= waitingFrom &&
                        kind != visit.initialKind && !visit.repeated && !visit.alternateTried && undelivered(visit)) {
                    openVisit(frame,kind,score,now,true);
                } else if (considerFollowUp(kind,score,gap,now)) {
                    visit.repeated = true;
                    frame.actions.add(new Action(Type.REPEAT, visit, kind, score, now));
                    frame.reasons[i] = "visit_repeat";
                } else {
                    frame.reasons[i] = gap < VISIT_BREAK_MS ? "same_event" : "cooldown";
                }
                return;
            }
        }
        openVisit(frame,kind,score,now,false);
    }

    private void openVisit(Frame frame, Kind kind, float score, long now, boolean alternate) {
        visit = new Track(++sequence, now, isWaiting(now) ? task : -1, kind, policy.getScene(), false);
        visit.alternateTried = alternate;
        frame.actions.add(new Action(Type.NEW, visit, kind, score, now));
    }

    private void observeAlarm(Frame frame, Evidence evidence, float score, long now) {
        int i = Kind.ALARM.ordinal();
        // A simultaneous ambiguous ring belongs to the doorbell. Sustained, unambiguous
        // alarm evidence can still open its own event on the following windows.
        if (lastBell == now || (lastBell >= 0 && now - lastBell <= RING_RESOLUTION_MS &&
                evidence == Evidence.UNCERTAIN)) {
            frame.reasons[i] = "same_event";
            return;
        }
        if (evidence == Evidence.CLEAR_ALARM && undeliveredRing(alarm)) alarm = null;
        if (alarm != null) {
            boolean continuous = now - alarm.lastSeen <= Policy.SILENCE_GAP_MS;
            alarm.lastSeen = now;
            if (alarm.uncertain && evidence == Evidence.CLEAR_ALARM &&
                    (continuous || now - alarm.started <= RING_RESOLUTION_MS)) {
                alarm.uncertain = false;
                frame.reasons[i] = "same_event";
                if (pending(alarm)) {
                    frame.actions.add(new Action(Type.UPDATE, alarm, Kind.ALARM, score, now));
                    frame.reasons[i] = "confirmed_alarm";
                }
                return;
            }
            if (continuous || now - alarm.started < policy.cooldown(Kind.ALARM)) {
                frame.reasons[i] = continuous ? "same_event" : "cooldown";
                return;
            }
        }
        alarm = new Track(++sequence, now, isWaiting(now) ? task : -1, Kind.ALARM,
                policy.getScene(), evidence == Evidence.UNCERTAIN);
        frame.actions.add(new Action(Type.NEW, alarm, Kind.ALARM, score, now));
    }

    /** Commit each action before the next frame. A cleared, answered or stale event cannot reappear. */
    public synchronized EventHistory.Entry record(Action action, long wallTime, EventHistory.Delivery delivery) {
        return record(action, wallTime, delivery, EventHistory.Basis.LOCAL);
    }

    public synchronized EventHistory.Entry record(Action action, long wallTime, EventHistory.Delivery delivery,
                                                  EventHistory.Basis basis) {
        Track track = action.track;
        if (action.recorded || action.alert.detectedAt != lastFrame || (track != visit && track != alarm)) {
            return null;
        }
        action.recorded = true;
        if (action.type != Type.NEW) {
            EventHistory.Basis change = action.type == Type.REPEAT ? EventHistory.Basis.REPEATED : EventHistory.Basis.REVISED;
            return history.revise(track.historyId, action.alert, delivery, change);
        }
        EventHistory.Entry entry = history.add(action.alert, wallTime, delivery,
                action.alert.uncertainRing ? EventHistory.Basis.AMBIGUOUS : basis);
        track.historyId = entry.id;
        return entry;
    }
}
