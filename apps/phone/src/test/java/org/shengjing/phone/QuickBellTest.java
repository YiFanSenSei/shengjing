package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.EventHistory;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.QuickBell;
import org.shengjing.core.RingAdvisor.Advice;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class QuickBellTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final PersonalSounds sounds=app.sounds;
    private static final float[] WEAK=new float[6];

    private static float[] timbre(int band) {
        float[] feature=new float[HomeSounds.SIZE];
        feature[band]=240;
        feature[band+1]=100;
        return feature;
    }

    private static int[] pair(int low) {
        int[] pitch=new int[19];
        Arrays.fill(pitch,low|((low+33)<<9));
        return pitch;
    }

    private static Kind step(PersonalSounds sound, long at, int band) {
        return sound.observe(at,WEAK,timbre(band),pair(band),WEAK,Advice.NONE);
    }

    private static void play(PersonalSounds sound,long start,int band) {
        for (int ms=1000;ms<=4000;ms+=250) step(sound,start+ms,band);
    }

    private void enroll(long now,int band) {
        assertTrue(sounds.beginQuick(now));
        play(sounds,now,band);
        assertFalse(sounds.saveQuick());
        assertFalse(sounds.beginQuick(now+3000));
        assertTrue(sounds.beginQuick(now+5000));
        play(sounds,now+5000,band);
        assertTrue(sounds.message(),sounds.saveQuick());
    }

    private void lesson(long start,int... peaks) {
        assertTrue(sounds.beginQuick(start));
        int[] pitch=new int[19];
        int block=0;
        for (int i=0;i<peaks.length;i++) block|=peaks[i]<<(9*i);
        Arrays.fill(pitch,block);
        for (int ms=1000;ms<=4000;ms+=250)
            sounds.observe(start+ms,WEAK,timbre(40),pitch,WEAK,Advice.NONE);
    }

    @Test public void aPersistentAlternateCanWinButOnlyOneOriginalTemplateIsSaved() {
        lesson(0,40,73,100);
        lesson(5000,40,100);
        assertTrue(sounds.quick.canRecheck());
        assertFalse(new PersonalSounds(app).hasBell());
        assertTrue(sounds.saveQuick());
        var loaded=new PersonalSounds(app);
        assertNull(step(loaded,10000,40));
        assertNull(step(loaded,10250,40));
        int[] alternate=new int[19];
        Arrays.fill(alternate,40 | (100<<9));
        assertNull(loaded.observe(10500,WEAK,timbre(40),alternate,WEAK,Advice.NONE));
        assertEquals(Kind.DOORBELL,loaded.observe(10750,WEAK,timbre(40),alternate,WEAK,Advice.NONE));
        assertTrue(sounds.undoQuick());
        assertFalse(new PersonalSounds(app).hasBell());
    }

    @Test public void aShortAlternateOrMixedTrialCannotPassAndTheNextAttemptStartsClean() {
        lesson(0,40,73,100);
        int[] alternate=new int[19];
        Arrays.fill(alternate,40 | (100<<9));
        for (int i=1; i<=2; i++) {
            assertTrue(sounds.beginQuick(i*5000));
            for (int ms=1000;ms<=4000;ms+=250) {
                int[] pitch=i==1 && ms>1250 ? pair(140) : alternate;
                sounds.observe(i*5000L+ms,WEAK,timbre(40),pitch,WEAK,
                        i==2 && ms==3750 ? Advice.CONFLICT : Advice.NONE);
            }
            assertFalse(sounds.saveQuick());
            assertTrue(sounds.message(),sounds.message().contains(i==1 ? "时间太短" : "干扰声"));
        }
        lesson(15000,40,100);
        assertTrue(sounds.saveQuick());
    }

    @Test public void oneRememberedInterferenceFrameVetoesAllCandidatesEvenAfterATentativeHit() {
        int[] reference=new int[19], alternate=new int[19];
        Arrays.fill(reference,40 | (73<<9) | (100<<18));
        Arrays.fill(alternate,40 | (100<<9));
        var first=new QuickBell.Capture(null);
        for (int ms=1000;ms<=4000;ms+=250)
            first.add(ms,reference,timbre(40),WEAK,WEAK,Advice.NONE,false);
        var trial=first.draft().trial();
        for (int ms=1000;ms<=4000;ms+=250) {
            trial.add(ms,alternate,timbre(40),WEAK,WEAK,Advice.NONE,ms==3750);
            if (ms==3000) assertTrue(trial.detected());
        }
        assertTrue(trial.complete());
        assertTrue(trial.conflict());
        assertFalse(trial.detected());
        assertNull(trial.selected());
    }

    @Test public void extraCheckLocksTheChoiceAndCannotOverwriteAnOldProfileOnFailure() {
        enroll(0,90);
        lesson(10000,40,73,100);
        lesson(15000,40,100);
        assertTrue(sounds.quick.canRecheck());
        lesson(20000,40,73); // Valid primary, but it is no longer the selected pair.
        assertFalse(sounds.saveQuick());
        assertTrue(sounds.message(),sounds.message().contains("相同的两个音调"));
        assertTrue(sounds.quick.locked());
        assertTrue(sounds.beginQuick(25000));
        int[] alternate=new int[19];
        Arrays.fill(alternate,40 | (100<<9));
        for (int ms=1000;ms<=4000;ms+=250)
            sounds.observe(25000+ms,WEAK,timbre(120),alternate,WEAK,Advice.NONE);
        assertFalse(sounds.saveQuick());
        assertTrue(sounds.message(),sounds.message().contains("音色"));
        var restored=new PersonalSounds(app);
        assertNull(step(restored,30000,90));
        assertEquals(Kind.DOORBELL,step(restored,30250,90));
        lesson(35000,40,100);
        assertTrue(sounds.quick.canSave());
        assertFalse(sounds.quick.canRecheck());
        assertFalse(sounds.beginQuick(40000));
        assertTrue(sounds.saveQuick());
        assertTrue(sounds.quick.restoresProfile());
        assertTrue(sounds.undoQuick());
        assertNull(step(sounds,41000,90));
        assertEquals(Kind.DOORBELL,step(sounds,41250,90));
    }

    @Test public void interruptedWrongOrMixedTrialCannotInstallOrDisplaceOldReference() {
        assertTrue(sounds.beginQuick(0));
        for (int ms=1000;ms<=4000;ms+=250) if(ms!=2250)step(sounds,ms,40);
        assertFalse(sounds.quick.busy());
        enroll(5000,40);
        assertTrue(sounds.beginQuick(15000));
        play(sounds,15000,60);
        assertTrue(sounds.quick.hasDraft());
        assertFalse(sounds.begin(Kind.DOORBELL,19100));
        assertTrue(sounds.beginQuick(20000));
        play(sounds,20000,70);
        assertFalse(sounds.saveQuick());
        assertTrue(sounds.beginQuick(25000));
        for (int ms=1000;ms<=4000;ms+=250) {
            float[] raw=WEAK.clone();
            if(ms==3250)raw[2]=.90f;
            sounds.observe(25000+ms,raw,timbre(60),pair(60),raw,Advice.NONE);
        }
        assertFalse(sounds.saveQuick());
        sounds.cancel();
        PersonalSounds restarted=new PersonalSounds(app);
        assertNull(step(restarted,30000,40));
        assertEquals(Kind.DOORBELL,step(restarted,30250,40));
        assertNull(step(restarted,30500,60));
        assertNull(step(restarted,30750,60));
        assertFalse(restarted.undoQuick());
    }

    @Test public void pauseUndoRestoreAndDeletionDoNotRewriteOrdinaryOrMelodyData() {
        enroll(0,40);
        assertTrue(sounds.active());
        assertFalse(sounds.has(Kind.DOORBELL));
        assertTrue(sounds.undoQuick());
        assertFalse(new PersonalSounds(app).hasBell());
        assertFalse(sounds.undoQuick());
        enroll(10000,40);
        sounds.setBellPaused(true);
        enroll(20000,70);
        assertTrue(new PersonalSounds(app).bellPaused());
        assertNull(step(sounds,30500,70));
        assertNull(step(sounds,30750,70));
        assertTrue(sounds.beginCheck(Kind.DOORBELL,31000));
        play(sounds,31000,70);
        assertTrue(sounds.message(),sounds.message().contains("快速示例匹配"));
        assertTrue(sounds.undoQuick());
        assertTrue(sounds.bellPaused());
        sounds.setBellPaused(false);
        assertNull(step(sounds,36000,40));
        assertEquals(Kind.DOORBELL,step(sounds,36250,40));
        sounds.forget(Kind.DOORBELL);
        assertFalse(sounds.undoQuick());
        assertFalse(new PersonalSounds(app).hasBell());
    }

    @Test public void oneToneBadFramesCompetingAlarmsOrTimingBreaksBlockMatching() {
        enroll(0,40);
        long now=10000;
        for (int i=0;i<3;i++) {
            int[] oneTone=new int[19];
            Arrays.fill(oneTone,40);
            assertNull(sounds.observe(now+=250,WEAK,timbre(40),oneTone,WEAK,Advice.NONE));
            assertNull(sounds.observe(now+=250,WEAK,timbre(40),pair(40),WEAK,Advice.ROOM_CLOCK));
            assertNull(sounds.observe(now+=250,WEAK,timbre(40),pair(40),WEAK,Advice.CONFLICT));
            assertNull(sounds.observe(now+=250,WEAK,timbre(70),pair(40),WEAK,Advice.NONE));
        }
        assertNull(step(sounds,now+=250,40));
        assertNull(step(sounds,now+=500,40));
        assertNull(sounds.observe(now+=250,WEAK,timbre(40)));
        assertNull(step(sounds,now+=250,40));
        assertNull(sounds.observe(now+=250,WEAK,timbre(40),pair(40),new float[]{0,0,.40f},Advice.NONE));
        assertNull(step(sounds,now+=250,40));
        assertEquals(Kind.DOORBELL,step(sounds,now+250,40));
    }

    @Test public void corruptOrRemovedQuickExampleCannotDamageAnOrdinaryProfile() {
        enroll(0,40);
        float[] raw=WEAK.clone();
        raw[1]=.20f;
        for (int i=0;i<3;i++) {
            long start=10000+i*5000;
            assertTrue(sounds.begin(Kind.DOORBELL,start));
            sounds.observe(start+1500,raw,timbre(90));
            sounds.finishIfDue(start+4000);
        }
        sounds.save();
        assertTrue(sounds.quick.has());
        assertTrue(sounds.has(Kind.DOORBELL));
        assertFalse(sounds.quick.canUndo());
        assertTrue(sounds.forgetQuick());
        assertTrue(new PersonalSounds(app).has(Kind.DOORBELL));
        enroll(30000,40);
        var prefs=app.getSharedPreferences("home_yamnet_v1",Context.MODE_PRIVATE);
        String key="quick_chime_v1";
        byte[] bytes=android.util.Base64.decode(prefs.getString(key,""),android.util.Base64.NO_WRAP);
        assertNotNull(QuickBell.decode(bytes));
        bytes[200]^=1;
        assertNull(QuickBell.decode(bytes));
        prefs.edit().putString(key,android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)).apply();
        PersonalSounds restarted=new PersonalSounds(app);
        assertFalse(restarted.quick.has());
        assertFalse(prefs.contains(key));
        assertEquals(Kind.DOORBELL,restarted.observe(40500,raw,timbre(90)));
    }

    @Test public void screenRequiresExplicitSaveDiscardsDraftOnPauseAndConfirmsDeletion() {
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        try (var page=Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var ui=page.get();
            var start=findButton(ui.layout,"采集一次门铃 · 4 秒");
            var trial=findButton(ui.layout,"再按一次试认 · 4 秒");
            var save=findButton(ui.layout,"确认保存快速示例");
            assertFalse(start.isEnabled());
            app.listening=app.featuresAvailable=true;
            ui.refresh();
            assertTrue(start.isEnabled());
            start.performClick();
            play(sounds,SystemClock.elapsedRealtime(),40);
            ui.refresh();
            assertEquals(View.VISIBLE,trial.getVisibility());
            assertEquals(View.GONE,save.getVisibility());
            page.pause();
            assertFalse(sounds.quick.busy());
            page.resume();
            ui.refresh();
            start.performClick();
            play(sounds,SystemClock.elapsedRealtime(),40);
            shadowOf(Looper.getMainLooper()).idleFor(4500,TimeUnit.MILLISECONDS);
            ui.refresh();
            trial.performClick();
            play(sounds,SystemClock.elapsedRealtime(),40);
            ui.refresh();
            assertEquals(View.VISIBLE,save.getVisibility());
            var recheck=findButton(ui.layout,"换个位置再核对 · 4 秒");
            assertEquals(View.VISIBLE,recheck.getVisibility());
            shadowOf(Looper.getMainLooper()).idleFor(4500,TimeUnit.MILLISECONDS);
            recheck.performClick();
            assertEquals(View.GONE,save.getVisibility());
            play(sounds,SystemClock.elapsedRealtime(),40);
            ui.refresh();
            assertEquals(View.VISIBLE,save.getVisibility());
            assertEquals(View.GONE,recheck.getVisibility());
            assertFalse(new PersonalSounds(app).hasBell());
            save.performClick();
            assertTrue(new PersonalSounds(app).hasBell());
            findButton(ui.layout,"删除快速示例").performClick();
            assertTrue(new PersonalSounds(app).hasBell());
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(new PersonalSounds(app).hasBell());
            assertFalse(sounds.undoQuick());
        }
    }

    @Test public void undoNeedsConfirmationAndOldDialogsCannotRemoveAReplacement() {
        try (var page=Robolectric.buildActivity(SoundLearningActivity.class).setup()) {
            var ui=page.get();
            enroll(0,40);
            ui.refresh();
            var undo=findButton(ui.layout,"撤销快速学习（仅限本页）");
            undo.performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(new PersonalSounds(app).hasBell());
            findButton(ui.layout,"删除快速示例").performClick();
            var old=ShadowAlertDialog.getLatestAlertDialog();
            enroll(10000,80);
            old.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(sounds.quick.restoresProfile());
            undo.performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(sounds.quick.canUndo());
            var loaded=new PersonalSounds(app);
            assertNull(step(loaded,20500,40));
            assertEquals(Kind.DOORBELL,step(loaded,20750,40));
            findButton(ui.layout,"删除快速示例").performClick();
            var closed=ShadowAlertDialog.getLatestAlertDialog();
            page.pause();
            assertFalse(closed.isShowing());
            closed.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(new PersonalSounds(app).hasBell());
        }
    }

    @Test public void verifiedQuickProfileReachesHistoryThroughTheListeningService() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        enroll(0,40);
        var service=Robolectric.buildService(ListeningService.class).create();
        try {
            app.sessionReport.begin(SystemClock.elapsedRealtime());
            var diagnostics=new org.shengjing.core.AudioDiagnostics();
            for (int i=0;i<3;i++) {
                shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS);
                SoundDetector.Result frame=new SoundDetector.Result();
                frame.embedding=timbre(40);
                frame.pitches=pair(40);
                service.get().handleFrame(frame,SystemClock.elapsedRealtime(),diagnostics,-30,12);
            }
            assertEquals(1,app.history.snapshot().size());
            var saved=app.store.loadHistory().find(app.latestId);
            assertEquals(Kind.DOORBELL,saved.kind);
            assertEquals(EventHistory.Basis.PERSONAL,saved.basis);
            new FeedbackReceiver().onReceive(app,new Intent().setAction("FALSE_ALARM").putExtra("id",saved.id));
            Intent intent=new Intent(app,HistoryActivity.class).putExtra("eventId",saved.id);
            try (var page=Robolectric.buildActivity(HistoryActivity.class,intent).setup()) {
                assertTrue(sounds.quick.has());
                assertFalse(sounds.bellPaused());
                assertNotNull(findButton(page.get().layout,"管理门铃示例"));
            }
        } finally { service.destroy(); }
    }

    @Test public void reviewingARealBellOnlyOffersASeparateLessonWithoutCopyingHistoryOrStartingCapture() {
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        var frame=app.events.observe(SystemClock.elapsedRealtime(),new float[]{0,.21f,.62f},false,.21f,true,null);
        var entry=app.events.record(frame.actions.get(0),System.currentTimeMillis(),EventHistory.Delivery.REQUESTED);
        var intent=new Intent(app,HistoryActivity.class).putExtra("eventId",entry.id);
        try (var page=Robolectric.buildActivity(HistoryActivity.class,intent).setup()) {
            var ui=page.get();
            assertNull(findButton(ui.layout,"去学习自家门铃"));
            findButton(ui.layout,"是门铃").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(PlanPanelTest.shows(ui.layout,"没有保存录音"));
            findButton(ui.layout,"去学习自家门铃").performClick();
            Intent next=shadowOf(ui).getNextStartedActivity();
            assertEquals(SoundLearningActivity.class.getName(),next.getComponent().getClassName());
            assertNull(next.getExtras());
            assertFalse(app.listening);
            assertFalse(sounds.quick.busy());
            assertFalse(sounds.hasBell());
            assertEquals(EventHistory.RingReview.DOORBELL,app.history.find(entry.id).review);
        }
    }

    @Test public void anUnrelatedTonalAlarmCannotBorrowTheSignatureOfSequentialNotes() {
        // Same pitches and timbre, but the alarm sounds both notes together.
        int[] successive=new int[19];
        Arrays.fill(successive,0,9,40);
        Arrays.fill(successive,9,19,73);
        assertTrue(sounds.beginQuick(0));
        for (int ms=1000;ms<=4000;ms+=250)
            sounds.observe(ms,WEAK,timbre(40),successive,WEAK,Advice.NONE);
        assertTrue(sounds.quick.hasDraft());
        assertTrue(sounds.beginQuick(5000));
        play(sounds,5000,40);
        assertFalse(sounds.quick.canSave());
        assertTrue(sounds.message(),sounds.message().contains("节奏不同"));
        assertTrue(sounds.beginQuick(10000));
        for (int ms=1000;ms<=4000;ms+=250)
            sounds.observe(10000+ms,WEAK,timbre(40),successive,WEAK,Advice.NONE);
        assertTrue(sounds.saveQuick());
        assertNull(step(sounds,16000,40));
        assertNull(step(sounds,16250,40));
    }
}
