package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.Manifest;
import android.os.Looper;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.Policy;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class FieldExportTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    @Test public void uncertainRingKeepsItsLabelOnWristHistoryAndExport() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        app.policy.setTemporal(true);
        app.fieldRound.begin(app.history,app.policy);
        app.policy.observeWindow(Policy.Kind.ALARM,.1f,750,false,.3f);
        Policy.Alert alert=app.policy.observeWindow(Policy.Kind.ALARM,.7f,1000,false,.3f).alert;
        Alerts.show(app,alert);
        var entry=app.store.loadHistory().find(app.latestId);
        assertTrue(entry.uncertainRing);
        assertEquals(Policy.UNCERTAIN_TITLE,entry.title());
        var manager=app.getSystemService(android.app.NotificationManager.class);
        var posted=manager.getActiveNotifications();
        assertEquals(1,posted.length);
        assertEquals("uncertain_ring",posted[0].getNotification().getChannelId());
        assertEquals(Policy.UNCERTAIN_TITLE,posted[0].getNotification().extras.getString(android.app.Notification.EXTRA_TITLE));
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.complete(app.history);
        var report=new JSONObject(app.fieldRound.exportJson());
        assertEquals("uncertain_ring",report.getJSONArray("phone").getJSONObject(0).getString("label"));
    }

    @Test public void freezesRelativeEventsAndOmitsWatchAssumptions() throws Exception {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        app.fieldRound.begin(app.history,app.policy);
        Alerts.show(app,app.policy.simulate(Policy.Kind.DOORBELL,0));
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.recordWindow(android.os.SystemClock.elapsedRealtime(),
            new float[]{.9f,.02f,.01f},new String[]{"new_event","below_threshold","below_threshold"},(byte)3);
        Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,1000).alert);
        app.fieldRound.observeWatch(true);
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        Alerts.show(app,app.policy.observe(Policy.Kind.ALARM,.9f,2000).alert);
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.complete(app.history);
        String frozen=new FieldRound(app).exportJson();
        JSONObject doc=new JSONObject(frozen);
        assertFalse(doc.getBoolean("configuration_changed"));
        assertFalse(doc.getJSONObject("configuration_at_start").getBoolean("temporal"));
        assertEquals(15,doc.getJSONObject("configuration_at_start").getJSONObject("cooldown_s").getInt("knock"));
        assertEquals(1,doc.getInt("simulated_excluded"));
        assertEquals(2,doc.getJSONArray("phone").length());
        JSONObject first=doc.getJSONArray("phone").getJSONObject(0);
        assertEquals("knock",first.getString("label"));
        assertFalse(first.has("wrist"));
        assertEquals("requested",first.getString("delivery"));
        assertEquals("blocked",doc.getJSONArray("phone").getJSONObject(1).getString("delivery"));
        String fixture=System.getenv("FIELD_EXPORT_FIXTURE");
        if(fixture!=null){
            try(FileOutputStream output=new FileOutputStream(fixture)){
                output.write(frozen.getBytes(StandardCharsets.UTF_8));
            }
        }
        app.clearHistory();
        assertNull(app.fieldRound.exportJson());
    }
    @Test public void recordsInitialSettingsEvenWhenAChangeWasReversed() throws Exception {
        app.policy.setScene(Policy.Scene.STUDY);
        app.policy.setEnabled(Policy.Kind.DOORBELL,false);
        app.fieldRound.begin(app.history,app.policy);
        app.saveSettings();
        app.setQuiet(true);
        app.setQuiet(false);
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.complete(app.history);
        JSONObject doc=new JSONObject(app.fieldRound.exportJson());
        JSONObject start=doc.getJSONObject("configuration_at_start");
        assertEquals("study",start.getString("scene"));
        assertFalse(start.getBoolean("paused"));
        assertFalse(start.getJSONObject("enabled").getBoolean("doorbell"));
        assertEquals(60,start.getJSONObject("cooldown_s").getInt("knock"));
        assertTrue(doc.getBoolean("configuration_changed"));
        assertTrue(app.fieldRound.summary(app.history).contains("中途调整"));
        app.fieldRound.begin(app.history,app.policy);
        app.saveSettings();
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.complete(app.history);
        assertFalse(new JSONObject(app.fieldRound.exportJson()).getBoolean("configuration_changed"));
    }
    @Test public void interruptionAndOverLimitCannotBecomeCompleteExports(){
        app.fieldRound.begin(app.history,app.policy);
        new FieldRound(app).finish(app.history,"中断");
        assertNull(app.fieldRound.exportJson());
        app.fieldRound.begin(app.history,app.policy);
        for(int i=0;i<101;i++){
            Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,i*20000L).alert);
        }
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS);
        app.fieldRound.complete(app.history);
        assertNull(app.fieldRound.exportJson());
        assertTrue(app.fieldRound.summary(app.history).contains("超过 100 条"));
    }
}
