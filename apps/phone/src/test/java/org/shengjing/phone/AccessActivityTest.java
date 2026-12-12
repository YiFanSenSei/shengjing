package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.widget.Button;
import java.util.EnumSet;
import java.util.HashSet;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.EventHistory;
import org.shengjing.core.Policy;
import org.shengjing.phone.TouchSignals.Signal;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class AccessActivityTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final NotificationManager manager=app.getSystemService(NotificationManager.class);

    static void draft(AccessActivity page){
        click(page,"请家人帮我设置");
        click(page,"同意本次协助");
        // RadioButton uses the checked-change listener, not an OnClickListener.
        // Check the selection itself instead of the return value of performClick().
        android.widget.RadioButton elder=(android.widget.RadioButton)findButton(page.layout,"长辈模式");
        assertNotNull(elder);
        assertTrue(elder.isEnabled());
        elder.performClick();
        assertTrue(elder.isChecked());
        click(page,"下一步，选提醒节奏");
        click(page,"全部使用分明节奏");
        click(page,"下一步，和本人核对");
        assertTrue(PlanPanelTest.shows(page.layout,"长辈模式"));
    }

    @Test public void familyConsentIsOneSessionAndOnlyConfirmationWrites(){
        try(var controller=Robolectric.buildActivity(AccessActivity.class).setup()){
            AccessActivity page=controller.get();
            click(page,"听障模式");
            draft(page);
            Button stale=findButton(page.layout,"本人确认并保存");
            assertNotNull(stale);
            assertNull(manager.getNotificationChannel(Signal.BOTH.channel()));
            click(page,"退出协助，不保存");
            stale.performClick();
            assertTrue(app.store.visual("hearing"));
            assertTrue(TouchSignals.selected(app).isEmpty());
            draft(page);
            controller.pause().resume();
            assertNull(findButton(page.layout,"本人确认并保存"));
            assertTrue(app.store.visual("hearing"));
            assertTrue(TouchSignals.selected(app).isEmpty());
            draft(page);
            click(page,"本人确认并保存");
            assertTrue(app.store.visual("elder"));
            assertFalse(app.store.visual("hearing"));
            assertEquals(EnumSet.allOf(Signal.class),TouchSignals.selected(app));
            assertNotNull(manager.getNotificationChannel(Signal.BOTH.channel()));
            assertFalse(app.listening);
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(0,manager.getActiveNotifications().length);
        }
    }

    @Test public void visualDrillWorksOfflineWithoutPermissionsAndOnlyRetriesMissedSignals(){
        try(var controller=Robolectric.buildActivity(AccessActivity.class).setup()){
            AccessActivity page=controller.get();
            click(page,"节奏辨认练习");
            click(page,"开始看节奏");
            assertNull(findButton(page.layout,Signal.BOTH.title));
            for(int i=0;i<3;i++){
                Button answer=findButton(page.layout,"敲门");
                click(page,"敲门");
                answer.performClick();
                click(page,i==2?"查看练习结果":"下一题");
            }
            assertTrue(shows(page.layout,"答对 1 / 3 题"));
            click(page,"只练错题");
            assertTrue(shows(page.layout,"第 1 / 2 题"));
            click(page,"退出练习");
            click(page,"只凭振动练习");
            app.policy.setQuiet(true);
            click(page,"播放本题振动");
            assertTrue(shows(page.layout,"未试振"));
            assertFalse(shows(page.layout,"下一题"));
            assertTrue(app.policy.isQuiet());
            assertTrue(app.history.snapshot().isEmpty());
            assertEquals(0,manager.getActiveNotifications().length);
        }
    }

    @Test public void allCombinationsGiveDistinctTextAndFiniteWaveforms(){
        for(int mask=0;mask<16;mask++){
            HashSet<String> labels=new HashSet<>();
            for(Signal signal:Signal.values()){
                boolean enabled=(mask&(1<<signal.ordinal()))!=0;
                if(signal==Signal.BOTH && !enabled)continue;
                long[] pattern=signal.pattern(enabled);
                assertEquals(0,pattern[0]);
                assertEquals(0,pattern.length%2);
                long duration=0;
                for(int i=1;i<pattern.length;i++){
                    assertTrue(pattern[i]>0);
                    duration+=pattern[i];
                }
                assertTrue(duration<2500);
                assertTrue(labels.add(SetupActivity.vibrationDescription(pattern)));
            }
        }
    }

    @Test public void separateChannelsAreOptInReversibleAndNeverOverrideBaseBlock(){
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(TouchSignals.save(app,EnumSet.of(Signal.KNOCK)));
        assertEquals(Signal.KNOCK.channel(),TouchSignals.resolve(app,"KNOCK"));
        assertEquals("study_knock",TouchSignals.resolve(app,"study_knock"));
        assertEquals("DOORBELL",TouchSignals.resolve(app,"DOORBELL"));
        assertEquals("uncertain_ring",TouchSignals.resolve(app,"uncertain_ring"));
        int channels=manager.getNotificationChannels().size();
        assertTrue(TouchSignals.save(app,EnumSet.noneOf(Signal.class)));
        assertEquals("KNOCK",TouchSignals.resolve(app,"KNOCK"));
        assertTrue(TouchSignals.save(app,EnumSet.of(Signal.KNOCK)));
        assertEquals(channels,manager.getNotificationChannels().size());
        manager.deleteNotificationChannel("KNOCK");
        Alerts.show(app,app.policy.simulate(Policy.Kind.KNOCK,1));
        assertEquals(EventHistory.Delivery.BLOCKED,app.history.find(app.latestId).delivery);
        assertEquals(0,manager.getActiveNotifications().length);
    }

    @Test public void secondLiveEventCanPairWithoutCreatingAThirdRecord(){
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(TouchSignals.save(app,EnumSet.allOf(Signal.class)));
        Alerts.show(app,app.policy.observe(Policy.Kind.DOORBELL,.95f,100).alert);
        long door=app.latestId;
        Alerts.show(app,app.policy.observe(Policy.Kind.ALARM,.95f,200).alert);
        assertEquals(2,manager.getActiveNotifications().length);
        assertEquals(2,app.history.snapshot().size());
        boolean found=false;
        for(var item:manager.getActiveNotifications()){
            if(item.getTag().equals("event:"+door)){
                assertEquals(Signal.DOORBELL.channel(),item.getNotification().getChannelId());
            }else{
                found=true;
                assertEquals(Signal.BOTH.channel(),item.getNotification().getChannelId());
                assertTrue(item.getNotification().extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString().contains("两类提醒"));
            }
        }
        assertTrue(found);
        Alerts.show(app,app.policy.simulate(Policy.Kind.KNOCK,300));
        for(var item:manager.getActiveNotifications())if(item.getTag().equals("event:"+app.latestId))
            assertEquals(Signal.KNOCK.channel(),item.getNotification().getChannelId());
    }

    @Test public void dismissedAndOldRemindersDoNotJoinAnUnrelatedAlarm(){
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(TouchSignals.save(app,EnumSet.of(Signal.BOTH)));
        Alerts.show(app,app.policy.observe(Policy.Kind.KNOCK,.9f,100).alert);
        EventHistory.Entry previous=app.history.find(app.latestId);
        Policy.Alert alarm=app.policy.observe(Policy.Kind.ALARM,.9f,101).alert;
        assertTrue(TouchSignals.pair(alarm,previous,previous.time+15000));
        assertFalse(TouchSignals.pair(alarm,previous,previous.time+15001));
        assertFalse(TouchSignals.pair(alarm,previous,previous.time-1));
        Alerts.cancel(app,previous.id);
        Alerts.show(app,alarm);
        assertEquals(1,manager.getActiveNotifications().length);
        assertEquals("ALARM",manager.getActiveNotifications()[0].getNotification().getChannelId());
        app.history.feedback(previous.id,EventHistory.Feedback.ACK);
        assertFalse(TouchSignals.pair(alarm,app.history.find(previous.id),previous.time));
    }
}
