package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;

import android.app.ActivityManager;
import android.content.Intent;
import android.os.Environment;
import android.provider.Settings;
import android.widget.CheckBox;
import android.widget.EditText;

import androidx.recyclerview.widget.RecyclerView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowEnvironment;

import static org.robolectric.Shadows.shadowOf;

import top.weixiansen574.hybridfilexfer.listadapter.NetCardsAdapter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN", shadows = ConnectionScreenTest.Storage.class)
public class ConnectionScreenTest {
    @Implements(Environment.class)
    public static class Storage extends ShadowEnvironment {
        static boolean allowed;
        @Implementation public static boolean isExternalStorageManager() { return allowed; }
    }

    @Before public void before() { Storage.allowed = false; }

    @Test public void initialScreenDoesNotStartService() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            assertTrue(activity.findViewById(R.id.start_server).isEnabled());
            assertFalse(activity.findViewById(R.id.to_transfer).isEnabled());
            if (BuildConfig.APPLICATION_ID.endsWith(".local")) {
                assertEquals("多轨快传·本地版", activity.getString(R.string.app_name));
            }
        }
    }

    @Test public void grantContinuesOnceAndStopReleasesPendingBind() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            activity.findViewById(R.id.usb_only).performClick();
            activity.startServerBtn.performClick();
            ShadowActivity.IntentForResult request = shadowOf(activity).getNextStartedActivityForResult();
            assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, request.intent.getAction());
            assertEquals("package:" + activity.getPackageName(), request.intent.getDataString());
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            info.availMem = 1024L * 1024 * 1024;
            info.totalMem = info.availMem * 2;
            shadowOf(activity.getSystemService(ActivityManager.class)).setMemoryInfo(info);
            Storage.allowed = true;
            activity.onActivityResult(request.requestCode, 0, null);
            assertEquals(org.robolectric.shadows.ShadowToast.getTextOfLatestToast(), 1,
                    shadowOf(activity.getApplication()).getBoundServiceConnections().size());
            assertFalse(activity.findViewById(R.id.usb_only).isEnabled());
            activity.startServerBtn.performClick();
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            activity.onActivityResult(request.requestCode, 0, null);
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            assertTrue(activity.findViewById(R.id.select_lan).isEnabled());
        }
    }

    @Test public void denialDoesNotLoopOrLaunchLater() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            activity.startServerBtn.performClick();
            ShadowActivity.IntentForResult request = shadowOf(activity).getNextStartedActivityForResult();
            activity.onActivityResult(request.requestCode, 0, null);
            assertNull(shadowOf(activity).getNextStartedActivityForResult());
            Storage.allowed = true;
            activity.onActivityResult(request.requestCode, 0, new Intent());
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            assertTrue(activity.startServerBtn.isEnabled());
        }
    }

    @Test public void onlyUSBIsSelectedOnFirstRunAndRefreshDoesNotUndoUserChoice() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            RecyclerView list = activity.findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter adapter = (NetCardsAdapter) list.getAdapter();
            assertEquals(1, adapter.getSelectedInterfaces().size());
            assertEquals("USB_ADB", adapter.getSelectedInterfaces().get(0).name);
            NetCardsAdapter.ViewHolder holder = adapter.onCreateViewHolder(list, 0);
            adapter.onBindViewHolder(holder, 0);
            assertEquals(android.view.View.GONE, holder.itemView.findViewById(R.id.client_bind_row).getVisibility());
            CheckBox toggle = holder.itemView.findViewById(R.id.cb_interface_enable);
            toggle.setChecked(false);
            activity.findViewById(R.id.refresh).performClick();
            assertTrue(adapter.getSelectedInterfaces().isEmpty());
            if (adapter.getItemCount() > 1) {
                adapter.onBindViewHolder(holder, 1);
                assertEquals(android.view.View.GONE, holder.itemView.findViewById(R.id.client_bind_row).getVisibility());
                holder.itemView.findViewById(R.id.constraintLayout2).performClick();
                assertTrue(toggle.isChecked());
                assertEquals(android.view.View.VISIBLE, holder.itemView.findViewById(R.id.client_bind_row).getVisibility());
                EditText ip = holder.itemView.findViewById(R.id.edit_client_bind_ip);
                ip.setText("192.168.3.8");
                adapter.onBindViewHolder(holder, 0);
                assertFalse(toggle.isChecked());
                activity.findViewById(R.id.refresh).performClick();
                assertEquals(1, adapter.getSelectedInterfaces().size());
                assertEquals("192.168.3.8", adapter.getSelectedInterfaces().get(0).clientBindAddress.getHostAddress());
                adapter.onBindViewHolder(holder, 1);
                ip.setText("256.0.0.1");
                assertNull(adapter.getSelectedInterfaces());
            }
            activity.findViewById(R.id.usb_only).performClick();
            assertEquals(1, adapter.getSelectedInterfaces().size());
            assertNull(adapter.getSelectedInterfaces().get(0).clientBindAddress);
        }
    }

    @Test
    @Config(sdk = 24)
    public void legacyPermissionGrantResumesOnlyRequestedAction() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            String write = android.Manifest.permission.WRITE_EXTERNAL_STORAGE;
            shadowOf(activity.getApplication()).denyPermissions(write);
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            info.availMem = 1024L * 1024 * 1024;
            info.totalMem = info.availMem * 2;
            shadowOf(activity.getSystemService(ActivityManager.class)).setMemoryInfo(info);
            activity.startServerBtn.performClick();
            ShadowActivity.PermissionsRequest request = shadowOf(activity).getLastRequestedPermission();
            assertNotNull(request);
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            shadowOf(activity.getApplication()).grantPermissions(write);
            activity.onRequestPermissionsResult(request.requestCode, new String[]{write}, new int[]{0});
            assertEquals(1, shadowOf(activity.getApplication()).getBoundServiceConnections().size());
            activity.startServerBtn.performClick();
        }
    }
}
