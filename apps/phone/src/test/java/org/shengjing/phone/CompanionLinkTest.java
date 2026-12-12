package org.shengjing.phone;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

import org.junit.Test;
import org.shengjing.phone.CompanionLink.Sample;

public class CompanionLinkTest {
    private static byte[] pack(Sample sample, long now) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CompanionLink.writeReply(new DataOutputStream(bytes), sample, now);
        return bytes.toByteArray();
    }

    private static Sample unpack(byte[] bytes, long requestedAt) throws IOException {
        return CompanionLink.readReply(new DataInputStream(new ByteArrayInputStream(bytes)), requestedAt);
    }

    @Test public void localAndRemoteClocksAreIndependentAndDelayCountsAgainstFreshness() throws IOException {
        Sample sample = new Sample(678900, new float[]{.6601f, .9829f, Float.NaN});
        byte[] wire = pack(sample, 679100);
        assertEquals(12, wire.length);
        Sample received = unpack(wire, 9200);
        assertArrayEquals(new float[]{.660f, .983f, 0}, received.scores, .00001f);
        assertTrue(received.fresh(9500));
        assertFalse(received.fresh(9501));
        assertNull(unpack(pack(sample, 679401), 9200));
        assertNull(unpack(pack(null, 0), 9200));
        assertNull(unpack(pack(sample, 678899), 9200));
    }

    @Test public void rejectInvalidOrTruncatedPackets() throws IOException {
        byte[] wire = pack(new Sample(10, new float[]{.9f, .9f, .9f}), 20);
        for (int index : new int[]{0, 4, 6, 8, 10}) {
            byte[] corrupted = wire.clone();
            corrupted[index] = 127;
            assertThrows(IOException.class, () -> unpack(corrupted, 100));
        }
        assertThrows(IOException.class, () -> unpack(Arrays.copyOf(wire, wire.length - 1), 100));
    }

    @Test public void remoteOnlyEvidenceCannotTriggerAndLowerScoresCannotSuppress() {
        Sample tablet = new Sample(100, new float[]{.96f, .9f, .70f});
        float[] local = {.20f, .149f, .93f};
        tablet.reinforce(local);
        assertArrayEquals(new float[]{.542f, .149f, .93f}, local, .00001f);
        float[] unavailable = {0, Float.NaN, 0};
        tablet.reinforce(unavailable);
        assertArrayEquals(new float[]{0, Float.NaN, 0}, unavailable, 0);
        float[] weak = {.44f, .4f, .1f};
        new Sample(100, new float[]{.6f, .64f, .8f}).reinforce(weak);
        assertArrayEquals(new float[]{.44f, .4f, .1f}, weak, 0);
    }

    @Test public void offlineAndStoppedUseLocalScoresOnly() {
        CompanionLink link = new CompanionLink();
        float[] scores = {.22f, 0, .81f};
        link.exchange(30, scores);
        link.stop();
        link.exchange(40, scores);
        assertFalse(link.active());
        assertArrayEquals(new float[]{.22f, 0, .81f}, scores, 0);
    }
}
