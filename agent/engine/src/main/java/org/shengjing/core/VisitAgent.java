package org.shengjing.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.shengjing.core.EventEngine.FollowUp;
import org.shengjing.core.EventHistory.Delivery;
import org.shengjing.core.EventHistory.Entry;
import org.shengjing.core.EventHistory.Feedback;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

/** One confirmed waiting goal per listening session. Serialized by the phone main thread.
 * A sound is evidence of a possible visit, never proof of identity or task completion. */
public final class VisitAgent {
    public enum Phase { IDLE, LISTENING, CHECK, BLOCKED, ARRIVED, EXPIRED, STOPPED }

    public static String title(Goal goal) {
        return switch (goal) {
            case FAMILY -> "等家人";
            case DELIVERY -> "等快递或外卖";
            case GUEST -> "等客人";
            case VISIT -> "留意门口";
        };
    }

    public static final class Plan {
        public final Goal goal;
        public final Mode requested, effective;
        public final int minutes, votes, inFavor;

        private Plan(Goal goal, int minutes, Mode requested, VisitPreferences prefs) {
            if (goal == null || requested == null || minutes < 1 || minutes > 120)
                throw new IllegalArgumentException("Invalid visit plan");
            this.goal = goal;
            this.minutes = minutes;
            this.requested = requested;
            effective = requested == Mode.AUTO ? prefs.recommend(goal) : requested;
            votes = prefs.count(goal);
            inFavor = prefs.inFavor(goal);
        }

        public boolean personalized() { return requested == Mode.AUTO && effective != Mode.AUTO; }

        public String strategy() {
            return switch (effective) {
                case ONCE -> "同一次来访只提醒一次";
                case AUTO -> "未确认且再次响起时，换一种来访声最早 4 秒后补提醒，同一种最早 7 秒后";
                case RECHECK -> "未确认且再次响起时，最早 4 秒后补提醒";
            };
        }

        public String reason() {
            if (requested != Mode.AUTO) return "按你这次的选择执行。";
            if (personalized()) return "最近 " + votes + " 次同类选择中，" +
                    (effective == Mode.RECHECK ? inFavor + " 次希望补提醒。" : (votes-inFavor) + " 次希望少打扰。");
            return "敲门和门铃能互相印证。同一种声音再响时，把握不足就不补提醒。";
        }

        private FollowUp followUp() {
            return switch (effective) {
                case ONCE -> FollowUp.NONE;
                case RECHECK -> FollowUp.STANDARD;
                case AUTO -> FollowUp.CORROBORATED;
            };
        }
    }

    private final EventEngine engine;
    private final EventHistory history;
    private final VisitPreferences preferences;
    private final List<String> trail = new ArrayList<>();
    private Plan plan;
    private long token, deadline, start, lastObserved, linked = -1;
    private int visits, repeats;
    private long explainedWeakAt = -1;
    private Phase phase = Phase.IDLE;
    private boolean seen, voted;

    public VisitAgent(EventEngine engine, EventHistory history, VisitPreferences preferences) {
        this.engine = engine;
        this.history = history;
        this.preferences = preferences;
    }

    public Plan draft(Goal goal, int minutes, Mode requested) {
        return new Plan(goal,minutes,requested,preferences);
    }

    public Plan plan() { return plan; }
    public Phase phase() { return phase; }
    public long token() { return token; }
    public long linkedId() { return linked; }
    public int visits() { return visits; }
    public int repeats() { return repeats; }
    public boolean seen() { return seen; }
    public boolean voted() { return voted; }
    public boolean active() {
        return phase == Phase.LISTENING || phase == Phase.CHECK || phase == Phase.BLOCKED;
    }
    public List<String> trail() { return Collections.unmodifiableList(new ArrayList<>(trail)); }
    public String latest() { return trail.isEmpty() ? "" : trail.get(trail.size()-1); }
    public String memory() { return preferences.encode(); }
    public boolean hasMemory() {
        for (Goal g : Goal.values()) if (preferences.count(g)>0) return true;
        return false;
    }

    private void log(long now, String message) {
        if (trail.size() == 6) trail.remove(0);
        trail.add("第 " + Math.max(0,(now-start)/1000) + " 秒 · " + message);
    }

    /** A preview is not authorization. Call only on explicit confirmation of this exact plan. */
    public boolean start(Plan preview, long now) {
        tick(now);
        if (preview == null || active() || now < 0 || now > Long.MAX_VALUE-7_200_000 ||
                engine.isWaiting(now) || preview.effective !=
                draft(preview.goal,preview.minutes,preview.requested).effective) return false;
        start = lastObserved = now;
        plan = preview;
        explainedWeakAt = -1;
        deadline = now + preview.minutes*60_000L;
        token = engine.startWait(start,deadline,preview.followUp());
        trail.clear();
        visits = repeats = 0;
        linked = -1;
        seen = voted = false;
        phase = Phase.LISTENING;
        log(now,title(plan.goal) + "，开始留意来访声。");
        return true;
    }

    public long remaining(long now) {
        tick(now);
        return active() ? Math.max(0,deadline-now) : 0;
    }

    public void tick(long now) {
        if (!active() || now < start) return;
        if (engine.waitId() != token) {
            finish(Phase.STOPPED,now,"本次等候已结束。");
            return;
        }
        if (now >= deadline) {
            finish(Phase.EXPIRED,deadline,"时间到了，还没有收到到达确认。");
            return;
        }
        if (linked > 0) {
            Entry e = history.find(linked);
            if (e == null) resume(now,"记录已移除，继续等候。");
            else if (e.feedback != Feedback.PENDING && (e.feedback != Feedback.ACK || !seen)) feedback(e,now);
            else if (phase == Phase.CHECK && !seen && plan.effective == Mode.AUTO) {
                long weak = engine.weakEvidenceAt(token,linked);
                if (weak > explainedWeakAt && now >= weak) {
                    explainedWeakAt = weak;
                    log(now,"又有动静，来访证据不足，暂不补提醒。");
                }
            }
        }
    }

    /** Called after the event has been committed and delivery status is final for this action. */
    public void recorded(EventEngine.Action action, Entry entry, long now) {
        tick(now);
        if (!active() || action == null || entry == null || entry.simulated || action.waitId() != token ||
                action.alert.detectedAt < start || action.alert.detectedAt < lastObserved ||
                now < action.alert.detectedAt || entry.kind == Kind.ALARM || entry.uncertainRing ||
                entry.feedback != Feedback.PENDING || history.find(entry.id) != entry) return;
        if (!action.recordedAs(entry) || (visits > 0 && action.alert.detectedAt == lastObserved)) return;
        lastObserved = action.alert.detectedAt;
        // History describes the latest attempt. A failed repeat leaves the original
        // notification in place, so keep an already established CHECK for this same ID.
        if (action.type == EventEngine.Type.REPEAT && entry.delivery != Delivery.REQUESTED &&
                phase == Phase.CHECK && linked == entry.id) {
            log(now,entry.kind.title + "补提醒未能发出，仍可确认首次提醒。");
            return;
        }
        if (entry.id != linked) visits++;
        linked = entry.id;
        seen = false;
        if (entry.delivery != Delivery.REQUESTED) {
            phase = Phase.BLOCKED;
            log(now,entry.kind.title + "提醒未能发出，请检查手机通知。");
            return;
        }
        phase = Phase.CHECK;
        if (action.type == EventEngine.Type.REPEAT) {
            repeats++;
            log(now,"还没确认，又听到" + entry.kind.title + "，已请求补提醒。");
        } else if (action.type == EventEngine.Type.UPDATE) {
            log(now,"后续声音更像门铃，已更新判断。");
        } else {
            log(now,"可能听到" + entry.kind.title + "，已请求通知。");
        }
    }

    public void feedback(Entry e, long now) {
        if (!active() || e == null || linked != e.id || now < start || now >= deadline ||
                token != engine.waitId() || e.simulated || history.find(e.id) != e) return;
        if (e.feedback == Feedback.FALSE_ALARM) {
            engine.corrected(token,e.kind);
            resume(now,plan.effective == Mode.AUTO
                    ? "已纠错，本轮仅凭同类声音不再补提醒，首次提醒保留。"
                    : "已纠错，继续等候。");
        } else if (e.feedback == Feedback.TOO_FREQUENT || e.feedback == Feedback.ACK_TOO_FREQUENT) {
            resume(now,"已收到“太频繁”的反馈，继续等候。");
        } else if (e.feedback == Feedback.ACK && !seen) {
            seen = true;
            log(now,"已看到提醒，等你确认是否到了。");
        }
    }

    /** Acknowledgement alone must not finish the user's goal. */
    public boolean answer(long expectedTask, long id, boolean arrived, long now) {
        tick(now);
        if (expectedTask != token || linked != id || phase != Phase.CHECK || now < lastObserved) return false;
        Entry e = history.find(id);
        if (e == null || (e.delivery != Delivery.REQUESTED && e.basis != EventHistory.Basis.REPEATED) ||
                (e.feedback != Feedback.PENDING && e.feedback != Feedback.ACK)) return false;
        if (e.feedback == Feedback.PENDING && history.feedback(id,Feedback.ACK) == null) return false;
        if (arrived) finish(Phase.ARRIVED,now,"你已确认到达。本次等候完成。");
        else resume(now,"这次不是你等的来访，继续留意。");
        return true;
    }

    private void resume(long now, String reason) {
        phase = Phase.LISTENING;
        linked = -1;
        seen = false;
        log(now,reason);
    }

    private void finish(Phase result, long now, String why) {
        if (engine.waitId() == token) engine.setWaitingUntil(0);
        phase = result;
        linked = -1;
        log(now,why);
    }

    public void stop(long now) {
        tick(now);
        if (active()) finish(Phase.STOPPED,now,"已结束等候。");
    }

    /** Store exactly one explicit preference per completed goal. Silence is not a vote. */
    public boolean vote(long expectedTask, boolean recheck) {
        if (phase != Phase.ARRIVED || token != expectedTask || voted) return false;
        preferences.vote(plan.goal,recheck);
        voted = true;
        return true;
    }

    public void forgetPreferences() { preferences.clear(); }

    /** No transcript, sound, identity or active plan can be recovered after clearing. */
    public void clear(long now) {
        stop(now);
        preferences.clear();
        trail.clear();
        plan = null;
        phase = Phase.IDLE;
        token = 0;
        linked = -1;
        visits = repeats = 0;
        seen = voted = false;
    }
}
