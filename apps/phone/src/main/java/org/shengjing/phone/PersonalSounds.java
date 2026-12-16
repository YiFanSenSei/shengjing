package org.shengjing.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.nio.ByteBuffer;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.RingAdvisor;
import org.shengjing.core.SoundLesson;
import org.shengjing.core.Policy.Kind;

/** Enrollment and inference run on the main thread. No audio leaves the capture worker. */
final class PersonalSounds {
    private static final long SAMPLE_MS = 4000;
    private static final long ALARM_CHECK_MS = 40_000;
    private static final String PAUSED = "pause_doorbell";
    private static final String IGNORED = "ignored_bell";
    private static final String ALTERNATE = "doorbell_other_position";
    private boolean addingPosition,positionVerified,alarmVerified,positionMatched;
    private boolean bellPaused, teachingIgnore;
    private float[] firstIgnore, pendingIgnore;
    final PersonalMelody melody;
    final PersonalQuickBell quick;
    private boolean melodyHit;
    private final SharedPreferences storage;
    // Only the last replaced example, only until leaving this screen. No backup file.
    private record Previous(Kind kind,String vector,String floor,String ignored,String alternate) {}
    private Previous previous;
    private final HomeSounds profiles = new HomeSounds();
    private static final String STRICT_KNOCK = "strict_knock";
    private boolean strictKnock;
    private static final String FLOOR = "doorbell_floor";
    private SoundLesson lesson;
    private HomeSounds preview;
    private Check trial;
    private boolean previousMatch, trialFailed, alarmFailed;
    private final ToneEvidence tones = new ToneEvidence();
    private String trialReport = "";
    private Kind selected;
    // The capture worker reads only the active flag via capturing().
    private volatile long start = -1;
    private float[] best;
    private float peak;
    private String message = "";
    private Check check;

    boolean trying() { return trial != null; }
    boolean tryingAlarm() { return trying() && trial.alarmCheck; }
    boolean canSave() { return ready() && !capturing() && !trialFailed && !alarmFailed &&
            (!addingPosition || (positionVerified && alarmVerified)); }
    boolean canTrial(){return ready() && !capturing() && preview!=null;}
    boolean addingPosition(){return addingPosition;}
    boolean confirmableClock() { return canTrial() && selected==Kind.DOORBELL && tones.pending(); }
    boolean confirmClockOnScreen(long now) {
        if (!confirmableClock()) return false;
        finishIfDue(now);
        if (!confirmableClock()) return false;
        tones.reset();
        alarmFailed=false;
        alarmVerified=true;
        trialReport="你已核对另一台设备的闹钟。这次未匹配新门铃档案。";
        message=canSave() ? "确认后才会保存。" : "还需单独试认门铃。";
        return true;
    }
    boolean hasAlternate(){return profiles.hasAlternate();}
    boolean beginPosition(long now){
        if(!has(Kind.DOORBELL) || selected!=null || melody.busy() || !begin(Kind.DOORBELL,now))return false;
        addingPosition=true;
        return true;
    }
    void forgetPosition(){
        if(selected!=null)return;
        discardUndo();
        profiles.forgetAlternate();
        storage.edit().remove(ALTERNATE).apply();
        message="已移除第二个位置，原门铃档案保留。";
    }
    String needsRetry() {
        if (confirmableClock()) return "请在 1 分钟内核对另一台设备的闹钟画面。不确定就重试。";
        if(addingPosition && ready() && preview==null)return "与原门铃差异太大，或过于接近干扰声。请确认是同一门铃，重录或换个位置。";
        if (trialFailed) return "请试认目标声音，或重录示例。";
        if (alarmFailed) return "请重新试放闹钟，或重录示例。";
        if(addingPosition && !positionVerified)return "在新位置再按一次门铃，点“保存前试认”核对。";
        if(addingPosition && !alarmVerified)return "请试放一次闹钟，确认不会与门铃混淆。";
        return "";
    }
    boolean detected() { return lesson != null && lesson.detected(); }
    String trialReport() { return trialReport; }
    int weakest() { return ready() ? lesson.weakest() : -1; }

    String review() {
        if (!ready()) return "";
        int hits = lesson.selfMatches(preview,selected != Kind.DOORBELL && bellPaused);
        if (hits == 3) return "三次示例都能匹配新档案。建议换到平时放手机的位置，再响一次试试。";
        return "新档案只匹配了 " + hits + " 次示例。建议重录第 " + (weakest()+1)
                + " 次，或检查是否和其他已学声音太像。";
    }

    boolean redo(int index) {
        if (capturing() || lesson == null || !lesson.remove(index)) return false;
        tones.reset();
        preview = null;
        positionVerified=alarmVerified=false;
        trialReport = "";
        trialFailed = alarmFailed = false;
        message = "已移除第 " + (index+1) + " 次，保留其余示例。请补录一次。";
        return true;
    }

    boolean beginTrial(long now) { return beginTrial(now,false); }

    boolean beginTrial(long now, boolean alarm) {
        if (alarm && selected != Kind.DOORBELL) return false;
        if (!canTrial() || now < 0) return false;
        trial = new Check(alarm);
        tones.reset();
        positionMatched=false;
        trialReport = "";
        previousMatch = false;
        start = now;
        message = alarm ? "请只让另一台设备的闹钟响起，保持门铃安静。" :
                "请让" + selected.title + "再响一次。试认声音不会加入示例。";
        return true;
    }

    private void finishTrial(long now) {
        boolean complete = trial.complete(duration());
        boolean rejected;
        String outcome;
        if (tryingAlarm()) {
            if (complete && !trial.alarmEvidence && !trial.bellMatch && trial.matched==null)
                tones.offer(start+duration(),now);
            alarmFailed = !complete || !trial.alarmEvidence || trial.bellMatch;
            alarmVerified=!alarmFailed;
            rejected = alarmFailed;
            outcome = trial.bellMatch ? "新档案把这次声音当成了门铃。"
                    : !complete ? "采集不完整，请检查监听后重试。"
                    : tones.pending() ? "检测到音调，没能认出闹钟。请核对刚才是否只有闹钟响起。"
                    : !trial.alarmEvidence ? "没有确认闹钟响起，本次无法判断。"
                    : "这次听到了闹钟，新档案没有匹配门铃。";
        } else {
            trialFailed = !complete || trial.matched != selected || trial.mixed || (addingPosition && !positionMatched);
            positionVerified=!trialFailed;
            rejected = trialFailed;
            outcome = !complete ? "采集不完整，请检查监听后重试。"
                    : trial.mixed ? "出现多种声音，请单独试一次。"
                    : addingPosition && !positionMatched ? "本次声音未匹配新位置，请重新试认。"
                    : !trialFailed ? "新档案认出了" + selected.title + "。"
                    : "新档案未认出" + selected.title + "。";
        }
        if (complete && has(selected)) outcome += previousMatch
                ? "旧档案匹配过" + selected.title + "。" : "旧档案未匹配" + selected.title + "。";
        trialReport = outcome;
        message = rejected || trialFailed || alarmFailed ? "暂不保存，原有设置不变。" : "确认后才会保存。";
        trial = null;
        start = -1;
    }

    /** Only count the normal matcher's decisions. Keep no vectors from verification. */
    private static final class Check {
        private int windows;
        private long last = -1;
        private Kind matched;
        private boolean interrupted, mixed, bellMatch, alarmEvidence, ignored, quickMatch;
        private final boolean alarmCheck;

        Check(boolean alarmCheck) { this.alarmCheck = alarmCheck; }

        void accept(long elapsed, Kind kind, float alarm, boolean corrected) {
            if (elapsed <= last) return;
            // Windows end every 250 ms. Ignore the pre-start portion and tolerate two lost hops.
            if (elapsed - (last < 0 ? 975 : last) > 750) interrupted = true;
            last = elapsed;
            windows++;
            ignored |= corrected;
            bellMatch |= kind == Kind.DOORBELL;
            alarmEvidence |= alarm >= .40f || kind == Kind.ALARM;
            if (kind != null) {
                if (matched != null && matched != kind) mixed = true;
                matched = kind;
            }
        }

        boolean complete(long elapsed) {
            return windows >= 6 && !interrupted && elapsed - last <= 750;
        }

        String result(Kind target, long elapsed, boolean paused) {
            if (windows == 0) return "没有收到有效的声音数据，请检查监听后再试。";
            if (alarmCheck) {
                if (bellMatch) return "这次声音匹配到了个人门铃。如果只响了闹钟，"
                        + (paused ? "可保持暂停或重新学习。" : "建议暂停个人门铃或重新学习。");
                if (windows < elapsed/400 || interrupted || elapsed - last > 750)
                    return "声音数据不足或有中断，请再试一次。";
                if (!alarmEvidence) return "没有辨认出闹钟，无法判断。请把另一台设备靠近手机再试。";
                if (ignored) return "这次听到了闹钟，干扰声示例拦住了个人门铃匹配。通用识别仍可能提醒。";
                return "这次听到了闹钟，没有匹配到个人门铃。其他铃声和环境下仍可能误认。";
            }
            if (!complete(SAMPLE_MS))
                return "声音数据不足或有中断，请再试一次。";
            if (mixed) return "这次匹配到多种声音，请只让" + target.title + "响一次。";
            if (ignored && matched == null) return "这次更像已保存的干扰声。如果按了真门铃，请删除干扰声后重试。";
            if (matched == null) return "这次未匹配到已保存的声音，可靠近声源再试。";
            if (matched != target) return "这次匹配到的是" + matched.title + "，请再试一次" + target.title + "。";
            return "这次与已保存的" + target.title + "匹配。";
        }
    }

    PersonalSounds(Context context) {
        storage = context.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        melody = new PersonalMelody(storage);
        quick = new PersonalQuickBell(storage);
        try { bellPaused = storage.getBoolean(PAUSED, false); }
        catch (ClassCastException invalid) { storage.edit().remove(PAUSED).apply(); }
        for (Kind kind : Kind.values()) {
            try {
                float[] saved = decode(storage.getString(kind.name(), ""));
                if (kind != Kind.DOORBELL || saved == null) {
                    profiles.remember(kind, saved);
                } else {
                    int floor = 840;
                    try { floor = Integer.parseInt(storage.getString(FLOOR,"840")); }
                    catch (ClassCastException | NumberFormatException invalid) { storage.edit().remove(FLOOR).apply(); }
                    if (!profiles.remember(kind,saved,floor)) {
                        storage.edit().remove(FLOOR).apply();
                        profiles.remember(kind,saved);
                    }
                }
            } catch (IllegalArgumentException | ClassCastException invalid) {
                // A damaged entry must not prevent other categories or monitoring from working.
                removeProfile(kind);
            }
            if (storage.contains(kind.name()) && !has(kind)) removeProfile(kind);
        }
        if (has(Kind.KNOCK)) {
            try { strictKnock = storage.getBoolean(STRICT_KNOCK,false); }
            catch (ClassCastException invalid) { storage.edit().remove(STRICT_KNOCK).apply(); }
            profiles.setStrictKnock(strictKnock);
        } else if (storage.contains(STRICT_KNOCK)) storage.edit().remove(STRICT_KNOCK).apply();
        if (!has(Kind.DOORBELL) && (bellPaused || storage.contains(FLOOR) || storage.contains(PAUSED)))
            removeProfile(Kind.DOORBELL);
        if (storage.contains(IGNORED)) {
            try {
                if (!profiles.rememberIgnoredBell(decode(storage.getString(IGNORED, ""))))
                    storage.edit().remove(IGNORED).apply();
            } catch (IllegalArgumentException | ClassCastException invalid) {
                storage.edit().remove(IGNORED).apply();
            }
        }
        if(storage.contains(ALTERNATE)){
            try{
                if(!profiles.rememberAlternate(decode(storage.getString(ALTERNATE,""))))
                    storage.edit().remove(ALTERNATE).apply();
            }catch(IllegalArgumentException | ClassCastException invalid){
                storage.edit().remove(ALTERNATE).apply();
            }
        }
    }

    private static float[] decode(String value) {
        if (value == null || value.length() > 5500) return null;
        byte[] data = Base64.decode(value, Base64.NO_WRAP);
        if (data.length != HomeSounds.SIZE * Float.BYTES) return null;
        float[] vector = new float[HomeSounds.SIZE];
        ByteBuffer.wrap(data).asFloatBuffer().get(vector);
        return vector;
    }

    private static String encode(float[] vector) {
        ByteBuffer data = ByteBuffer.allocate(HomeSounds.SIZE * Float.BYTES);
        data.asFloatBuffer().put(vector);
        return Base64.encodeToString(data.array(), Base64.NO_WRAP);
    }

    boolean hasIgnoredBell() { return profiles.hasIgnoredBell(); }
    boolean teachingIgnore() { return teachingIgnore; }
    boolean ignoreReady() { return pendingIgnore != null; }
    int ignoreStep() { return firstIgnore == null ? 1 : 2; }

    boolean beginIgnore(long now) {
        if (now < 0 || !has(Kind.DOORBELL) || capturing() || ignoreReady()
                || (selected != null && !teachingIgnore)) return false;
        teachingIgnore = true;
        selected = Kind.DOORBELL;
        start = now;
        best = null;
        peak = 0;
        message = "只让误认的声音响起，保持门铃安静。";
        return true;
    }

    boolean mayFinishIgnore(long now) {
        return teachingIgnore && capturing() && now - start >= SAMPLE_MS;
    }

    void finishIgnore(long now) {
        if (!mayFinishIgnore(now)) return;
        start = -1;
        if (best == null) {
            message = "这次没有匹配到个人门铃。请确认是否由通用识别发出提醒。";
        } else if (!profiles.distinctBellExample(best)) {
            message = "和真门铃太像，无法可靠区分。这次不采用，请再试一次。";
        } else if (firstIgnore == null) {
            firstIgnore = best;
            message = "已收集一次。等声音完全停止，再让同一个声音响一次。";
        } else {
            pendingIgnore = profiles.ignoredBellCentroid(firstIgnore, best);
            message = ignoreReady() ? "已收集两次。确认这两次都没有按门铃后再保存。"
                    : "两次声音差异较大，或与门铃太像。请重试第二次。";
        }
        best = null;
    }

    void saveIgnore() {
        if(!ignoreReady())return;
        if(!profiles.rememberIgnoredBell(pendingIgnore)){
            cancel();
            message="与已保存的门铃位置太相似，未保存干扰声。";
            return;
        }
        discardUndo();
        storage.edit().putString(IGNORED, encode(pendingIgnore)).apply();
        cancel();
        message = "已保存干扰声。请再按一次真门铃核对。通用识别仍可能发出提醒。";
    }

    void forgetIgnore() {
        if (selected != null) return;
        discardUndo();
        profiles.clearIgnoredBell();
        storage.edit().remove(IGNORED).apply();
        message = "已删除干扰声，个人门铃仍保留。";
    }

    boolean has(Kind kind) { return profiles.has(kind); }
    boolean hasBell() { return has(Kind.DOORBELL) || melody.has() || quick.has(); }
    boolean active() { return has(Kind.ALARM) || has(Kind.KNOCK) || (hasBell() && !bellPaused); }
    boolean melodyHit() { return melodyHit; }
    void forgetMelody() {
        melody.forget();
        clearPauseIfEmpty();
    }
    private void clearPauseIfEmpty() {
        if (!hasBell()) {
            bellPaused = false;
            storage.edit().remove(PAUSED).apply();
        }
    }
    boolean beginQuick(long now) {
        if (now<0 || melody.busy() || capturing() || (selected!=null && !quick.hasDraft())) return false;
        if (!quick.begin(now)) return false;
        selected=Kind.DOORBELL;
        start=now;
        message=quick.locked() ? "请再按一次同一个门铃，核对刚选好的示例。本次声音不会加入示例。"
                : quick.hasDraft() ? "请再按一次同一个门铃。试认不会加入示例。" : "现在请按一次门铃。";
        return true;
    }

    boolean saveQuick() {
        if (selected!=Kind.DOORBELL || !quick.canSave()) return false;
        discardUndo();
        quick.save();
        cancel();
        message="已保存快速示例。"+(bellPaused()?"个人门铃仍暂停。":"建议用另一台设备的闹钟排查误认。");
        return true;
    }

    boolean undoQuick() {
        if (selected!=null || melody.busy() || !quick.canUndo()) return false;
        quick.undo();
        clearPauseIfEmpty();
        message=quick.has()?"已恢复替换前的快速示例。":"已撤销快速学习。";
        return true;
    }

    boolean forgetQuick() {
        if (selected!=null || melody.busy() || !quick.has()) return false;
        quick.forget();
        clearPauseIfEmpty();
        message="已删除快速示例。其他门铃档案保留。";
        return true;
    }
    boolean strictKnock() { return strictKnock; }
    void setStrictKnock(boolean strict) {
        if (selected != null || !has(Kind.KNOCK)) return;
        strictKnock = strict;
        profiles.setStrictKnock(strict);
        storage.edit().putBoolean(STRICT_KNOCK,strict).apply();
        message = strict ? "已启用严格核对。请在关门后试一次轻敲，确认还能匹配。"
                : "已恢复普通核对。通用敲门识别不变。";
    }
    boolean bellPaused() { return hasBell() && bellPaused; }
    void setBellPaused(boolean pause) {
        if (selected != null || melody.busy() || !hasBell()) return;
        melody.restart(0);
        quick.resetStream();
        bellPaused = pause;
        storage.edit().putBoolean(PAUSED, pause).apply();
        message = pause ? "已暂停个人门铃，示例已保留。通用识别和其他声音设置不变。" : "已恢复个人门铃。";
    }
    boolean testingAlarm() { return check != null && check.alarmCheck; }
    private long duration() { return tryingAlarm() ? 8000 : testingAlarm() || teachingIgnore ? ALARM_CHECK_MS : SAMPLE_MS; }
    boolean capturing() { return start >= 0; }
    boolean checking() { return check != null; }
    boolean ready() { return lesson != null && lesson.ready(); }
    int count() { return lesson == null ? 0 : lesson.count(); }
    String message() { return message; }
    Kind selected() { return selected; }

    boolean beginCheck(Kind kind, long now) {
        if (kind == null || now < 0 || selected != null ||
                (!has(kind) && !(kind==Kind.DOORBELL && quick.has()))) return false;
        quick.resetStream();
        selected = kind;
        start = now;
        check = new Check(false);
        message = "请让" + kind.title + "再响一次。";
        return true;
    }

    boolean beginAlarmCheck(long now) {
        if (now < 0 || selected != null || !hasBell()) return false;
        quick.resetStream();
        selected = Kind.DOORBELL;
        start = now;
        check = new Check(true);
        message = "只让另一台设备的闹钟响起。";
        return true;
    }

    boolean begin(Kind kind, long now) {
        if (now < 0 || teachingIgnore || quick.busy() || capturing() || ready() || kind == null || (selected != null && selected != kind)) return false;
        selected = kind;
        start = now;
        message = "现在请让" + kind.title + "响起一次";
        if (lesson == null) lesson = new SoundLesson(kind);
        lesson.startCapture();
        return true;
    }

    void cancel() {
        tones.reset();
        addingPosition=positionVerified=alarmVerified=positionMatched=false;
        melody.cancel();
        quick.cancel();
        teachingIgnore = false;
        firstIgnore = pendingIgnore = null;
        check = null;
        selected = null;
        start = -1;
        best = null;
        lesson = null;
        trial = null;
        preview = null;
        trialFailed = alarmFailed = previousMatch = false;
        trialReport = "";
        message = "";
    }

    long secondsLeft(long now) {
        return capturing() ? Math.max(0, (start + duration() - now + 999) / 1000) : 0;
    }

    boolean mayFinishAlarmCheck(long now) {
        return testingAlarm() && now - start >= 8000;
    }

    void finishAlarmCheck(long now) {
        if (mayFinishAlarmCheck(now)) finishCheck(now);
    }

    private void finishCheck(long now) {
        message = check.result(selected, Math.min(duration(), now - start), bellPaused());
        if (check.quickMatch) message+="\n快速示例匹配了这次声音。";
        start = -1;
        check = null;
        selected = null;
    }

    void finishIfDue(long now) {
        if (tones.expire(now)) trialReport="核对已过期，请单独再放一次闹钟。";
        if (!capturing() || now < start + duration()) return;
        if (quick.busy()) {
            start=-1;
            message=quick.finish();
            if (!quick.hasDraft()) selected=null;
            return;
        }
        if (teachingIgnore) {
            finishIgnore(now);
            return;
        }
        if (checking()) {
            finishCheck(now);
            return;
        }
        if (trying()) {
            finishTrial(now);
            return;
        }
        start = -1;
        SoundLesson.Result result = lesson.finishCapture();
        if (ready()) {
            preview = addingPosition?profiles.previewAlternate(lesson.centroid()):profiles.preview(lesson);
            trialFailed = lesson.selfMatches(preview,selected != Kind.DOORBELL && bellPaused) == 0;
        }
        message = switch (result) {
            case EMPTY -> "没有收到有效的声音数据，请检查监听后再试。";
            case WEAK -> "声音不够清楚。请把手机靠近声源后再试。";
            case DIFFERENT -> "与之前的声音差异较大。可以重录之前的示例。";
            case CONFLICT -> "同时听到其他目标声，请等它停止后单独采集。";
            case ACCEPTED -> trialFailed ? "三次示例都没有匹配新档案。请先试认成功或重录。"
                    : ready() ? "三次示例已收齐，尚未保存。" : "已学到一次。等声音停下后再继续。";
        };
    }

    Kind observe(long at, float[] raw, float[] embedding) {
        return observe(at,raw,embedding,null,raw,RingAdvisor.Advice.NONE);
    }

    Kind observe(long at, float[] raw, float[] embedding, int[] pitches,
                 float[] scores, RingAdvisor.Advice advice) {
        melodyHit = false;
        if (embedding == null || raw == null || raw.length < 6) {
            quick.resetStream();
            melody.observe(at,null,null,advice,true,false);
            finishIfDue(at);
            return null;
        }
        Kind matched = profiles.match(embedding, raw, bellPaused);
        boolean blocked=matched == Kind.ALARM || matched == Kind.KNOCK || profiles.ignoredBellMatches(embedding);
        boolean fromQuick=quick.observe(at,at-start,pitches,embedding,raw,scores,advice,blocked,
                !bellPaused || (checking() && selected==Kind.DOORBELL && at>=start+975));
        boolean fromMelody = melody.observe(at,pitches,scores,advice,blocked,
                matched == Kind.ALARM || raw[2] >= .40f && validScores(raw));
        if (fromMelody && !bellPaused && matched == null) {
            matched = Kind.DOORBELL;
            melodyHit = true;
        }
        if (fromQuick && !bellPaused && matched==null) matched=Kind.DOORBELL;
        if (!quick.busy() && capturing() && at >= start + 975 && at <= start + duration()) {
            if (teachingIgnore) {
                double score = profiles.bellCandidate(embedding, raw);
                if (score > peak) {
                    peak = (float) score;
                    best = embedding.clone();
                    message = profiles.distinctBellExample(best)
                            ? "听到了相似的声音。等声音停下后结束采集。"
                            : "声音太像真门铃，请保持门铃安静后重试。";
                }
            } else if (trying()) {
                if (validScores(raw) && HomeSounds.normalized(embedding) != null) {
                    Kind proposed = preview.match(embedding,raw,selected != Kind.DOORBELL && bellPaused);
                    if (tryingAlarm()) tones.observe(at-start,pitches,proposed!=null);
                    if(addingPosition && preview.confirmsAlternate(embedding,raw))positionMatched=true;
                    trial.accept(at-start,proposed,raw[2],false);
                    previousMatch |= (selected == Kind.DOORBELL ? profiles.match(embedding,raw) : matched) == selected;
                }
            } else if (checking()) {
                if (HomeSounds.normalized(embedding) != null && validScores(raw)) {
                    // Inspect the saved bell even while paused, without changing live decisions.
                    Kind compared = bellPaused && selected == Kind.DOORBELL
                            ? profiles.match(embedding, raw) : matched;
                    boolean corrected = selected == Kind.DOORBELL && compared == null
                            && profiles.hasIgnoredBell() && profiles.bellCandidate(embedding,raw) > 0;
                    if (compared == null && selected == Kind.DOORBELL && (fromMelody || fromQuick)) compared = Kind.DOORBELL;
                    check.quickMatch |= selected==Kind.DOORBELL && fromQuick;
                    check.accept(at - start, compared, raw[2], corrected);
                }
            } else {
                lesson.observe(embedding,raw);
            }
        }
        finishIfDue(at);
        return matched;
    }

    private static boolean validScores(float[] raw) {
        for (float score : raw) if (!(score >= 0 && score <= 1)) return false;
        return true;
    }

    private Previous snapshot(){
        if(!has(selected))return null;
        try{
            return new Previous(selected,storage.getString(selected.name(),""),
                    selected==Kind.DOORBELL?storage.getString(FLOOR,"840"):"840",
                    selected==Kind.DOORBELL?storage.getString(IGNORED,null):null,
                    selected==Kind.DOORBELL?storage.getString(ALTERNATE,null):null);
        }catch(ClassCastException invalid){return null;}
    }
    void discardUndo(){previous=null;quick.discardUndo();}
    Kind undoKind(){return previous==null?null:previous.kind;}
    boolean restorePrevious(Kind expected){
        if(expected==null || expected!=undoKind() || selected!=null || melody.busy() || !has(expected))return false;
        Previous old=previous;
        discardUndo();
        try{
            int floor=Integer.parseInt(old.floor);
            float[] vector=decode(old.vector);
            float[] ignored=old.ignored==null?null:decode(old.ignored);
            float[] alternate=old.alternate==null?null:decode(old.alternate);
            HomeSounds validation=new HomeSounds();
            if(!validation.remember(expected,vector,floor)
                    || (old.ignored!=null && !validation.rememberIgnoredBell(ignored))
                    || (old.alternate!=null && !validation.rememberAlternate(alternate)))return false;
            profiles.remember(expected,vector,floor);
            SharedPreferences.Editor edit=storage.edit().putString(expected.name(),old.vector);
            if(expected==Kind.DOORBELL){
                edit.putString(FLOOR,old.floor).remove(IGNORED).remove(ALTERNATE);
                if(alternate!=null){
                    profiles.rememberAlternate(alternate);
                    edit.putString(ALTERNATE,old.alternate);
                }
                if(ignored!=null){
                    profiles.rememberIgnoredBell(ignored);
                    edit.putString(IGNORED,old.ignored);
                }
            }
            edit.apply();
            message="已恢复上一次的"+expected.title+"示例，请再核对一次。";
            return true;
        }catch(IllegalArgumentException invalid){return false;}
    }

    void save() {
        if (!canSave())return;
        Previous old=snapshot();
        quick.discardUndo();
        if(addingPosition){
            float[] next=lesson.centroid();
            if(!profiles.rememberAlternate(next))return;
            previous=old;
            storage.edit().putString(ALTERNATE,encode(next)).apply();
            cancel();
            message="两个位置的门铃特征已保存。"+(bellPaused()?"个人门铃仍暂停。":"");
            return;
        }
        if(!lesson.install(profiles))return;
        previous=old;
        float[] vector = lesson.centroid();
        SharedPreferences.Editor edit = storage.edit().putString(selected.name(), encode(vector));
        if (selected == Kind.DOORBELL) edit.remove(IGNORED).remove(ALTERNATE).putString(FLOOR,Integer.toString(lesson.floor()));
        edit.apply();
        Kind saved = selected;
        cancel();
        message = "已保存本机的" + saved.title + "特征。"
                + (bellPaused() && saved == Kind.DOORBELL ? "个人门铃仍暂停，可手动恢复。" : "");
    }

    private void removeProfile(Kind kind) {
        discardUndo();
        profiles.forget(kind);
        SharedPreferences.Editor edit = storage.edit().remove(kind.name());
        if (kind == Kind.KNOCK) {
            strictKnock = false;
            profiles.setStrictKnock(false);
            edit.remove(STRICT_KNOCK);
        }
        if (kind == Kind.DOORBELL) {
            if (!melody.has() && !quick.has()) {
                bellPaused = false;
                edit.remove(PAUSED);
            }
            edit.remove(IGNORED).remove(FLOOR).remove(ALTERNATE);
        }
        edit.apply();
    }

    void forget(Kind kind) {
        cancel();
        if (kind == Kind.DOORBELL) {
            melody.forget();
            quick.forget();
        }
        removeProfile(kind);
        message = "已删除" + kind.title + "特征。";
    }
}
