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

    private void handleClock(boolean enabled) {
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
                    frame.ring=org.shengjing.core.RingAdvisor.Advice.TWO_NOTES;
                }
                service.get().handleFrame(frame,SystemClock.elapsedRealtime(),diagnostics,-27,12);
            }
            assertEquals(1,app.history.snapshot().size());
            var saved=app.store.loadHistory().find(app.latestId);
            assertEquals(enabled?Kind.ALARM:Kind.DOORBELL,saved.kind);
            assertFalse(saved.uncertainRing);
            assertEquals(enabled?org.shengjing.core.EventHistory.Basis.PERSONAL:
                    org.shengjing.core.EventHistory.Basis.TWO_NOTES,saved.basis);
        } finally { service.destroy(); }
    }

    @Test public void personalAlarmOutweighsWeakDoorbellAcrossServiceAndHistory() {
        handleClock(true);
    }

    @Test public void disabledPersonalAlarmDoesNotBlockTheDoorbellAdvisor() {
        handleClock(false);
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
        enroll(app.sounds, Kind.ALARM, 4);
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
}
