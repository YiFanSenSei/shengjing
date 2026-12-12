package org.shengjing.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Explicit, single-session RFCOMM connection. The receiver polls so neither side queues audio frames. */
final class CompanionLink {
    private static final UUID SERVICE = UUID.fromString("b050aa72-b94e-4ad9-a95e-ca56846bdc66");
    private static final int REQUEST = 0x534a3201;
    private static final int REPLY = 0x534a3202;
    private static final int NO_SAMPLE = 0xffff;
    private static final int MAX_AGE_MS = 500;
    private static final int CONNECT_MS = 60000;
    private static final int IDLE_MS = 3000;
    private volatile Session current;
    private volatile String idleStatus = "未连接，仅使用本机声音。";

    static boolean permitted(Context context) {
        return Build.VERSION.SDK_INT < 31 ||
                context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    boolean active() { return current != null; }

    String status() {
        Session session = current;
        return session == null ? idleStatus : session.status;
    }

    synchronized void start(App app, BluetoothAdapter adapter, BluetoothDevice peer, boolean sending) {
        if (current != null || !app.listening || app.policy.isQuiet() || !permitted(app)) return;
        Session session = new Session(app, adapter, peer, sending);
        current = session;
        session.start();
    }

    synchronized void stop() {
        idleStatus = "已结束辅助连接，仅使用本机声音。";
        current = null;
    }

    /** Main-thread handoff. No Bluetooth operations, waits, or retention of microphone buffers. */
    boolean exchange(long sampleAtMs, float[] scores) {
        Session session = current;
        if (session == null || scores.length != 3) return false;
        long now = SystemClock.elapsedRealtime();
        if (sampleAtMs < 0 || sampleAtMs > now || now - sampleAtMs > MAX_AGE_MS) return false;
        session.lastLocal = now;
        if (session.sending) {
            session.latest.set(new Sample(sampleAtMs, scores.clone()));
        } else {
            Sample remote = session.latest.getAndSet(null);
            if (remote != null && remote.fresh(now)) {
                remote.reinforce(scores);
                return true;
            }
        }
        return false;
    }

    static final class Sample {
        final long at;
        final float[] scores;

        Sample(long at, float[] scores) {
            this.at = at;
            this.scores = scores;
        }

        boolean fresh(long now) { return at >= 0 && now >= at && now - at <= MAX_AGE_MS; }

        // Remote evidence can strengthen only the same class with local support.
        void reinforce(float[] local) {
            for (int i = 0; i < 3; i++) {
                if (local[i] >= .15f && scores[i] >= .65f && scores[i] > local[i] && scores[i] <= 1f) {
                    local[i] += .45f * (scores[i] - local[i]);
                }
            }
        }
    }

    static void writeReply(DataOutputStream out, Sample sample, long now) throws IOException {
        out.writeInt(REPLY);
        if (sample == null || !sample.fresh(now)) {
            out.writeShort(NO_SAMPLE);
        } else {
            out.writeShort((int) (now - sample.at));
            for (float score : sample.scores) {
                out.writeShort(score >= 0 && score <= 1 ? Math.round(score * 1000) : 0);
            }
        }
        out.flush();
    }

    static Sample readReply(DataInputStream in, long requestedAt) throws IOException {
        if (in.readInt() != REPLY) throw new IOException("Incompatible companion");
        int age = in.readUnsignedShort();
        if (age == NO_SAMPLE) return null;
        if (age > MAX_AGE_MS) throw new IOException("Invalid frame age");
        float[] scores = new float[3];
        for (int i = 0; i < scores.length; i++) {
            int score = in.readUnsignedShort();
            if (score > 1000) throw new IOException("Invalid score");
            scores[i] = score / 1000f;
        }
        // Conservative upper bound on age includes the full round trip, without shared clocks.
        return new Sample(requestedAt - age, scores);
    }

    private static void close(Closeable resource) {
        if (resource == null) return;
        try { resource.close(); } catch (IOException | SecurityException ignored) { }
    }

    // Access is checked at start and while connected. Android may revoke it during blocking I/O.
    @SuppressLint("MissingPermission")
    private final class Session implements Runnable {
        final App app;
        final BluetoothAdapter adapter;
        final BluetoothDevice peer;
        final boolean sending;
        final AtomicReference<Sample> latest = new AtomicReference<>();
        final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        volatile String status;
        volatile long deadline = SystemClock.elapsedRealtime() + CONNECT_MS;
        volatile long lastLocal = -1;
        volatile BluetoothServerSocket server;
        volatile BluetoothSocket socket;

        Session(App app, BluetoothAdapter adapter, BluetoothDevice peer, boolean sending) {
            this.app = app;
            this.adapter = adapter;
            this.peer = peer;
            this.sending = sending;
            status = sending ? "正在连接接收设备…" : "等待辅助设备连接，请在另一台设备上选择发送。";
        }

        void start() {
            watchdog.scheduleWithFixedDelay(this::checkConnection, 250, 500, TimeUnit.MILLISECONDS);
            new Thread(this, "shengjing-companion").start();
        }

        private void end(String message) {
            synchronized (CompanionLink.this) {
                if (current == this) {
                    idleStatus = message;
                    current = null;
                }
            }
            // Closing RFCOMM from the watchdog also releases blocked accept/connect/read calls.
            close(server);
            close(socket);
        }

        private void checkConnection() {
            try {
                if (current != this || !app.listening || app.policy.isQuiet() ||
                        !permitted(app) || peer.getBondState() != BluetoothDevice.BOND_BONDED) {
                    end("辅助连接已结束，请检查监听、蓝牙授权和配对。");
                } else if (SystemClock.elapsedRealtime() >= deadline) {
                    end("辅助设备超时，已回到本机判断。");
                }
            } catch (RuntimeException unavailable) {
                end("蓝牙不可用，已回到本机判断。");
            }
        }

        private void connect() throws IOException {
            if (peer.getBondState() != BluetoothDevice.BOND_BONDED) throw new IOException("Not paired");
            if (sending) {
                socket = peer.createRfcommSocketToServiceRecord(SERVICE);
                if (current != this) throw new IOException("Cancelled");
                socket.connect();
            } else {
                server = adapter.listenUsingRfcommWithServiceRecord("Shengjing", SERVICE);
                if (current != this) throw new IOException("Cancelled");
                socket = server.accept(CONNECT_MS);
                close(server);
                server = null;
            }
            if (!peer.equals(socket.getRemoteDevice())) throw new IOException("Unexpected peer");
        }

        @Override public void run() {
            try {
                connect();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 12));
                deadline = SystemClock.elapsedRealtime() + IDLE_MS;
                status = "已连接，正在核对两端的监听状态。";
                while (current == this) {
                    if (sending) {
                        if (in.readInt() != REQUEST) throw new IOException("Incompatible request");
                        if (current != this || !app.listening || app.policy.isQuiet() || !permitted(app)) break;
                        Sample local = latest.getAndSet(null);
                        long now = SystemClock.elapsedRealtime();
                        writeReply(out, local, now);
                        if (local != null && local.fresh(now)) {
                            status = "已连接，正在发送三类声音分数。";
                            deadline = now + IDLE_MS;
                        }
                    } else {
                        long requestAt = SystemClock.elapsedRealtime();
                        out.writeInt(REQUEST);
                        out.flush();
                        Sample remote = readReply(in, requestAt);
                        long now = SystemClock.elapsedRealtime();
                        if (remote != null && remote.fresh(now) && lastLocal >= 0 && now - lastLocal <= MAX_AGE_MS) {
                            latest.set(remote);
                            status = "已连接，正在结合两台设备的声音分数。";
                            deadline = now + IDLE_MS;
                        }
                        Thread.sleep(180);
                    }
                }
            } catch (IOException | RuntimeException unavailable) {
                end("辅助连接中断，请检查配对和另一台设备的监听状态。本机仍可独立判断。");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                end("已结束辅助连接，仅使用本机声音。");
                watchdog.shutdownNow();
            }
        }
    }
}
