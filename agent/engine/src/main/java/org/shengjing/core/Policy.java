package org.shengjing.core;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/** Deterministic notification policy. All times are monotonic milliseconds. */
public final class Policy {
    public static final String UNCERTAIN_TITLE="铃声待确认（门铃或闹钟）";
    public enum Scene {
        HOME("居家"), STUDY("学习");
        public final String title;
        Scene(String title) { this.title=title; }
    }
    public enum Kind {
        KNOCK("敲门", "Knock"), DOORBELL("门铃", "Doorbell"), ALARM("闹钟", "Alarm clock");
        public final String title;
        public final String modelLabel;
        Kind(String title, String label) { this.title = title; this.modelLabel = label; }
    }
    public static final class Alert {
        public final long id, detectedAt;
        public final Kind kind;
        public final boolean simulated, uncertainRing;
        public String title() { return uncertainRing ? UNCERTAIN_TITLE : kind.title; }
        public final float score;
        public final Scene scene;
        Alert(long id, Kind kind, float score, long now, boolean simulated, boolean uncertainRing, Scene scene) {
            this.uncertainRing=uncertainRing;
            this.id=id; this.kind=kind; this.score=score; this.detectedAt=now; this.simulated=simulated;
            this.scene=scene;
        }
    }
    public static final class Decision {
        public final Alert alert;
        public final String reason;
        Decision(Alert alert, String reason) { this.alert=alert; this.reason=reason; }
    }
    private static final class State {
        long lastSeen=-1, lastAlert=-1, lastWindow=-1;
        int weakWindows;
        boolean corroborated(Kind kind, float score, long now) {
            if (kind == Kind.ALARM) return false;
            // Nominal 250 ms hop. A stalled or backlogged input starts a new sequence.
            long gap = now - lastWindow;
            if (lastWindow < 0 || gap < 125 || gap > 375) weakWindows = 0;
            lastWindow = now;
            float floor = kind == Kind.DOORBELL ? .18f : .10f;
            weakWindows = ((weakWindows << 1) | (score >= floor ? 1 : 0)) & 31;
            int required = kind == Kind.DOORBELL ? 3 : 17;
            return (weakWindows & required) == required;
        }
    }
    private long lastBellHint=-1, lastAlarmWindow=-1;
    private int clearAlarmWindows;
    private boolean previousBellHint;
    private long pendingRingAt=-1;
    private void resetBellContext() {
        lastBellHint=-1; lastAlarmWindow=-1; clearAlarmWindows=0; previousBellHint=false;
    }
    private boolean competingBell(float alarm, float bell, long now) {
        if (lastAlarmWindow<0 || now-lastAlarmWindow<125 || now-lastAlarmWindow>375)
            resetBellContext();
        lastAlarmWindow=now;
        if (!Float.isFinite(bell) || bell<0 || bell>1) {
            resetBellContext();
            return false;
        }
        if (bell>=.08f && previousBellHint) lastBellHint=now;
        previousBellHint=bell>=.08f;
        clearAlarmWindows=alarm>=THRESHOLD && bell<.02f ? Math.min(4,clearAlarmWindows+1) : 0;
        return lastBellHint>=0 && now-lastBellHint<5000 && clearAlarmWindows<4;
    }
    // This changes even if the user turns a control off and on between captures.
    private long evidenceRevision;
    public synchronized long evidenceRevision() { return evidenceRevision; }

    private void clearWindows(Kind kind) {
        State state = states.get(kind);
        state.weakWindows = 0;
        state.lastWindow = -1;
    }
    synchronized void clearRingEvidence() {
        clearWindows(Kind.DOORBELL);
        resetBellContext();
    }
    private void restartEvidence() {
        evidenceRevision++;
        clearWindows(Kind.KNOCK);
        clearRingEvidence();
    }

    private boolean temporal;
    public synchronized boolean isTemporal() { return temporal; }
    public synchronized void setTemporal(boolean value) {
        if (temporal != value) {
            restartEvidence();
            pendingRingAt=-1;
            temporal = value;
        }
    }
    private final Map<Kind, State> states = new EnumMap<>(Kind.class);
    private final Map<Long, Alert> pending = new HashMap<>();
    private final Map<Kind, Boolean> enabled = new EnumMap<>(Kind.class);
    private long sequence=0, clock=-1;
    private boolean quiet=false;
    private boolean enhanced=false;
    private Scene scene=Scene.HOME;
    public synchronized void setScene(Scene value) { scene=java.util.Objects.requireNonNull(value); }
    public synchronized Scene getScene() { return scene; }
    private final Map<Scene, java.util.EnumSet<Kind>> lessFrequent = new EnumMap<>(Scene.class);
    public static long defaultCooldown(Scene scene, Kind kind) {
        return scene == Scene.STUDY && kind == Kind.KNOCK ? 60000 : COOLDOWN_MS;
    }
    public static long extendedCooldown(Scene scene, Kind kind) {
        return Math.max(60000, 2 * defaultCooldown(scene, kind));
    }
    public synchronized boolean isLessFrequent(Scene scene, Kind kind) {
        return lessFrequent.containsKey(scene) && lessFrequent.get(scene).contains(kind);
    }
    public synchronized void setLessFrequent(Scene scene, Kind kind, boolean enabled) {
        if (kind == Kind.ALARM) return;
        var kinds = lessFrequent.computeIfAbsent(scene, key -> java.util.EnumSet.noneOf(Kind.class));
        if (enabled) kinds.add(kind);
        else kinds.remove(kind);
    }
    public synchronized long cooldown(Kind kind) {
        if (isLessFrequent(scene, kind)) return extendedCooldown(scene, kind);
        return preferredBaseCooldown(scene,kind);
    }
    public synchronized long preferredBaseCooldown(Scene selected, Kind kind) {
        if (selected == Scene.STUDY && kind == Kind.KNOCK && expectingVisitors) return 30000;
        return defaultCooldown(selected, kind);
    }
    private boolean expectingVisitors;
    public synchronized void setExpectingVisitors(boolean enabled) { expectingVisitors=enabled; }
    public synchronized boolean isExpectingVisitors() { return expectingVisitors; }
    public static final long SILENCE_GAP_MS=2500, COOLDOWN_MS=15000;
    public static final float THRESHOLD=0.60f;
    public static final float ENHANCED_THRESHOLD=0.40f;
    public synchronized void setEnhanced(boolean value) {
        if (enhanced != value) { restartEvidence(); enhanced=value; }
    }
    public synchronized boolean isEnhanced() { return enhanced; }
    public synchronized float threshold(Kind kind) {
        return enhanced && kind!=Kind.DOORBELL ? ENHANCED_THRESHOLD : THRESHOLD;
    }

    public Policy() { for (Kind k:Kind.values()) { states.put(k,new State()); enabled.put(k,true); } }
    public synchronized void setQuiet(boolean value) {
        if (quiet != value) { restartEvidence(); quiet=value; }
    }
    public synchronized void setEnabled(Kind kind, boolean value) {
        if (enabled.put(kind,value) != value) {
            evidenceRevision++;
            clearWindows(kind);
            if (kind != Kind.KNOCK) resetBellContext();
        }
    }
    public synchronized boolean isQuiet() { return quiet; }
    public synchronized boolean isEnabled(Kind kind) { return enabled.get(kind); }
    public synchronized Decision observe(Kind kind, float score, long now) {
        return observeWindow(kind,score,now,false,Float.NaN);
    }

    // Both the original per-label replay and the whole-frame engine use these acoustic tests.
    enum Evidence {
        INVALID("invalid_event"), BELOW("below_threshold"), DIRECT("new_event"),
        QUIET("quiet_mode"), DISABLED("disabled"),
        TEMPORAL("temporal_event"), PAIR("impact_pair"), UNCERTAIN("uncertain_ring"),
        CLEAR_ALARM("new_event");

        final String reason;
        Evidence(String reason) { this.reason = reason; }
        boolean actionable() {
            return this != INVALID && this != BELOW && this != QUIET && this != DISABLED;
        }
    }

    synchronized Evidence classify(Kind kind, float score, long now, boolean pairedKnock, float bellHint) {
        if (!Float.isFinite(score) || score < 0 || score > 1) return Evidence.INVALID;
        if (!enabled.get(kind)) return Evidence.DISABLED;
        if (quiet) return Evidence.QUIET;
        boolean corroborated = temporal && states.get(kind).corroborated(kind, score, now);
        boolean conflict = temporal && kind == Kind.ALARM && competingBell(score, bellHint, now);
        if (score < threshold(kind)) {
            if (corroborated) return Evidence.TEMPORAL;
            if (temporal && kind == Kind.KNOCK && pairedKnock) return Evidence.PAIR;
            return Evidence.BELOW;
        }
        if (conflict) return Evidence.UNCERTAIN;
        if (kind == Kind.ALARM && temporal && clearAlarmWindows >= 4) return Evidence.CLEAR_ALARM;
        return Evidence.DIRECT;
    }

    public synchronized Decision observeWindow(Kind kind,float score,long now,boolean pairedKnock,float bellHint) {
        if (kind==null || now<0 || now<clock) return new Decision(null,"invalid_event");
        Evidence evidence = classify(kind,score,now,pairedKnock,bellHint);
        if (evidence == Evidence.INVALID) return new Decision(null, evidence.reason);
        clock=now;
        if (!evidence.actionable()) return new Decision(null, evidence.reason);
        State s=states.get(kind);
        boolean continuing=s.lastSeen>=0 && now-s.lastSeen<=SILENCE_GAP_MS;
        s.lastSeen=now;
        boolean confirmed=evidence==Evidence.CLEAR_ALARM
                && pendingRingAt>=0 && now-pendingRingAt<=5000 && continuing;
        if (!confirmed && continuing) return new Decision(null,"same_event");
        if (!confirmed && s.lastAlert>=0 && now-s.lastAlert<cooldown(kind)) return new Decision(null,"cooldown");
        s.lastAlert=now;
        boolean bellConflict=evidence==Evidence.UNCERTAIN;
        if (kind==Kind.ALARM) pendingRingAt=bellConflict ? now : -1;
        String reason=confirmed ? "confirmed_alarm" : evidence.reason;
        return new Decision(add(kind,score,now,false,bellConflict),reason);
    }
    public synchronized Alert simulate(Kind kind, long now) {
        // Simulation never touches live classification cooldown state.
        return add(kind,1f,now,true,false);
    }
    private Alert add(Kind kind,float score,long now,boolean simulated,boolean uncertainRing) {
        if (pending.size()>=100) pending.clear(); // bounded in-memory prototype state
        Alert alert=new Alert(++sequence,kind,score,now,simulated,uncertainRing,scene);
        pending.put(alert.id,alert);
        return alert;
    }
    public synchronized Alert feedback(long id) { return pending.remove(id); }
    public synchronized void resetListeningSession() {
        resetBellContext();
        pendingRingAt=-1;
        clock=-1;
        for (Kind k:Kind.values()) states.put(k,new State());
        pending.clear();
    }
}
