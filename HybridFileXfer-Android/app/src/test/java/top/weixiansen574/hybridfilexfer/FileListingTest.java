package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;

import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import top.weixiansen574.hybridfilexfer.aidl.IFileListCallback;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.droidcore.HFXServer;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FileListingTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    // Force generated AIDL proxies to serialize instead of returning the local Java interface.
    private static class Service extends IOServiceImpl {
        @Override public IInterface queryLocalInterface(String descriptor) { return null; }
    }

    private static class Receiver extends IFileListCallback.Stub {
        final List<Integer> sizes = new ArrayList<>();
        final Set<String> names = new HashSet<>();
        @Override public IInterface queryLocalInterface(String descriptor) { return null; }
        @Override public boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            sizes.add(data.dataSize());
            return super.onTransact(code, data, reply, flags);
        }
        @Override public void onFiles(List<ParcelableRemoteFile> files) {
            assertFalse(files.isEmpty());
            for (RemoteFile file : files) assertTrue(names.add(file.getName()));
        }
    }

    @Test public void actualParcelBatchesCarryLongNamesExactlyOnce() throws Exception {
        File dir = folder.newFolder("中文目录");
        String longName = String.join("", Collections.nCopies(32, "long"));
        Set<String> names = new HashSet<>();
        for (int i = 0; i < 260; i++) {
            String name = i + "照片" + longName;
            assertTrue(new File(dir, name).createNewFile());
            names.add(name);
        }
        IIOService remote = IIOService.Stub.asInterface(new Service());
        Receiver receiver = new Receiver();
        assertTrue(remote.listFiles(dir.getPath(), IFileListCallback.Stub.asInterface(receiver)));
        assertEquals(names, receiver.names);
        assertTrue(receiver.sizes.toString(), receiver.sizes.size() > 1);
        for (int size : receiver.sizes) assertTrue("Parcel " + size, size <= 64 * 1024);
    }

    @Test public void failedCallbackAndParallelListingsDoNotLeakEntries() throws Exception {
        IOServiceImpl service = new IOServiceImpl();
        File a = folder.newFolder("a");
        File b = folder.newFolder("b");
        assertTrue(HFXServer.listLocalFiles(service, a.getPath()).isEmpty());
        assertNull(HFXServer.listLocalFiles(service, new File(b, "missing").getPath()));
        assertTrue(new File(a, "a.txt").createNewFile());
        assertTrue(new File(b, "b.txt").createNewFile());
        assertThrows(RemoteException.class, () -> service.listFiles(a.getPath(),
                new IFileListCallback.Stub() {
                    @Override public void onFiles(List<ParcelableRemoteFile> files) throws RemoteException {
                        throw new RemoteException("receiver disconnected");
                    }
                }));
        ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<RemoteFile>>> reads = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                String root = (i % 2 == 0 ? a : b).getPath();
                reads.add(threads.submit(() -> HFXServer.listLocalFiles(service, root)));
            }
            for (int i = 0; i < reads.size(); i++) {
                List<RemoteFile> files = reads.get(i).get(5, TimeUnit.SECONDS);
                assertEquals(1, files.size());
                assertEquals(i % 2 == 0 ? "a.txt" : "b.txt", files.get(0).getName());
            }
        } finally {
            threads.shutdownNow();
        }
    }

    @Test public void sharedMetadataComesFromFileServiceAndStaysInsideRoot() throws Exception {
        File root = folder.newFolder("shared");
        File child = new File(root, "sub");
        assertTrue(child.mkdir());
        IIOService remote = IIOService.Stub.asInterface(new Service());
        RemoteFile result = remote.sharedFileInfo(root.getPath(), child.getPath());
        assertTrue(result.isDirectory());
        assertEquals(child.lastModified(), result.lastModified());
        assertEquals(child.getPath(), result.getPath());
        assertNull(remote.sharedFileInfo(root.getPath(), folder.newFile("outside").getPath()));
        assertNull(remote.sharedFileInfo(root.getPath(), new File(root, "gone").getPath()));
    }
}
