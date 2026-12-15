package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Context;
import android.content.DialogInterface;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.View;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class PersonalSoundsTest {
    private final App app = (App) RuntimeEnvironment.getApplication();

    private static float[] feature(int index) {
        float[] values = new float[HomeSounds.SIZE];
        values[index] = 10;
        return values;
    }

    private static float[] evidence(Kind kind) {
        float[] raw = new float[6];
        raw[kind.ordinal()] = .18f;
        return raw;
    }

    private static void sample(PersonalSounds sounds, Kind kind, float[] vector, long start) {
        assertTrue(sounds.begin(kind, start));
        sounds.observe(start + 1500, evidence(kind), vector);
        sounds.finishIfDue(start + 4000);
    }

    private static void enroll(PersonalSounds sounds, Kind kind, int index) {
        for (int i = 0; i < HomeSounds.EXAMPLES; i++) sample(sounds, kind, feature(index), i * 5000L);
        assertTrue(sounds.ready());
        sounds.save();
    }

    private float[] positionDraft() {
        var sound=app.sounds;
        enroll(sound,Kind.DOORBELL,1);
        float[] alt=new float[HomeSounds.SIZE];
        alt[1]=.65f;alt[2]=.76f;
        assertTrue(sound.beginPosition(20_000));
        sound.observe(21_500,evidence(Kind.DOORBELL),alt);
        sound.finishIfDue(24_000);
        sample(sound,Kind.DOORBELL,alt,25_000);
        sample(sound,Kind.DOORBELL,alt,30_000);
        assertTrue(sound.canTrial());
        assertFalse(sound.canSave());
        return alt;
    }

    private void verifyPosition(long at,boolean alarm,float[] vector) {
        var sound=app.sounds;
        assertTrue(sound.beginTrial(at,alarm));
        float[] scores=evidence(Kind.DOORBELL);
        if(alarm){scores[1]=0;scores[2]=.85f;}
        for(int elapsed=1000;elapsed<=(alarm?8000:4000);elapsed+=250)
            sound.observe(at+elapsed,scores,vector);
        assertFalse(sound.trying());
    }

    private void visibleClock(long start,boolean gap) {
        var sound=app.sounds;
        assertTrue(sound.beginTrial(start,true));
        int[] tone=new int[19];
        java.util.Arrays.fill(tone,93);
        float[] raw=new float[6];
        for(int elapsed=1000;elapsed<=8000;elapsed+=250) {
            if(gap && elapsed==4500) continue;
            sound.observe(start+elapsed,raw,feature(6),tone,raw,
                    org.shengjing.core.RingAdvisor.Advice.NONE);
        }
        assertFalse(sound.canSave());
    }

    @Test public void visualWitnessRequiresFreshContinuousAudioAndSeparatePositionTrial() {
        float[] alt=positionDraft();
        var sound=app.sounds;
        visibleClock(35000,true);
        assertFalse(sound.confirmClockOnScreen(43500));
        visibleClock(45000,false);
        assertTrue(sound.confirmableClock());
        assertFalse(sound.confirmClockOnScreen(113001));
        assertTrue(sound.trialReport().contains("过期"));
        visibleClock(115000,false);
        assertTrue(sound.confirmClockOnScreen(124000));
        assertFalse(sound.confirmClockOnScreen(125000));
        assertFalse(sound.canSave());
        verifyPosition(126000,false,alt);
        assertTrue(sound.canSave());
        visibleClock(135000,false);
        assertTrue(sound.redo(0));
        assertFalse(sound.confirmClockOnScreen(144000));
    }

    @Test public void secondPositionNeedsBothTrialsAndSupportsPauseRestoreAndErasure(){
        float[] alt=positionDraft();
        var sound=app.sounds;
        verifyPosition(35_000,false,feature(1));
        verifyPosition(40_000,true,feature(3));
        assertFalse("The original location cannot validate the new one",sound.canSave());
        sound.save();
        assertFalse(sound.hasAlternate());
        verifyPosition(50_000,false,alt);
        assertTrue(sound.trialReport(),sound.canSave());
        sound.save();
        var restored=new PersonalSounds(app);
        assertTrue(restored.hasAlternate());
        float[] weak=evidence(Kind.DOORBELL);
        weak[1]=.015f;
        assertEquals(Kind.DOORBELL,restored.observe(61_000,weak,alt));
        assertEquals(Kind.DOORBELL,restored.observe(62_000,evidence(Kind.DOORBELL),feature(1)));
        weak[2]=.60f;
        assertNull(restored.observe(63_000,weak,alt));
        sound.setBellPaused(true);
        assertNull(sound.observe(64_000,evidence(Kind.DOORBELL),alt));
        sound.setBellPaused(false);
        assertTrue(sound.restorePrevious(Kind.DOORBELL));
        assertFalse(new PersonalSounds(app).hasAlternate());
        assertTrue(sound.hasBell());
        sound.forget(Kind.DOORBELL);
        assertFalse(new PersonalSounds(app).hasBell());
    }

    @Test public void redoingOneExampleInvalidatesTheIndependentChecks(){
        float[] alt=positionDraft();
        var sound=app.sounds;
        verifyPosition(35_000,false,alt);
        assertFalse(sound.canSave());
        verifyPosition(40_000,true,feature(3));
        assertTrue(sound.canSave());
        assertTrue(sound.redo(1));
        sample(sound,Kind.DOORBELL,alt,51_000);
        assertFalse(sound.canSave());
        sound.cancel();
        assertFalse(new PersonalSounds(app).hasAlternate());
    }

    @Test public void replacementCanBeRestoredOnceWithoutCreatingAPersistentBackup(){
        PersonalSounds sound=app.sounds;
        enroll(sound,Kind.DOORBELL,1);
        assertNull(sound.undoKind());
        enroll(sound,Kind.DOORBELL,2);
        assertEquals(Kind.DOORBELL,sound.undoKind());
        assertNull(new PersonalSounds(app).undoKind());
        assertFalse(sound.restorePrevious(Kind.KNOCK));
        assertTrue(sound.restorePrevious(Kind.DOORBELL));
        assertFalse(sound.restorePrevious(Kind.DOORBELL));
        assertEquals(Kind.DOORBELL,new PersonalSounds(app).observe(80_000,evidence(Kind.DOORBELL),feature(1)));
        enroll(sound,Kind.DOORBELL,3);
        sound.forget(Kind.DOORBELL);
        assertNull(sound.undoKind());
        assertFalse(sound.restorePrevious(Kind.DOORBELL));
        assertFalse(new PersonalSounds(app).hasBell());
    }

    private void handleClock(boolean enabled, org.shengjing.core.RingAdvisor.Advice advice,
                             org.shengjing.core.EventHistory.Basis expected) {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        enroll(app.sounds, Kind.ALARM, 5);
        app.policy.setEnabled(Kind.ALARM, enabled);
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        var service = Robolectric.buildService(ListeningService.class).create();
        try {
            var diagnostics = new org.shengjing.core.AudioDiagnostics();
            app.sessionReport.begin(SystemClock.elapsedRealtime());
            for (int i=0;i<2;i++) {
                shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
                SoundDetector.Result frame = new SoundDetector.Result();
                frame.raw[1]=.20f;
                frame.raw[2]=i==1?.10f:0f;
                frame.topLabel="Doorbell";
                frame.topScore=.2f;
                if (i==1) {
                    frame.embedding=feature(5);
                    frame.ring=advice;
                }
                service.get().handleFrame(frame,SystemClock.elapsedRealtime(),diagnostics,-27,12);
            }
            assertEquals(1,app.history.snapshot().size());
            var saved=app.store.loadHistory().find(app.latestId);
            assertEquals(enabled?Kind.ALARM:Kind.DOORBELL,saved.kind);
            assertFalse(saved.uncertainRing);
            assertEquals(enabled?org.shengjing.core.EventHistory.Basis.PERSONAL:
                    expected,saved.basis);
        } finally { service.destroy(); }
    }

    @Test public void personalAlarmOutweighsWeakDoorbellAcrossServiceAndHistory() {
        handleClock(true, org.shengjing.core.RingAdvisor.Advice.TWO_NOTES,
                org.shengjing.core.EventHistory.Basis.TWO_NOTES);
    }

    @Test public void disabledPersonalAlarmDoesNotBlockTheDoorbellAdvisor() {
        handleClock(false, org.shengjing.core.RingAdvisor.Advice.TWO_NOTES,
                org.shengjing.core.EventHistory.Basis.TWO_NOTES);
    }

    @Test public void specialistReasonSurvivesLocalHistorySerialization() {
        handleClock(false, org.shengjing.core.RingAdvisor.Advice.SPECIALIST,
                org.shengjing.core.EventHistory.Basis.SPECIALIST);
    }

    @Test public void spectralReasonSurvivesLocalHistorySerialization() {
        handleClock(false, org.shengjing.core.RingAdvisor.Advice.SPECTRUM,
                org.shengjing.core.EventHistory.Basis.SPECTRUM);
    }

    @Test public void roomBellHasItsOwnReason() {
        handleClock(false, org.shengjing.core.RingAdvisor.Advice.ROOM_BELL,
                org.shengjing.core.EventHistory.Basis.ROOM_BELL);
    }

    @Test public void roomBellDefersToPersonalClock() {
        handleClock(true, org.shengjing.core.RingAdvisor.Advice.ROOM_BELL,
                org.shengjing.core.EventHistory.Basis.ROOM_BELL);
    }

    @Test public void roomClockNeedsEnabledAlarmAndStoresCorrectReason() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        app.policy.setEnabled(Kind.DOORBELL, false);
        var service = Robolectric.buildService(ListeningService.class).create();
        try {
            app.sessionReport.begin(SystemClock.elapsedRealtime());
            for (boolean enabled : new boolean[]{false,true}) {
                app.policy.setEnabled(Kind.ALARM, enabled);
                shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
                SoundDetector.Result frame = new SoundDetector.Result();
                frame.raw[2] = .25f;
                frame.topLabel = "Alarm clock";
                frame.topScore = .25f;
                frame.embedding = new float[HomeSounds.SIZE];
                frame.ring = org.shengjing.core.RingAdvisor.Advice.ROOM_CLOCK;
                service.get().handleFrame(frame,SystemClock.elapsedRealtime(),
                        new org.shengjing.core.AudioDiagnostics(),-27,12);
                assertEquals(enabled ? 1 : 0, app.history.snapshot().size());
            }
            var saved = app.store.loadHistory().find(app.latestId);
            assertEquals(Kind.ALARM, saved.kind);
            assertEquals(org.shengjing.core.EventHistory.Basis.ROOM_CLOCK, saved.basis);
        } finally { service.destroy(); }
    }

    @Test public void spectrumNeverOverridesEnrolledAlarm() {
        handleClock(true, org.shengjing.core.RingAdvisor.Advice.SPECTRUM,
                org.shengjing.core.EventHistory.Basis.SPECTRUM);
    }

    @Test public void specialistNeverOverridesEnrolledAlarm() {
        handleClock(true, org.shengjing.core.RingAdvisor.Advice.SPECIALIST,
                org.shengjing.core.EventHistory.Basis.SPECIALIST);
    }

    // Both distractors genuinely match the positive bell, but not each other.
    private static float[] similarBell(int other) {
        float[] values = feature(1);
        values[other] = 5;
        return values;
    }

    private static void ignoreSample(PersonalSounds sounds, float[] vector, long at) {
        assertTrue(sounds.beginIgnore(at));
        assertFalse(sounds.begin(Kind.DOORBELL,at));
        assertFalse(sounds.beginAlarmCheck(at));
        assertFalse(sounds.beginIgnore(at));
        assertEquals(40,sounds.secondsLeft(at));
        sounds.observe(at+1500,evidence(Kind.DOORBELL),vector);
        sounds.finishIgnore(at+3999);
        assertTrue(sounds.capturing());
        sounds.finishIgnore(at+4000);
        assertFalse(sounds.capturing());
    }

    @Test public void correctionNeedsTwoConsistentMatchesAndExplicitSave() {
        PersonalSounds sounds = app.sounds;
        assertFalse(sounds.beginIgnore(10));
        enroll(sounds,Kind.DOORBELL,1);
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        var original = prefs.getAll();
        ignoreSample(sounds,feature(1),20_000);
        assertEquals(1,sounds.ignoreStep());
        ignoreSample(sounds,similarBell(2),25_000);
        assertEquals(2,sounds.ignoreStep());
        ignoreSample(sounds,similarBell(3),30_000);
        assertFalse(sounds.ignoreReady());
        sounds.saveIgnore();
        assertEquals(original,prefs.getAll());
        assertTrue(sounds.beginIgnore(35_000));
        assertEquals(Kind.DOORBELL,sounds.observe(71_250,evidence(Kind.DOORBELL),similarBell(2)));
        sounds.finishIfDue(75_000);
        assertTrue(sounds.ignoreReady());
        assertFalse(sounds.beginIgnore(76_000));
        sounds.save();
        assertEquals(original,prefs.getAll());
        sounds.saveIgnore();
        assertEquals(original.size()+1,prefs.getAll().size());
        PersonalSounds restored = new PersonalSounds(app);
        assertTrue(restored.hasIgnoredBell());
        assertEquals(Kind.DOORBELL,restored.observe(80_000,evidence(Kind.DOORBELL),feature(1)));
        assertNull(restored.observe(81_000,evidence(Kind.DOORBELL),similarBell(2)));
        assertEquals(Kind.DOORBELL,restored.observe(82_000,evidence(Kind.DOORBELL),similarBell(3)));
        restored.forgetIgnore();
        assertEquals(original,prefs.getAll());
        assertEquals(Kind.DOORBELL,new PersonalSounds(app).observe(83_000,evidence(Kind.DOORBELL),similarBell(2)));
    }

    @Test public void correctionCanBeTaughtWhilePausedAndSurvivesCancelledReplacements() {
        PersonalSounds sounds = app.sounds;
        enroll(sounds,Kind.DOORBELL,1);
        sounds.setBellPaused(true);
        assertTrue(sounds.beginIgnore(20_000));
        assertNull(sounds.observe(20_950,evidence(Kind.DOORBELL),similarBell(2)));
        float[] conflict = evidence(Kind.DOORBELL);
        conflict[2]=.65f;
        assertNull(sounds.observe(21_500,conflict,similarBell(2)));
        sounds.finishIgnore(24_000);
        assertEquals(1,sounds.ignoreStep());
        ignoreSample(sounds,similarBell(2),25_000);
        ignoreSample(sounds,similarBell(2),30_000);
        sounds.saveIgnore();
        assertTrue(sounds.bellPaused());
        ignoreSample(sounds,similarBell(3),35_000);
        ignoreSample(sounds,similarBell(3),40_000);
        sounds.cancel();
        sounds.setBellPaused(false);
        assertNull(sounds.observe(45_000,evidence(Kind.DOORBELL),similarBell(2)));
        assertEquals(Kind.DOORBELL,sounds.observe(46_000,evidence(Kind.DOORBELL),similarBell(3)));
        enroll(sounds,Kind.ALARM,9);
        assertTrue(sounds.hasIgnoredBell());
        enroll(sounds,Kind.DOORBELL,1);
        assertFalse(new PersonalSounds(app).hasIgnoredBell());
        ignoreSample(sounds,similarBell(3),50_000);
        ignoreSample(sounds,similarBell(3),55_000);
        sounds.saveIgnore();
        sounds.forget(Kind.DOORBELL);
        assertFalse(new PersonalSounds(app).hasIgnoredBell());
        assertTrue(sounds.has(Kind.ALARM));
    }

    @Test public void verificationExplainsAnIgnoredMatchAndDamagedCorrectionsFailOpen() {
        PersonalSounds sounds = app.sounds;
        enroll(sounds,Kind.DOORBELL,1);
        ignoreSample(sounds,similarBell(2),20_000);
        ignoreSample(sounds,similarBell(2),25_000);
        sounds.saveIgnore();
        assertTrue(sounds.beginCheck(Kind.DOORBELL,30_000));
        for (int t=1000; t<=4000; t+=250)
            assertNull(sounds.observe(30_000+t,evidence(Kind.DOORBELL),similarBell(2)));
        assertTrue(sounds.message().contains("更像已保存的干扰声"));
        assertTrue(sounds.beginAlarmCheck(40_000));
        for (int t=1000; t<=8000; t+=250) {
            float[] raw = t==1000 ? new float[]{0,0,.75f,0,0,0} : evidence(Kind.DOORBELL);
            assertNull(sounds.observe(40_000+t,raw,similarBell(2)));
        }
        sounds.finishAlarmCheck(48_000);
        assertTrue(sounds.message().contains("拦住了个人门铃匹配"));
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        prefs.edit().putString("ignored_bell",prefs.getString(Kind.DOORBELL.name(),"")).apply();
        PersonalSounds restored = new PersonalSounds(app);
        assertFalse(restored.hasIgnoredBell());
        assertFalse(prefs.contains("ignored_bell"));
        assertEquals(Kind.DOORBELL,restored.observe(50_000,evidence(Kind.DOORBELL),similarBell(2)));
    }

    @Test public void aStrongGenericDoorbellStillReachesHistoryDuringCorrection() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        enroll(app.sounds,Kind.DOORBELL,1);
        ignoreSample(app.sounds,similarBell(2),20_000);
        ignoreSample(app.sounds,similarBell(2),25_000);
        app.sounds.saveIgnore();
        app.policy.setEnhanced(false);
        app.policy.setTemporal(false);
        var service = Robolectric.buildService(ListeningService.class).create();
        try {
            long now = SystemClock.elapsedRealtime();
            app.sessionReport.begin(now);
            SoundDetector.Result frame = new SoundDetector.Result();
            frame.embedding = similarBell(2);
            frame.raw[1] = .9f;
            frame.topLabel = "Doorbell";
            frame.topScore = .9f;
            assertNull(app.sounds.observe(now,frame.raw,frame.embedding));
            service.get().handleFrame(frame,now,new org.shengjing.core.AudioDiagnostics(),-24,10);
            var event = app.store.loadHistory().find(app.latestId);
            assertNotNull(event);
            assertEquals(Kind.DOORBELL,event.kind);
            assertEquals(org.shengjing.core.EventHistory.Basis.LOCAL,event.basis);
        } finally { service.destroy(); }
    }

    @Test public void correctionPageDiscardsPendingWorkAndConfirmsDeletion() {
        PersonalSounds sounds = app.sounds;
        enroll(sounds,Kind.DOORBELL,1);
        app.listening = app.featuresAvailable = true;
        try (var page = Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var ui = page.get();
            findButton(ui.layout,"学习干扰声").performClick();
            assertTrue(sounds.teachingIgnore());
            assertTrue(sounds.capturing());
            assertEquals(View.GONE,findButton(ui.layout,"保存这三次示例").getVisibility());
            page.pause();
            assertFalse(sounds.teachingIgnore());
            assertFalse(sounds.hasIgnoredBell());
            page.resume();
            ignoreSample(sounds,similarBell(2),20_000);
            ignoreSample(sounds,similarBell(2),25_000);
            ui.refresh();
            var confirm = findButton(ui.layout,"确认保存干扰声");
            assertEquals(View.VISIBLE,confirm.getVisibility());
            confirm.performClick();
            assertTrue(new PersonalSounds(app).hasIgnoredBell());
            findButton(ui.layout,"删除干扰声").performClick();
            assertTrue(sounds.hasIgnoredBell());
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(new PersonalSounds(app).hasIgnoredBell());
            assertTrue(sounds.has(Kind.DOORBELL));
            assertTrue(app.listening);
        }
    }

    @Test public void alarmChallengeCountsLateMatchesWithoutChangingLiveDecisions() {
        PersonalSounds sounds = app.sounds;
        assertFalse(sounds.beginAlarmCheck(10));
        enroll(sounds, Kind.DOORBELL, 1);
        var prefs = app.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        var saved = prefs.getAll();
        for (int i = 0; i < 4; i++) {
            long at = 20_000 + i * 50_000L;
            assertTrue(sounds.beginAlarmCheck(at));
            assertEquals(40, sounds.secondsLeft(at));
            assertFalse(sounds.beginCheck(Kind.DOORBELL,at));
            sounds.setBellPaused(true);
            assertFalse(sounds.bellPaused());
            for (int t = 1000; t <= 40_000; t += 250) {
                if (i == 2 && t >= 3000 && t < 5000) continue;
                boolean late = i == 0 && t == 36_250;
                float[] raw = new float[6];
                if (late) raw[1]=.18f;
                else if (i != 1) raw[2]=.65f;
                assertEquals(late ? Kind.DOORBELL : null, sounds.observe(at+t,raw,feature(late ? 1 : 2)));
            }
            assertFalse(sounds.capturing());
            assertFalse(sounds.testingAlarm());
            String[] messages = {"匹配到了个人门铃", "无法判断", "中断", "没有匹配到个人门铃"};
            assertTrue(sounds.message(), sounds.message().contains(messages[i]));
            assertEquals(saved,prefs.getAll());
        }
    }

    @Test public void pausedDoorbellCanBeCheckedAndRestoredWithoutRelearning() {
        enroll(app.sounds, Kind.DOORBELL, 1);
        app.sounds.setBellPaused(true);
        PersonalSounds sounds = new PersonalSounds(app);
        assertTrue(sounds.has(Kind.DOORBELL));
        assertFalse(sounds.active());
        assertTrue(sounds.beginAlarmCheck(20_000));
        assertFalse(sounds.mayFinishAlarmCheck(27_999));
        for (int i=1000;i<=8000;i+=250)
            assertNull(sounds.observe(20_000+i,evidence(Kind.DOORBELL),feature(1)));
        assertTrue(sounds.mayFinishAlarmCheck(28_000));
        sounds.finishAlarmCheck(28_000);
        assertTrue(sounds.message().contains("匹配到了个人门铃"));
        assertTrue(sounds.message().contains("保持暂停"));
        enroll(sounds, Kind.ALARM, 2);
        assertTrue(sounds.active());
        assertEquals(Kind.ALARM,sounds.observe(31_000,evidence(Kind.ALARM),feature(2)));
        sounds.setBellPaused(false);
        assertEquals(Kind.DOORBELL,new PersonalSounds(app).observe(32_000,evidence(Kind.DOORBELL),feature(1)));
        sounds.setBellPaused(true);
        sounds.forget(Kind.DOORBELL);
        enroll(sounds,Kind.DOORBELL,1);
        assertFalse(new PersonalSounds(app).bellPaused());
    }

    // Earlier releases allowed identical profiles. Restore that state directly,
    // because new drafts with zero self-matches require an independent trial.
    private static void legacyAlarm(Context app,int index) {
        ByteBuffer data = ByteBuffer.allocate(HomeSounds.SIZE * Float.BYTES);
        data.asFloatBuffer().put(feature(index));
        app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE).edit()
                .putString(Kind.ALARM.name(), Base64.encodeToString(data.array(),Base64.NO_WRAP)).apply();
    }

    @Test public void pausedBellDoesNotCompeteWithClockOrSurviveBrokenProfile() {
        enroll(app.sounds,Kind.DOORBELL,1);
        legacyAlarm(app,1);
        app.sounds = new PersonalSounds(app);
        assertNull(app.sounds.observe(25_000,evidence(Kind.ALARM),feature(1)));
        app.sounds.setBellPaused(true);
        assertEquals(Kind.ALARM,app.sounds.observe(26_000,evidence(Kind.ALARM),feature(1)));
        app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE)
                .edit().putString(Kind.DOORBELL.name(),"").apply();
        PersonalSounds reloaded = new PersonalSounds(app);
        enroll(reloaded,Kind.DOORBELL,5);
        assertFalse(reloaded.bellPaused());
        assertEquals(Kind.DOORBELL,reloaded.observe(27_000,evidence(Kind.DOORBELL),feature(5)));
    }

    @Test public void alarmCheckControlsRespectEnrollmentAndLeavingPage() {
        app.featuresAvailable = app.listening = true;
        try (var page = Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var ui = page.get();
            var test = findButton(ui.layout,"用闹钟排查误认");
            assertEquals(View.GONE,test.getVisibility());
            enroll(app.sounds,Kind.DOORBELL,1);
            ui.refresh();
            assertEquals(View.VISIBLE,test.getVisibility());
            findButton(ui.layout,"暂停个人门铃").performClick();
            assertTrue(app.sounds.bellPaused());
            findButton(ui.layout,"恢复个人门铃").performClick();
            test.performClick();
            assertTrue(app.sounds.testingAlarm());
            assertEquals(View.GONE,test.getVisibility());
            page.pause();
            assertNull(app.sounds.selected());
            assertFalse(app.sounds.testingAlarm());
            assertTrue(app.sounds.has(Kind.DOORBELL));
            assertFalse(app.sounds.bellPaused());
        }
    }

    @Test public void checkingUsesLiveMatchesAndNeverWritesExamplesOrProfiles() {
        PersonalSounds sounds = app.sounds;
        assertFalse(sounds.beginCheck(Kind.DOORBELL, 10));
        enroll(sounds, Kind.DOORBELL, 1);
        var prefs = app.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        var saved = prefs.getAll();
        assertTrue(sounds.beginCheck(Kind.DOORBELL, 20_000));
        assertTrue(sounds.checking());
        assertTrue(sounds.capturing());
        assertEquals(Kind.DOORBELL, sounds.selected());
        assertEquals(4, sounds.secondsLeft(20_000));
        assertFalse(sounds.begin(Kind.DOORBELL, 20_000));
        assertFalse(sounds.beginCheck(Kind.DOORBELL, 20_000));
        for (int t = 21_000; t <= 24_000; t += 250) {
            boolean bell = t == 22_000;
            assertEquals(bell ? Kind.DOORBELL : null,
                    sounds.observe(t, evidence(Kind.DOORBELL), feature(bell ? 1 : 2)));
        }
        assertFalse(sounds.checking());
        assertFalse(sounds.capturing());
        assertNull(sounds.selected());
        assertEquals(0, sounds.count());
        assertTrue(sounds.message().contains("门铃匹配"));
        sounds.save();
        assertEquals(saved, prefs.getAll());
        sample(sounds, Kind.DOORBELL, feature(2), 25_000);
        assertFalse(sounds.beginCheck(Kind.DOORBELL, 30_000));
        assertEquals(1, sounds.count());
        sounds.cancel();
        assertTrue(sounds.beginCheck(Kind.DOORBELL, 31_000));
        sounds.cancel();
        assertFalse(sounds.checking());
        assertNull(sounds.selected());
        assertEquals("", sounds.message());
        assertEquals(saved, prefs.getAll());
    }

    @Test public void checksDistinguishNoDataMissingFramesNoMatchOtherAndMixedSounds() {
        PersonalSounds sounds = app.sounds;
        enroll(sounds, Kind.DOORBELL, 1);
        enroll(sounds, Kind.ALARM, 2);
        assertTrue(sounds.beginCheck(Kind.DOORBELL, 20_000));
        sounds.observe(20_950, evidence(Kind.DOORBELL), feature(1));
        sounds.observe(21_000, evidence(Kind.DOORBELL), new float[HomeSounds.SIZE]);
        sounds.observe(24_000, evidence(Kind.DOORBELL), null);
        assertTrue(sounds.message().contains("没有收到"));
        assertTrue(sounds.beginCheck(Kind.DOORBELL, 25_000));
        for (int i = 0; i < 12; i++) sounds.observe(27_000, evidence(Kind.DOORBELL), feature(1));
        sounds.finishIfDue(29_000);
        assertTrue(sounds.message().contains("不足"));
        String[] expected = {"中断", "未匹配", "匹配到的是闹钟", "多种声音"};
        for (int test = 0; test < expected.length; test++) {
            long start = 30_000 + test * 5000L;
            assertTrue(sounds.beginCheck(Kind.DOORBELL, start));
            for (int t = 1000; t < 4000; t += 250) {
                if (test == 0 && t >= 2000 && t < 3000) continue;
                boolean alarm = test == 2 || (test == 3 && t >= 2500);
                sounds.observe(start + t, evidence(alarm ? Kind.ALARM : Kind.DOORBELL),
                        feature(test == 1 ? 3 : (alarm ? 2 : 1)));
            }
            sounds.finishIfDue(start + 4000);
            assertTrue(sounds.message(), sounds.message().contains(expected[test]));
            assertNull(sounds.selected());
            assertFalse(sounds.checking());
        }
    }

    @Test public void threeCapturesRequireExplicitSaveThenSurviveRestartUntilConfirmedDeletion() {
        try (var page = Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            SoundLearningActivity screen = page.get();
            assertFalse(findButton(screen.layout, "学习门铃").isEnabled());
            app.listening = true;
            app.featuresAvailable = true;
            screen.refresh();
            assertEquals(View.VISIBLE, findButton(screen.layout, "停止监听").getVisibility());
            var learn = findButton(screen.layout, "学习门铃");
            var save = findButton(screen.layout, "保存这三次示例");
            for (int i = 0; i < HomeSounds.EXAMPLES; i++) {
                assertTrue(learn.isEnabled());
                assertEquals(View.GONE, save.getVisibility());
                learn.performClick();
                assertFalse(learn.isEnabled());
                assertTrue(app.sounds.capturing());
                shadowOf(Looper.getMainLooper()).idleFor(1200, TimeUnit.MILLISECONDS);
                app.sounds.observe(SystemClock.elapsedRealtime(), evidence(Kind.DOORBELL), feature(7));
                shadowOf(Looper.getMainLooper()).idleFor(2900, TimeUnit.MILLISECONDS);
                screen.refresh();
                assertEquals(i + 1, app.sounds.count());
                assertFalse(new PersonalSounds(app).active());
            }
            assertEquals(View.VISIBLE, save.getVisibility());
            save.performClick();
            app.sounds = new PersonalSounds(app);
            assertTrue(app.sounds.has(Kind.DOORBELL));
            assertEquals(Kind.DOORBELL, app.sounds.observe(20_000, evidence(Kind.DOORBELL), feature(7)));
            screen.refresh();
            var forget = findButton(screen.layout, "删除已保存的门铃");
            assertEquals(View.VISIBLE, forget.getVisibility());
            forget.performClick();
            assertTrue(new PersonalSounds(app).has(Kind.DOORBELL));
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(new PersonalSounds(app).active());
            assertTrue(app.listening);
        }
    }

    @Test public void leavingEnrollmentDiscardsPartialReplacementAndKeepsSavedSound() {
        enroll(app.sounds, Kind.KNOCK, 0);
        app.listening = true;
        app.featuresAvailable = true;
        try (var page = Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            findButton(page.get().layout, "重新学习敲门").performClick();
            app.sounds.observe(SystemClock.elapsedRealtime() + 1100, evidence(Kind.KNOCK), feature(2));
            assertTrue(app.sounds.capturing());
            page.pause();
            assertNull(app.sounds.selected());
            assertFalse(app.sounds.capturing());
            assertEquals(0, app.sounds.count());
            assertEquals(Kind.KNOCK, app.sounds.observe(40_000, evidence(Kind.KNOCK), feature(0)));
            assertNull(app.sounds.observe(41_000, evidence(Kind.KNOCK), feature(2)));
            page.resume();
        }
    }

    @Test public void preCaptureAudioNoiseAndInconsistentExamplesDoNotAdvanceEnrollment() {
        PersonalSounds sounds = app.sounds;
        assertTrue(sounds.begin(Kind.ALARM, 1000));
        assertFalse(sounds.begin(Kind.DOORBELL, 1100));
        sounds.observe(1100, evidence(Kind.ALARM), feature(0));
        sounds.observe(3500, new float[6], feature(1));
        sounds.finishIfDue(5000);
        assertEquals(0, sounds.count());
        sample(sounds, Kind.ALARM, feature(0), 6000);
        sample(sounds, Kind.ALARM, feature(1), 11000);
        sample(sounds, Kind.ALARM, new float[HomeSounds.SIZE], 16000);
        assertEquals(1, sounds.count());
        sounds.save();
        assertFalse(new PersonalSounds(app).active());
    }

    @Test public void closeClassesWeakEvidenceAndConflictingScoresSuppressPersonalMatches() {
        enroll(app.sounds, Kind.DOORBELL, 4);
        float[] vector = feature(4);
        assertNull(app.sounds.observe(20_000, new float[6], vector));
        assertNull(app.sounds.observe(21_000, evidence(Kind.DOORBELL), feature(1)));
        float[] conflict = evidence(Kind.DOORBELL);
        conflict[Kind.ALARM.ordinal()] = .9f;
        assertNull(app.sounds.observe(22_000, conflict, vector));
        legacyAlarm(app,4);
        app.sounds = new PersonalSounds(app);
        assertNull(app.sounds.observe(23_000, evidence(Kind.DOORBELL), vector));
        app.sounds.forget(Kind.ALARM);
        assertEquals(Kind.DOORBELL, app.sounds.observe(24_000, evidence(Kind.DOORBELL), vector));
    }

    @Test public void corruptedProfilesCannotHideValidCategoriesOrPoisonMatching() {
        enroll(app.sounds, Kind.KNOCK, 3);
        var storage = app.getSharedPreferences("home_yamnet_v1", Context.MODE_PRIVATE);
        ByteBuffer invalid = ByteBuffer.allocate(HomeSounds.SIZE * Float.BYTES);
        invalid.putFloat(Float.NaN);
        storage.edit().putString(Kind.DOORBELL.name(), Base64.encodeToString(invalid.array(), Base64.NO_WRAP))
                .putInt(Kind.ALARM.name(), 7).apply();
        PersonalSounds restored = new PersonalSounds(app);
        assertFalse(restored.has(Kind.ALARM));
        assertFalse(restored.has(Kind.DOORBELL));
        assertEquals(Kind.KNOCK, restored.observe(20_000, evidence(Kind.KNOCK), feature(3)));
        storage.edit().putString(Kind.DOORBELL.name(), "AQI=").apply();
        assertFalse(new PersonalSounds(app).has(Kind.DOORBELL));
    }

    private static void draft(PersonalSounds sounds, Kind kind, int index) {
        for (int i=0;i<3;i++) sample(sounds,kind,feature(index),30_000+5000L*i);
        assertTrue(sounds.ready());
    }

    @Test public void replacementTrialCannotPublishOrChangeLiveDecisions() {
        PersonalSounds sounds=app.sounds;
        Kind bell=Kind.DOORBELL;
        enroll(sounds,bell,1);
        draft(sounds,bell,4);
        assertTrue(sounds.beginTrial(50000));
        assertFalse(sounds.canSave());
        assertFalse(sounds.redo(0));
        sounds.save();
        for(int i=1000;i<=4000;i+=250)
            assertEquals(bell,sounds.observe(50000+i,evidence(bell),feature(1)));
        assertTrue(sounds.trialReport().contains("旧档案匹配过"));
        assertFalse(sounds.canSave());
        sounds.save();
        assertEquals(bell,new PersonalSounds(app).observe(55000,evidence(bell),feature(1)));
        assertTrue(sounds.beginTrial(60000));
        for(int i=1000;i<=4000;i+=250)
            assertNull(sounds.observe(60000+i,evidence(bell),feature(4)));
        assertTrue(sounds.canSave());
        assertTrue(sounds.trialReport().contains("新档案认出了"));
        sounds.save();
        PersonalSounds restored = new PersonalSounds(app);
        assertEquals(bell,restored.observe(66000,evidence(bell),feature(4)));
        assertNull(restored.observe(67000,evidence(bell),feature(1)));
    }

    @Test public void alarmAndPositiveChallengesHaveIndependentResults() {
        PersonalSounds sounds=app.sounds;
        draft(sounds,Kind.DOORBELL,1);
        assertTrue(sounds.beginTrial(50000,true));
        assertEquals(8,sounds.secondsLeft(50000));
        for(int i=1000;i<=8000;i+=250)
            sounds.observe(50000+i,evidence(Kind.DOORBELL),feature(1));
        assertTrue(sounds.trialReport().contains("当成了门铃"));
        assertFalse(sounds.canSave());
        assertTrue(sounds.beginTrial(60000));
        for(int i=1000;i<=4000;i+=250)
            sounds.observe(60000+i,evidence(Kind.DOORBELL),feature(1));
        assertFalse(sounds.canSave());
        assertTrue(sounds.beginTrial(70000,true));
        float[] clock=evidence(Kind.ALARM);
        clock[2]=.75f;
        for(int i=1000;i<=8000;i+=250) sounds.observe(70000+i,clock,feature(3));
        assertTrue(sounds.canSave());
        assertTrue(sounds.beginTrial(80000));
        sounds.observe(81500,evidence(Kind.DOORBELL),feature(1));
        sounds.finishIfDue(84000);
        assertFalse(sounds.canSave());
        assertFalse(new PersonalSounds(app).active());
    }

    @Test public void replaceOnlyOneExampleAndRejectInvalidWindows() {
        PersonalSounds sounds=app.sounds;
        Kind kind=Kind.KNOCK;
        draft(sounds,kind,1);
        assertFalse(sounds.beginTrial(45000,true));
        assertTrue(sounds.redo(1));
        assertEquals(2,sounds.count());
        assertFalse(sounds.ready());
        assertTrue(sounds.begin(kind,46000));
        sounds.observe(47500,new float[]{2,0,0,0,0,0},feature(1));
        sounds.observe(48000,new float[]{.8f,.8f,0,0,0,0},feature(1));
        sounds.finishIfDue(50000);
        assertTrue(sounds.message().contains("其他目标声"));
        assertEquals(2,sounds.count());
        sample(sounds,kind,feature(1),51000);
        assertTrue(sounds.canSave());
        sounds.cancel();
        assertFalse(sounds.canSave());
        assertFalse(sounds.active());
    }

    @Test public void calibratedBellRequiresStrongAgreementForFaintCuesAndSurvivesRestart() {
        Kind bell=Kind.DOORBELL;
        PersonalSounds sounds=app.sounds;
        float[] faint={0,.015f,0,0,0,0};
        assertTrue(sounds.begin(bell,0));
        sounds.observe(1500,faint,feature(2));
        sounds.finishIfDue(4000);
        assertEquals(0,sounds.count());
        sample(sounds,bell,feature(2),5000);
        sample(sounds,bell,feature(2),10000);
        assertTrue(sounds.begin(bell,15000));
        sounds.observe(16500,faint,feature(2));
        sounds.finishIfDue(19000);
        assertTrue(sounds.canSave());
        sounds.save();
        PersonalSounds restored=new PersonalSounds(app);
        assertEquals(bell,restored.observe(20000,faint,feature(2)));
        assertNull(restored.observe(21000,faint,feature(3)));
        assertNull(restored.observe(22000,new float[6],feature(2)));
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        prefs.edit().putString("doorbell_floor","broken").apply();
        assertNull(new PersonalSounds(app).observe(23000,faint,feature(2)));
        assertEquals(bell,new PersonalSounds(app).observe(24000,evidence(bell),feature(2)));
        sounds.forget(bell);
        assertFalse(prefs.contains("doorbell_floor"));
    }

    @Test public void unusableDraftAndCorruptStorageCannotReplaceGoodProfiles() {
        PersonalSounds s=app.sounds;
        enroll(s,Kind.DOORBELL,1);
        for(int i=0;i<3;i++) {
            float[] vec=feature(2);
            vec[3+i]=9;
            sample(s,Kind.DOORBELL,vec,30000+5000L*i);
        }
        assertTrue(s.ready());
        assertFalse(s.canSave());
        s.save();
        assertEquals(Kind.DOORBELL,new PersonalSounds(app).observe(50000,evidence(Kind.DOORBELL),feature(1)));
        var prefs=app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        prefs.edit().putString(Kind.DOORBELL.name(),"AA==").apply();
        assertFalse(new PersonalSounds(app).active());
        assertFalse(prefs.contains(Kind.DOORBELL.name()));
        assertFalse(prefs.contains("doorbell_floor"));
    }

    @Test public void proposedProfileButtonsAndCancelRemainSeparate() {
        app.listening = app.featuresAvailable = true;
        try (var page=Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var screen=page.get();
            draft(app.sounds,Kind.DOORBELL,3);
            screen.refresh();
            findButton(screen.layout,"重录第 2 次").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(2,app.sounds.count());
            sample(app.sounds,Kind.DOORBELL,feature(3),46000);
            screen.refresh();
            findButton(screen.layout,"保存前试认 · 4 秒").performClick();
            assertTrue(app.sounds.trying());
            assertEquals(View.GONE,findButton(screen.layout,"保存这三次示例").getVisibility());
            page.pause();
            assertFalse(app.sounds.trying());
            assertFalse(app.sounds.active());
        }
    }

    @Test public void strictKnockIsOptionalAndIndependentOfDoorbell() {
        PersonalSounds s=app.sounds;
        float[] similar=feature(1);
        similar[4]=6;
        Kind knock=Kind.KNOCK;
        s.setStrictKnock(true);
        assertFalse(s.strictKnock());
        enroll(s,knock,1);
        assertEquals(knock,s.observe(25000,evidence(knock),similar));
        s.setStrictKnock(true);
        PersonalSounds restored=new PersonalSounds(app);
        assertTrue(restored.strictKnock());
        assertNull(restored.observe(26000,evidence(knock),similar));
        assertEquals(knock,restored.observe(27000,evidence(knock),feature(1)));
        assertTrue(restored.beginCheck(knock,28000));
        restored.setStrictKnock(false);
        assertTrue(restored.strictKnock());
        restored.cancel();
        draft(restored,Kind.DOORBELL,5);
        restored.save();
        assertTrue(new PersonalSounds(app).strictKnock());
        restored.setStrictKnock(false);
        assertEquals(knock,restored.observe(55000,evidence(knock),similar));
        restored.setStrictKnock(true);
        restored.forget(knock);
        assertFalse(new PersonalSounds(app).strictKnock());
        assertTrue(new PersonalSounds(app).has(Kind.DOORBELL));
    }
}
