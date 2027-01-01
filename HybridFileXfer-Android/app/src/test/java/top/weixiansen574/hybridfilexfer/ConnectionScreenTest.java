package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;

import android.app.ActivityManager;
import android.content.Intent;
import android.os.Environment;
import android.provider.Settings;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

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
import top.weixiansen574.hybridfilexfer.core.TransferConnection;
import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN", shadows = ConnectionScreenTest.Storage.class)
public class ConnectionScreenTest {
    @Implements(Environment.class)
    public static class Storage extends ShadowEnvironment {
        static boolean allowed;
        @Implementation public static boolean isExternalStorageManager() { return allowed; }
    }

    @Before public void before() { Storage.allowed = false; }

    @Test public void multipleAddressesKeepSeparateStatesAndSpeedRows() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            NetCardsAdapter adapter = new NetCardsAdapter(activity);
            List<NetCardsAdapter.ItemServerNetInterface> items =
                    org.robolectric.util.ReflectionHelpers.getField(adapter, "netInterfaceList");
            items.clear();
            for (int i = 1; i <= 2; i++) {
                items.add(new NetCardsAdapter.ItemServerNetInterface("wlan0",
                        InetAddress.getByAddress(new byte[]{10, 0, 0, (byte) i}), "idle"));
            }
            // The same adapter may have multiple usable addresses. Every row starts checked.
            assertEquals(2, adapter.getSelectedInterfaces().size());
            adapter.selectOnly(0);
            ServerNetInterface first = adapter.getSelectedInterfaces().get(0);
            adapter.changeItemState(first, "connected");
            RecyclerView list = new RecyclerView(activity);
            list.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(activity));
            NetCardsAdapter.ViewHolder holder = adapter.onCreateViewHolder(list, 0);
            TextView state = holder.itemView.findViewById(R.id.txv_interface_name_and_state);
            adapter.onBindViewHolder(holder, 0);
            assertEquals("wlan0 | connected", state.getText().toString());
            adapter.onBindViewHolder(holder, 1);
            assertEquals("wlan0 | idle", state.getText().toString());
            holder.itemView.findViewById(R.id.cb_interface_enable).performClick();
            ServerNetInterface second = adapter.getSelectedInterfaces().get(1);
            adapter.changeItemState(second, "waiting");
            adapter.onBindViewHolder(holder, 0);
            assertEquals("wlan0 | connected", state.getText().toString());
            assertEquals(2, adapter.getSelectedInterfaces().size());
            adapter.selectOnly(1);
            adapter.setEnableModify(false);
            adapter.selectAll();
            assertEquals(1, adapter.getSelectedInterfaces().size());
            adapter.setEnableModify(true);
            adapter.selectAll();
            assertEquals(2, adapter.getSelectedInterfaces().size());

            List<String> names = Arrays.asList(first.name, second.name);
            String one = TransferConnection.label(names, first.name, first.address);
            String two = TransferConnection.label(names, second.name, second.address);
            assertNotEquals(one, two);
            assertEquals("wlan0", TransferConnection.label(Arrays.asList("USB_ADB", "wlan0"), "wlan0", first.address));
            TransferDialog dialog = new TransferDialog(activity, false, Arrays.asList(one, two));
            dialog.show(() -> { });
            LinearLayout rows = dialog.getDialog().findViewById(R.id.linearLayout);
            dialog.showSpeeds(Arrays.asList(new TrafficInfo(two, 0, 2048), new TrafficInfo(one, 0, 1024)));
            TextView row1 = rows.getChildAt(0).findViewById(R.id.download_speed);
            TextView row2 = rows.getChildAt(1).findViewById(R.id.download_speed);
            assertEquals(Utils.formatSpeed(1024), row1.getText().toString());
            assertEquals(Utils.formatSpeed(2048), row2.getText().toString());
            dialog.dismiss();
        }
    }

    @Test public void serverCodeIsTransientAndHiddenFromScreenCapture() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            TextView label = activity.findViewById(R.id.pairing_status);
            assertFalse(label.isSaveEnabled());
            activity.showPairingCode("01234567");
            assertTrue(label.getText().toString().contains("0123 4567"));
            int secure = android.view.WindowManager.LayoutParams.FLAG_SECURE;
            assertNotEquals(0, activity.getWindow().getAttributes().flags & secure);
            activity.showPairingCode(null);
            assertEquals(activity.getString(R.string.trusted_tracks), label.getText());
            assertEquals(0, activity.getWindow().getAttributes().flags & secure);
            activity.showPairingCode("12703515");
            controller.recreate();
            TextView reset = controller.get().findViewById(R.id.pairing_status);
            assertEquals(activity.getString(R.string.trusted_tracks), reset.getText());
        }
    }

    @Test public void phoneClientRequiresCodeBeforeBindingAndCancelFinishes() {
        Intent request = new Intent().putExtra("controller_ip", "192.0.2.1")
                .putExtra("home_dir", "/sdcard/Download");
        try (ActivityController<ClientActivity> controller =
                     Robolectric.buildActivity(ClientActivity.class, request).setup()) {
            ClientActivity activity = controller.get();
            android.app.AlertDialog prompt = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(prompt.isShowing());
            assertNotEquals(0, prompt.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE);
            EditText input = (EditText) shadowOf(prompt).getView();
            assertFalse(input.isSaveEnabled());
            input.setText("123");
            prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(prompt.isShowing());
            assertNotNull(input.getError());
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            prompt.cancel();
            shadowOf(android.os.Looper.getMainLooper()).idle();
            assertTrue(activity.isFinishing());
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
        }
    }

    @Test public void initialScreenDoesNotStartService() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            assertTrue(activity.findViewById(R.id.start_server).isEnabled());
            assertFalse(activity.findViewById(R.id.to_transfer).isEnabled());
            assertEquals("多轨快传", activity.getString(R.string.app_name));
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
            assertFalse(activity.findViewById(R.id.select_all_tracks).isEnabled());
            activity.startServerBtn.performClick();
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            activity.onActivityResult(request.requestCode, 0, null);
            assertTrue(shadowOf(activity.getApplication()).getBoundServiceConnections().isEmpty());
            assertTrue(activity.findViewById(R.id.select_lan).isEnabled());
            assertTrue(activity.findViewById(R.id.select_all_tracks).isEnabled());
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

    @Test public void rotationKeepsManualChoiceButFreshStartIgnoresOldPreference() {
        org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("config", 0).edit()
                .putStringSet("last_interfaces", java.util.Collections.singleton("gone")).commit();
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            RecyclerView list = controller.get().findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter adapter = (NetCardsAdapter) list.getAdapter();
            assertEquals(adapter.getItemCount(), adapter.getSelectedInterfaces().size());
            adapter.selectOnly(0);
            NetCardsAdapter.ViewHolder holder = adapter.onCreateViewHolder(list, 0);
            adapter.onBindViewHolder(holder, 0);
            holder.itemView.findViewById(R.id.cb_interface_enable).performClick();
            assertTrue(adapter.getSelectedInterfaces().isEmpty());
            controller.recreate();
            RecyclerView recreated = controller.get().findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter restored = (NetCardsAdapter) recreated.getAdapter();
            assertTrue(restored.getSelectedInterfaces().isEmpty());
            controller.get().findViewById(R.id.select_all_tracks).performClick();
            assertEquals(restored.getItemCount(), restored.getSelectedInterfaces().size());
            restored.selectOnly(0);
        }
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            RecyclerView list = controller.get().findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter adapter = (NetCardsAdapter) list.getAdapter();
            assertEquals(adapter.getItemCount(), adapter.getSelectedInterfaces().size());
        }
    }

    @Test public void refreshDoesNotEnableUnreviewedAddresses() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            RecyclerView list = controller.get().findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter adapter = (NetCardsAdapter) list.getAdapter();
            android.os.Bundle old = new android.os.Bundle();
            old.putBoolean("old/192.0.2.1", true);
            assertFalse(adapter.reload(old));
            assertTrue(adapter.getSelectedInterfaces().isEmpty());
            controller.get().findViewById(R.id.select_all_tracks).performClick();
            assertEquals(adapter.getItemCount(), adapter.getSelectedInterfaces().size());
        }
    }

    @Test public void allChannelsAreCheckedOnFirstRunAndRefreshDoesNotUndoUserChoice() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            RecyclerView list = activity.findViewById(R.id.rec_view_net_cards);
            NetCardsAdapter adapter = (NetCardsAdapter) list.getAdapter();
            assertEquals(adapter.getItemCount(), adapter.getSelectedInterfaces().size());
            assertEquals("USB_ADB", adapter.getSelectedInterfaces().get(0).name);
            NetCardsAdapter.ViewHolder holder = adapter.onCreateViewHolder(list, 0);
            for (int i = 0; i < adapter.getItemCount(); i++) {
                adapter.onBindViewHolder(holder, i);
                assertTrue(((CheckBox) holder.itemView.findViewById(R.id.cb_interface_enable)).isChecked());
            }
            activity.findViewById(R.id.usb_only).performClick();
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
