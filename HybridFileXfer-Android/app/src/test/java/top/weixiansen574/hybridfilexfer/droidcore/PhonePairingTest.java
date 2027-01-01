package top.weixiansen574.hybridfilexfer.droidcore;

import static org.junit.Assert.*;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.*;
import java.lang.reflect.Proxy;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import top.weixiansen574.hybridfilexfer.IOServiceImpl;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.bean.*;
import top.weixiansen574.hybridfilexfer.core.callback.*;
import top.weixiansen574.hybridfilexfer.droidcore.callback.StartServerCallback;

/** Both ends run the Android implementation. Only native buffer allocation is substituted. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class PhonePairingTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();
    private final ExecutorService work = Executors.newCachedThreadPool();
    private final ServerHandshakeTest.TestPool pool = new ServerHandshakeTest.TestPool();
    private final IOServiceImpl io = new IOServiceImpl();
    private final HFXServer server = new HFXServer(io, pool, 8000);
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final CountDownLatch displayed = new CountDownLatch(1);
    private final CountDownLatch connected = new CountDownLatch(1);
    private char[] code;
    private Future<?> listening;
    private int port;
    private File local;
    private File remote;

    private <T> T callback(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, m, args) -> {
            events.add(m.getName());
            if (m.getName().equals("onPairingCode") && args[0] != null) {
                code = args[0].toString().toCharArray();
                displayed.countDown();
            }
            if (m.getName().equals("onConnectSuccess") && type == StartServerCallback.class) connected.countDown();
            return null;
        }));
    }

    private void start(boolean blockedFirst) throws Exception {
        ServerNetInterface usb = new ServerNetInterface("USB_ADB", InetAddress.getByName("127.0.0.1"), null);
        ServerNetInterface good = new ServerNetInterface("wifi", InetAddress.getByName("127.0.0.2"), null);
        ServerNetInterface bad = new ServerNetInterface("secondary", InetAddress.getByName("127.0.0.3"), null);
        List<ServerNetInterface> tracks = blockedFirst ? Arrays.asList(usb, bad, good) : Arrays.asList(usb, good, bad);
        start(tracks);
    }

    private void start(List<ServerNetInterface> tracks) throws Exception {
        local = files.newFolder("phone-one");
        remote = files.newFolder("phone-two");
        listening = work.submit(() -> {
            server.startServer(0, tracks, 3, 3, callback(StartServerCallback.class));
            return null;
        });
        assertTrue(displayed.await(5, TimeUnit.SECONDS));
        assertTrue(SessionAuth.valid(code));
        port = server.serverSocketChannel.socket().getLocalPort();
    }

    private DroidHFXClient phone(boolean blockAll) throws Exception {
        return new DroidHFXClient("127.0.0.2", port, remote.getCanonicalPath(), io, null) {
            @Override public ByteBuffer createBuffer(int size) { return ByteBuffer.allocate(size); }
            @Override public long getAvailableMemoryMB() { return 128; }
            @Override protected InetSocketAddress transferAddress(String name, InetAddress address) throws IOException {
                if (blockAll || name.equals("secondary")) throw new NoRouteToHostException(name);
                return super.transferAddress(name, address);
            }
        };
    }

    @After public void close() {
        server.close();
        work.shutdownNow();
        assertTrue(pool.live.isEmpty());
    }

    @Test public void unreachableFirstStillTransfers() throws Exception { roundTrip(true); }
    @Test public void unreachableLastStillTransfers() throws Exception { roundTrip(false); }

    private void roundTrip(boolean badFirst) throws Exception {
        start(badFirst);
        byte[] source = new byte[1234567];
        new Random(305).nextBytes(source);
        File sent = new File(remote, "原文件.bin");
        Files.write(sent.toPath(), source);
        try (DroidHFXClient client = phone(false)) {
            client.pairWith(code);
            assertTrue(client.connect(callback(ConnectServerCallback.class)));
            assertTrue(connected.await(5, TimeUnit.SECONDS));
            listening.get(4, TimeUnit.SECONDS);
            assertArrayEquals(new char[8], code);
            assertEquals(Collections.singletonList("wifi"), server.getConnectionListINames());
            assertEquals(1, Collections.frequency(events, "onTransferChannelSkipped"));
            assertEquals(2, Collections.frequency(events, "onSkipped"));
            Future<?> session = work.submit(() -> { client.start(callback(ClientCallBack.class)); return null; });
            Future<?> transfer = work.submit(() -> {
                Directory from = new Directory(remote.getCanonicalPath(), server.getRemoteFileSystem());
                Directory to = new Directory(local.getCanonicalPath(), Directory.getCurrentFileSystem());
                List<RemoteFile> input = server.listClientFiles(remote.getCanonicalPath());
                assertEquals(1, input.size());
                TransferFileCallback progress = callback(TransferFileCallback.class);
                server.sendFilesToShelf(input, to, from, progress);
                File copy = new File(local, "原文件.bin");
                assertArrayEquals(source, Files.readAllBytes(copy.toPath()));
                server.sendFilesToRemote(Collections.singletonList(new RemoteFile(copy)), to, from, progress);
                assertArrayEquals(source, Files.readAllBytes(new File(remote, "原文件 (1).bin").toPath()));
                return null;
            });
            transfer.get(15, TimeUnit.SECONDS);
            server.disconnect();
            session.get(5, TimeUnit.SECONDS);
            assertFalse(events.contains("onIncomplete"));
        }
    }

    @Test public void oversizedSelectionStillConnectsWithOneReachableTrack() throws Exception {
        List<ServerNetInterface> tracks = new ArrayList<>();
        InetAddress localAddress = InetAddress.getByName("127.0.0.2");
        for (int i = 0; i < 130; i++) {
            tracks.add(new ServerNetInterface(i == 127 ? "wifi" : "secondary", localAddress, null));
        }
        start(tracks);
        try (DroidHFXClient client = phone(false)) {
            client.pairWith(code);
            assertTrue(client.connect(callback(ConnectServerCallback.class)));
            listening.get(4, TimeUnit.SECONDS);
            assertEquals(128, Collections.frequency(events, "onConnectingTransferChannel"));
            assertEquals(127, Collections.frequency(events, "onTransferChannelSkipped"));
            assertEquals(129, Collections.frequency(events, "onSkipped"));
            assertEquals(Collections.singletonList("wifi"), server.getConnectionListINames());
            assertEquals(remote.getCanonicalPath(), server.getRemoteHomeDir());
        }
    }

    @Test public void noUsableChannelCannotExposeAFolder() throws Exception {
        start(true);
        try (DroidHFXClient client = phone(true)) {
            client.pairWith(code);
            assertFalse(client.connect(callback(ConnectServerCallback.class)));
            listening.get(4, TimeUnit.SECONDS);
            assertTrue(events.contains("onAcceptFailed"));
            assertFalse(events.contains("onConnectSuccess"));
            assertNull(server.getRemoteHomeDir());
        }
    }

    @Test public void idleLanServiceExpiresAndReleasesItsPort() throws Exception {
        HFXServer idle = new HFXServer(io, pool, 5000, 100);
        ServerNetInterface network = new ServerNetInterface("wifi", InetAddress.getByName("127.0.0.2"), null);
        try {
            Future<?> started = work.submit(() -> {
                idle.startServer(0, Collections.singletonList(network), 3, 3, callback(StartServerCallback.class));
                return null;
            });
            assertTrue(displayed.await(5, TimeUnit.SECONDS));
            started.get(4, TimeUnit.SECONDS);
            assertTrue(events.contains("onPairingExpired"));
            assertFalse(idle.serverSocketChannel.isOpen());
        } finally { idle.close(); }
    }

    @Test public void wrongPinEndsTheAttemptBeforeOffersOrBuffers() throws Exception {
        start(true);
        code[0] = code[0] == '9' ? '0' : '9';
        try (DroidHFXClient client = phone(false)) {
            client.pairWith(code);
            assertThrows(SessionAuth.Rejected.class, () -> client.connect(callback(ConnectServerCallback.class)));
            assertTrue(assertThrows(ExecutionException.class, () -> listening.get(4, TimeUnit.SECONDS))
                    .getCause() instanceof SessionAuth.Rejected);
            assertTrue(pool.live.isEmpty());
            assertFalse(events.contains("onConnectingTransferChannel"));
            assertArrayEquals(new char[8], code);
            assertNull(server.getRemoteHomeDir());
        }
    }

    @Test public void networkCannotRequestLegacyOrClaimAdb() throws Exception {
        start(true);
        for (int version : new int[]{300, SessionAuth.VERSION}) {
            try (Socket peer = new Socket("127.0.0.2", port)) {
                peer.setSoTimeout(3500);
                DataOutputStream out = new DataOutputStream(peer.getOutputStream());
                DataInputStream in = new DataInputStream(peer.getInputStream());
                out.writeBytes("HFXC");
                out.writeInt(version);
                if (version == 300) {
                    assertFalse(in.readBoolean());
                    assertEquals(SessionAuth.VERSION, in.readInt());
                } else {
                    assertTrue(in.readBoolean());
                    out.writeBoolean(true);
                }
                assertEquals(-1, in.read());
            }
        }
        assertTrue(assertThrows(ExecutionException.class, () -> listening.get(4, TimeUnit.SECONDS))
                .getCause() instanceof SessionAuth.Rejected);
        assertFalse(events.contains("onAccepted"));
        assertNull(server.getRemoteHomeDir());
    }

    @Test public void wrongDataProofCannotJoinAnApprovedSession() throws Exception {
        start(true);
        try (Socket peer = new Socket("127.0.0.1", port); Socket data = new Socket("127.0.0.1", port)) {
            peer.setSoTimeout(3500);
            data.setSoTimeout(3500);
            DataOutputStream out = new DataOutputStream(peer.getOutputStream());
            DataInputStream in = new DataInputStream(peer.getInputStream());
            out.writeBytes("HFXC");
            out.writeInt(SessionAuth.VERSION);
            assertTrue(in.readBoolean());
            try (SessionAuth auth = SessionAuth.client(in, out, true, null)) {
                int count = in.readInt();
                assertEquals(3, count);
                for (int i = 0; i < count; i++) {
                    String name = in.readUTF();
                    byte[] ip = new byte[in.readUnsignedByte()];
                    in.readFully(ip);
                    assertEquals(0, in.readUnsignedByte());
                    SessionAuth.verify(in, auth.offer(count, i, new ServerNetInterface(name, InetAddress.getByAddress(ip), null)));
                }
                data.getOutputStream().write(auth.track(1, true));
                out.writeBoolean(true);
                out.writeUTF("USB_ADB");
                assertEquals(-1, in.read());
                assertEquals(-1, data.getInputStream().read());
            }
        }
        assertTrue(assertThrows(ExecutionException.class, () -> listening.get(4, TimeUnit.SECONDS))
                .getCause() instanceof SessionAuth.Rejected);
        assertFalse(events.contains("onAccepted"));
    }
}
