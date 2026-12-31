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
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

import top.weixiansen574.hybridfilexfer.aidl.IFileListCallback;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;
import top.weixiansen574.hybridfilexfer.core.ReadFileCall;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.droidcore.HFXServer;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FileListingTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void typedPhonePathsPreserveOnlyTheSelectedSubtree() {
        Directory pc = new Directory("D:\\Share", Directory.FILE_SYSTEM_WINDOWS);
        Directory phone = new Directory("/receive", Directory.FILE_SYSTEM_UNIX);
        for (String entered : new String[]{"/storage/DCIM", "/storage/DCIM//", "//storage///DCIM/"}) {
            Directory source = new Directory(entered, Directory.FILE_SYSTEM_UNIX);
            assertEquals("D:\\Share\\旅行\\图.png",
                    source.generateTransferPath("/storage/DCIM/旅行/图.png", pc));
            assertEquals("/receive/照_片.jpg",
                    source.generateTransferPath("/storage//DCIM/照\\片.jpg", phone));
            assertEquals("/storage/", source.parent().path);
            for (String other : new String[]{"/storage/DCIM2/a", "/storage/dcim/a", "/storage/DCIM/../a"}) {
                assertThrows(IllegalArgumentException.class, () -> source.generateTransferPath(other, pc));
            }
        }
        Directory root = new Directory("///", Directory.FILE_SYSTEM_UNIX);
        assertNull(root.parent());
        assertEquals("/receive/example", root.generateTransferPath("/example", phone));
    }

    @Test public void onlyWindowsTargetsNeedSafeTrailingCharacters() {
        Directory source = new Directory("/sd", Directory.FILE_SYSTEM_UNIX);
        Directory windows = new Directory("D:\\Share", Directory.FILE_SYSTEM_WINDOWS);
        Directory phone = new Directory("/receive", Directory.FILE_SYSTEM_UNIX);
        assertEquals("D:\\Share\\文件夹_\\备忘录_", source.generateTransferPath("/sd/文件夹./备忘录 ", windows));
        assertEquals("D:\\Share\\a.b_", source.generateTransferPath("/sd/a.b. .", windows));
        assertEquals("D:\\Share\\_", source.generateTransferPath("/sd/...", windows));
        assertEquals("D:\\Share\\.nomedia", source.generateTransferPath("/sd/.nomedia", windows));
        assertEquals("/receive/文件夹./备忘录 ", source.generateTransferPath("/sd/文件夹./备忘录 ", phone));
        assertThrows(IllegalArgumentException.class, () -> source.generateTransferPath("/sd/../file", windows));
    }

    @Test public void mappedSiblingsKeepSeparateTreesOnWindows() throws Exception {
        Directory source = new Directory("/sd", Directory.FILE_SYSTEM_UNIX);
        Directory pc = new Directory("D:\\Share", Directory.FILE_SYSTEM_WINDOWS);
        List<RemoteFile> selected = new ArrayList<>();
        for (String name : new String[]{"10:30", "10_30 (1)", "10_30", "Pictures", "PICTURES",
                "备忘录.", "备忘录 ", "备忘录_"}) {
            selected.add(new RemoteFile(name, "/sd/" + name, 1, 0, true));
        }
        ReadFileCall sender = new ReadFileCall(new LinkedBlockingDeque<>(), selected, source, pc, 1) {
            @Override protected boolean fileExists(String path) { return true; }
            @Override protected List<RemoteFile> listFiles(String path) {
                return path.endsWith("/child") ? Collections.emptyList()
                        : Collections.singletonList(new RemoteFile("child", path + "/child", 2, 0, true));
            }
            @Override protected FileChannel openFile(String path) { throw new AssertionError(path); }
            @Override protected void closeFile() { throw new AssertionError(); }
        };
        sender.call();
        for (String name : new String[]{"10_30", "10_30 (1)", "10_30 (2)", "Pictures", "PICTURES (1)",
                "备忘录_", "备忘录_ (1)", "备忘录_ (2)"}) {
            assertEquals(pc.path + name, sender.takeBlock().path);
            assertEquals(pc.path + name + "\\child", sender.takeBlock().path);
        }
        assertSame(ReadFileCall.END_POINT, sender.takeBlock());
    }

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
