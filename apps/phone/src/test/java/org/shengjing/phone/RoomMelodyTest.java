package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.RingAdvisor;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class RoomMelodyTest {
    private final App app = (App)RuntimeEnvironment.getApplication();
    private final PersonalSounds sounds = app.sounds;
    private final PersonalMelody melody = sounds.melody;

    private static int feed(PersonalSounds sound, long start, int duration, boolean withBell,
                            boolean withAlarm, boolean gap) {
        float[] embedding = new float[HomeSounds.SIZE];
        embedding[0] = 1;
        float[] scores = {0,0,withAlarm ? .66f : 0,0,0,0};
        int count = 0;
        for (int t=1000; t<=duration; t+=250) {
            if (gap && t==2250) continue;
            int[] pitches = new int[19];
            for (int i=0; i<19 && withBell; i++) {
                int ms = t-950+i*50;
                if (ms >= 200 && ms < 600) pitches[i] = 256;
                if (ms >= 600 && ms < 1500) pitches[i] = 256 | (336 << 18);
            }
            Kind matched = sound.observe(start+t,scores,embedding,pitches,scores,RingAdvisor.Advice.NONE);
            if (matched == Kind.DOORBELL) count++;
        }
        return count;
    }

    private void draft() {
        for (long t=0; t<15000; t+=5000) {
            assertTrue(melody.begin(t,false));
            feed(sounds,t,4000,true,false,false);
        }
        assertTrue(melody.ready());
        assertTrue(melody.needsRoomCheck());
        assertFalse(melody.canSave());
        assertTrue(melody.review().contains("仅供试认"));
    }

    private void verify(long t) {
        assertTrue(melody.begin(t,true));
        feed(sounds,t,4000,true,false,false);
        assertTrue(melody.review().contains("已认出"));
    }

    private void clock(long t) {
        assertTrue(melody.beginAlarm(t));
        assertTrue(melody.checkingAlarm());
        assertEquals(8,melody.secondsLeft(t));
        feed(sounds,t,8000,false,true,false);
        assertTrue(melody.review().contains("未混淆"));
    }

    @Test public void theFourthRingAndClockStayInPreviewWithoutOverwritingOrAlerting() {
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        var before = prefs.getAll();
        assertFalse(melody.beginAlarm(0));
        draft();
        melody.save(14500);
        assertFalse(melody.has());
        verify(15000);
        melody.save(19500);
        assertFalse(melody.has());
        clock(20000);
        assertTrue(melody.previewChecksPassed());
        assertFalse(melody.canSave());
        assertEquals(3,melody.count());
        assertEquals(before,prefs.getAll());
        melody.save(29000);
        assertFalse(melody.canUndo());
        assertEquals(before,prefs.getAll());
        var reopened = new PersonalSounds(app);
        assertFalse(reopened.melody.has());
        assertEquals(0,feed(reopened,30000,4000,true,false,false));
        assertEquals(0,feed(reopened,35000,4000,true,true,false));
        reopened.setBellPaused(true);
        assertEquals(0,feed(reopened,40000,4000,true,false,false));
        reopened.forgetMelody();
        assertEquals(before,prefs.getAll());
    }

    @Test public void previewPatternsCannotReturnAsLiveAlertsOnColdStart() {
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        for (String kind : new String[]{"rise1","fade1"}) {
            prefs.edit().putString("bell_sequence_v1",kind+",256,336").apply();
            PersonalSounds reload = new PersonalSounds(app);
            assertFalse(reload.melody.has());
            assertFalse(prefs.contains("bell_sequence_v1"));
            assertEquals(0,feed(reload,30000,4000,true,false,false));
        }
    }

    @Test public void silenceInterruptedInputAndClockCollisionCannotPass() {
        draft();
        verify(15000);
        assertTrue(melody.beginAlarm(20000));
        feed(sounds,20000,8000,false,false,false);
        assertFalse(melody.canSave());
        assertTrue(melody.message().contains("未确认"));
        assertTrue(melody.beginAlarm(30000));
        feed(sounds,30000,8000,false,true,true);
        assertFalse(melody.canSave());
        assertTrue(melody.message().contains("中断"));
        assertTrue(melody.beginAlarm(40000));
        feed(sounds,40000,8000,true,true,false);
        assertFalse(melody.canSave());
        assertTrue(melody.message().contains("也匹配"));
        verify(50000);
        assertFalse(melody.canSave());
        clock(55000);
        assertTrue(melody.previewChecksPassed());
        assertFalse(melody.canSave());
    }

    @Test public void failureCannotBeOverwrittenByAnUnrelatedSuccess() {
        draft();
        clock(15000);
        assertFalse(melody.canSave());
        assertTrue(melody.begin(24000,true));
        feed(sounds,24000,4000,true,false,true);
        clock(30000);
        assertFalse(melody.canSave());
        verify(40000);
        assertTrue(melody.previewChecksPassed());
        melody.redo(1);
        assertFalse(melody.previewChecksPassed());
        assertTrue(melody.begin(45000,false));
        feed(sounds,45000,4000,true,false,false);
        assertTrue(melody.needsRoomCheck());
        assertFalse(melody.canSave());
        verify(50000);
        assertFalse(melody.canSave());
    }

    @Test public void aWeakerPatternCanNeverReplaceTheOriginal() {
        PersonalMelodyTest.draft(sounds);
        melody.save(0);
        draft();
        assertEquals(1,PersonalMelodyTest.ring(sounds,15000,false,false));
        verify(20000);
        clock(25000);
        melody.save(34000);
        assertFalse(melody.canUndo());
        assertEquals(1,PersonalMelodyTest.ring(sounds,35000,false,false));
        assertFalse(melody.undo(40000));
        assertEquals(1,PersonalMelodyTest.ring(new PersonalSounds(app),41000,false,false));
    }

    @Test public void aRegularReplacementCanBeUndoneOnlyOnce() {
        PersonalMelodyTest.draft(sounds);
        melody.save(15000);
        for (long t=16000;t<31000;t+=5000) {
            assertTrue(melody.begin(t,false));
            PersonalMelodyTest.ring(sounds,t,true,false);
        }
        assertTrue(melody.canSave());
        melody.save(32000);
        assertTrue(melody.canUndo());
        assertEquals(0,PersonalMelodyTest.ring(sounds,35000,false,false));
        assertTrue(melody.undo(40000));
        assertFalse(melody.undo(40000));
        assertEquals(1,PersonalMelodyTest.ring(new PersonalSounds(app),41000,false,false));
    }

    @Test public void retryingARegularMelodyStillHonorsAnOptionalFailedClockCheck() {
        PersonalMelodyTest.draft(sounds);
        assertTrue(melody.canSave());
        assertTrue(melody.beginAlarm(15000));
        melody.finishIfDue(23000);
        assertFalse(melody.canSave());
        clock(25000);
        assertTrue(melody.canSave());
        melody.save(34000);
        PersonalMelodyTest.draft(sounds);
        melody.save(35000);
        assertTrue(melody.canUndo());
        melody.cancel();
        assertFalse(melody.canUndo());
        assertFalse(melody.undo(36000));
    }

    private void weakClock(long start, int stable, boolean interrupted) {
        assertTrue(melody.beginAlarm(start));
        for (int ms=1000; ms<=8000; ms+=250) {
            if (interrupted && ms==6000) continue;
            int[] pitches = new int[19];
            for (int i=0; i<19; i++) if (ms-950+i*50<750+stable*250) pitches[i]=94;
            melody.observe(start+ms,pitches,new float[3],RingAdvisor.Advice.NONE,false,false);
        }
    }

    @Test public void aClearToneStillNeedsASeparateExplicitVisualConfirmation() {
        draft();
        verify(15000);
        weakClock(20000,5,false);
        assertTrue(melody.confirmable());
        assertFalse(melody.canSave());
        melody.save(29000);
        assertFalse(melody.has());
        assertTrue(melody.confirmClockOnScreen(30000));
        assertTrue(melody.previewChecksPassed());
        assertFalse(melody.canSave());
        assertFalse(melody.confirmClockOnScreen(30500));
        assertTrue(melody.review().contains("本人已核对"));
        melody.save(31000);
        assertFalse(melody.has());
        assertFalse(melody.confirmable());
    }

    @Test public void silenceShortToneCollisionGapAndExpiredChecksCannotBeConfirmed() {
        draft();
        verify(15000);
        weakClock(20000,0,false);
        assertFalse(melody.confirmClockOnScreen(29000));
        weakClock(30000,3,false);
        assertFalse(melody.confirmClockOnScreen(39000));
        weakClock(40000,8,true);
        assertFalse(melody.confirmClockOnScreen(49000));
        assertTrue(melody.beginAlarm(50000));
        feed(sounds,50000,8000,true,false,false);
        assertFalse(melody.confirmClockOnScreen(59000));
        weakClock(60000,8,false);
        assertTrue(melody.confirmable());
        assertFalse(melody.confirmClockOnScreen(128001));
        assertFalse(melody.canSave());
        weakClock(130000,8,false);
        assertTrue(melody.confirmable());
        melody.redo(0);
        assertFalse(melody.confirmClockOnScreen(139000));
    }

    @Test public void visualCheckNeverReplacesAFailedOrMissingDoorbellTrial() {
        draft();
        weakClock(15000,8,false);
        assertTrue(melody.confirmClockOnScreen(24000));
        assertFalse(melody.canSave());
        assertFalse(melody.previewChecksPassed());
        verify(25000);
        assertTrue(melody.previewChecksPassed());
        assertFalse(melody.canSave());
        weakClock(30000,8,false);
        assertFalse(melody.previewChecksPassed());
        assertFalse(melody.canSave());
        melody.cancel();
        assertFalse(melody.confirmClockOnScreen(39000));
    }

    @Test public void thePageShowsBothChecksAndRejectsBlankInput() {
        app.listening = app.featuresAvailable = true;
        app.policy.setTemporal(true);
        app.policy.setEnhanced(true);
        app.sessionReport.begin(SystemClock.elapsedRealtime());
        app.sessionReport.completedWindow(SystemClock.elapsedRealtime());
        draft();
        try (var page = Robolectric.buildActivity(MelodyLearningActivity.class).setup()) {
            var screen = page.get();
            var root = screen.getWindow().getDecorView();
            var verify = findButton(root,"换个位置试认 · 4 秒");
            var clock = findButton(root,"单独试放闹钟 · 8 秒");
            var save = findButton(root,"保存这段旋律");
            assertTrue(verify.isEnabled());
            assertTrue(clock.isEnabled());
            assertEquals(View.GONE,save.getVisibility());
            app.blankInput = true;
            screen.refresh();
            assertFalse(verify.isEnabled());
            assertFalse(clock.isEnabled());
            app.blankInput = false;
            verify(15000);
            clock(20000);
            screen.refresh();
            assertEquals(View.GONE,save.getVisibility());
            assertFalse(save.isEnabled());
            findButton(root,"结束试认，重新采集").performClick();
            assertEquals(0,melody.count());
        }
        assertFalse(melody.busy());
        assertFalse(melody.has());
    }
}
