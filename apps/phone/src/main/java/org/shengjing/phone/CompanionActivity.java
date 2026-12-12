package org.shengjing.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Both sides choose the other already-paired device for this listening session only. */
public final class CompanionActivity extends PhoneScreen {
    private static final int RECEIVE_PERMISSION = 41;
    private static final int SEND_PERMISSION = 42;
    private TextView state, detail;
    private Switch receipts;
    private Button receive, send, disconnect;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        heading(layout, "连接辅助设备", 28);
        text(layout, "可选试验。把另一台装有声境的平板或手机放在门边，辅助判断较弱的声音。", 18);
        LinearLayout controls = card();
        state = text(controls, "", 20);
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        detail = text(controls, "", 18);
        receipts = toggle(controls, "本次接收时，将「已看到」回执发给辅助设备", false, (button, on) -> {});
        receipts.setSaveEnabled(false);
        text(controls, "回执默认关闭。开启后，双方同时识别到的真实提醒，在 30 秒内手动点「已看到」时，会发送声音类别和本次连接中的窗口序号。对方仅展示回执。", 16);
        receive = button(controls, "在本机接收辅助", () -> choose(false));
        primary(receive);
        send = button(controls, "从本机发送分数", () -> choose(true));
        disconnect = button(controls, "断开辅助连接", () -> {
            app.companion.stop();
            app.fieldRound.markChanged();
            refresh();
        });
        LinearLayout help = card();
        heading(help, "首次连接", 21);
        text(help, "两台设备使用同一版本的声境，先在系统蓝牙设置里配对。两端都开始监听并开启需要关注的声音。", 17);
        button(help, "打开蓝牙设置", this::openBluetooth);
        text(help, "先在随身手机上点接收，选择门边设备。再于一分钟内在门边设备上点发送，选择随身手机。", 17);
        text(help, "本次连接通过加密蓝牙传递敲门、门铃和闹钟的分数及数据新鲜度。禁用类别发送零分。原始录音留在各自设备的临时内存中。", 17);
        text(help, "识别分数表示声音与模型类别的相似程度。分数高低会受麦克风和附近噪声影响，无法据此判断方向、远近或具体房间。", 17);
        text(help, "两台设备各自执行本地提醒。任一端断开、停止监听或暂停提醒后，辅助连接会结束。", 17);
        button(layout, "返回首页", this::finish);
    }

    @Override void refresh() {
        boolean active = app.companion.active();
        boolean ready = app.listening && !app.policy.isQuiet();
        String message = app.companion.status();
        if (!ready) message = "请先回到首页，开始监听并恢复声音提醒。";
        show(state, message);
        String evidence = active && ready ? app.companion.detail() : "";
        show(detail, evidence);
        detail.setVisibility(evidence.isEmpty() ? View.GONE : View.VISIBLE);
        receipts.setVisibility(active ? View.GONE : View.VISIBLE);
        if (active || !ready) receipts.setChecked(false);
        receipts.setEnabled(ready);
        receive.setVisibility(active ? View.GONE : View.VISIBLE);
        send.setVisibility(active ? View.GONE : View.VISIBLE);
        disconnect.setVisibility(active ? View.VISIBLE : View.GONE);
        receive.setEnabled(ready);
        send.setEnabled(ready);
        receive.setAlpha(ready ? 1f : .55f);
        send.setAlpha(ready ? 1f : .55f);
    }

    private void openBluetooth() {
        try {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (ActivityNotFoundException unsupported) {
            message("请从系统设置找到蓝牙。");
        }
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @SuppressLint("MissingPermission")
    private void choose(boolean sending) {
        if (Build.VERSION.SDK_INT >= 31 && !CompanionLink.permitted(this)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},
                    sending ? SEND_PERMISSION : RECEIVE_PERMISSION);
            return;
        }
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        try {
            if (adapter == null || !adapter.isEnabled()) {
                message("请确认这台设备支持蓝牙并已打开蓝牙。");
                return;
            }
            List<BluetoothDevice> peers = new ArrayList<>(adapter.getBondedDevices());
            if (peers.isEmpty()) {
                message("请先在系统蓝牙设置里配对两台设备。");
                return;
            }
            String[] labels = new String[peers.size()];
            for (int i = 0; i < peers.size(); i++) {
                BluetoothDevice peer = peers.get(i);
                String name = peer.getName();
                String address = peer.getAddress();
                labels[i] = (name == null ? "已配对设备" : name) + " · " + address.substring(address.length() - 5);
            }
            new AlertDialog.Builder(this)
                    .setTitle(sending ? "选择要发送到的手机" : "选择提供分数的辅助设备")
                    .setItems(labels, (dialog, index) -> {
                        app.companion.start(app, adapter, peers.get(index), sending, receipts.isChecked());
                        receipts.setChecked(false);
                        if (app.companion.active()) app.fieldRound.markChanged();
                        refresh();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } catch (SecurityException permissionLost) {
            message("请在应用设置中允许声境连接附近设备。");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != RECEIVE_PERMISSION && code != SEND_PERMISSION) return;
        if (!CompanionLink.permitted(this)) {
            message("连接辅助设备需要附近设备权限，可在应用设置中开启。");
        } else if (app.listening && !app.policy.isQuiet() && !app.companion.active()) {
            choose(code == SEND_PERMISSION);
        }
    }
}
