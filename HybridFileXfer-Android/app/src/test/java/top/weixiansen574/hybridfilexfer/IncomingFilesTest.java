package top.weixiansen574.hybridfilexfer;

import static org.junit.Assert.*;

import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.LinkedBlockingDeque;

import top.weixiansen574.hybridfilexfer.core.FileBlock;
import top.weixiansen574.hybridfilexfer.droidcore.DroidWriteFileCall;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class IncomingFilesTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void numberingDoesNotTouchTheOriginalOrDirectories() throws Exception {
        File root = folder.newFolder("接收");
        IncomingFiles files = new IncomingFiles(root.getPath());
        File original = new File(root, "音乐.txt");
        Files.write(original.toPath(), new byte[]{1, 2});
        assertTrue(new File(root, "音乐 (1).txt").mkdir());
        File part = files.prepare(original.getPath());
        assertTrue(part.getName().endsWith(".part"));
        Files.write(part.toPath(), new byte[]{42});
        File result = files.finish(part.getPath(), original.getPath());
        assertEquals("音乐 (2).txt", result.getName());
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(original.toPath()));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(result.toPath()));
        assertFalse(part.exists());
        assertThrows(IOException.class, () -> files.mkdirs(original.getPath()));
        assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(original.toPath()));
    }

    @Test public void longDuplicatePreservesExtensionAndWholeUtf8Characters() throws Exception {
        File root = folder.newFolder("long-duplicate");
        IncomingFiles files = new IncomingFiles(root.getPath());
        String prefix = String.join("", java.util.Collections.nCopies(82, "文"));
        File original = new File(root, prefix + "📁.txt"); // 254 UTF-8 bytes
        Files.write(original.toPath(), new byte[]{8});
        for (int n = 1; n <= 10; n++) {
            File part = files.prepare(original.getPath());
            Files.write(part.toPath(), new byte[]{(byte) n});
            File published = files.finish(part.getPath(), original.getPath());
            assertEquals(prefix + " (" + n + ").txt", published.getName());
            assertTrue(published.getName().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255);
            assertArrayEquals(new byte[]{(byte) n}, Files.readAllBytes(published.toPath()));
        }
        assertArrayEquals(new byte[]{8}, Files.readAllBytes(original.toPath()));
    }

    @Test public void firstAndRepeatedLongNamesKeepCodePointsAndExtension() throws Exception {
        String prefix = String.join("", java.util.Collections.nCopies(82, "文"));
        for (String end : new String[]{"📁", "a📁", "ab📁", String.join("", java.util.Collections.nCopies(18, "文"))}) {
            String name = prefix + end + ".txt"; // 254, 255, 256 or 304 UTF-8 bytes
            File root = folder.newFolder();
            IncomingFiles files = new IncomingFiles(root.getPath());
            String path = new File(root, name).getPath();
            File first = files.finish(files.prepare(path).getPath(), path);
            File second = files.finish(files.prepare(path).getPath(), path);
            assertEquals(name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255
                    ? name : prefix + (end.equals("ab📁") ? "ab" : "文") + ".txt", first.getName());
            assertTrue(first.isFile() && second.isFile());
            assertTrue(second.getName().endsWith(" (1).txt"));
            for (File file : new File[]{first, second}) {
                byte[] bytes = file.getName().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(bytes.length <= 255);
                assertEquals(file.getName(), new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            }
        }
    }

    @Test public void directoryTimeWaitsForChildrenAndSkipsExistingDirectories() throws Exception {
        File root = folder.newFolder();
        File old = new File(root, "old");
        File fresh = new File(root, "fresh");
        long time = 1700000000000L;
        assertTrue(old.mkdir());
        assertTrue(old.setLastModified(time - 60000));
        DroidWriteFileCall call = new DroidWriteFileCall(new LinkedBlockingDeque<>(), 1,
                new IOServiceImpl(), root.getPath());
        call.putBlock(block(new File(fresh, "first"), 1, 0, 1, new byte[]{7}), 0);
        call.putBlock(new FileBlock(false, 0, fresh.getPath(), time, 0, 0, null), 0);
        call.putBlock(block(new File(fresh, "last"), 2, 0, 1, new byte[]{8}), 0);
        call.putBlock(new FileBlock(false, 3, old.getPath(), time, 0, 0, null), 0);
        call.finishChannel(0);
        call.call();
        assertEquals(time, fresh.lastModified());
        assertEquals(time - 60000, old.lastModified());
    }

    @Test public void incompleteFilesStayPrivateToTheirTemporaryName() throws Exception {
        File root = folder.newFolder("receive");
        IncomingFiles files = new IncomingFiles(root.getPath());
        String name = new File(root, "sub/data.txt").getPath();
        File staging = files.prepare(name);
        assertFalse(new File(name).exists());
        assertTrue(staging.isFile());
        assertThrows(IOException.class, () -> files.finish(staging.getPath(), new File(root, "x").getPath()));
        assertTrue(staging.isFile());
        assertEquals(new File(name).getCanonicalFile(), files.finish(staging.getPath(), name));
    }

    @Test public void rejectsEscapesBeforeCreatingAnything() throws Exception {
        File root = folder.newFolder("receive");
        IncomingFiles files = new IncomingFiles(root.getPath());
        File outside = new File(folder.getRoot(), "receive-other/newdir/image");
        assertThrows(IOException.class, () -> files.prepare(outside.getPath()));
        assertThrows(IOException.class, () -> files.prepare(new File(root, "../escape/file").getPath()));
        assertThrows(IOException.class, () -> files.mkdirs(root.getPath()));
        assertFalse(outside.getParentFile().exists());
        assertFalse(new File(folder.getRoot(), "escape").exists());
    }

    private FileBlock block(File file, int number, int index, int size, byte[] bytes) {
        ByteBuffer data = ByteBuffer.allocate(bytes.length);
        data.put(bytes);
        return new FileBlock(true, number, file.getPath(), 1700000000000L, size, index, data);
    }

    @Test public void delayedFirstBlockCanReopenAfterAnotherFileWithoutLosingData() throws Exception {
        File root = folder.newFolder("phone");
        File a = new File(root, "first");
        File b = new File(root, "second");
        int length = FileBlock.BLOCK_SIZE + 1;
        DroidWriteFileCall call = new DroidWriteFileCall(new LinkedBlockingDeque<>(), 2,
                new IOServiceImpl(), root.getPath());
        call.putBlock(block(a, 0, 1, length, new byte[]{9}), 0);
        call.putBlock(block(b, 1, 0, 1, new byte[]{7}), 0);
        byte[] prefix = new byte[FileBlock.BLOCK_SIZE];
        Arrays.fill(prefix, (byte) 4);
        call.putBlock(block(a, 0, 0, length, prefix), 0);
        call.finishChannel(0);
        call.finishChannel(1);
        call.call();
        byte[] expected = Arrays.copyOf(prefix, length);
        expected[length - 1] = 9;
        assertArrayEquals(expected, Files.readAllBytes(a.toPath()));
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(b.toPath()));
    }

    @Test public void missingAndDuplicateBlocksNeverPublishPartialResults() throws Exception {
        for (boolean duplicate : new boolean[]{true, false}) {
            File root = folder.newFolder(duplicate ? "duplicate" : "missing");
            File dest = new File(root, "file");
            int length = FileBlock.BLOCK_SIZE + 1;
            DroidWriteFileCall call = new DroidWriteFileCall(new LinkedBlockingDeque<>(), 1,
                    new IOServiceImpl(), root.getPath());
            call.putBlock(block(dest, 0, 1, length, new byte[]{9}), 0);
            if (duplicate) call.putBlock(block(dest, 0, 1, length, new byte[]{9}), 0);
            call.finishChannel(0);
            assertThrows(IOException.class, call::call);
            assertFalse(dest.exists());
            String[] remainder = root.list();
            assertNotNull(remainder);
            assertEquals(1, remainder.length);
            assertTrue(remainder[0].endsWith(".part"));
        }
    }

    @Test public void clientShareCannotDeleteTheRootOrReachItsSiblings() throws Exception {
        File root = folder.newFolder("share");
        File child = new File(root, "child");
        IOServiceImpl io = new IOServiceImpl();
        assertTrue(io.isSharedPath(root.getPath(), root.getPath(), true));
        assertFalse(io.isSharedPath(root.getPath(), root.getPath(), false));
        assertTrue(io.isSharedPath(root.getPath(), child.getPath(), false));
        assertFalse(io.isSharedPath(root.getPath(), new File(root, "../other").getPath(), true));
    }
}
