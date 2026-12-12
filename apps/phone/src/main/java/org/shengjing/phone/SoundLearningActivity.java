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
    private TextView progress;
    private Button listen, cancel, save;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        heading(layout, "学习家里的声音", 28);
        text(layout, "选一种声音，分三次让它响起。每次有 4 秒，请尽量避开谈话和其他响声。", 19);
        text(layout, "学习期间照常提醒。离开页面会放弃未保存的示例，监听仍会继续。点“停止监听”可关闭麦克风。", 17);
        text(layout, "保存时仅在本机保留平均声音特征，可随时删除。", 17);
        text(layout, "相似的敲桌声也可能触发提醒。若误报增多，请删除或重新学习。", 17);
        LinearLayout task = card();
        progress = text(task, "", 20);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        listen = button(task, "开始监听", this::toggleListening);
        save = button(task, "保存这三次示例", () -> {
            app.sounds.save();
            app.fieldRound.markChanged();
            refresh();
        });
        primary(save);
        cancel = button(task, "放弃本次学习", () -> { app.sounds.cancel(); refresh(); });
        for (Kind kind : Kind.values()) {
            LinearLayout group = card();
            int index = kind.ordinal();
            learn[index] = button(group, kind.title, () -> {
                if (app.listening && app.featuresAvailable) {
                    app.sounds.begin(kind, SystemClock.elapsedRealtime());
                }
                refresh();
            });
            primary(learn[index]);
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
        button(layout, "返回首页", this::finish);
    }

    @Override void refresh() {
        PersonalSounds sound = app.sounds;
        long now = SystemClock.elapsedRealtime();
        sound.finishIfDue(now);
        String prompt = sound.message();
        if (!app.listening) prompt = "请先开启本机监听。";
        else if (!app.featuresAvailable) prompt = app.sessionReport.windows == 0
                ? "正在准备声音学习…" : "当前只能使用基础识别。请停止监听后重新开启。";
        else if (sound.selected() != null) {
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
            boolean visible = sound.selected() == null || chosen;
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
