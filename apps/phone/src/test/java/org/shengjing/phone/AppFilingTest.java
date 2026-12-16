package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.HomeActivityTest.click;
import static org.shengjing.phone.HomeActivityTest.input;
import static org.shengjing.phone.PlanPanelTest.field;
import static org.shengjing.phone.PlanPanelTest.shows;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.content.Intent;
import android.os.Bundle;
import android.widget.EditText;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.shengjing.core.PlanReview;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public final class AppFilingTest {
    private final App app=(App)RuntimeEnvironment.getApplication();
    private static final String SUBJECT="京ICP备00000000号", APP=SUBJECT+"-12A";
    private static final String ORIGIN="https://api.example.org", QUERY="工信部备案查询";

    private static Bundle values(String number,String origin) {
        Bundle data=new Bundle();
        data.putString("shengjing.appFiling",number);
        data.putString("shengjing.teamOrigin",origin);
        return data;
    }

    private void metadata(Bundle data) {
        shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName())
                .applicationInfo.metaData=data;
    }

    @Test public void requiresAnAppNumberAndOnlyOffersABareHttpsDomain() {
        assertTrue(AppFiling.parse(null).number().isEmpty());
        for (String invalid:new String[]{"",SUBJECT,SUBJECT+"-1",SUBJECT+"-1X",APP+"\n"}) {
            AppFiling result=AppFiling.parse(values(invalid,ORIGIN));
            assertTrue(result.number().isEmpty());
            assertTrue(result.teamOrigin().isEmpty());
        }
        for (String invalid:new String[]{"",ORIGIN+"/v1","http://example.org","https://127.0.0.1",
                "https://localhost",ORIGIN+":8443",ORIGIN+"?data=x","https://user@example.org"}) {
            AppFiling result=AppFiling.parse(values(APP,invalid));
            assertEquals(APP,result.number());
            assertTrue(result.teamOrigin().isEmpty());
        }
        assertEquals(ORIGIN,AppFiling.parse(values(APP,ORIGIN)).teamOrigin());
    }

    @Test public void subjectAloneNeverShowsAnAppBadge() {
        metadata(values(SUBJECT,ORIGIN));
        try (var screen=Robolectric.buildActivity(PersonalActivity.class).setup()) {
            assertFalse(shows(screen.get().layout,SUBJECT));
            assertNull(findButton(screen.get().layout,QUERY));
        }
    }

    @Test public void onlyExplicitOnlineTapOpensTheOfficialRegistryWithoutParameters() {
        metadata(values(APP,ORIGIN));
        try (var screen=Robolectric.buildActivity(PersonalActivity.class).setup()) {
            var page=screen.get();
            assertEquals(BuildConfig.CLOUD_PLANS,shows(page.layout,APP));
            assertEquals(BuildConfig.CLOUD_PLANS,findButton(page.layout,QUERY)!=null);
            assertNull(shadowOf(page).getNextStartedActivity());
            if (!BuildConfig.CLOUD_PLANS) return;
            click(page,QUERY);
            Intent intent=shadowOf(page).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW,intent.getAction());
            assertEquals("https://beian.miit.gov.cn/",intent.getDataString());
            assertNull(intent.getExtras());
            shadowOf(app).checkActivities(true);
            try {
                click(page,QUERY);
                assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            } finally { shadowOf(app).checkActivities(false); }
        }
    }

    @Test public void presetOnlyFillsAnEditableDestinationAndNeverStartsARequest() {
        metadata(values(APP,ORIGIN));
        try (var screen=Robolectric.buildActivity(HomeActivity.class).setup()) {
            HomeActivity page=screen.get();
            page.wireFactory=()->{throw new AssertionError("unexpected request");};
            assertNull(field(page.layout,"服务地址"));
            if (!BuildConfig.CLOUD_PLANS) {
                assertTrue(AppFiling.read(page).teamOrigin().isEmpty());
                assertNull(findButton(page.layout,"试试云端规划"));
                return;
            }
            input(page.layout).setText(PlanReview.EXAMPLE);
            click(page,"试试云端规划");
            EditText address=field(page.layout,"服务地址");
            assertEquals(ORIGIN,address.getText().toString());
            assertTrue(address.isEnabled());
            assertEquals(0,field(page.layout,"邀请码").length());
            address.setText("https://other.example.org");
            click(page,"返回本机规划");
            assertEquals(0,address.length());
            click(page,"试试云端规划");
            assertEquals(ORIGIN,field(page.layout,"服务地址").getText().toString());
        }
    }
}
