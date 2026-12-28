package org.shengjing.phone;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;

public final class SoundLearningActivity extends PhoneScreen {
    private final Button[] learn = new Button[Kind.values().length];
    private final Button[] forget = new Button[Kind.values().length];
    private final Button[] check = new Button[Kind.values().length];
    private TextView progress, intro, checkNote, heading;
    private boolean wasBusy, wasCapturing;
    private Button melody;
    private LinearLayout quickTools, lessons;
    private TextView quickHelp;
    private Button quickStart, quickVerify, quickSave, quickRecheck, quickForget, quickUndo;
    private AlertDialog quickDialog;
    private Button undo;
    private Button addPosition,forgetPosition;
    private TextView positionHelp;
    private Button listen, cancel, save, alarmCheck, pauseBell, finishAlarm;
    private TextView alarmNote, ignoreNote, guidance, verdict;
    private Button trySound, tryAlarm, confirmClock, strictKnock;
    private TextView knockNote;
    private final Button[] redo = new Button[HomeSounds.EXAMPLES];
    private LinearLayout ignoreTools;
    private Button startIgnore, retryIgnore, finishIgnore, saveIgnore, forgetIgnore;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        heading = heading(layout, "学习家里的声音", 28);
        LinearLayout task = card();
        progress = text(task, "", 20);
        progress.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        verdict = text(task, "", 19);
        verdict.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        guidance = text(task, "", 17);
        quickVerify=button(task,"再按一次试认 · 4 秒",this::quickLearn);
        primary(quickVerify);
        quickSave=button(task,"确认保存快速示例",()->{
            if (quickAvailable() && app.sounds.saveQuick()) app.fieldRound.markChanged();
            refresh();
        });
        primary(quickSave);
        quickRecheck=button(task,"换个位置再核对 · 4 秒",this::quickLearn);
        quickUndo=button(task,"撤销快速学习（仅限本页）",()->confirmQuickChange(true));
        undo = button(task,"恢复上一次示例",()->{
            Kind old=app.sounds.undoKind();
            if(old==null)return;
            new AlertDialog.Builder(this).setTitle("恢复上一次的"+old.title+"示例？")
                    .setMessage(old==Kind.DOORBELL ? "本次门铃示例会被覆盖，原有的门铃门槛和干扰声一并恢复。旋律和暂停设置不变。"
                            : "本次示例会被覆盖。恢复后请再核对一次。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("恢复",(dialog,which)->{
                        if(!app.sounds.restorePrevious(old))
                            android.widget.Toast.makeText(this,"之前的示例已不可用",android.widget.Toast.LENGTH_SHORT).show();
                        else app.fieldRound.markChanged();
                        refresh();
                    }).show();
        });
        trySound = button(task, "保存前试认 · 4 秒", () -> trial(false));
        primary(trySound);
        tryAlarm = button(task, "试放闹钟 · 8 秒", () -> trial(true));
        confirmClock = button(task, "我看到另一台设备的闹钟响了", () -> {
            if (canLearn()) app.sounds.confirmClockOnScreen(SystemClock.elapsedRealtime());
            refresh();
        });
        save = button(task, "保存这三次示例", () -> {
            if (!canLearn() || !app.sounds.canSave()) return;
            app.sounds.save();
            app.fieldRound.markChanged();
            refresh();
        });
        for (int i=0; i<redo.length; i++) {
            int index = i;
            redo[i] = button(task, "重录第 " + (i+1) + " 次", () ->
                    new AlertDialog.Builder(this).setTitle("重录第 " + (index+1) + " 次？")
                            .setMessage("仅移除这次示例。补录后请重新试认，已保存的档案不会改变。")
                            .setNegativeButton("取消",null)
                            .setPositiveButton("重录",(dialog,which) -> {
                                app.sounds.redo(index);
                                refresh();
                            }).show());
        }
        finishAlarm = button(task, "闹钟响完了，查看结果", () -> {
            app.sounds.finishAlarmCheck(SystemClock.elapsedRealtime());
            refresh();
        });
        primary(finishAlarm);
        finishIgnore = button(task, "声音停了，完成本次采集", () -> {
            app.sounds.finishIgnore(SystemClock.elapsedRealtime());
            refresh();
        });
        primary(finishIgnore);
        retryIgnore = button(task, "再次采集干扰声", this::beginIgnore);
        primary(retryIgnore);
        saveIgnore = button(task, "确认保存干扰声", () -> {
            app.sounds.saveIgnore();
            app.fieldRound.markChanged();
            refresh();
        });
        primary(saveIgnore);
        cancel = button(task, "放弃本次学习", () -> { app.sounds.cancel(); refresh(); });
        listen = button(task, "开始监听", this::toggleListening);
        primary(listen);
        checkNote = text(task, "核对只比较这一次与已存声音的相似性，不会改动示例。日常提醒仍按设置发送，手表是否收到请在腕上确认。", 16);
        quickTools=card();
        AssistantUi.labelled(this,heading(quickTools,"门铃快速学习",21),R.drawable.ic_bell);
        quickHelp=text(quickTools,"",17);
        quickStart=button(quickTools,"采集一次门铃 · 4 秒",this::quickLearn);
        primary(quickStart);
        quickForget=button(quickTools,"删除快速示例",()->confirmQuickChange(false));
        melody = button(quickTools,"学习门铃旋律",() -> go(MelodyLearningActivity.class));
        linkStyle(melody,R.drawable.ic_sound);

        intro = text(layout, "普通学习 · 每种声音采集三次，每次 4 秒。", 17);
        lessons = card();
        // The list owns its separators so hiding a lesson also removes its divider.
        GradientDrawable line = new GradientDrawable();
        line.setColor(divider());
        line.setSize(1, Math.max(1,dp(1)/2));
        lessons.setDividerDrawable(line);
        lessons.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        lessons.setPadding(lessons.getPaddingLeft(),dp(4),lessons.getPaddingRight(),dp(4));
        ColorStateList rowColors = new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled},{}},new int[]{muted,INK});
        for (Kind kind : Kind.values()) {
            LinearLayout group = new LinearLayout(this);
            group.setOrientation(LinearLayout.VERTICAL);
            lessons.addView(group,new LinearLayout.LayoutParams(-1,-2));
            int index = kind.ordinal();
            check[index] = button(group, "核对" + kind.title + " · 4 秒", () -> {
                if (canLearn()) {
                    app.sounds.beginCheck(kind, SystemClock.elapsedRealtime());
                }
                refresh();
            });
            primary(check[index]);
            if (kind == Kind.KNOCK) {
                knockNote = text(group, "", 17);
                strictKnock = button(group,"启用严格核对",() -> {
                    app.sounds.setStrictKnock(!app.sounds.strictKnock());
                    app.fieldRound.markChanged();
                    refresh();
                });
            }
            if (kind == Kind.DOORBELL) {
                positionHelp=text(group,"",17);
                addPosition=button(group,"补学第二个位置",()->{
                    if (canLearn()) app.sounds.beginPosition(SystemClock.elapsedRealtime());
                    refresh();
                });
                forgetPosition=button(group,"移除第二个位置",()->new AlertDialog.Builder(this)
                    .setTitle("移除第二个位置？").setMessage("保留原门铃、旋律和干扰声。")
                    .setNegativeButton("取消",null).setPositiveButton("移除",(d,i)->{
                        app.sounds.forgetPosition();app.fieldRound.markChanged();refresh();
                    }).show());
                alarmNote = text(group, "", 17);
                alarmCheck = button(group, "用闹钟排查误认", () -> {
                    if (canLearn()) {
                        app.sounds.beginAlarmCheck(SystemClock.elapsedRealtime());
                    }
                    refresh();
                });
                pauseBell = button(group, "暂停个人门铃", () -> {
                    app.sounds.setBellPaused(!app.sounds.bellPaused());
                    app.sounds.melody.restart(SystemClock.elapsedRealtime());
                    app.fieldRound.markChanged();
                    refresh();
                });
            }
            learn[index] = button(group, kind.title, () -> {
                if (canLearn()) {
                    app.sounds.begin(kind, SystemClock.elapsedRealtime());
                }
                refresh();
            });
            int icon=switch(kind){
                case KNOCK -> R.drawable.ic_door;
                case DOORBELL -> R.drawable.ic_bell;
                case ALARM -> R.drawable.ic_helper_clock;
            };
            AssistantUi.row(this,learn[index],icon,false);
            learn[index].setTextColor(rowColors);
            forget[index] = button(group, "删除已保存的" + kind.title, () ->
                    new AlertDialog.Builder(this).setTitle("删除" + kind.title + "特征？")
                        .setMessage(kind == Kind.DOORBELL
                                ? "会同时删除门铃的两个位置、快速示例、旋律和干扰声。通用识别不变。"
                                : "删除后仍可使用通用识别。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (dialog, which) -> {
                            app.sounds.forget(kind);
                            app.fieldRound.markChanged();
                            refresh();
                        }).show());
            if (kind == Kind.DOORBELL) {
                ignoreTools = card();
                heading(ignoreTools, "有声音被当成门铃？", 21);
                ignoreNote = text(ignoreTools, "", 17);
                startIgnore = button(ignoreTools, "学习干扰声", this::beginIgnore);
                forgetIgnore = button(ignoreTools, "删除干扰声", () ->
                        new AlertDialog.Builder(this).setTitle("删除干扰声？")
                            .setMessage("门铃示例和暂停状态都会保留。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", (dialog, which) -> {
                                app.sounds.forgetIgnore();
                                app.fieldRound.markChanged();
                                refresh();
                            }).show());
            }
        }
        LinearLayout safety = card();
        heading(safety, "采集和保存", 21);
        text(safety, "请避开谈话和其他响声。学习期间照常监听。离开页面会放弃未保存的示例，点“停止监听”可关闭麦克风。", 17);
        text(safety, "仅在本机保存声音特征和匹配门槛。快速示例含两个音调、相对时间和音色特征。可随时删除，不保存录音。", 17);
        text(safety, "相似的敲桌声或手机铃声也可能触发提醒。误认时，可暂停个人门铃、删除示例或重新学习。",17);
        button(layout, "返回首页", this::finish);
    }

    private boolean canLearn() {
        return app.listening && app.featuresAvailable && !app.blankInput
                && !app.stalled(SystemClock.elapsedRealtime());
    }

    private boolean quickMode() {
        return !app.policy.isQuiet() && app.policy.isEnabled(Kind.DOORBELL)
                && app.policy.isTemporal() && app.policy.isEnhanced();
    }

    private boolean quickAvailable() { return canLearn() && quickMode(); }

    private void confirmQuickChange(boolean undoing) {
        PersonalSounds sound=app.sounds;
        PersonalQuickBell quick=sound.quick;
        if (undoing ? !quick.canUndo() : !quick.has()) return;
        int revision=quick.revision();
        String detail=!undoing ? "删除当前快速示例，并清除本页的撤销记录。"
                : quick.restoresProfile() ? "恢复上一次保存的快速示例，移除刚替换的示例。"
                : "移除刚保存的快速示例。";
        quickDialog=new AlertDialog.Builder(this)
                .setTitle(undoing ? "撤销快速学习？" : "删除快速示例？")
                .setMessage(detail+"保留普通门铃、第二个位置、旋律和干扰声。")
                .setNegativeButton("取消",null)
                .setPositiveButton(undoing ? "撤销" : "删除",(dialog,which)->{
                    if (dialog!=quickDialog || isFinishing() || isDestroyed()) return;
                    if (app.sounds==sound && quick.revision()==revision &&
                            (undoing ? sound.undoQuick() : sound.forgetQuick())) app.fieldRound.markChanged();
                    else android.widget.Toast.makeText(this,"示例状态已变化，请重新核对。",android.widget.Toast.LENGTH_SHORT).show();
                    refresh();
                }).show();
        quickDialog.setOnDismissListener(dialog->{ if (dialog==quickDialog) quickDialog=null; });
    }

    private void quickLearn() {
        if (quickAvailable()) app.sounds.beginQuick(SystemClock.elapsedRealtime());
        refresh();
    }

    private void showQuick(PersonalSounds sound, boolean busy) {
        PersonalQuickBell quick=sound.quick;
        quickTools.setVisibility(busy ? View.GONE : View.VISIBLE);
        String detail=quick.has() ? "已保存一个快速示例。重新采集后，确认保存才会替换。"
                : "适合音调清楚、能重复按响的门铃。第一次采集，第二次试认。确认后只在手机上保存特征，不保存录音。";
        if (!quickMode()) detail+="\n请恢复提醒、开启门铃提醒，并在诊断工具中打开居家声音增强和多窗口识别。";
        if (sound.bellPaused()) detail+="\n个人门铃已暂停，保存后也会保持暂停。";
        show(quickHelp,detail);
        quickStart.setEnabled(quickAvailable() && !busy);
        show(quickStart,quick.has()?"重新采集门铃 · 4 秒":"采集一次门铃 · 4 秒");
        quickForget.setVisibility(!busy && quick.has() ? View.VISIBLE : View.GONE);
        quickUndo.setVisibility(!busy && quick.canUndo() ? View.VISIBLE : View.GONE);
        quickVerify.setVisibility(quick.hasDraft() && !sound.capturing() && !quick.canSave() ? View.VISIBLE : View.GONE);
        quickVerify.setEnabled(quickAvailable());
        quickRecheck.setVisibility(quick.canRecheck() ? View.VISIBLE : View.GONE);
        quickRecheck.setEnabled(quickAvailable() && quick.canRecheck());
        quickSave.setVisibility(quick.canSave()?View.VISIBLE:View.GONE);
        quickSave.setEnabled(quickAvailable() && quick.canSave());
        show(quickSave,quick.has()?"确认替换快速示例":"确认保存快速示例");
    }

    private void trial(boolean alarm) {
        if (canLearn())
            app.sounds.beginTrial(SystemClock.elapsedRealtime(),alarm);
        refresh();
    }

    private void showLesson(PersonalSounds sound) {
        boolean review = sound.ready() && !sound.capturing();
        boolean enabled = canLearn();
        boolean bell = sound.selected() == Kind.DOORBELL;
        for (int i=0; i<redo.length; i++)
            redo[i].setVisibility(!sound.capturing() && i < sound.count() ? View.VISIBLE : View.GONE);
        trySound.setVisibility(review ? View.VISIBLE : View.GONE);
        tryAlarm.setVisibility(review && bell ? View.VISIBLE : View.GONE);
        confirmClock.setVisibility(review && sound.confirmableClock() ? View.VISIBLE : View.GONE);
        confirmClock.setEnabled(enabled && sound.confirmableClock());
        trySound.setEnabled(enabled && sound.canTrial());
        tryAlarm.setEnabled(enabled && sound.canTrial());
        guidance.setVisibility(review ? View.VISIBLE : View.GONE);
        verdict.setVisibility(review && !sound.trialReport().isEmpty() ? View.VISIBLE : View.GONE);
        if (review) {
            show(verdict, sound.trialReport());
            String message = sound.needsRetry().isEmpty() ? sound.review() : sound.needsRetry();
            if(sound.addingPosition())message+="\n新位置需通过独立试认和闹钟对照。原位置继续有效。";
            else{
                if (bell) message += "\n也可以让另一台设备响闹钟，检查会不会误认门铃。";
                if (sound.has(sound.selected())) message += "\n确认保存后才替换旧档案。";
                if (bell && sound.hasAlternate())message+="重新保存原门铃会清除第二个位置。";
            }
            show(guidance, message);
        }
        save.setVisibility(sound.canSave() ? View.VISIBLE : View.GONE);
        save.setEnabled(enabled && sound.canSave());
    }

    private void beginIgnore() {
        if (canLearn()) app.sounds.beginIgnore(SystemClock.elapsedRealtime());
        refresh();
    }

    private void showIgnore(PersonalSounds sound, long now, int visibility) {
        ignoreTools.setVisibility(visibility);
        boolean enabled = canLearn();
        startIgnore.setEnabled(enabled);
        show(ignoreNote, sound.hasIgnoredBell()
                ? "已保存一种干扰声。再次保存会替换它，重新保存门铃会清除它。通用识别仍会工作。"
                : "只让干扰声响两次，分开采集。保存后仅影响个人门铃匹配，通用识别和闹钟仍会工作。");
        show(startIgnore, sound.hasIgnoredBell() ? "重新学习干扰声" : "学习干扰声");
        forgetIgnore.setVisibility(sound.hasIgnoredBell() ? View.VISIBLE : View.GONE);
        retryIgnore.setVisibility(sound.teachingIgnore() && !sound.capturing() && !sound.ignoreReady()
                ? View.VISIBLE : View.GONE);
        retryIgnore.setEnabled(enabled);
        show(retryIgnore, "采集干扰声 · 第 " + sound.ignoreStep() + " 次");
        finishIgnore.setVisibility(sound.mayFinishIgnore(now) ? View.VISIBLE : View.GONE);
        saveIgnore.setVisibility(sound.ignoreReady() ? View.VISIBLE : View.GONE);
        show(saveIgnore, sound.hasIgnoredBell() ? "确认替换干扰声" : "确认保存干扰声");
    }

    @Override void refresh() {
        PersonalSounds sound = app.sounds;
        long now = SystemClock.elapsedRealtime();
        sound.finishIfDue(now);
        boolean busy = sound.selected() != null;
        Kind old=sound.undoKind();
        undo.setVisibility(!busy && old!=null ? View.VISIBLE : View.GONE);
        if(old!=null)show(undo,"恢复上一次的"+old.title+"示例（仅限本页）");
        if (busy != wasBusy || wasCapturing != sound.capturing()) {
            wasBusy = busy;
            wasCapturing = sound.capturing();
            // A timed prompt must stay in view even when the start button was below the fold.
            scroller.scrollTo(0, 0);
            revealContent(progress);
        }
        intro.setVisibility(busy ? View.GONE : View.VISIBLE);
        showQuick(sound,busy);
        show(heading, sound.quick.busy() ? "门铃快速学习" : sound.tryingAlarm() ? "新门铃会误认闹钟吗？" : sound.trying() ? "试认新档案"
                : sound.ready() ? "检查三次示例" : sound.teachingIgnore() ? "学习干扰声" : sound.testingAlarm() ? "闹钟会被认成门铃吗？"
                : sound.checking() ? "核对家里的声音" : "学习家里的声音");
        int knockTools = !busy && sound.has(Kind.KNOCK) ? View.VISIBLE : View.GONE;
        boolean canAdd=!busy && sound.has(Kind.DOORBELL);
        addPosition.setVisibility(canAdd ? View.VISIBLE : View.GONE);
        addPosition.setEnabled(canLearn());
        positionHelp.setVisibility(canAdd?View.VISIBLE:View.GONE);
        show(positionHelp,sound.hasAlternate()?"已保存两个位置。可只重学第二个位置。":
                "近门能识别，换到客厅就不行？在常放手机的地方，单独采集同一个门铃三次。");
        show(addPosition,sound.hasAlternate()?"重学第二个位置":"补学第二个位置");
        forgetPosition.setVisibility(canAdd && sound.hasAlternate()?View.VISIBLE:View.GONE);
        strictKnock.setVisibility(knockTools);
        knockNote.setVisibility(knockTools);
        show(strictKnock,sound.strictKnock() ? "恢复普通核对" : "启用严格核对");
        show(knockNote,sound.strictKnock()
                ? "严格核对中。隔门或轻敲可能更难匹配。只影响个人敲门，通用提醒不变。"
                : "若关门声等经常匹配个人敲门，可试用严格核对。也可能漏掉较远的轻敲。");
        melody.setVisibility(busy ? View.GONE : View.VISIBLE);
        show(melody,sound.melody.has() ? "我家的门铃旋律 · 已保存" : "学习门铃旋律 · 试验");
        int tools = !busy && sound.hasBell() ? View.VISIBLE : View.GONE;
        showIgnore(sound, now, sound.has(Kind.DOORBELL) ? tools : View.GONE);
        alarmNote.setVisibility(tools);
        alarmCheck.setVisibility(tools);
        alarmCheck.setEnabled(canLearn() && !busy && (!sound.quick.has() || quickMode()));
        pauseBell.setVisibility(tools);
        finishAlarm.setVisibility(sound.mayFinishAlarmCheck(now) ? View.VISIBLE : View.GONE);
        show(pauseBell, sound.bellPaused() ? "恢复个人门铃" : "暂停个人门铃");
        show(alarmNote, (sound.bellPaused() ? "个人门铃已暂停，仍可核对。" : "")
                + "可用另一台设备的闹钟试试是否会匹配个人门铃。暂停会保留示例，通用识别不变。");
        checkNote.setVisibility(sound.checking() || (!busy && sound.active()) ? View.VISIBLE : View.GONE);
        show(cancel, sound.checking() ? "取消核对" : "放弃本次学习");
        String prompt = sound.message();
        if (!app.listening) prompt = "请先开启本机监听。";
        else if (app.blankInput) prompt = "收到的是空白音频，请检查麦克风后重试。";
        else if (app.stalled(now)) prompt = "声音输入中断，请恢复收音后重试。";
        else if (!app.featuresAvailable) prompt = app.sessionReport.windows == 0
                ? "正在准备声音学习…" : "当前只能使用基础识别。请停止监听后重新开启。";
        else if (sound.trying()) {
            prompt += "\n剩余 " + sound.secondsLeft(now) + " 秒 · 未改变日常提醒";
        } else if (sound.teachingIgnore()) {
            if (sound.capturing()) prompt = "第 " + sound.ignoreStep() + " 次，共 2 次\n" + prompt
                    + (sound.mayFinishIgnore(now) ? "\n剩余 " : "\n4 秒后可结束，剩余 ")
                    + sound.secondsLeft(now) + " 秒";
        } else if (sound.testingAlarm()) {
            prompt = "请只让另一台设备的闹钟响起。等铃声完全停下，8 秒后可查看结果。\n剩余 " + sound.secondsLeft(now) + " 秒";
        } else if (sound.checking()) {
            prompt = "请让" + sound.selected().title + "响起一次\n剩余 " + sound.secondsLeft(now) + " 秒";
        } else if (sound.quick.busy()) {
            if (!quickMode()) prompt="请恢复门铃提醒、居家声音增强和多窗口识别。";
            else if (sound.capturing()) {
                if (sound.quick.detected()) prompt="已捕捉到铃音，请等倒计时结束。";
                prompt+="\n剩余 " + sound.secondsLeft(now) + " 秒";
            }
        } else if (sound.selected() != null) {
            if (sound.detected()) prompt = "已捕捉到候选声音，请等倒计时结束。";
            prompt = (sound.addingPosition()?"门铃 · 第二位置":sound.selected().title) + " · 已完成 " + sound.count() + " / " + HomeSounds.EXAMPLES + "\n" + prompt;
            if (sound.capturing()) prompt += "（剩余 " + sound.secondsLeft(now) + " 秒）";
        } else if (prompt.isEmpty()) prompt = "请选择要学习的声音。";
        show(progress, prompt);
        // Once the microphone is running, recording or verifying is the main action.
        String actionLabel=app.listening ? "停止监听" : "开始监听";
        if(!actionLabel.contentEquals(listen.getText())){
            prominence(listen,!app.listening);
            show(listen,actionLabel);
        }
        cancel.setVisibility(sound.selected() == null ? View.GONE : View.VISIBLE);
        show(save, sound.addingPosition()?"保留原位置并保存第二个位置":sound.selected() == Kind.DOORBELL && sound.hasIgnoredBell()
                ? "保存门铃并清除旧干扰声" : "保存这三次示例");
        showLesson(sound);
        boolean hasLesson = false;
        for (Kind kind : Kind.values()) {
            Button action = learn[kind.ordinal()];
            boolean chosen = sound.selected() == kind;
            boolean visible = !busy || (chosen && !sound.checking() && !sound.teachingIgnore() && !sound.quick.busy());
            Button verify = check[kind.ordinal()];
            boolean canCheck=sound.has(kind) || (kind==Kind.DOORBELL && sound.quick.has());
            verify.setVisibility(!busy && canCheck ? View.VISIBLE : View.GONE);
            verify.setEnabled(canLearn() && !busy && (kind!=Kind.DOORBELL || !sound.quick.has() || quickMode()));
            action.setVisibility(visible && !sound.ready() ? View.VISIBLE : View.GONE);
            hasLesson |= action.getVisibility() == View.VISIBLE;
            action.setEnabled(canLearn() && !sound.capturing());
            show(action, chosen ? "采集" + kind.title + " · 第 " + (sound.count() + 1) + " 次"
                    : (sound.has(kind) ? "重新学习" : "学习") + kind.title);
            forget[kind.ordinal()].setVisibility(sound.has(kind) && sound.selected() == null ? View.VISIBLE : View.GONE);
            ((View) action.getParent()).setVisibility(action.getVisibility());
        }
        lessons.setVisibility(hasLesson ? View.VISIBLE : View.GONE);
    }

    @Override protected void onPause() {
        if (quickDialog!=null) {
            quickDialog.dismiss();
            quickDialog=null;
        }
        app.sounds.discardUndo();
        app.sounds.cancel();
        super.onPause();
    }
}
