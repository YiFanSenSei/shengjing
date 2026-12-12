package org.shengjing.phone;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.shengjing.phone.PreferenceFlowTest.findButton;

import android.Manifest;
import android.view.View;
import android.widget.Button;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CompanionActivityTest {
    @Test public void roleSelectionRequiresListeningAndDoesNotAutoConnect() {
        App app = (App) RuntimeEnvironment.getApplication();
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT);
        try (var controller = Robolectric.buildActivity(CompanionActivity.class).setup()) {
            CompanionActivity screen = controller.get();
            Button receive = findButton(screen.layout, "在本机接收辅助");
            Button send = findButton(screen.layout, "从本机发送分数");
            android.widget.Switch receipt = (android.widget.Switch) findButton(screen.layout,
                    "本次接收时，将「已看到」回执发给辅助设备");
            assertFalse(receipt.isChecked());
            assertFalse(receipt.isEnabled());
            assertFalse(receive.isEnabled());
            assertFalse(send.isEnabled());
            assertEquals(View.GONE, findButton(screen.layout, "断开辅助连接").getVisibility());
            app.listening = true;
            screen.refresh();
            assertTrue(receive.isEnabled());
            assertTrue(send.isEnabled());
            receipt.performClick();
            assertTrue(receipt.isChecked());
            send.performClick();
            assertFalse(app.companion.active());
            assertNull(shadowOf(app).getNextStartedService());
            app.policy.setQuiet(true);
            screen.refresh();
            assertFalse(receipt.isChecked());
            assertFalse(receive.isEnabled());
            assertFalse(send.isEnabled());
        }
    }
}
