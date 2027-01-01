package top.weixiansen574.hybridfilexfer.droidcore;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.droidcore.callback.StartServerCallback;

public class ServerHandshakeTest {
    static final class TestPool extends NativeBufferPool {
        int limit = 8;
        final Set<ByteBuffer> live = Collections.newSetFromMap(new IdentityHashMap<>());
        @Override ByteBuffer allocateNative(int size) {
            if (live.size() >= limit) return null;
            ByteBuffer block = ByteBuffer.allocate(size);
            live.add(block);
            return block;
        }
        @Override void releaseNative(ByteBuffer block) { assertTrue(live.remove(block)); }
    }

    private final TestPool pool = new TestPool();
    private final List<Socket> sockets = new ArrayList<>();
    private HFXServer server;
    private FutureTask<Void> task;
    private int port;
    private DataInputStream in;
    private SessionAuth auth;
    private DataOutputStream out;
    private String result;
    private final CountDownLatch connected = new CountDownLatch(1);

    private void start(int tracks, long timeout) throws Exception {
        start(tracks, timeout, false);
    }

    private void start(int tracks, long timeout, boolean useStartTask) throws Exception {
        server = new HFXServer(null, pool, timeout);
        CountDownLatch bound = new CountDownLatch(1);
        List<ServerNetInterface> adapters = new ArrayList<>();
        for (int i = 0; i < tracks; i++) {
            adapters.add(new ServerNetInterface(i == 0 ? "USB_ADB" : "test", InetAddress.getByName("127.0.0.1"), null));
        }
        task = new FutureTask<>(() -> {
            StartServerCallback callback = new StartServerCallback() {
                @Override public void onBindFailed(int port) { fail("bind"); }
                @Override public void onStatedServer() { bound.countDown(); }
                @Override public void onAccepted(ServerNetInterface network) { }
                @Override public void onAcceptFailed(String name) { result = name; }
                @Override public void onPcOOM() { result = "PC"; }
                @Override public void onMeOOM(int created, int requested) { result = created + "/" + requested; }
                @Override public void onConnectSuccess() { result = "connected"; connected.countDown(); }
            };
            if (useStartTask) {
                StartServerTask start = new StartServerTask(callback, server, 0, adapters, 3, 5);
                try {
                    start.onStart(callback);
                } catch (Throwable failure) {
                    start.onError(failure);
                    if (failure instanceof Exception) throw (Exception) failure;
                    throw new AssertionError(failure);
                }
            } else {
                server.startServer(0, adapters, 3, 5, callback);
            }
            return null;
        });
        Thread thread = new Thread(task, "test-server");
        thread.setDaemon(true);
        thread.start();
        assertTrue(bound.await(5, TimeUnit.SECONDS));
        port = server.serverSocketChannel.socket().getLocalPort();
        if (tracks == 1) assertTrue(server.serverSocketChannel.socket().getInetAddress().isLoopbackAddress());
    }

    private Socket socket() throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(3500);
        sockets.add(socket);
        return socket;
    }

    private void connect(int version) throws IOException {
        Socket control = socket();
        in = new DataInputStream(control.getInputStream());
        out = new DataOutputStream(control.getOutputStream());
        out.writeBytes("HFXC");
        out.writeInt(version);
        if (version != 300 && version != SessionAuth.VERSION) {
            assertFalse(in.readBoolean());
            assertEquals(300, in.readInt());
            assertEquals(-1, in.read());
            return;
        }
        assertTrue(in.readBoolean());
        if (version == SessionAuth.VERSION) auth = SessionAuth.client(in, out, true, null);
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            assertEquals(i == 0 ? "USB_ADB" : "test", in.readUTF());
            assertEquals(4, in.readUnsignedByte());
            assertEquals(0x7f000001, in.readInt());
            assertEquals(0, in.readUnsignedByte());
            if (auth != null) SessionAuth.verify(in, auth.offer(count, i,
                    selected(i == 0 ? "USB_ADB" : "test", "127.0.0.1")));
        }
    }

    private Socket addUSB() throws IOException {
        Socket data = socket();
        if (auth != null) data.getOutputStream().write(auth.track(0, true));
        out.writeBoolean(true);
        out.writeUTF("USB_ADB");
        assertTrue(in.readBoolean());
        if (auth != null) SessionAuth.verify(new DataInputStream(data.getInputStream()), auth.track(0, false));
        return data;
    }

    @After public void cleanup() throws Exception {
        if (auth != null) auth.close();
        if (server != null) server.close();
        for (Socket socket : sockets) socket.close();
        assertTrue(pool.live.isEmpty());
    }

    @Test public void acceptsRetryThenReleasesBothChannelsAndEveryAllocationOnce() throws Exception {
        start(1, 5000);
        connect(299);
        connect(300);
        Socket data = addUSB();
        assertEquals(5, in.readInt());
        out.writeBoolean(true);
        assertTrue(in.readBoolean());
        out.writeInt(1);
        out.writeUTF("C:\\shared");
        task.get(5, TimeUnit.SECONDS);
        assertEquals("connected", result);
        assertEquals("C:\\shared", server.getRemoteHomeDir());
        assertFalse(server.serverSocketChannel.isOpen());
        assertEquals(3, pool.live.size());
        server.disconnect();
        server.disconnect();
        assertEquals(ControllerIdentifiers.SHUTDOWN, in.readShort());
        assertEquals(-1, in.read());
        assertEquals(-1, data.getInputStream().read());
    }

    private Socket idleSession() throws Exception {
        start(1, 5000, true);
        connect(300);
        Socket data = addUSB();
        assertEquals(5, in.readInt());
        out.writeBoolean(true);
        assertTrue(in.readBoolean());
        out.writeInt(1);
        out.writeUTF("C:\\shared");
        assertTrue(connected.await(3, TimeUnit.SECONDS));
        return data;
    }

    @Test public void dataChannelEofIsNotADiskError() throws Exception {
        Socket data = idleSession();
        List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
        TransferFileCallback progress = (TransferFileCallback) Proxy.newProxyInstance(
                TransferFileCallback.class.getClassLoader(), new Class<?>[]{TransferFileCallback.class},
                (proxy, method, args) -> { events.add(method.getName()); return null; });
        FutureTask<Void> receive = background(new FutureTask<>(() -> {
            server.sendFilesToShelf(Collections.singletonList(new RemoteFile("a", "/share/a", 1, 2, false)),
                    new Directory("/phone", 0), new Directory("/share", 0), progress);
            return null;
        }));
        assertEquals(ControllerIdentifiers.REQUEST_SEND, in.readShort());
        assertEquals(1, in.readInt());
        assertEquals("/share/a", in.readUTF());
        assertEquals("/phone/", in.readUTF());
        assertEquals(0, in.readInt());
        assertEquals("/share/", in.readUTF());
        data.shutdownOutput();
        assertFalse(in.readBoolean());
        assertTrue(in.readUTF().contains("EOFException"));
        receive.get(5, TimeUnit.SECONDS);
        assertTrue(events.toString(), events.contains("onIncomplete"));
        assertFalse(events.toString(), events.contains("onWriteFileError"));
        assertFalse(events.toString(), events.contains("onComplete"));
    }

    @Test public void closingIdleControlReleasesDataSocketAndWakesPhone() throws Exception {
        Socket data = idleSession();
        sockets.get(0).close();
        ExecutionException ex = assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IOException);
        assertEquals(-1, data.getInputStream().read());
        assertTrue(pool.live.isEmpty());
    }

    private static <T> FutureTask<T> background(FutureTask<T> work) {
        Thread thread = new Thread(work, "test-command");
        thread.setDaemon(true);
        thread.start();
        return work;
    }

    @Test public void idleWatcherDoesNotReadPartialCommandReplies() throws Exception {
        idleSession();
        FutureTask<List<RemoteFile>> pending = background(new FutureTask<>(() ->
                server.listClientFiles("/share")));
        assertEquals(ControllerIdentifiers.LIST_FILES, in.readShort());
        assertEquals("/share", in.readUTF());
        out.writeByte(0);
        // Keep the command in flight across an idle check with only a partial list count.
        Thread.sleep(2250);
        assertFalse(pending.isDone());
        out.write(new byte[]{0, 0, 0});
        assertTrue(pending.get(4, TimeUnit.SECONDS).isEmpty());
        server.disconnect();
        task.get(3, TimeUnit.SECONDS);
        assertEquals(ControllerIdentifiers.SHUTDOWN, in.readShort());
    }

    @Test public void userDisconnectDuringWorkerStartup() throws Exception {
        disconnectReceive(false);
    }

    @Test public void userDisconnectReleasesAStalledReceive() throws Exception {
        disconnectReceive(true);
    }

    private void disconnectReceive(boolean waitForStall) throws Exception {
        Socket data = idleSession();
        TransferFileCallback progress = (TransferFileCallback) Proxy.newProxyInstance(
                TransferFileCallback.class.getClassLoader(), new Class<?>[]{TransferFileCallback.class},
                (proxy, method, args) -> null);
        FutureTask<Void> receive = background(new FutureTask<>(() -> {
            server.sendFilesToShelf(Collections.singletonList(new RemoteFile("a", "/share/a", 1, 2, false)),
                    new Directory("/phone", 0), new Directory("/share", 0), progress);
            return null;
        }));
        assertEquals(ControllerIdentifiers.REQUEST_SEND, in.readShort());
        assertEquals(1, in.readInt());
        assertEquals("/share/a", in.readUTF());
        assertEquals("/phone/", in.readUTF());
        assertEquals(0, in.readInt());
        assertEquals("/share/", in.readUTF());
        // Keep both sockets open without sending any file data.
        if (waitForStall) {
            assertThrows(java.util.concurrent.TimeoutException.class,
                    () -> receive.get(300, TimeUnit.MILLISECONDS));
        }
        assertFalse(receive.isDone());
        FutureTask<Void> close = background(new FutureTask<>(() -> {
            server.disconnect();
            return null;
        }));
        close.get(4, TimeUnit.SECONDS);
        task.get(3, TimeUnit.SECONDS);
        try {
            receive.get(3, TimeUnit.SECONDS);
        } catch (ExecutionException stopped) {
            assertTrue(stopped.getCause().toString(), stopped.getCause() instanceof IOException);
        }
        assertEquals(-1, data.getInputStream().read());
        assertTrue(pool.live.isEmpty());
    }

    @Test public void failedSecondTrackClosesTheFirst() throws Exception {
        start(2, 5000);
        connect(SessionAuth.VERSION);
        Socket data = addUSB();
        out.writeBoolean(false);
        out.writeUTF("test");
        assertFalse(in.readBoolean());
        task.get(5, TimeUnit.SECONDS);
        assertEquals("test", result);
        assertEquals(-1, in.read());
        assertEquals(-1, data.getInputStream().read());
    }

    @Test public void lanControlOffersOnlyNetworkAddressesAndKeepsPhoneSelection() throws Exception {
        ServerNetInterface usb = new ServerNetInterface("USB_ADB", InetAddress.getByName("127.0.0.1"), null);
        ServerNetInterface wifi = new ServerNetInterface("wlan0", InetAddress.getByName("192.0.2.1"), null);
        ServerNetInterface second = new ServerNetInterface("wlan0", InetAddress.getByName("192.0.2.2"), null);
        List<ServerNetInterface> selected = java.util.Arrays.asList(usb, wifi, second);
        List<ServerNetInterface> skipped = new ArrayList<>();
        StartServerCallback callback = (StartServerCallback) Proxy.newProxyInstance(
                StartServerCallback.class.getClassLoader(), new Class<?>[]{StartServerCallback.class},
                (proxy, method, args) -> {
                    assertEquals("onSkipped", method.getName());
                    skipped.add((ServerNetInterface) args[0]);
                    return null;
                });
        assertEquals(java.util.Arrays.asList(wifi, second),
                HFXServer.tracksForControl(false, false, selected, callback));
        assertEquals(java.util.Arrays.asList(usb, wifi, second),
                HFXServer.tracksForControl(true, false, selected, callback));
        assertEquals(Collections.singletonList(usb), skipped);
        assertEquals(Collections.singletonList(usb), HFXServer.tracksForControl(true, true, selected, callback));
    }

    @Test public void skipMustMatchAndCannotLeaveNoTransfers() throws Exception {
        start(2, 5000);
        connect(SessionAuth.VERSION);
        out.writeBoolean(false);
        out.writeUTF("skip:USB_ADB");
        assertTrue(in.readBoolean());
        out.writeBoolean(false);
        out.writeUTF("skip:test");
        assertFalse(in.readBoolean());
        task.get(5, TimeUnit.SECONDS);
        assertEquals("test", result);
        assertTrue(pool.live.isEmpty());
    }

    @Test public void wrongSkipNameFailsBeforeAllocating() throws Exception {
        start(2, 5000);
        connect(SessionAuth.VERSION);
        out.writeBoolean(false);
        out.writeUTF("skip:test");
        assertFalse(in.readBoolean());
        task.get(5, TimeUnit.SECONDS);
        assertEquals("USB_ADB", result);
        assertTrue(pool.live.isEmpty());
    }

    @Test public void partialAllocationIsFreedOnFailure() throws Exception {
        pool.limit = 1;
        start(1, 5000);
        connect(300);
        Socket data = addUSB();
        assertEquals(5, in.readInt());
        out.writeBoolean(true);
        assertFalse(in.readBoolean());
        task.get(5, TimeUnit.SECONDS);
        assertEquals("1/3", result);
        assertTrue(pool.live.isEmpty());
        assertEquals(-1, data.getInputStream().read());
    }

    @Test public void userStopUnblocksControlRead() throws Exception {
        start(1, 10000);
        connect(300);
        server.disconnect();
        expectStopped();
    }

    @Test public void handshakeDeadlineUnblocksMissingDataChannel() throws Exception {
        start(1, 1200);
        connect(300);
        out.writeBoolean(true);
        out.writeUTF("USB_ADB");
        expectStopped();
    }

    private static ServerNetInterface selected(String name, String ip) throws IOException {
        return new ServerNetInterface(name, InetAddress.getByName(ip), null);
    }

    @Test public void multipleSelectedAddressesLeaveUnselectedPortFreeAndCloseTogether() throws Exception {
        ServerNetInterface first = selected("USB_ADB", "127.0.0.1");
        ServerNetInterface second = selected("wifi", "127.0.0.2");
        ServerNetInterface other = selected("not-selected", "127.0.0.3");
        try (SelectedListeners listeners = new SelectedListeners(0, java.util.Arrays.asList(first, second))) {
            port = listeners.first().socket().getLocalPort();
            assertEquals(2, listeners.active.size());
            assertFalse(listeners.first().socket().getInetAddress().isAnyLocalAddress());
            try (java.net.ServerSocket untouched = new java.net.ServerSocket(port, 1, other.address);
                 Socket a = new Socket(first.address, port); Socket b = new Socket(second.address, port);
                 SocketChannel peerB = listeners.accept(second.address, System.nanoTime() + TimeUnit.SECONDS.toNanos(1));
                 SocketChannel peerA = listeners.accept(first.address, System.nanoTime() + TimeUnit.SECONDS.toNanos(1))) {
                assertEquals(second.address, peerB.socket().getLocalAddress());
                assertEquals(first.address, peerA.socket().getLocalAddress());
            }
            assertThrows(SocketTimeoutException.class, () -> listeners.accept(null, System.nanoTime() - 1));
        }
        try (java.net.ServerSocket a = new java.net.ServerSocket(port, 1, first.address);
             java.net.ServerSocket b = new java.net.ServerSocket(port, 1, second.address)) {
            assertTrue(a.isBound() && b.isBound());
        }
    }

    @Test public void skipUnavailableAndExcessWithoutRejectingTheGroup() throws Exception {
        ServerNetInterface cable = selected("USB_ADB", "127.0.0.1");
        ServerNetInterface busy = selected("busy", "127.0.0.2");
        List<ServerNetInterface> tracks = new ArrayList<>();
        tracks.add(busy);
        tracks.add(cable);
        tracks.add(selected("wildcard", "0.0.0.0"));
        for (int i = 1; i < 130; i++) tracks.add(selected("track" + i, "127.0.0.1"));
        try (java.net.ServerSocket taken = new java.net.ServerSocket(0, 1, busy.address);
             SelectedListeners listeners = new SelectedListeners(taken.getLocalPort(), tracks)) {
            assertEquals(128, listeners.active.size());
            assertSame(cable, listeners.active.get(0));
            assertEquals(4, listeners.skipped.size());
            assertSame(busy, listeners.skipped.get(0));
        }
    }

    private void expectStopped() throws Exception {
        ExecutionException ex = assertThrows(ExecutionException.class, () -> task.get(4, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IOException);
        assertFalse(server.serverSocketChannel.isOpen());
        assertEquals(-1, in.read());
    }
}
