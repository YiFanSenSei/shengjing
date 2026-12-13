package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.shengjing.core.AppointmentText.Kind;
import org.shengjing.core.HomeRequest;
import org.shengjing.phone.AppointmentBook.Entry;
import org.shengjing.phone.AppointmentBook.State;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class AppointmentActivityTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private final NotificationManager manager=app.getSystemService(NotificationManager.class);
    private final AppointmentBook book=new AppointmentBook(app);
    private final long now=System.currentTimeMillis(),future=(now/60_000+90)*60_000;
    private final ZoneId zone=ZoneId.systemDefault();

    private Intent share(String message){
        return new Intent(app,AppointmentShareActivity.class).setAction(Intent.ACTION_SEND)
                .setType("text/plain").putExtra(Intent.EXTRA_TEXT,message);
    }

    @Test public void exportedComponentPassesOnlyComputedFieldsForReview(){
        Intent source=share("测试文本，明天下午三点半上门维修").putExtra("save",true).putExtra("start",true);
        try(var bridge=Robolectric.buildActivity(AppointmentShareActivity.class,source).create()){
            Intent review=shadowOf(bridge.get()).getNextStartedActivity();
            assertNotNull(review);
            assertEquals(AppointmentActivity.class.getName(),review.getComponent().getClassName());
            assertFalse(review.hasExtra(Intent.EXTRA_TEXT));
            assertNull(review.getClipData());
            assertFalse(review.hasExtra("save") || review.hasExtra("start"));
            try(var c=Robolectric.buildActivity(AppointmentActivity.class,review).setup()){
                var page=c.get();
                assertTrue(shows(page.layout,"15:30"));
                assertFalse(shows(page.layout,"测试文本"));
                assertTrue(book.read().isEmpty());
                var save=findButton(page.layout,"确认保存预约");
                assertNotNull("First launch via system sharing must resolve the local time",save);
                click(page,"放弃草稿，回到预约");
                save.performClick();
                assertTrue(book.read().isEmpty());
                click(page,"试一条预约");
                click(page,"确认保存预约");
                assertEquals(1,book.read().size());
                long old=book.read().get(0).at();
                click(page,"推迟半小时");
                assertEquals(old,book.read().get(0).at());
                click(page,"确认只改这一项");
                assertEquals(old+1_800_000,book.read().get(0).at());
                click(page,"删除预约");
                click(page,"确认删除预约");
                assertTrue(book.read().isEmpty());
            }
        }
        assertNull(shadowOf(app).getNextStartedService());
        assertFalse(app.listening);
        assertEquals(0,app.home.count());
    }

    @Test public void untrustedShareCannotSupplyFilesOrExecutionActions(){
        LocalDate day=LocalDate.now();
        String s="明天上午九点家人回家";
        assertNull(AppointmentShareActivity.extract(share(s).setAction(Intent.ACTION_VIEW),day));
        assertNull(AppointmentShareActivity.extract(share(s).setType("text/html"),day));
        assertNull(AppointmentShareActivity.extract(share(s).putExtra(Intent.EXTRA_STREAM,Uri.EMPTY),day));
        assertNull(AppointmentShareActivity.extract(share(s+"字".repeat(320)),day));
        Intent attached=share(s);
        attached.setClipData(ClipData.newIntent("other",new Intent("ignore")));
        assertNull(AppointmentShareActivity.extract(attached,day));
        assertTrue(book.read().isEmpty());
    }

    @Test public void rescheduleTouchesOnlyOneAndRejectsStaleChanges(){
        assertTrue(book.save(book.read(),null,Kind.REPAIR,future,zone,now));
        List<Entry> before=book.read();
        Entry repair=before.get(0);
        assertFalse(book.save(before,null,Kind.REPAIR,future,zone,now));
        assertTrue(book.save(before,null,Kind.FAMILY,future,zone,now));
        assertFalse(book.save(before,repair,Kind.REPAIR,future+60_000,zone,now));
        assertFalse(book.save(book.read(),repair,Kind.FAMILY,future+60_000,zone,now));
        ZoneId other=ZoneId.of(zone.getId().equals("UTC")?"Asia/Shanghai":"UTC");
        assertFalse(book.save(book.read(),repair,Kind.REPAIR,future+60_000,other,now));
        assertTrue(book.save(book.read(),repair,Kind.REPAIR,future+60_000,zone,now));
        assertEquals(2,book.read().size());
        assertEquals(new Entry(Kind.FAMILY,future,State.PENDING),book.read().get(0));
        assertEquals(new Entry(Kind.REPAIR,future+60_000,State.PENDING),book.read().get(1));
        assertFalse(book.remove(repair));
        assertFalse(book.save(book.read(),null,Kind.PARCEL,now-60_000,zone,now));
    }

    @Test public void oneWakeupCoversBothAndNeverReplaysAfterDismissal(){
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(book.save(book.read(),null,Kind.REPAIR,future,zone,now));
        assertTrue(book.save(book.read(),null,Kind.PARCEL,future,zone,now));
        AppointmentReceiver receiver=new AppointmentReceiver();
        receiver.onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertEquals(0,manager.getActiveNotifications().length);
        AppointmentReceiver.reconcile(app,future);
        assertEquals(1,manager.getActiveNotifications().length);
        for(Entry e:book.read())assertEquals(State.REQUESTED,e.state());
        manager.cancelAll();
        AppointmentReceiver.reconcile(app,future+1_000);
        assertEquals(0,manager.getActiveNotifications().length);
        AppointmentReceiver.reconcile(app,future+AppointmentBook.WINDOW);
        assertTrue(book.read().isEmpty());
        assertEquals(0,app.home.count());
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test public void permissionDenialNeverCountsAsDeliveryOrStartsTheMicrophone(){
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(book.save(book.read(),null,Kind.REPAIR,future,zone,now));
        AppointmentReceiver.reconcile(app,future);
        assertEquals(State.BLOCKED,book.read().get(0).state());
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        AppointmentReceiver.reconcile(app,future+1);
        assertEquals(0,manager.getActiveNotifications().length);
        assertNull(shadowOf(app).getNextStartedService());
    }

    @Test public void onlyManualConfirmationAddsTheWaitingTask(){
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS,Manifest.permission.RECORD_AUDIO);
        long due=Math.max(60_000,now/60_000*60_000);
        assertTrue(book.write(List.of(new Entry(Kind.PARCEL,due,State.PENDING))));
        try(var c=Robolectric.buildActivity(AppointmentActivity.class).setup()){
            AppointmentActivity page=c.get();
            click(page,"准备等候");
            click(page,"核对等候任务");
            assertEquals(0,app.home.count());
            assertNull(shadowOf(app).getNextStartedService());
            app.listening=true;
            long t=SystemClock.elapsedRealtime();
            app.sessionReport.begin(t);
            app.sessionReport.completedWindow(t);
            click(page,"核对等候任务");
            assertEquals(0,app.home.count());
            click(page,"确认开始等候");
            assertTrue(app.home.has(HomeRequest.Goal.DELIVERY));
            assertTrue(book.read().isEmpty());
        }
    }
}
