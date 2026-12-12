package org.shengjing.phone;

import android.app.AlertDialog;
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
    private Button listen, cancel, save, alarmCheck, pauseBell, finishAlarm;
    private TextView alarmNote;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        heading = heading(layout, "学习家里的声音", 28);
        intro = text(layout, "分三次让同一种声音响起，每次 4 秒。保存后可以再响一次，核对声境能否认出它。", 18);
        LinearLayout task = card();
        progress = text(task, "", 20);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        save = button(task, "保存这三次示例", () -> {
            app.sounds.save();
            app.fieldRound.markChanged();
            refresh();
        });
        primary(save);
        finishAlarm = button(task, "闹钟响完了，查看结果", () -> {
            app.sounds.finishAlarmCheck(SystemClock.elapsedRealtime());
            refresh();
        });
        primary(finishAlarm);
        cancel = button(task, "放弃本次学习", () -> { app.sounds.cancel(); refresh(); });
        listen = button(task, "开始监听", this::toggleListening);
        checkNote = text(task, "核对只比较这一次与已存声音的相似性，不会改动示例。日常提醒仍按设置发送，手表是否收到请在腕上确认。", 16);
        for (Kind kind : Kind.values()) {
            LinearLayout group = card();
            int index = kind.ordinal();
            check[index] = button(group, "核对" + kind.title + " · 4 秒", () -> {
                if (app.listening && app.featuresAvailable) {
                    app.sounds.beginCheck(kind, SystemClock.elapsedRealtime());
                }
                refresh();
            });
            primary(check[index]);
            if (kind == Kind.DOORBELL) {
                alarmNote = text(group, "", 17);
                alarmCheck = button(group, "用闹钟排查误认", () -> {
                    if (app.listening && app.featuresAvailable) {
                        app.sounds.beginAlarmCheck(SystemClock.elapsedRealtime());
                    }
                    refresh();
                });
                pauseBell = button(group, "暂停个人门铃", () -> {
                    app.sounds.setBellPaused(!app.sounds.bellPaused());
                    app.fieldRound.markChanged();
                    refresh();
                });
            }
            learn[index] = button(group, kind.title, () -> {
                if (app.listening && app.featuresAvailable) {
                    app.sounds.begin(kind, SystemClock.elapsedRealtime());
                }
                refresh();
            });
            learn[index].setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_sound, 0, 0, 0);
            learn[index].setCompoundDrawablePadding(dp(8));
            forget[index] = button(group, "删除已保存的" + kind.title, () ->
                    new AlertDialog.Builder(this).setTitle("删除" + kind.title + "特征？")
                        .setMessage("删除后仍可使用通用识别。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (dialog, which) -> {
                            app.sounds.forget(kind);
                            app.fieldRound.markChanged();
                            refresh();
                        }).show());
        }
        LinearLayout safety = card();
        heading(safety, "采集和保存", 21);
        text(safety, "请避开谈话和其他响声。学习期间照常监听。离开页面会放弃未保存的示例，点“停止监听”可关闭麦克风。", 17);
        text(safety, "仅在本机保存平均声音特征，可随时删除。相似的敲桌声也可能触发提醒，误报增多时可以删除或重新学习。", 17);
        button(layout, "返回首页", this::finish);
    }

    @Override void refresh() {
        PersonalSounds sound = app.sounds;
        long now = SystemClock.elapsedRealtime();
        sound.finishIfDue(now);
        boolean busy = sound.selected() != null;
        if (busy != wasBusy || wasCapturing != sound.capturing()) {
            wasBusy = busy;
            wasCapturing = sound.capturing();
            // A timed prompt must stay in view even when the start button was below the fold.
            scroller.scrollTo(0, 0);
        }
        intro.setVisibility(busy ? View.GONE : View.VISIBLE);
        show(heading, sound.testingAlarm() ? "闹钟会被认成门铃吗？"
                : sound.checking() ? "核对家里的声音" : "学习家里的声音");
        int tools = !busy && sound.has(Kind.DOORBELL) ? View.VISIBLE : View.GONE;
        alarmNote.setVisibility(tools);
        alarmCheck.setVisibility(tools);
        alarmCheck.setEnabled(app.listening && app.featuresAvailable && !busy);
        alarmCheck.setAlpha(alarmCheck.isEnabled() ? 1f : .60f);
        pauseBell.setVisibility(tools);
        finishAlarm.setVisibility(sound.mayFinishAlarmCheck(now) ? View.VISIBLE : View.GONE);
        show(pauseBell, sound.bellPaused() ? "恢复个人门铃" : "暂停个人门铃");
        show(alarmNote, (sound.bellPaused() ? "个人门铃已暂停，仍可核对。" : "")
                + "可用另一台设备的闹钟试试是否会匹配个人门铃。暂停会保留示例，通用识别不变。");
        checkNote.setVisibility(sound.checking() || (!busy && sound.active()) ? View.VISIBLE : View.GONE);
        show(cancel, sound.checking() ? "取消核对" : "放弃本次学习");
        String prompt = sound.message();
        if (!app.listening) prompt = "请先开启本机监听。";
        else if (!app.featuresAvailable) prompt = app.sessionReport.windows == 0
                ? "正在准备声音学习…" : "当前只能使用基础识别。请停止监听后重新开启。";
        else if (sound.testingAlarm()) {
            prompt = "请只让另一台设备的闹钟响起。等铃声完全停下，8 秒后可查看结果。\n剩余 " + sound.secondsLeft(now) + " 秒";
        } else if (sound.checking()) {
            prompt = "请让" + sound.selected().title + "响起一次\n剩余 " + sound.secondsLeft(now) + " 秒";
        } else if (sound.selected() != null) {
            prompt = sound.selected().title + " · 已完成 " + sound.count() + " / " + HomeSounds.EXAMPLES + "\n" + prompt;
            if (sound.capturing()) prompt += "（剩余 " + sound.secondsLeft(now) + " 秒）";
        } else if (prompt.isEmpty()) prompt = "请选择要学习的声音。";
        show(progress, prompt);
        show(listen, app.listening ? "停止监听" : "开始监听");
        cancel.setVisibility(sound.selected() == null ? View.GONE : View.VISIBLE);
        save.setVisibility(sound.ready() ? View.VISIBLE : View.GONE);
        for (Kind kind : Kind.values()) {
            Button action = learn[kind.ordinal()];
            boolean chosen = sound.selected() == kind;
            boolean visible = !busy || (chosen && !sound.checking());
            Button verify = check[kind.ordinal()];
            verify.setVisibility(!busy && sound.has(kind) ? View.VISIBLE : View.GONE);
            verify.setEnabled(app.featuresAvailable && app.listening && !busy);
            verify.setAlpha(verify.isEnabled() ? 1f : .60f);
            action.setVisibility(visible && !sound.ready() ? View.VISIBLE : View.GONE);
            action.setEnabled(app.featuresAvailable && app.listening && !sound.capturing());
            action.setAlpha(action.isEnabled() ? 1f : .60f);
            show(action, chosen ? "采集" + kind.title + " · 第 " + (sound.count() + 1) + " 次"
                    : (sound.has(kind) ? "重新学习" : "学习") + kind.title);
            forget[kind.ordinal()].setVisibility(sound.has(kind) && sound.selected() == null ? View.VISIBLE : View.GONE);
            ((View) action.getParent()).setVisibility(visible && !sound.ready() ? View.VISIBLE : View.GONE);
        }
    }

    @Override protected void onPause() {
        app.sounds.cancel();
        super.onPause();
    }
}
