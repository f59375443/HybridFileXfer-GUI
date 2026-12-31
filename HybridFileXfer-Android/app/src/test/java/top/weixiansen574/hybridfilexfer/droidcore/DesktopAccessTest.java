package top.weixiansen574.hybridfilexfer.droidcore;

import android.app.AlertDialog;
import android.os.Environment;
import android.os.Looper;
import android.widget.ListView;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import top.weixiansen574.hybridfilexfer.IOServiceImpl;
import top.weixiansen574.hybridfilexfer.MainActivity;
import top.weixiansen574.hybridfilexfer.R;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.nio.DataByteChannel;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN")
public class DesktopAccessTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final HFXServer server = new HFXServer(new IOServiceImpl(), new ServerHandshakeTest.TestPool(), 8000) {
        @Override boolean transferDesktop(String root, String path, List<RemoteFile> files) {
            throw new AssertionError("Rejected selection must not start a transfer");
        }
    };
    private MainActivity activity;
    private final DesktopAccess access = server.enableDesktopControl(() -> {
        if (activity != null) activity.runOnUiThread(() -> {
            if (activity != null && HFXServer.instance == server) {
                ReflectionHelpers.callInstanceMethod(activity, "showDesktopAccess");
            }
        });
    });

    @After public void close() {
        activity = null;
        HFXServer.instance = null;
        server.close();
    }

    private DataInputStream poll(short state, short action, String... paths) throws IOException {
        return reply(state, action, false, paths);
    }

    private DataInputStream reply(short state, short action, boolean revokeAfterCount, String... paths) throws IOException {
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        DataOutputStream request = new DataOutputStream(input);
        request.writeShort(action);
        for (int i = 0; i < paths.length; i++) {
            if (i == 1) request.writeInt(paths.length - 1);
            request.writeUTF(paths[i]);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ReadableByteChannel reader = Channels.newChannel(new ByteArrayInputStream(input.toByteArray()));
        WritableByteChannel writer = Channels.newChannel(output);
        access.poll(new DataByteChannel(new ByteChannel() {
            @Override public int read(ByteBuffer dst) throws IOException { return reader.read(dst); }
            @Override public int write(ByteBuffer src) throws IOException {
                int n = writer.write(src);
                if (revokeAfterCount && output.size() == 6) access.revoke(access.request());
                return n;
            }
            @Override public boolean isOpen() { return true; }
            @Override public void close() {}
        }), server);
        DataInputStream response = new DataInputStream(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(state, response.readShort());
        return response;
    }

    @Test public void onlyOneApprovedDirectoryIsAvailable() throws Exception {
        File root = folder.newFolder("scope");
        File sibling = folder.newFolder("scope-other");
        assertTrue(new File(sibling, "photo.jpg").createNewFile());
        assertTrue(new File(root, "photo.jpg").createNewFile());
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.pending());
        assertNull(access.root());
        poll(DESKTOP_WAITING, RELEASE_ACCESS);
        assertFalse(access.active());
        assertFalse(access.grant(access.request(), root));
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.grant(access.request(), root));
        assertEquals(1, poll(DESKTOP_SHARED, LIST_FILES, "").readInt());
        for (String invalid : new String[]{sibling.toString(), root.getParent(), new File(root, "..").toString()}) {
            assertEquals(-1, poll(DESKTOP_SHARED, LIST_FILES, invalid).readInt());
            assertFalse(poll(DESKTOP_SHARED, REQUEST_RECEIVE, invalid).readBoolean());
        }
        for (String name : new String[]{"..", ".", "../scope-other/photo.jpg", "photo.jpg/..", "missing"}) {
            assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), name).readBoolean());
        }
        assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), "photo.jpg", "photo.jpg").readBoolean());
        assertFalse(access.transferring());
        server.close();
        assertNull(access.root());
    }

    @Test public void selectionMustMatchLastCompletedListingAndGrant() throws Exception {
        File root = folder.newFolder("scope");
        File sub = new File(root, "sub");
        assertTrue(sub.mkdir());
        File file = new File(root, "photo");
        assertTrue(file.createNewFile());
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.grant(access.request(), root));
        assertEquals(2, poll(DESKTOP_SHARED, LIST_FILES, "").readInt());
        assertTrue(file.renameTo(new File(root, "moved")));
        assertTrue(file.mkdir());
        assertTrue(new File(file, "unselected").createNewFile());
        assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), "photo").readBoolean());
        assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), "moved").readBoolean());
        assertEquals(0, poll(DESKTOP_SHARED, LIST_FILES, sub.toString()).readInt());
        assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), "sub").readBoolean());
        assertEquals(3, poll(DESKTOP_SHARED, LIST_FILES, "").readInt());
        poll(DESKTOP_SHARED, RELEASE_ACCESS);
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.grant(access.request(), root));
        assertFalse(poll(DESKTOP_SHARED, REQUEST_SEND, root.toString(), "photo").readBoolean());
        assertFalse(access.transferring());
    }

    @Test public void revokingDuringListingEndsOnlyThatListing() throws Exception {
        File root = folder.newFolder("scope");
        assertTrue(new File(root, "first.jpg").createNewFile());
        assertTrue(new File(root, "second.jpg").createNewFile());
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.grant(access.request(), root));
        DataInputStream interrupted = reply(DESKTOP_SHARED, LIST_FILES, true, "");
        assertEquals(2, interrupted.readInt());
        assertEquals(root.getAbsolutePath(), interrupted.readUTF());
        interrupted.readInt();
        assertEquals("", interrupted.readUTF());
        assertEquals(-1, interrupted.read());
        assertNull(access.root());
        poll(DESKTOP_LOCKED, REQUEST_ACCESS);
        assertTrue(access.grant(access.request(), root));
        assertEquals(2, poll(DESKTOP_SHARED, LIST_FILES, "").readInt());
    }

    private static void waitFor(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            shadowOf(Looper.getMainLooper()).idle();
            if (System.nanoTime() > end) fail("Timed out waiting for phone UI");
            Thread.sleep(10);
        }
    }

    @Test
    @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void delayedReleaseAndReopenReplaceTheOldPrompt() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            activity = controller.get();
            HFXServer.instance = server;
            ReflectionHelpers.setField(activity, "server", server);
            ReflectionHelpers.setField(activity, "desktop", access);
            poll(DESKTOP_LOCKED, REQUEST_ACCESS);
            int previous = access.request();
            AlertDialog first = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(first.isShowing());
            // Hold the main queue until both notifications have been posted.
            FutureTask<Void> reopen = new FutureTask<>(() -> {
                poll(DESKTOP_WAITING, RELEASE_ACCESS);
                poll(DESKTOP_LOCKED, REQUEST_ACCESS);
                return null;
            });
            new Thread(reopen).start();
            reopen.get(4, TimeUnit.SECONDS);
            assertNotEquals(previous, access.request());
            assertFalse(access.grant(previous, folder.newFolder("old")));
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog current = ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(first, current);
            assertFalse(first.isShowing());
            assertTrue(current.isShowing());
            assertTrue(current.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertNull(access.root());
            current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            waitFor(() -> access.root() != null);
            assertEquals(new File(Environment.getExternalStorageDirectory(), "Download/多轨快传").getCanonicalPath(),
                    access.root());
            assertFalse(current.isShowing());
            poll(DESKTOP_SHARED, RELEASE_ACCESS);
            ReflectionHelpers.setField(activity, "server", null);
        }
    }

    @Test public void phoneCanDeclineBrowseGrantAndStop() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            activity = controller.get();
            HFXServer.instance = server;
            ReflectionHelpers.setField(activity, "server", server);
            ReflectionHelpers.setField(activity, "desktop", access);
            poll(DESKTOP_LOCKED, REQUEST_ACCESS);
            AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(prompt.isShowing());
            prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(access.root());
            assertFalse(access.pending());
            assertTrue(activity.findViewById(R.id.to_transfer).isEnabled());

            File storage = Environment.getExternalStorageDirectory();
            File photos = new File(storage, "Selected photos");
            assertTrue(photos.mkdirs() || photos.isDirectory());
            poll(DESKTOP_LOCKED, REQUEST_ACCESS);
            AlertDialog ask = ShadowAlertDialog.getLatestAlertDialog();
            ask.findViewById(R.id.desktop_browse).performClick();
            ListView folders = ask.findViewById(R.id.desktop_folders);
            waitFor(() -> folders.getCount() > 0);
            assertFalse(ask.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            for (int i = 0; i < folders.getCount(); i++) {
                if (folders.getItemAtPosition(i).equals("Selected photos/")) {
                    folders.performItemClick(null, i, i);
                    break;
                }
            }
            waitFor(() -> ask.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            ask.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            waitFor(() -> access.root() != null);
            assertEquals(photos.getCanonicalPath(), access.root());
            assertFalse(ask.isShowing());
            activity.findViewById(R.id.to_transfer).performClick();
            assertNull(access.root());

            poll(DESKTOP_LOCKED, REQUEST_ACCESS);
            AlertDialog inbox = ShadowAlertDialog.getLatestAlertDialog();
            inbox.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            waitFor(() -> access.root() != null);
            assertTrue(new File(access.root()).isDirectory());
            assertEquals(new File(storage, "Download/多轨快传").getCanonicalPath(), access.root());
            poll(DESKTOP_SHARED, RELEASE_ACCESS);
            assertNull(access.root());
            assertTrue(activity.findViewById(R.id.to_transfer).isEnabled());
            ReflectionHelpers.setField(activity, "server", null);
        }
    }
}
