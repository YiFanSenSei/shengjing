package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.shows;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.SystemClock;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import org.shengjing.core.AudioDiagnostics;
import org.shengjing.core.EventHistory.Basis;
import org.shengjing.core.EventHistory.RingReview;
import org.shengjing.core.HomeRequest;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.Policy;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.RingAdvisor;
import org.shengjing.core.VisitIntent;

/** Exercise the queue, event routing, task and history with synthetic model results. No recorder. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class VisitFocusFlowTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private ServiceController<ListeningService> service;
    private final AudioDiagnostics stats=new AudioDiagnostics();
    private static long now(){return SystemClock.elapsedRealtime();}

    @Before public void prepare(){
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        service=Robolectric.buildService(ListeningService.class).create();
        ReflectionHelpers.setField(service.get(),"running",true);
        ReflectionHelpers.setField(service.get(),"session",app.audioSession);
        app.listening=true;
        app.policy.setEnhanced(true);
        app.policy.setTemporal(true);
        app.sessionReport.begin(now());
        app.sessionReport.completedWindow(now());
        app.featuresAvailable=true;
    }

    @After public void finish(){service.destroy();}

    private void start(){
        assertTrue(app.startPlan(app.assistant.draft(VisitIntent.Goal.FAMILY,5,VisitIntent.Mode.AUTO)));
        assertEquals(app.assistant.token(),app.events.bellFocus(now()));
    }

    private SoundDetector.Result candidate(){
        SoundDetector.Result frame=new SoundDetector.Result();
        frame.visitCandidate=app.events.bellFocus(now());
        assertTrue(frame.visitCandidate>=0);
        frame.raw[1]=.02f;
        return frame;
    }

    private void consume(SoundDetector.Result frame){
        service.get().handleFrame(frame,now(),stats,-40,7);
    }

    private void only(Kind kind,Basis basis){
        assertEquals(1,app.history.snapshot().size());
        var saved=app.store.loadHistory().find(app.latestId);
        assertNotNull(saved);
        assertFalse(saved.simulated);
        assertEquals(kind,saved.kind);
        assertEquals(basis,saved.basis);
    }

    private Runnable queued(){
        Runnable drain=ReflectionHelpers.getField(service.get(),"batch");
        CaptureInbox inbox=ReflectionHelpers.getField(drain,"inbox");
        assertTrue(inbox.offer(new CaptureInbox.Window(app.policy.evidenceRevision(),now(),-40,5,candidate())));
        return drain;
    }

    private Notification notification(long id){
        for(var item:app.getSystemService(NotificationManager.class).getActiveNotifications())
            if(("event:"+id).equals(item.getTag()))return item.getNotification();
        throw new AssertionError("Missing event notification");
    }

    private Notification.Action action(long id,String title){
        for(var action:notification(id).actions)if(title.contentEquals(action.title))return action;
        return null;
    }

    private long uncertain(){
        var frame=new SoundDetector.Result();
        frame.ring=RingAdvisor.Advice.CONFLICT;
        frame.raw[2]=.84f;
        consume(frame);
        only(Kind.ALARM,Basis.AMBIGUOUS);
        assertTrue(app.history.find(app.latestId).uncertainRing);
        return app.latestId;
    }

    @Test public void uncertainRingOpensItsOwnReviewAndLeavesTheVisitRunning(){
        start();
        long token=app.assistant.token();
        long id=uncertain();
        assertEquals("等候中，请核对门口和闹钟。等候会继续。",
                notification(id).extras.getString(Notification.EXTRA_TEXT));
        assertNull(action(id,"查看等候"));
        assertNull(action(id,"核对任务"));
        Notification.Action review=action(id,"核对铃声");
        assertNotNull(review);
        assertTrue(app.assistant.linkedId()<0);
        Alerts.show(app,app.policy.simulate(Kind.KNOCK,now()));
        assertNotEquals(id,app.latestId);
        Intent intent=shadowOf(review.actionIntent).getSavedIntent();
        assertEquals(HistoryActivity.class.getName(),intent.getComponent().getClassName());
        assertEquals(id,intent.getLongExtra("eventId",-1));
        try(var page=Robolectric.buildActivity(HistoryActivity.class,intent).setup()){
            assertTrue(shows(page.get().layout,"刚才是什么铃声？"));
            click(page.get(),"是门铃");
            ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            shadowOf(android.os.Looper.getMainLooper()).idle();
        }
        assertEquals(RingReview.DOORBELL,app.store.loadHistory().find(id).review);
        assertEquals(RingReview.NONE,app.history.find(app.latestId).review);
        assertTrue(app.assistant.active());
        assertEquals(token,app.assistant.token());
    }

    @Test public void uncertainRingInCombinedPlanIsNotAssignedUntilTheUserChooses(){
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时，留意闹钟20分钟").items)));
        long id=uncertain();
        assertNotNull(action(id,"核对铃声"));
        assertNull(action(id,"核对任务"));
        assertEquals(0,app.home.candidates(id));
        assertTrue(app.reviewRing(app.history.find(id),RingReview.ALARM));
        assertNotNull(app.home.pending(true));
        assertNull(app.home.pending(false));
        assertEquals(2,app.home.count());
        assertTrue(app.events.bellFocus(now())>=0);
    }

    @Test public void quickWaitDoesNotClaimAnUncertainRingingEvent(){
        app.beginWait();
        assertTrue(app.waitRemainingMs()>0);
        assertNull(action(uncertain(),"核对铃声"));
    }

    @Test public void replacingAWaitBeforePostingCannotGiveItsSuccessorTheOldReview(){
        start();
        long token=app.assistant.token();
        var observed=app.events.observe(now(),new float[]{0,0,.84f},false,0,true);
        assertEquals(1,observed.actions.size());
        var old=observed.actions.get(0);
        assertEquals(token,old.waitId());
        assertTrue(old.alert.uncertainRing);
        app.endWait();
        start();
        assertNotEquals(token,app.assistant.token());
        Alerts.show(app,old);
        only(Kind.ALARM,Basis.AMBIGUOUS);
        assertNull(action(app.latestId,"核对铃声"));
        assertTrue(app.assistant.linkedId()<0);
    }

    @Test public void householdDraftExplainsVisitTradeoffButAClockOnlyDraftDoesNot(){
        for(boolean visitor:new boolean[]{true,false}){
            try(var page=Robolectric.buildActivity(HomeActivity.class).setup()){
                var screen=page.get();
                input(screen.layout).setText(visitor?"等家人半小时，留意闹钟20分钟":"留意闹钟20分钟");
                click(screen,"生成家庭计划");
                assertTrue(shows(screen.layout,"确认并开始"));
                assertEquals(visitor,shows(screen.layout,SoundDetector.VISIT_HINT));
                assertTrue(app.events.bellFocus(now())<0);
                if(!visitor){
                    click(screen,"确认并开始");
                    assertTrue(app.events.bellFocus(now())<0);
                    assertNull(action(uncertain(),"核对铃声"));
                    app.home.stopGroup(true,now());
                }
            }
        }
    }

    @Test public void previewNeedsConfirmationAndAFalseBellOnlyRemovesTheExtraSignal(){
        try(var page=Robolectric.buildActivity(VisitActivity.class).setup()){
            var screen=page.get();
            input(screen.layout).setText("半小时内等快递，别反复提醒");
            click(screen,"帮我安排");
            assertTrue(shows(screen.layout,"门铃"));
            assertTrue(shows(screen.layout,"其他铃声") || shows(screen.layout,"误报"));
            assertTrue(app.events.bellFocus(now())<0);
            click(screen,"确认并开始等候");
            SystemClock.sleep(250);
            consume(candidate());
            only(Kind.DOORBELL,Basis.VISIT_BELL);
            assertTrue(Basis.VISIT_BELL.explanation.contains("核对"));
            long event=app.latestId;
            assertEquals(event,app.assistant.linkedId());
            Runnable pending=queued();
            new FeedbackReceiver().onReceive(app,new Intent("FALSE_ALARM").putExtra("id",event));
            assertTrue(app.assistant.active());
            assertTrue(app.events.bellFocus(now())<0);
            pending.run();
            assertEquals(1,app.history.snapshot().size());
            assertEquals(event,app.latestId);
        }
    }

    @Test public void oldQueueCannotCrossAPauseControlsOrReplacementEvenWhenReenabled(){
        start();
        Runnable pending=queued();
        app.setQuiet(true);
        app.setQuiet(false);
        pending.run();
        pending=queued();
        app.policy.setEnhanced(false);
        app.policy.setEnhanced(true);
        pending.run();
        pending=queued();
        app.policy.setTemporal(false);
        app.policy.setTemporal(true);
        pending.run();
        pending=queued();
        app.policy.setEnabled(Kind.DOORBELL,false);
        app.policy.setEnabled(Kind.DOORBELL,true);
        pending.run();
        assertEquals(1,app.sessionReport.windows);
        pending=queued();
        long old=app.assistant.token();
        app.endWait();
        start();
        assertNotEquals(old,app.assistant.token());
        pending.run();
        assertTrue(app.history.snapshot().isEmpty());
        SystemClock.sleep(250);
        queued().run();
        only(Kind.DOORBELL,Basis.VISIT_BELL);
    }

    @Test public void expiredWindowDoesNotFireButValidQueuedSoundSurvivesAnExtension(){
        assertTrue(app.startHome(app.home.draft(HomeRequest.parse("等家人半小时").items)));
        Runnable pending=queued();
        SystemClock.sleep(ListeningMeter.EXPIRY_MS+1);
        pending.run();
        assertTrue(app.history.snapshot().isEmpty());
        assertEquals(1,app.sessionReport.meter.expired);
        pending=queued();
        var task=app.home.tasks().get(0);
        var change=app.home.adjust(task,5,VisitIntent.Mode.ONCE,now());
        SystemClock.sleep(250);
        assertTrue(app.home.apply(change,now()));
        pending.run();
        only(Kind.DOORBELL,Basis.VISIT_BELL);
        assertEquals(1,app.home.candidates(app.latestId));
    }

    @Test public void alarmAtTheEnhancedThresholdBeatsTheVisitSupplement(){
        start();
        var frame=candidate();
        frame.raw[2]=Policy.ENHANCED_THRESHOLD;
        consume(frame);
        only(Kind.ALARM,Basis.LOCAL);
        assertTrue(app.assistant.linkedId()<0);
        assertNull(action(app.latestId,"核对铃声"));
        assertNull(action(app.latestId,"查看等候"));
    }

    @Test public void quickWaitDoesNotAdoptAnOldPlanOrLoseStrongBells(){
        start();
        Runnable old=queued();
        app.endWait();
        app.beginWait();
        assertTrue(app.waitRemainingMs()>0);
        assertTrue(app.events.bellFocus(now())<0);
        old.run();
        assertTrue(app.history.snapshot().isEmpty());
        SystemClock.sleep(250);
        SoundDetector.Result ordinary=new SoundDetector.Result();
        ordinary.raw[1]=.90f;
        consume(ordinary);
        only(Kind.DOORBELL,Basis.LOCAL);
    }

    @Test public void ordinaryKnockKeepsItsBasis(){
        start();
        var frame=candidate();
        frame.raw[0]=Policy.ENHANCED_THRESHOLD;
        consume(frame);
        only(Kind.KNOCK,Basis.LOCAL);
    }

    @Test public void priorClockClassificationIsNotReplacedByAVisitSuggestion(){
        start();
        var frame=candidate();
        frame.ring=RingAdvisor.Advice.ROOM_CLOCK;
        consume(frame);
        only(Kind.ALARM,Basis.ROOM_CLOCK);
    }

    @Test public void strongBellKeepsItsIndependentExplanation(){
        start();
        var frame=candidate();
        frame.raw[1]=.98f;
        consume(frame);
        only(Kind.DOORBELL,Basis.LOCAL);
    }

    @Test public void personalClockWinsEvenBelowTheOrdinaryAlarmThreshold(){
        float[] feature=new float[HomeSounds.SIZE];
        feature[5]=10;
        for(int i=0;i<HomeSounds.EXAMPLES;i++){
            long start=5000L*i;
            assertTrue(app.sounds.begin(Kind.ALARM,start));
            app.sounds.observe(start+1500,new float[]{0,0,.18f,0,0,0},feature.clone());
            app.sounds.finishIfDue(start+4000);
        }
        assertTrue(app.sounds.ready());
        app.sounds.save();
        start();
        var frame=candidate();
        frame.raw[2]=.1f;
        frame.embedding=feature;
        consume(frame);
        only(Kind.ALARM,Basis.PERSONAL);
        assertTrue(app.assistant.linkedId()<0);
    }
}
