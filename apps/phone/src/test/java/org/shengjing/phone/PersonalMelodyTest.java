package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Context;
import android.os.SystemClock;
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
public class PersonalMelodyTest {
    private final App app = (App)RuntimeEnvironment.getApplication();

    static int[] window(int end, boolean reverse) {
        int[] bins = new int[19];
        for (int i=0; i<19; i++) {
            int t = end-950+i*50;
            if (t >= 600 && t < 1100) bins[i] = reverse ? 48 : 64;
            if (t >= 1200 && t < 2000) bins[i] = reverse ? 64 : 48;
        }
        return bins;
    }

    static int ring(PersonalSounds sound, long start, boolean reverse, boolean alarm) {
        float[] embedding = new float[HomeSounds.SIZE];
        embedding[0] = 1;
        int hits = 0;
        for (int t=1000; t<=4000; t+=250) {
            float[] scores = {0,0,alarm ? .65f : 0,0,0,0};
            Kind k = sound.observe(start+t,scores,embedding,window(t,reverse),scores,RingAdvisor.Advice.NONE);
            if (k == Kind.DOORBELL) hits++;
        }
        return hits;
    }

    static void draft(PersonalSounds sound) {
        for (long t=0; t<15000; t+=5000) {
            assertTrue(sound.melody.begin(t,false));
            assertEquals(0,ring(sound,t,false,false));
        }
        assertTrue(sound.melody.canSave());
    }

    @Test public void separateVerificationAndExplicitSaveSurviveRestart() {
        var s = app.sounds;
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        var before = prefs.getAll();
        draft(s);
        assertEquals(before,prefs.getAll());
        assertTrue(s.melody.begin(15000,true));
        assertEquals(0,ring(s,15000,true,false));
        assertFalse(s.melody.canSave());
        s.melody.save(19000);
        assertFalse(s.melody.has());
        assertEquals(3,s.melody.count());
        assertTrue(s.melody.begin(20000,true));
        assertEquals(0,ring(s,20000,false,false));
        assertTrue(s.melody.canSave());
        s.melody.save(24000);
        assertEquals(before.size()+1,prefs.getAll().size());
        s = new PersonalSounds(app);
        assertTrue(s.melody.has());
        assertFalse(s.has(Kind.DOORBELL));
        assertTrue(s.active());
        assertEquals(1,ring(s,25000,false,false));
        assertEquals(0,ring(s,30000,true,false));
        assertEquals(0,ring(s,35000,false,true));
        s.setBellPaused(true);
        s = new PersonalSounds(app);
        assertTrue(s.bellPaused());
        assertEquals(0,ring(s,40000,false,false));
        s.setBellPaused(false);
        assertEquals(1,ring(s,45000,false,false));
        s.forgetMelody();
        assertFalse(new PersonalSounds(app).hasBell());
        assertEquals(before,prefs.getAll());
    }

    @Test public void interruptedSamplesAndAbandonedReplacementCannotChangeSavedMelody() {
        var s = app.sounds;
        draft(s);
        s.melody.redo(1);
        assertFalse(s.melody.canSave());
        assertEquals(2,s.melody.count());
        assertTrue(s.melody.begin(15000,false));
        s.melody.finishIfDue(19000);
        assertEquals(2,s.melody.count());
        s.melody.begin(20000,false);
        ring(s,20000,false,false);
        s.melody.save(24000);
        s.melody.begin(25000,false);
        ring(s,25000,true,false);
        s.cancel();
        assertFalse(s.melody.busy());
        assertEquals(1,ring(s,30000,false,false));
        s.forget(Kind.DOORBELL);
        assertFalse(new PersonalSounds(app).melody.has());
    }

    @Test public void damagedEntryIsIgnored() {
        var prefs = app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        prefs.edit().putInt("bell_sequence_v1",3).apply();
        assertFalse(new PersonalSounds(app).hasBell());
        assertFalse(prefs.contains("bell_sequence_v1"));
    }

    @Test public void serviceHonorsPreferenceAndRecordsTheReasonForAMelodyAlert() {
        var s = app.sounds;
        draft(s);
        s.melody.save(0);
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        var service = Robolectric.buildService(ListeningService.class).create();
        try {
            var clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper());
            app.sessionReport.begin(SystemClock.elapsedRealtime());
            var diagnostics = new org.shengjing.core.AudioDiagnostics();
            for (boolean enabled : new boolean[]{false,true}) {
                app.policy.setEnabled(Kind.DOORBELL,enabled);
                clock.idleFor(1,java.util.concurrent.TimeUnit.SECONDS);
                for (int t=1000; t<=4000; t+=250) {
                    clock.idleFor(250,java.util.concurrent.TimeUnit.MILLISECONDS);
                    var frame = new SoundDetector.Result();
                    frame.topLabel = "Silence";
                    frame.topScore = .9f;
                    frame.embedding = new float[HomeSounds.SIZE];
                    frame.embedding[0] = 1;
                    frame.pitches = window(t,false);
                    service.get().handleFrame(frame,SystemClock.elapsedRealtime(),diagnostics,-28,10);
                }
                assertEquals(enabled ? 1 : 0,app.history.snapshot().size());
            }
            var entry = app.store.loadHistory().find(app.latestId);
            assertEquals(Kind.DOORBELL,entry.kind);
            assertEquals(org.shengjing.core.EventHistory.Basis.MELODY,entry.basis);
        } finally {
            service.destroy();
        }
    }

    @Test public void pageRequiresEnabledRecognitionAndDropsDraftOnExit() {
        var s = app.sounds;
        app.listening = app.featuresAvailable = true;
        app.policy.setTemporal(false);
        try (var page = Robolectric.buildActivity(MelodyLearningActivity.class).setup()) {
            var screen = page.get();
            var learn = findButton(screen.getWindow().getDecorView(),"采集第 1 次 · 4 秒");
            assertFalse(learn.isEnabled());
            app.policy.setEnhanced(true);
            app.policy.setTemporal(true);
            screen.refresh();
            assertTrue(learn.isEnabled());
            long start = SystemClock.elapsedRealtime();
            learn.performClick();
            assertTrue(s.melody.capturing());
            ring(s,start+10,false,false);
            assertEquals(1,s.melody.count());
        }
        assertFalse(s.melody.busy());
        assertFalse(s.melody.has());
    }
}
