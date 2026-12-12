package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.shengjing.core.EventHistory.Delivery.*;
import static org.shengjing.core.EventHistory.Feedback.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;
import org.shengjing.phone.CompanionEvidence.Receipt;

/** No physical devices or timing-sensitive sleeps needed. */
public class DeviceReliabilityTest {
    private static final float[] HERE = {0, .32f, .15f}, THERE = {0, .84f, .20f};
    private static EventHistory.Entry bell(long id, EventHistory.Feedback feedback) {
        return new EventHistory.Entry(id, 0, Policy.Kind.DOORBELL, Policy.Scene.HOME, .65f,
                false, REQUESTED, feedback);
    }

    @Test public void scoreComparisonIsRelativeDeduplicatedAndShortLived() {
        CompanionEvidence m = new CompanionEvidence(false);
        assertTrue(m.pair(7, 900, HERE, THERE));
        assertFalse(m.pair(7, 901, THERE, HERE));
        assertFalse(m.pair(6, 902, THERE, HERE));
        String summary = m.summary(950, false);
        assertTrue(summary.contains("门铃") && summary.contains("辅助设备识别分数更高"));
        assertTrue(summary.contains("共核对 1 个窗口，辅助增强 1 个"));
        assertTrue(m.summary(1401, false).contains("仅依靠本机"));
        m.pair(8, 1450, THERE, HERE);
        assertTrue(m.summary(1450, false).contains("随身手机识别分数更高"));
        m.pair(9, 1600, THERE, THERE);
        assertTrue(m.summary(1601, false).contains("两端识别分数接近"));
        m.pair(10, 10000, new float[]{0, Float.NaN, 0}, THERE);
        assertFalse(m.summary(10001, false).contains("门铃"));
    }

    @Test public void explicitAckOnlyForTheMatchingRealNotificationOnce() {
        CompanionEvidence phone = new CompanionEvidence(true);
        phone.pair(9, 1000, HERE, THERE);
        phone.alert(bell(901, PENDING), 1001);
        phone.feedback(bell(902, ACK), 1500);
        for (EventHistory.Feedback feedback : new EventHistory.Feedback[]{PENDING, FALSE_ALARM,
                TOO_FREQUENT, ACK_TOO_FREQUENT}) phone.feedback(bell(901, feedback), 1600);
        assertNull(phone.poll(1601));
        phone.feedback(bell(901, ACK), 2000);
        Receipt ack = phone.poll(2001);
        assertEquals(9, ack.serial);
        assertEquals(1, ack.kind);
        phone.feedback(bell(901, ACK), 2001);
        assertNull(phone.poll(2002));

        CompanionEvidence tablet = new CompanionEvidence(false);
        assertFalse(tablet.receive(ack, 700));
        tablet.sent(9, 1000, THERE);
        assertFalse(tablet.receive(new Receipt(9, 0), 1100));
        assertTrue(tablet.receive(ack, 1200));
        assertFalse(tablet.receive(ack, 1201));
        assertTrue(tablet.summary(1300, true).contains("已看到"));
        assertEquals("", tablet.summary(31201, true));
        tablet.sent(10, 2000, THERE);
        assertFalse(tablet.receive(new Receipt(10, 1), 32001));
    }

    @Test public void noOptInNoMatchStaleSimulatedOrFailedAreNeverShared() {
        for (int scenario = 0; scenario < 9; scenario++) {
            CompanionEvidence phone = new CompanionEvidence(scenario != 0);
            phone.pair(11, 1000, HERE, scenario == 1 ? HERE : THERE);
            if (scenario == 2) phone.beginFrame();
            phone.alert(new EventHistory.Entry(8, 0, Policy.Kind.DOORBELL, Policy.Scene.HOME,
                    .7f, scenario == 3, scenario == 4 ? BLOCKED : scenario == 5 ? FAILED : REQUESTED, PENDING),
                    scenario == 6 ? 1501 : 1000);
            phone.feedback(bell(8, ACK), scenario == 7 ? 31001 : scenario == 8 ? 999 : 1700);
            assertNull(phone.poll(2000));
        }
        CompanionEvidence phone = new CompanionEvidence(true);
        phone.pair(12, 1000, THERE, new float[]{0, 0, .9f});
        phone.alert(new EventHistory.Entry(9, 0, Policy.Kind.ALARM, Policy.Scene.HOME,
                .7f, false, REQUESTED, PENDING, true), 1000);
        phone.feedback(new EventHistory.Entry(9, 0, Policy.Kind.ALARM, Policy.Scene.HOME,
                .7f, false, REQUESTED, ACK), 1200);
        assertNull(phone.poll(1300));
        phone.pair(13, 2000, HERE, THERE);
        phone.alert(bell(17, PENDING), 2001);
        phone.feedback(bell(17, ACK), 2002);
        assertNull(phone.poll(32002));
    }

    private static byte[] encode(boolean enable, Receipt receipt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CompanionLink.writeRequest(new DataOutputStream(bytes), enable, receipt);
        return bytes.toByteArray();
    }

    private static Receipt decode(byte[] bytes, boolean negotiated) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        return CompanionLink.readReceipt(in, in.readInt(), negotiated);
    }

    @Test public void legacyRequestIsUnchangedAndFeedbackRequiresNegotiation() throws Exception {
        assertArrayEquals(new byte[]{0x53, 0x4a, 0x32, 1}, encode(false, null));
        assertNull(decode(encode(false, null), false));
        assertArrayEquals(new byte[]{0x53, 0x4a, 0x32, 3}, encode(true, null));
        byte[] ack = encode(false, new Receipt(4, 1));
        assertEquals(9, ack.length);
        assertEquals(4, decode(ack, true).serial);
        assertEquals(1, decode(ack, true).kind);
        assertThrows(IOException.class, () -> decode(ack, false));
        assertThrows(IOException.class, () -> decode(Arrays.copyOf(ack, 8), true));
        assertThrows(IOException.class, () -> decode(encode(false, new Receipt(0, 1)), true));
        assertThrows(IOException.class, () -> decode(encode(false, new Receipt(4, 3)), true));
    }

    @Test public void percentilesIncludeExpiredWorkAndResetBetweenRuns() {
        ListeningMeter m = new ListeningMeter();
        for (int i = 0; i < 18; i++) m.measure(10, 250);
        m.measure(12, 1000);
        m.measure(16, 1800);
        assertEquals(1000, m.p95());
        assertEquals(2, m.slow);
        assertEquals(1, m.expired);
        assertEquals(16, m.inferenceMax);
        assertEquals(1800, m.lagMax);
        m.measure(16, 1200);
        assertTrue(m.summary().contains(">1000"));
        m.reset();
        assertEquals(0, m.frames + m.slow + m.expired + m.gaps);
        m.measure(3, 12);
        assertEquals(12, m.p95());
    }

    @Test public void dayOfSimulatedContinuousPcmRetainsEveryHopWithFewerEmptyPolls() {
        ListeningMeter meter = new ListeningMeter();
        long ticks = 0, consumed = 0, polls = 0;
        for (int frame = 1; frame <= 24 * 3600 * 4; frame++) {
            int remaining = 4000;
            while (remaining > 0) {
                int ready = (int)Math.min(remaining, ticks * 16 - consumed);
                if (ready == 0) {
                    int wait = ListeningMeter.idleDelayMs(remaining);
                    assertTrue(wait >= 25 && wait <= 125);
                    ticks += wait;
                    polls++;
                } else {
                    consumed += ready;
                    remaining -= ready;
                }
            }
            long lag = ticks - frame * 250L;
            assertTrue(lag >= 0 && lag < 25);
            meter.measure(0, lag);
        }
        assertEquals(345600, meter.frames);
        assertEquals(1382400000L, consumed);
        assertEquals(1036800, polls);
        assertEquals(0, meter.slow);
    }
}
