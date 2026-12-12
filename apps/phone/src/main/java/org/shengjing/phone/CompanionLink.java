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
import org.shengjing.core.EventHistory;
import org.shengjing.phone.CompanionEvidence.Receipt;

/** Explicit, single-session RFCOMM connection. The receiver polls so neither side queues audio frames. */
final class CompanionLink {
    private static final UUID SERVICE = UUID.fromString("b050aa72-b94e-4ad9-a95e-ca56846bdc66");
    private static final int REQUEST = 0x534a3201;
    private static final int REPLY = 0x534a3202;
    private static final int RECEIPTS_ENABLED = 0x534a3203;
    private static final int WITH_RECEIPT = 0x534a3204;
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

    String detail() {
        Session session = current;
        if (session == null) return "";
        String result = session.evidence.summary(SystemClock.elapsedRealtime(), session.sending);
        if (!session.sending) result += session.receipts ? "\n本次已开启「已看到」回执。" : "\n本次不发送回执。";
        return result;
    }

    void alert(EventHistory.Entry event, long now) {
        Session session = current;
        if (session != null && session.receipts) session.evidence.alert(event, now);
    }

    void feedback(EventHistory.Entry event, long now) {
        Session session = current;
        if (session != null && session.receipts) session.evidence.feedback(event, now);
    }

    synchronized void start(App app, BluetoothAdapter adapter, BluetoothDevice peer, boolean sending, boolean receipts) {
        if (current != null || !app.listening || app.policy.isQuiet() || !permitted(app)) return;
        Session session = new Session(app, adapter, peer, sending, receipts && !sending);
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
        if (session.receipts) session.evidence.beginFrame();
        long now = SystemClock.elapsedRealtime();
        if (sampleAtMs < 0 || sampleAtMs > now || now - sampleAtMs > MAX_AGE_MS || now >= session.deadline) return false;
        session.lastLocal = now;
        if (session.sending) {
            session.latest.set(new Sample(sampleAtMs, scores.clone()));
        } else {
            Sample remote = session.latest.getAndSet(null);
            if (remote != null && remote.fresh(now) && current == session &&
                    session.evidence.pair(remote.serial, now, scores, remote.scores)) {
                remote.reinforce(scores);
                return true;
            }
        }
        return false;
    }

    static final class Sample {
        final long at;
        final float[] scores;
        final int serial;

        Sample(long at, float[] scores) {
            this(at, scores, 0);
        }

        Sample(long at, float[] scores, int serial) {
            this.at = at;
            this.scores = scores;
            this.serial = serial;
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

    // Default wire format stays identical. Negotiate optional receipts before sharing
    // any scores, so a mismatched peer disconnects at setup rather than on an alert.
    static void writeRequest(DataOutputStream out, boolean enable, Receipt receipt) throws IOException {
        if (receipt == null) out.writeInt(enable ? RECEIPTS_ENABLED : REQUEST);
        else {
            out.writeInt(WITH_RECEIPT);
            out.writeInt(receipt.serial);
            out.writeByte(receipt.kind);
        }
        out.flush();
    }

    static Receipt readReceipt(DataInputStream in, int marker, boolean negotiated) throws IOException {
        if (marker == REQUEST) return null;
        if (marker != WITH_RECEIPT || !negotiated) throw new IOException("Incompatible request");
        int serial = in.readInt(), kind = in.readUnsignedByte();
        if (serial <= 0 || kind >= 3) throw new IOException("Invalid receipt");
        return new Receipt(serial, kind);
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
        final boolean sending, receipts;
        final CompanionEvidence evidence;
        final AtomicReference<Sample> latest = new AtomicReference<>();
        final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        volatile String status;
        volatile long deadline = SystemClock.elapsedRealtime() + CONNECT_MS;
        volatile long lastLocal = -1;
        volatile BluetoothServerSocket server;
        volatile BluetoothSocket socket;

        Session(App app, BluetoothAdapter adapter, BluetoothDevice peer, boolean sending, boolean receipts) {
            this.app = app;
            this.adapter = adapter;
            this.peer = peer;
            this.sending = sending;
            this.receipts = receipts;
            evidence = new CompanionEvidence(receipts);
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
                boolean negotiated = false;
                int serial = 0;
                while (current == this) {
                    // Both peers advance once per request, including empty replies.
                    if (++serial <= 0) throw new IOException("Session expired");
                    if (sending) {
                        int marker = in.readInt();
                        boolean hello = serial == 1 && marker == RECEIPTS_ENABLED;
                        if (hello) negotiated = true;
                        Receipt ack = hello ? null : readReceipt(in, marker, negotiated);
                        if (current != this || !app.listening || app.policy.isQuiet() || !permitted(app)) break;
                        Sample local = latest.getAndSet(null);
                        long now = SystemClock.elapsedRealtime();
                        if (now >= deadline) break;
                        if (ack != null) evidence.receive(ack, now);
                        writeReply(out, local, now);
                        if (local != null && local.fresh(now)) {
                            if (negotiated) evidence.sent(serial, now, local.scores);
                            status = "已连接，正在发送三类声音分数。";
                            deadline = now + IDLE_MS;
                        }
                    } else {
                        long requestAt = SystemClock.elapsedRealtime();
                        if (requestAt >= deadline || !app.listening || app.policy.isQuiet() || !permitted(app)) break;
                        writeRequest(out, receipts && serial == 1, receipts ? evidence.poll(requestAt) : null);
                        Sample remote = readReply(in, requestAt);
                        long now = SystemClock.elapsedRealtime();
                        if (now >= deadline) break;
                        if (remote != null && remote.fresh(now) && lastLocal >= 0 && now - lastLocal <= MAX_AGE_MS) {
                            latest.set(new Sample(remote.at, remote.scores, serial));
                            status = "已连接，正在接收辅助设备的声音分数。";
                            deadline = now + IDLE_MS;
                        }
                        Thread.sleep(180);
                    }
                }
            } catch (IOException | RuntimeException unavailable) {
                end("辅助连接中断，本机仍可独立判断。请检查两端版本、配对和监听状态，再重新连接。");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                end("已结束辅助连接，仅使用本机声音。");
                watchdog.shutdownNow();
            }
        }
    }
}
