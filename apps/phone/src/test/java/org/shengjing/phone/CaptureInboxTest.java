package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.shengjing.phone.SoundDetector.Skip.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import android.os.SystemClock;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.Policy;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class CaptureInboxTest {
    private CaptureInbox.Window window(long revision,long i) {
        return new CaptureInbox.Window(revision,i*250,-60,10,new SoundDetector.Result());
    }

    @Test public void boundedUnderLoadAndRestartsEvenAfterLastPoll() {
        CaptureInbox queue=new CaptureInbox();
        for(int i=0;i<10000;i++)assertEquals(i==0,queue.offer(window(1,i)));
        for(int i=9995;i<10000;i++){
            CaptureInbox.Delivery d=queue.poll();
            assertEquals(i*250L,d.window().at());
            assertEquals(i==9995 ? 9995 : 0,d.discarded());
        }
        // Writer arrives after the last item was read, before the UI checks for empty.
        assertFalse(queue.offer(window(1,10000)));
        assertEquals(2500000,queue.poll().window().at());
        assertNull(queue.poll());
        assertTrue(queue.offer(window(1,10001)));
        queue.close();
        assertFalse(queue.offer(window(1,10002)));
        assertNull(queue.poll());
    }

    @Test public void settingsInvalidateTheOldQueueAndItsCounters() {
        CaptureInbox queue=new CaptureInbox();
        for(int i=0;i<20;i++)queue.offer(window(7,i));
        assertFalse(queue.offer(window(9,20)));
        CaptureInbox.Delivery d=queue.poll();
        assertEquals(9,d.window().revision());
        assertEquals(0,d.discarded());
        assertNull(queue.poll());
    }

    @Test public void noLoudnessGateOrLostLesson() {
        float[] pcm=new float[15600];
        assertEquals(ZERO,SoundDetector.skip(AudioDiagnostics.rmsDbfs(pcm),false,false,false));
        pcm[15599]=1f/32768;
        double faint=AudioDiagnostics.rmsDbfs(pcm);
        assertEquals(NONE,SoundDetector.skip(faint,false,false,false));
        assertEquals(NONE,SoundDetector.skip(faint,true,true,false));
        assertEquals(NONE,SoundDetector.skip(faint,true,false,true));
        assertEquals(PAUSED,SoundDetector.skip(faint,true,false,false));
    }

    @Test public void heartbeatKeepsInputHealthAndDeadlinesOutsideInferenceStatistics() {
        App app=(App)RuntimeEnvironment.getApplication();
        var service=Robolectric.buildService(ListeningService.class).create();
        long now=SystemClock.elapsedRealtime();
        app.listening=true;
        app.sessionReport.begin(now);
        app.setQuiet(true);
        SoundDetector.Result f=new SoundDetector.Result();
        f.skip=PAUSED;
        f.featuresReady=true;
        f.raw[0]=1;
        AudioDiagnostics stats=new AudioDiagnostics();
        service.get().handleFrame(f,now,stats,-55,0);
        assertTrue(app.featuresAvailable);
        assertEquals(1,app.sessionReport.windows);
        assertTrue(app.history.snapshot().isEmpty());
        assertFalse(app.sessionReport.performance().contains("P95"));
        app.setQuiet(false);
        f.skip=ZERO;
        service.get().handleFrame(f,now,stats,Double.NEGATIVE_INFINITY,0);
        assertTrue(app.history.snapshot().isEmpty());
        var meter=app.sessionReport.meter;
        assertEquals(1,meter.paused);
        assertEquals(1,meter.zero);
        assertEquals(0,meter.frames);
        assertEquals(0,stats.frames());
        app.sessionReport.measured(34,76,now);
        assertEquals(76,meter.p95());
        meter.discarded=6;
        app.sessionReport.finish(ListeningSession.State.STOPPED,now);
        assertTrue(new ListeningSession(app).performance().contains("队列丢弃 6"));
        meter.reset();
        assertEquals(0,meter.paused+meter.zero+meter.discarded);
        service.destroy();
    }

    @Test public void fiveSecondsOfZeroDuringPauseStillWarnAndARealSignalRecovers() {
        App app=(App)RuntimeEnvironment.getApplication();
        var service=Robolectric.buildService(ListeningService.class).create();
        long now=SystemClock.elapsedRealtime();
        app.listening=true;
        app.sessionReport.begin(now);
        assertTrue(app.pauseFor(10));
        AudioDiagnostics stats=new AudioDiagnostics();
        SoundDetector.Result f=new SoundDetector.Result();
        f.skip=ZERO;
        for(int i=0;i<=20;i++){
            android.os.SystemClock.sleep(250);
            service.get().handleFrame(f,SystemClock.elapsedRealtime(),stats,Double.NEGATIVE_INFINITY,0);
        }
        assertTrue(app.blankInput);
        assertEquals(21,app.sessionReport.meter.zero);
        f.skip=PAUSED;
        android.os.SystemClock.sleep(250);
        long t=SystemClock.elapsedRealtime();
        service.get().handleFrame(f,t-1500,stats,-42,0);
        assertTrue(app.blankInput);
        service.get().handleFrame(f,t,stats,-42,0);
        assertFalse(app.blankInput);
        assertFalse(app.stalled(t));
        assertEquals(0,app.sessionReport.meter.frames);
        assertEquals(22,app.sessionReport.windows);
        app.checkPause(now+600001);
        assertFalse(app.policy.isQuiet());
        assertTrue(app.history.snapshot().isEmpty());
        service.destroy();
    }

    @Test public void hiddenDiagnosticsStillCaptureShortPeaks() {
        AudioDiagnostics stats=new AudioDiagnostics();
        stats.recordScores(new float[]{.08f,.9f,0});
        stats.recordScores(new float[]{.3f,.2f,0});
        String text=stats.updateLevel(-40,new float[]{.12f,.5f,0},new String[3],"test",.5f,2);
        assertEquals(3,stats.frames());
        assertEquals(.9f,stats.peak(Policy.Kind.DOORBELL),0);
        assertTrue(text.contains("0.900"));
    }
}
