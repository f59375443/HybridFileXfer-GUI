package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Looper;
import android.os.RemoteException;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.droidcore.HFXServer;
import top.weixiansen574.hybridfilexfer.listadapter.FileSelectAdapter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "zh-rCN")
public class TransferScreenTest {
    private static class TestServer extends HFXServer {
        volatile boolean disconnected, localUnavailable, inaccessible;
        volatile Directory sentTo;
        volatile TransferFileCallback callback;
        TestServer() {
            super(null);
            remoteHomeDir = "/share/";
            remoteFileSystem = Directory.FILE_SYSTEM_UNIX;
        }

        private List<RemoteFile> entries(String dir) {
            List<RemoteFile> result = new ArrayList<>();
            result.add(new RemoteFile("a.txt", dir + (dir.endsWith("/") ? "" : "/") + "a.txt", 1, 2, false));
            return result;
        }

        @Override public List<RemoteFile> listClientFiles(String path) throws IOException {
            if (disconnected) return super.listClientFiles(path);
            return inaccessible ? null : entries(path);
        }

        @Override public List<RemoteFile> listLocalFiles(String path) throws RemoteException {
            if (localUnavailable) throw new RemoteException("IO service unavailable");
            return entries(path);
        }

        @Override public boolean deleteRemoteFile(String file) throws IOException {
            if (disconnected) return super.deleteRemoteFile(file);
            return false;
        }

        @Override public boolean createLocalDir(String parent, String child) throws RemoteException {
            throw new RemoteException("IO service unavailable");
        }

        @Override public void sendFilesToRemote(List<RemoteFile> files, Directory local,
                                                Directory remote, TransferFileCallback progress) {
            sentTo = remote;
            callback = progress;
        }
    }

    private TestServer server;
    private ActivityController<TransferActivity> controller;
    private TransferActivity activity;
    private FileSelectAdapter left, right;

    @Before public void before() {
        server = new TestServer();
        HFXServer.instance = server;
    }

    private void open() throws Exception {
        controller = Robolectric.buildActivity(TransferActivity.class).setup();
        activity = controller.get();
        left = (FileSelectAdapter) activity.leftList.getAdapter();
        right = (FileSelectAdapter) activity.rightList.getAdapter();
        await(() -> left.isDirectoryReady() && right.loadingView.getVisibility() != View.VISIBLE);
    }

    @After public void after() {
        if (controller != null) controller.close();
        HFXServer.instance = null;
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("No UI callback");
    }

    private void assertDisconnected() throws Exception {
        await(() -> shadowOf(activity).getResultCode() == MainActivity.RESULT_CODE_SERVER_DISCONNECT);
        assertEquals(View.GONE, right.loadingView.getVisibility());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertEquals(activity.getString(R.string.disconnection), shadowOf(dialog).getTitle());
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(activity.isFinishing());
    }

    @Test public void refreshAfterDisconnectReturnsToConnectionScreen() throws Exception {
        open();
        server.disconnected = true;
        activity.switchTo(false);
        right.refresh();
        assertDisconnected();
    }

    @Test public void disconnectDuringDeletionDismissesProgressAndNotifies() throws Exception {
        open();
        server.disconnected = true;
        right.selectAll();
        assertTrue(right.fileSelectToolbar.getMenu().performIdentifierAction(R.id.delete, 0));
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        assertDisconnected();
    }

    @Test public void rejectedDeleteCountsFromOne() throws Exception {
        open();
        right.selectAll();
        assertTrue(right.fileSelectToolbar.getMenu().performIdentifierAction(R.id.delete, 0));
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        String expected = activity.getString(R.string.delete_failed_message, 1, "/share/a.txt");
        await(() -> activity.getString(R.string.shan_chu_wen_jian_shi_bai).contentEquals(
                shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getTitle()));
        assertEquals(expected, shadowOf(ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString());
    }

    @Test public void unavailableLocalServiceRestoresListAndReportsFailure() throws Exception {
        open();
        server.localUnavailable = true;
        left.refresh();
        await(left::isDirectoryReady);
        assertEquals(activity.getString(R.string.shua_xin_shi_bai), ShadowToast.getTextOfLatestToast());
        left.mkdir(left.getCurrentDir(), "abc");
        assertEquals(activity.getString(R.string.chuang_jian_shi_bai), ShadowToast.getTextOfLatestToast());
        assertFalse(activity.isFinishing());
    }

    private void requestUpload() {
        RecyclerView list = activity.leftList;
        FileSelectAdapter.ViewHolder holder = left.onCreateViewHolder(list, 0);
        left.onBindViewHolder(holder, 1);
        if (!left.isSelectMode()) holder.itemView.performLongClick();
        holder.itemView.performLongClick();
    }

    @Test public void failedOrLoadingTargetCannotFallBackToRoot() throws Exception {
        server.inaccessible = true;
        open();
        assertFalse(right.isDirectoryReady());
        requestUpload();
        assertEquals(activity.getString(R.string.directory_not_ready), ShadowToast.getTextOfLatestToast());
        assertNull(server.sentTo);
        server.inaccessible = false;
        right.refresh();
        requestUpload();
        assertEquals(activity.getString(R.string.directory_not_ready), ShadowToast.getTextOfLatestToast());
        await(right::isDirectoryReady);
        assertEquals("/share/", right.getCurrentDir());
        assertNull(server.sentTo);
    }

    private AlertDialog startPendingUpload() throws Exception {
        open();
        requestUpload();
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> server.callback != null);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test public void stalledTransferCanBeStoppedOnlyAfterConfirmation() throws Exception {
        AlertDialog progress = startPendingUpload();
        View stop = progress.getButton(DialogInterface.BUTTON_NEGATIVE);
        assertNotNull(stop);
        assertEquals(View.VISIBLE, stop.getVisibility());
        stop.performClick();
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(progress, confirm);
        confirm.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(activity.isFinishing());
        assertTrue(progress.isShowing());
        stop.performClick();
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(activity.isFinishing());
        assertEquals(MainActivity.RESULT_CODE_SERVER_DISCONNECT, shadowOf(activity).getResultCode());
    }

    @Test public void completionDismissesPendingStopConfirmation() throws Exception {
        AlertDialog progress = startPendingUpload();
        View stop = progress.getButton(DialogInterface.BUTTON_NEGATIVE);
        stop.performClick();
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(progress, confirm);
        server.callback.onComplete(true, 2, 1);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(confirm.isShowing());
        assertEquals(View.GONE, stop.getVisibility());
        assertTrue(progress.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled());
        assertFalse(activity.isFinishing());
    }

    @Test public void confirmationFreezesTargetAndDestroyedScreenIgnoresCallbacks() throws Exception {
        open();
        requestUpload();
        AlertDialog confirmation = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(shadowOf(confirmation).getMessage().toString().contains("/share/"));
        right.jump("/share/new/");
        await(right::isDirectoryReady);
        confirmation.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        await(() -> server.callback != null);
        assertEquals("/share/", server.sentTo.path);
        AlertDialog progress = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(progress.isShowing());
        controller.close();
        controller = null;
        assertFalse(progress.isShowing());
        server.callback.onWriteFileError("late write failure");
        server.callback.onComplete(true, 2, 1);
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(progress, ShadowAlertDialog.getLatestAlertDialog());
        assertFalse(progress.isShowing());
    }
}
