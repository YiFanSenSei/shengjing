package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowNotificationManager;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy.Kind;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class EventJourneyTest {
    private final App app = (App) RuntimeEnvironment.getApplication();
    private final NotificationManager manager = app.getSystemService(NotificationManager.class);

    private void frame(int delay, float knock, float bell, float alarm) {
        shadowOf(Looper.getMainLooper()).idleFor(delay, TimeUnit.MILLISECONDS);
        float[] scores = {knock, bell, alarm};
        long now = SystemClock.elapsedRealtime();
        var result = app.events.observe(now, scores, false, bell);
        for (var action : result.actions) Alerts.show(app, action);
        app.fieldRound.recordWindow(now, scores, result.reasons, (byte) 0);
    }

    @Test public void pendingRingUpdatesOneRecordAndPreservesOriginalFieldObservation() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        app.fieldRound.begin(app.history, app.policy);
        frame(1000, 0, .10f, 0);
        frame(250, 0, .10f, .7f);
        long first = app.latestId;
        assertTrue(app.history.find(first).uncertainRing);
        frame(250, 0, .85f, 0);
        assertEquals(first, app.latestId);
        assertEquals(1, manager.getActiveNotifications().length);
        assertEquals(Kind.DOORBELL, app.store.loadHistory().find(first).kind);
        assertEquals(EventHistory.Basis.REVISED, app.store.loadHistory().find(first).basis);
        Notification posted = manager.getActiveNotifications()[0].getNotification();
        assertTrue((posted.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
        app.fieldRound.complete(app.history);
        JSONObject export = new JSONObject(app.fieldRound.exportJson());
        assertEquals(1, export.getInt("silent_updates"));
        assertEquals(1, export.getJSONArray("phone").length());
        assertEquals("uncertain_ring", export.getJSONArray("phone").getJSONObject(0).getString("label"));
    }

    @Implements(NotificationManager.class)
    public static class RejectDoorbell extends ShadowNotificationManager {
        @Override @Implementation
        protected void notify(String tag, int id, Notification notification) {
            if ("DOORBELL".equals(notification.getChannelId())) throw new SecurityException("Rejected update");
            super.notify(tag, id, notification);
        }
    }

    private void failedCorrection(EventHistory.Delivery expected) throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Alerts.show(app, app.policy.simulate(Kind.KNOCK, 1));
        long unrelated = app.latestId;
        app.fieldRound.begin(app.history, app.policy);
        frame(1000, 0, .10f, 0);
        frame(250, 0, .10f, .7f);
        long ring = app.latestId;
        assertTrue(app.history.find(ring).uncertainRing);
        assertEquals(2, manager.getActiveNotifications().length);
        if (expected == EventHistory.Delivery.BLOCKED) manager.deleteNotificationChannel("DOORBELL");
        frame(250, 0, .85f, 0);
        assertEquals(ring, app.latestId);
        var revised = app.store.loadHistory().find(ring);
        assertEquals(Kind.DOORBELL, revised.kind);
        assertEquals(EventHistory.Basis.REVISED, revised.basis);
        assertEquals(expected, revised.delivery);
        assertEquals(EventHistory.Feedback.PENDING, revised.feedback);
        assertEquals(1, manager.getActiveNotifications().length);
        assertEquals("event:" + unrelated, manager.getActiveNotifications()[0].getTag());
        app.fieldRound.complete(app.history);
        JSONObject export = new JSONObject(app.fieldRound.exportJson());
        assertEquals(1, export.getInt("silent_updates"));
        assertEquals(1, export.getJSONArray("phone").length());
        assertEquals("uncertain_ring", export.getJSONArray("phone").getJSONObject(0).getString("label"));
    }

    @Test public void blockedCorrectionWithdrawsOnlyTheObsoleteRing() throws Exception {
        failedCorrection(EventHistory.Delivery.BLOCKED);
    }

    @Test @Config(shadows=RejectDoorbell.class)
    public void rejectedCorrectionWithdrawsOnlyTheObsoleteRing() throws Exception {
        failedCorrection(EventHistory.Delivery.FAILED);
    }

    @Test public void acknowledgedRingCannotBeReplacedByALateCorrection() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        frame(1000, 0, .10f, 0);
        frame(250, 0, .10f, .7f);
        long ring = app.latestId;
        var action = app.events.observe(SystemClock.elapsedRealtime() + 250,
                new float[]{0, .85f, 0}, false, .85f).actions.get(0);
        manager.getActiveNotifications()[0].getNotification().actions[0].actionIntent.send();
        shadowOf(Looper.getMainLooper()).idle();
        manager.deleteNotificationChannel("DOORBELL");
        Alerts.show(app, action);
        var saved = app.store.loadHistory().find(ring);
        assertEquals(EventHistory.Feedback.ACK, saved.feedback);
        assertTrue(saved.uncertainRing);
        assertEquals(EventHistory.Delivery.REQUESTED, saved.delivery);
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void blockedFollowUpDoesNotWithdrawTheOriginalKnock() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening = true;
        app.beginWait();
        frame(1000, .8f, 0, 0);
        long id = app.latestId;
        manager.deleteNotificationChannel("DOORBELL");
        frame(5000, 0, .85f, 0);
        assertEquals(id, app.latestId);
        assertEquals(EventHistory.Basis.REPEATED, app.history.find(id).basis);
        assertEquals(EventHistory.Delivery.BLOCKED, app.history.find(id).delivery);
        assertEquals(1, manager.getActiveNotifications().length);
        assertEquals("event:" + id, manager.getActiveNotifications()[0].getTag());
        assertEquals("KNOCK", manager.getActiveNotifications()[0].getNotification().getChannelId());
    }

    @Test public void companionEvidenceCountsReceivedAndReinforcedWindowsSeparately() throws Exception {
        app.fieldRound.recordCompanion(true);
        app.fieldRound.begin(app.history, app.policy);
        app.fieldRound.recordCompanion(false);
        app.fieldRound.recordCompanion(true);
        shadowOf(Looper.getMainLooper()).idleFor(1000, TimeUnit.MILLISECONDS);
        app.fieldRound.complete(app.history);
        JSONObject export = new JSONObject(app.fieldRound.exportJson());
        assertEquals(2, export.getInt("companion_received"));
        assertEquals(1, export.getInt("companion_reinforced"));
    }

    @Test public void missingRingChannelDoesNotBlockLaterBell() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        manager.deleteNotificationChannel("uncertain_ring");
        frame(1000, 0, .10f, 0);
        frame(250, 0, .10f, .7f);
        long blocked = app.latestId;
        assertEquals(EventHistory.Delivery.BLOCKED, app.history.find(blocked).delivery);
        frame(250, 0, .85f, 0);
        assertNotEquals(blocked, app.latestId);
        assertEquals(Kind.DOORBELL, app.history.find(app.latestId).kind);
        assertEquals(1, manager.getActiveNotifications().length);
        assertEquals("DOORBELL", manager.getActiveNotifications()[0].getNotification().getChannelId());
    }

    @Test public void sameVisitCanVibrateAgainUntilAnsweredAndAlarmRemainsIndependent() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.POST_NOTIFICATIONS);
        app.listening = true;
        app.beginWait();
        app.fieldRound.begin(app.history, app.policy);
        frame(1000, .8f, 0, 0);
        long first = app.latestId;
        frame(5000, .8f, 0, 0);
        assertEquals(first, app.latestId);
        assertEquals(1, app.history.snapshot().size());
        Notification reminder = manager.getActiveNotifications()[0].getNotification();
        assertEquals(0, reminder.flags & Notification.FLAG_ONLY_ALERT_ONCE);
        reminder.actions[0].actionIntent.send();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(EventHistory.Feedback.ACK, app.history.find(first).feedback);
        assertEquals(EventHistory.Basis.REPEATED, app.store.loadHistory().find(first).basis);
        frame(5000, .8f, 0, 0);
        assertEquals(0, manager.getActiveNotifications().length);
        frame(250, 0, 0, .9f);
        assertEquals(Kind.ALARM, app.history.find(app.latestId).kind);
        app.fieldRound.complete(app.history);
        JSONObject export = new JSONObject(app.fieldRound.exportJson());
        assertEquals(3, export.getJSONArray("phone").length());
        assertEquals(1, export.getInt("follow_ups"));
        long deadline=app.events.waitingUntil();
        app.setQuiet(true);
        assertTrue(app.waitRemainingMs()>0);
        app.setQuiet(false);
        assertEquals(deadline,app.events.waitingUntil());
    }
}
