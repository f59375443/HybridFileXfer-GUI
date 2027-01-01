package top.weixiansen574.hybridfilexfer.droidcore;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import top.weixiansen574.hybridfilexfer.IOServiceImpl;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.droidcore.callback.StartServerCallback;

/** With HFX_PC_JAR set, talk to the independently compiled desktop client via real TCP. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DesktopInteropTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String PKG = "top.weixiansen574.hybridfilexfer.";

    private static <T> T callback(Class<T> type, Consumer<String> event) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            String name = method.getName();
            event.accept(name.endsWith("Error") || name.endsWith("Failed") || name.endsWith("loading")
                    ? name + Arrays.toString(args) : name);
            return null;
        }));
    }

    private interface Condition { boolean ready() throws Exception; }

    private static void await(Condition condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!condition.ready()) {
            if (System.nanoTime() >= end) fail("Timed out waiting for desktop action");
            Thread.sleep(25);
        }
    }

    private static Object invoke(Object target, String method, Object... args) throws Exception {
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(method);
    }

    private static List<?> entries(Object listing) throws Exception {
        return (List<?>) listing.getClass().getField("files").get(listing);
    }

    private void selectFromDesktop(HFXServer server, DesktopAccess access, Object picker, File pc,
                                   byte[] bytes, List<String> events) throws Exception {
        File outside = folder.newFolder("selected-outside-share");
        File source = new File(outside, "原图.bin");
        Files.write(source.toPath(), bytes);
        Files.write(new File(outside, "private.txt").toPath(), new byte[]{8});
        File tree = new File(outside, "相册");
        assertTrue(new File(tree, "空目录").mkdirs());
        Files.write(new File(tree, "001.txt").toPath(), new byte[]{3, 5, 7});
        File scope = folder.newFolder("allowed");
        File sub = new File(scope, "子目录");
        assertTrue(sub.mkdir());
        await(() -> (Boolean) invoke(picker, "supported"));
        invoke(picker, "open");
        await(access::pending);
        assertNull(invoke(picker, "listing"));
        int denied = access.request();
        access.revoke(denied);
        await(() -> !(Boolean) invoke(picker, "waiting"));
        assertNull(invoke(picker, "listing"));
        assertFalse(((String) invoke(picker, "error")).isEmpty());
        invoke(picker, "open");
        await(access::pending);
        assertFalse(access.grant(denied, outside));
        assertTrue(access.grant(access.request(), scope));
        await(() -> invoke(picker, "listing") != null && (Boolean) invoke(picker, "idle"));
        Object base = invoke(picker, "listing");
        assertFalse((Boolean) invoke(picker, "up", base));
        assertEquals(1, entries(base).size());
        assertTrue((Boolean) invoke(picker, "enter", base, entries(base).get(0)));
        await(() -> invoke(picker, "listing") != base && (Boolean) invoke(picker, "idle"));
        Object listing = invoke(picker, "listing");
        assertTrue(entries(listing).isEmpty());
        assertFalse((Boolean) invoke(picker, "refresh", base));
        assertNull(server.listClientFiles(outside.toString()));
        // Keep the worker from polling between enqueue and the filesystem change.
        // Reject the whole batch, including the still-valid folder.
        File swapped = new File(outside, "notes");
        Files.write(swapped.toPath(), new byte[]{1});
        synchronized (picker) {
            assertTrue((Boolean) invoke(picker, "upload", listing, new File[]{tree, swapped}));
            Files.move(swapped.toPath(), new File(outside, "archived").toPath());
            assertTrue(swapped.mkdir());
            Files.write(new File(swapped, "unselected").toPath(), new byte[]{2});
        }
        await(() -> (Boolean) invoke(picker, "idle"));
        assertFalse(((String) invoke(picker, "error")).isEmpty());
        assertArrayEquals(new String[0], sub.list());
        assertEquals(0, Collections.frequency(events, "onComplete"));
        assertTrue((Boolean) invoke(picker, "upload", listing, new File[]{source, tree}));
        assertFalse((Boolean) invoke(picker, "refresh", listing));
        await(() -> invoke(picker, "listing") != listing && (Boolean) invoke(picker, "idle"));
        assertArrayEquals(bytes, Files.readAllBytes(new File(sub, "原图.bin").toPath()));
        assertArrayEquals(new byte[]{3, 5, 7}, Files.readAllBytes(new File(sub, "相册/001.txt").toPath()));
        assertTrue(new File(sub, "相册/空目录").isDirectory());
        assertFalse(new File(sub, "private.txt").exists());
        assertNull(server.listClientFiles(outside.toString()));
        Files.write(new File(pc, "原图.bin").toPath(), new byte[]{42});
        Object updated = invoke(picker, "listing");
        assertEquals(2, entries(updated).size());
        assertTrue((Boolean) invoke(picker, "download", updated, entries(updated)));
        await(() -> (Boolean) invoke(picker, "idle"));
        assertEquals(events.toString(), 2, Collections.frequency(events, "onComplete"));
        assertArrayEquals(bytes, Files.readAllBytes(new File(pc, "原图 (1).bin").toPath()));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(new File(pc, "原图.bin").toPath()));
        assertArrayEquals(new byte[]{3, 5, 7}, Files.readAllBytes(new File(pc, "相册/001.txt").toPath()));
        assertTrue(new File(pc, "相册/空目录").isDirectory());
        // A phone file can disappear after listing. Refuse the entire stale selection
        // before any payload, keeping the channel usable for the next command.
        Files.delete(new File(sub, "原图.bin").toPath());
        assertTrue((Boolean) invoke(picker, "download", updated, entries(updated)));
        await(() -> (Boolean) invoke(picker, "idle"));
        assertFalse(((String) invoke(picker, "error")).isEmpty());
        assertEquals(2, Collections.frequency(events, "onComplete"));
        File replaced = new File(sub, "原图.bin");
        assertTrue(replaced.mkdir());
        Files.write(new File(replaced, "unselected").toPath(), new byte[]{9});
        assertTrue((Boolean) invoke(picker, "download", updated, entries(updated)));
        await(() -> (Boolean) invoke(picker, "idle"));
        assertFalse(((String) invoke(picker, "error")).isEmpty());
        assertEquals(2, Collections.frequency(events, "onComplete"));
        assertFalse(new File(pc, "相册/001 (1).txt").exists());
        assertFalse(new File(pc, "原图.bin/unselected").exists());
        assertTrue((Boolean) invoke(picker, "up", updated));
        await(() -> invoke(picker, "listing") != updated && (Boolean) invoke(picker, "idle"));
        access.revoke(access.request());
        await(() -> invoke(picker, "listing") == null);
        assertFalse((Boolean) invoke(picker, "download", updated, entries(updated)));
        invoke(picker, "open");
        await(access::pending);
        assertTrue(access.grant(access.request(), scope));
        await(() -> invoke(picker, "listing") != null);
        invoke(picker, "close");
        await(() -> !access.active());
        assertNull(invoke(picker, "listing"));
        assertFalse(events.toString(), events.contains("onIncomplete"));
    }

    @Test public void twoWayTransferWithDesktopJar() throws Exception {
        runTransfer(false, true, true);
    }

    @Test public void desktopPicksFilesInBothDirections() throws Exception {
        runTransfer(true, true, true);
    }

    @Test public void withoutCableSkipsUsbAndTransfersOnLan() throws Exception {
        runTransfer(false, false, true);
    }

    @Test public void usbOnlySkipsOfferedLanAndTransfersOnCable() throws Exception {
        runTransfer(false, true, false);
    }

    private void runTransfer(boolean desktopInitiates, boolean usb, boolean lan) throws Exception {
        String jar = System.getenv("HFX_PC_JAR");
        assumeTrue("Set HFX_PC_JAR to the built desktop JAR", jar != null);
        assertTrue(new File(jar).isFile());
        File phone = folder.newFolder("phone");
        File pc = folder.newFolder("PC-电脑");
        byte[] content = new byte[3 * FileBlock.BLOCK_SIZE + 27];
        new Random(5740).nextBytes(content);
        Files.write(new File(pc, "中文.dat").toPath(), content);
        Files.write(new File(pc, "empty").toPath(), new byte[0]);
        File child = new File(pc, "资料/2026");
        assertTrue(child.mkdirs());
        assertTrue(new File(pc, "资料/空目录").mkdir());
        Files.write(new File(child, "测试.txt").toPath(), new byte[]{1, 2, 3});
        Files.write(new File(phone, "中文.dat").toPath(), new byte[]{9});
        Files.write(new File(phone, "one.bin").toPath(), Arrays.copyOf(content, FileBlock.BLOCK_SIZE));

        IOServiceImpl io = new IOServiceImpl();
        ServerHandshakeTest.TestPool pool = new ServerHandshakeTest.TestPool();
        HFXServer server = new HFXServer(io, pool, 8000);
        DesktopAccess access = server.enableDesktopControl(() -> {});
        ExecutorService threads = Executors.newCachedThreadPool();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{new File(jar).toURI().toURL()}, null)) {
            Class<?> shared = loader.loadClass(PKG + "jdkcore.SharedFolder");
            Class<?> desktop = loader.loadClass(PKG + "jdkcore.JdkHFXClient");
            Class<?> handshake = loader.loadClass(PKG + "core.callback.ConnectServerCallback");
            Class<?> session = loader.loadClass(PKG + "core.callback.ClientCallBack");
            CountDownLatch bound = new CountDownLatch(1);
            InetAddress local = InetAddress.getByName("127.0.0.1");
            InetAddress network = InetAddress.getByName("127.0.0.2");
            java.util.concurrent.atomic.AtomicReference<char[]> pin = new java.util.concurrent.atomic.AtomicReference<>();
            List<ServerNetInterface> tracks = Arrays.asList(new ServerNetInterface("USB_ADB", local, null),
                    new ServerNetInterface("test", network, null));
            Future<?> started = threads.submit(() -> {
                StartServerCallback listener = (StartServerCallback) Proxy.newProxyInstance(
                        StartServerCallback.class.getClassLoader(), new Class<?>[]{StartServerCallback.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("onPairingCode") && args[0] != null) {
                                pin.set(((String) args[0]).toCharArray());
                                bound.countDown();
                            }
                            return null;
                        });
                server.startServer(0, tracks, 4, 4, listener);
                return null;
            });
            assertTrue(bound.await(5, TimeUnit.SECONDS));
            int port = server.serverSocketChannel.socket().getLocalPort();
            Object share = shared.getConstructor(Path.class).newInstance(pc.toPath());
            Object client = lan
                    ? desktop.getConstructor(String.class, int.class, shared, int.class)
                        .newInstance(usb ? "127.0.0.1" : "127.0.0.2", port, share, usb ? port : 0)
                    : desktop.getConstructor(String.class, int.class, shared, int.class, boolean.class)
                        .newInstance("127.0.0.1", port, share, port, false);
            if (!usb) desktop.getMethod("pairWith", char[].class).invoke(client, (Object) pin.get());
            List<String> events = new CopyOnWriteArrayList<>();
            Object picker = desktopInitiates ? desktop.getMethod("enableDesktopControl").invoke(client) : null;
            try (AutoCloseable ignored = (AutoCloseable) client) {
                Future<?> desktopTask = threads.submit(() -> {
                    assertTrue((Boolean) desktop.getMethod("connect", handshake).invoke(client, callback(handshake, events::add)));
                    desktop.getMethod("start", session).invoke(client, callback(session, events::add));
                    return null;
                });
                started.get(10, TimeUnit.SECONDS);
                Future<?> watcher = threads.submit(() -> {
                    server.watchIdleConnection();
                    return null;
                });
                assertEquals(usb && lan ? Arrays.asList("USB_ADB", "test")
                        : Collections.singletonList(usb ? "USB_ADB" : "test"), server.getConnectionListINames());
                // For a LAN control connection the server omits USB before advertising tracks.
                assertEquals(lan ? 0 : 1, Collections.frequency(events, "onTransferChannelSkipped"));
                if (!usb) assertArrayEquals(new char[8], pin.get());
                assertEquals(pc.getCanonicalPath(), server.getRemoteHomeDir());
                if (picker != null) {
                    selectFromDesktop(server, access, picker, pc, content, events);
                    events.clear();
                }
                Future<?> transfers = threads.submit(() -> {
                    Directory source = new Directory(pc.getPath(), server.getRemoteFileSystem());
                    Directory dest = new Directory(phone.getPath(), Directory.getCurrentFileSystem());
                    List<RemoteFile> selected = server.listClientFiles(pc.getPath());
                    if (desktopInitiates) {
                        assertEquals(6, selected.size());
                        selected.removeIf(f -> f.getName().startsWith("原图") || f.getName().equals("相册"));
                    }
                    assertEquals(3, selected.size());
                    assertNull(server.listClientFiles(pc.getParent()));
                    assertFalse(server.deleteRemoteFile(selected.get(0).getPath()));
                    TransferFileCallback progress = callback(TransferFileCallback.class, events::add);
                    server.sendFilesToShelf(selected, dest, source, progress);
                    assertArrayEquals(new byte[]{9}, Files.readAllBytes(new File(phone, "中文.dat").toPath()));
                    File received = new File(phone, "中文 (1).dat");
                    assertTrue(events + " files=" + Arrays.toString(phone.list()), received.isFile());
                    assertArrayEquals(events.toString(), content, Files.readAllBytes(received.toPath()));
                    assertTrue(new File(phone, "empty").isFile());
                    assertEquals(0, new File(phone, "empty").length());
                    assertTrue(new File(phone, "资料/空目录").isDirectory());
                    assertArrayEquals(new byte[]{1, 2, 3},
                            Files.readAllBytes(new File(phone, "资料/2026/测试.txt").toPath()));
                    List<RemoteFile> returning = new ArrayList<>();
                    returning.add(new RemoteFile(new File(phone, "资料")));
                    returning.add(new RemoteFile(received));
                    returning.add(new RemoteFile(new File(phone, "one.bin")));
                    returning.add(new RemoteFile(new File(phone, "empty")));
                    server.sendFilesToRemote(returning, dest, source, progress);
                    assertArrayEquals(content, Files.readAllBytes(new File(pc, "中文 (1).dat").toPath()));
                    assertArrayEquals(Arrays.copyOf(content, FileBlock.BLOCK_SIZE),
                            Files.readAllBytes(new File(pc, "one.bin").toPath()));
                    assertTrue(new File(pc, "empty (1)").isFile());
                    assertArrayEquals(new byte[]{1, 2, 3},
                            Files.readAllBytes(new File(child, "测试 (1).txt").toPath()));
                    if (server.getRemoteFileSystem() == Directory.FILE_SYSTEM_WINDOWS) {
                        String jump = pc.getCanonicalPath().replace("PC-电脑", "pc-电脑") + "\\\\";
                        List<RemoteFile> entries = server.listClientFiles(jump);
                        assertNotNull(entries);
                        RemoteFile empty = entries.stream().filter(f -> f.getName().equals("empty")).findFirst().get();
                        server.sendFilesToShelf(Collections.singletonList(empty), dest,
                                new Directory(jump, server.getRemoteFileSystem()), progress);
                        assertTrue(new File(phone, "empty (1)").isFile());
                    }
                    return null;
                });
                transfers.get(20, TimeUnit.SECONDS);
                server.disconnect();
                watcher.get(5, TimeUnit.SECONDS);
                desktopTask.get(5, TimeUnit.SECONDS);
                assertEquals(events.toString(), server.getRemoteFileSystem() == Directory.FILE_SYSTEM_WINDOWS ? 6 : 4,
                        Collections.frequency(events, "onComplete"));
                assertFalse(events.toString(), events.contains("onIncomplete"));
                assertTrue(pool.live.isEmpty());
            }
        } finally {
            server.close();
            threads.shutdownNow();
        }
    }
}
