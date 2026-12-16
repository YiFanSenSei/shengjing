package org.shengjing.phone;

import android.app.AlertDialog;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.shengjing.core.Policy.Kind;

public final class MelodyLearningActivity extends PhoneScreen {
    private PersonalMelody melody;
    private TextView stage, description, prompt, settings, shape, review;
    private Button listen, learn, verify, alarm, confirmClock, save, undo, pause, forget, cancel;
    private final Button[] redo = new Button[3];
    private boolean wasCapturing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        melody = app.sounds.melody;
        heading(layout,"我家的门铃旋律",28);
        description = text(layout,"适合会变调或几个音叠在一起的门铃。即使普通学习没认出，也可以在这里试试。",18);
        LinearLayout task = card();
        stage = heading(task,"",22);
        shape = text(task,"",19);
        prompt = text(task,"",18);
        prompt.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        review = text(task,"",18);
        listen = button(task,"开始监听",this::toggleListening);
        learn = button(task,"开始",() -> begin(false));
        primary(learn);
        verify = button(task,"再响一次试认",() -> begin(true));
        alarm = button(task,"单独试放闹钟 · 8 秒",() -> {
            if (issue().isEmpty() && app.sounds.selected() == null)
                melody.beginAlarm(SystemClock.elapsedRealtime());
            refresh();
        });
        confirmClock = button(task,"我看到另一台设备的闹钟响了",() -> {
            if (issue().isEmpty() && app.sounds.selected() == null)
                melody.confirmClockOnScreen(SystemClock.elapsedRealtime());
            refresh();
        });
        save = button(task,"保存旋律",() -> {
            if (!melody.canSave() || !issue().isEmpty()) return;
            melody.save(SystemClock.elapsedRealtime());
            changed();
        });
        primary(save);
        undo = button(task,"恢复替换前的旋律",() -> {
            if (melody.undo(SystemClock.elapsedRealtime())) changed();
        });
        for (int i=0; i<3; i++) {
            int index = i;
            redo[i] = button(task,"重录第 " + (i+1) + " 次",() -> {
                melody.redo(index);
                refresh();
            });
        }
        cancel = button(task,"放弃本次学习",() -> { melody.cancel(); refresh(); });
        pause = button(task,"暂停个人门铃",() -> {
            app.sounds.setBellPaused(!app.sounds.bellPaused());
            melody.restart(SystemClock.elapsedRealtime());
            changed();
        });
        forget = button(task,"删除门铃旋律",() -> new AlertDialog.Builder(this)
                .setTitle("删除已保存的旋律？")
                .setMessage("只删除这台手机的门铃旋律。其他声音示例和通用识别会保留。")
                .setNegativeButton("取消",null)
                .setPositiveButton("删除",(dialog,which) -> { app.sounds.forgetMelody(); changed(); }).show());
        settings = text(task,"",16);
        LinearLayout help = card();
        heading(help,"怎么让手机学得更准",20);
        text(help,"分三次按同一个门铃，每次采集 4 秒。尽量让其他设备保持安静。换个位置试认后再保存。",17);
        text(help,"请用另一台设备试放闹钟，核对时只响一种声音。如果手机只检测到音调，请在 1 分钟内对照闹钟画面确认。不确定就重试。相似门铃、来电仍可能匹配。",17);
        text(help,"暂停会同时停用个人门铃示例和旋律，通用识别继续工作。只在本机保存音高和节奏特征，不保存录音。离开页面后，未保存的示例会清除，也不能再撤销替换。",16);
        button(layout,"返回声音学习",this::finish);
    }

    private void changed() {
        app.fieldRound.markChanged();
        refresh();
    }

    private String issue() {
        if (app.policy.isQuiet()) return "请先在偏好设置中恢复声音提醒。";
        if (!app.policy.isEnabled(Kind.DOORBELL)) return "请先在偏好设置中打开门铃提醒。";
        if (!app.policy.isTemporal() || !app.policy.isEnhanced())
            return "请在诊断与测试工具中同时开启居家声音增强和多窗口识别。";
        if (!app.listening) return "请先开启本机监听。";
        if (app.blankInput) return "收到的是空白音频，请检查麦克风后重试。";
        if (app.stalled(SystemClock.elapsedRealtime())) return "声音输入中断，请恢复收音后重试。";
        if (!app.featuresAvailable) return "尚未收到音调数据。请等几秒，或重新开启监听。";
        return "";
    }

    private void begin(boolean verify) {
        if (issue().isEmpty() && app.sounds.selected() == null)
            melody.begin(SystemClock.elapsedRealtime(),verify);
        refresh();
    }

    private static void visible(View v, boolean shown) {
        v.setVisibility(shown ? View.VISIBLE : View.GONE);
    }

    @Override void refresh() {
        long now = SystemClock.elapsedRealtime();
        melody.finishIfDue(now);
        boolean recording = melody.capturing(), draft = melody.busy(), saved = melody.has();
        if (recording != wasCapturing) {
            scroller.scrollTo(0,0);
            wasCapturing = recording;
            revealContent(stage);
        }
        String issue = issue();
        boolean ok = issue.isEmpty();
        visible(description,!draft && !saved);
        show(stage, recording ? (melody.checkingAlarm() ? "正在排查闹钟" :
                melody.testing() ? "正在试认" : "第 " + (melody.count()+1) + " 次")
                + " · 剩余 " + melody.secondsLeft(now) + " 秒"
                : melody.needsRoomCheck() ? "伴音较弱 · 仅供试认"
                : melody.ready() ? "已学到旋律 · 尚未保存"
                : !draft && saved ? "已保存门铃旋律" : "已采集 " + melody.count() + " / 3 次");
        visible(shape,!recording && (melody.ready() || !draft && saved));
        show(shape,melody.shape());
        String message = melody.message();
        if (message.isEmpty()) message = saved ? "可以换个位置按门铃，核对保存的旋律。"
                : "手机放在平时的位置。点下方按钮，随后按一次门铃。";
        show(prompt, ok ? message : (melody.message().isEmpty() ? "" : message+"\n") + issue);
        visible(review,!recording && melody.ready());
        show(review,melody.review());
        visible(listen,!recording && (!app.listening || !draft));
        show(listen,app.listening ? "停止监听" : "开始监听");
        visible(learn,!recording && melody.count()<3);
        show(learn, (saved && !draft ? "重新学习" : "采集第 " + (melody.count()+1) + " 次") + " · 4 秒");
        learn.setEnabled(ok);
        visible(verify,!recording && (melody.ready() || saved && !draft));
        verify.setEnabled(ok);
        show(verify,melody.needsRoomCheck() ? "换个位置试认 · 4 秒" :
                melody.ready() ? "保存前试认 · 4 秒" : "核对已存旋律 · 4 秒");
        visible(alarm,!recording && (melody.ready() || saved && !draft));
        alarm.setEnabled(ok);
        visible(confirmClock,melody.confirmable());
        confirmClock.setEnabled(ok && melody.confirmable());
        visible(save,melody.canSave());
        save.setEnabled(ok && melody.canSave());
        show(save,saved ? "替换已保存的旋律" : "保存这段旋律");
        visible(undo,melody.canUndo());
        for (int i=0; i<3; i++) visible(redo[i],!recording && i<melody.count());
        visible(cancel,draft);
        show(cancel,melody.testing() ? "取消试认和本次草稿" :
                melody.needsRoomCheck() && !recording ? "结束试认，重新采集" : "放弃本次学习");
        visible(pause,saved && !draft);
        show(pause,app.sounds.bellPaused() ? "恢复个人门铃" : "暂停个人门铃");
        visible(forget,saved && !draft);
        visible(settings,saved || app.sounds.bellPaused());
        show(settings,app.sounds.bellPaused() ? "个人门铃已暂停。仍可试认，保存后也会保持暂停。"
                : "学习和试认期间，原有提醒照常工作。");
    }

    @Override protected void onPause() {
        melody.cancel();
        super.onPause();
    }
}
