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

    @Test public void twoWayTransferWithDesktopJar() throws Exception {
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
        ExecutorService threads = Executors.newCachedThreadPool();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{new File(jar).toURI().toURL()}, null)) {
            Class<?> shared = loader.loadClass(PKG + "jdkcore.SharedFolder");
            Class<?> desktop = loader.loadClass(PKG + "jdkcore.JdkHFXClient");
            Class<?> handshake = loader.loadClass(PKG + "core.callback.ConnectServerCallback");
            Class<?> session = loader.loadClass(PKG + "core.callback.ClientCallBack");
            CountDownLatch bound = new CountDownLatch(1);
            InetAddress local = InetAddress.getByName("127.0.0.1");
            List<ServerNetInterface> tracks = Arrays.asList(new ServerNetInterface("USB_ADB", local, null),
                    new ServerNetInterface("test", local, null));
            Future<?> started = threads.submit(() -> {
                server.startServer(0, tracks, 4, 4, callback(StartServerCallback.class, name -> {
                    if (name.equals("onStatedServer")) bound.countDown();
                }));
                return null;
            });
            assertTrue(bound.await(5, TimeUnit.SECONDS));
            int port = server.serverSocketChannel.socket().getLocalPort();
            Object share = shared.getConstructor(Path.class).newInstance(pc.toPath());
            Object client = desktop.getConstructor(String.class, int.class, shared, int.class)
                    .newInstance("127.0.0.1", port, share, port);
            List<String> events = new CopyOnWriteArrayList<>();
            try (AutoCloseable ignored = (AutoCloseable) client) {
                Future<?> desktopTask = threads.submit(() -> {
                    assertTrue((Boolean) desktop.getMethod("connect", handshake).invoke(client, callback(handshake, events::add)));
                    desktop.getMethod("start", session).invoke(client, callback(session, events::add));
                    return null;
                });
                started.get(10, TimeUnit.SECONDS);
                assertEquals(2, server.getConnectionListINames().size());
                assertEquals(pc.getCanonicalPath(), server.getRemoteHomeDir());
                Future<?> transfers = threads.submit(() -> {
                    Directory source = new Directory(pc.getPath(), server.getRemoteFileSystem());
                    Directory dest = new Directory(phone.getPath(), Directory.getCurrentFileSystem());
                    List<RemoteFile> selected = server.listClientFiles(pc.getPath());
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
