package top.weixiansen574.hybridfilexfer.droidcore;

import android.os.RemoteException;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.LinkedBlockingDeque;

import top.weixiansen574.async.BackstageTask;
import top.weixiansen574.hybridfilexfer.aidl.IFileListCallback;
import top.weixiansen574.hybridfilexfer.aidl.IIOService;
import top.weixiansen574.hybridfilexfer.aidl.ParcelableRemoteFile;
import top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import top.weixiansen574.hybridfilexfer.core.HFXService;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.ReadFileCall;
import top.weixiansen574.hybridfilexfer.core.TransferConnection;
import top.weixiansen574.hybridfilexfer.core.WriteFileCall;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.droidcore.callback.StartServerCallback;
import top.weixiansen574.hybridfilexfer.core.callback.TransferFileCallback;
import top.weixiansen574.nio.DataByteChannel;

public class HFXServer extends HFXService {
    public static HFXServer instance;
    protected final IIOService ioService;
    protected ServerSocketChannel serverSocketChannel;
    private SocketChannel controlSocket;
    private volatile SelectedListeners listeners;
    private volatile SocketChannel pendingData;
    protected int remoteFileSystem;
    protected String remoteHomeDir;
    private String receiveRoot;
    private String desktopReadRoot;
    private DesktopAccess desktop;

    public DesktopAccess enableDesktopControl(Runnable changed) {
        if (connected || desktop != null) throw new IllegalStateException();
        return desktop = new DesktopAccess(changed);
    }

    private final Object lifecycle = new Object();
    private final ReentrantLock commands = new ReentrantLock();
    private final NativeBufferPool memory;
    private volatile boolean closed;
    private volatile boolean connected;
    private final long handshakeTimeoutMs, pairingTimeoutMs;

    public HFXServer(IIOService ioService) {
        this(ioService, new NativeBufferPool(), 30000);
    }

    HFXServer(IIOService ioService, NativeBufferPool memory, long handshakeTimeoutMs) {
        this(ioService, memory, handshakeTimeoutMs, TimeUnit.MINUTES.toMillis(3));
    }

    HFXServer(IIOService ioService, NativeBufferPool memory, long handshakeTimeoutMs, long pairingTimeoutMs) {
        this.ioService = ioService;
        this.pairingTimeoutMs = pairingTimeoutMs;
        this.memory = memory;
        this.handshakeTimeoutMs = handshakeTimeoutMs;
        connections = new CopyOnWriteArrayList<>();
    }

    public void startServer(int port, List<ServerNetInterface> interfaces, int localCount,
                            int remoteCount, StartServerCallback callback) throws IOException {
        if (interfaces.isEmpty()) throw new IOException("No connection selected");
        boolean success = false;
        char[] code = null;
        try {
            SelectedListeners bound;
            try {
                bound = new SelectedListeners(port, interfaces);
            } catch (IOException failure) {
                if (!closed) callback.onBindFailed(port);
                return;
            }
            try (SelectedListeners listener = bound) {
                synchronized (lifecycle) {
                    if (closed) throw new ClosedChannelException();
                    listeners = listener;
                    serverSocketChannel = listener.first();
                }
                callback.onStatedServer();
                for (ServerNetInterface item : listener.skipped) callback.onSkipped(item);
                for (ServerNetInterface item : listener.active) {
                    if (!"USB_ADB".equals(item.name)) {
                        code = SessionAuth.newCode();
                        callback.onPairingCode(new String(code));
                        break;
                    }
                }
                long deadline = code == null ? 0 : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(pairingTimeoutMs);
                while (!closed) {
                    SocketChannel socket;
                    try {
                        socket = listener.accept(null, deadline);
                    } catch (SocketTimeoutException expired) {
                        callback.onPairingExpired();
                        return;
                    }
                    DataByteChannel control = new DataByteChannel(socket);
                    synchronized (lifecycle) {
                        if (closed) {
                            control.close();
                            throw new ClosedChannelException();
                        }
                        ctChannel = control;
                        controlSocket = socket;
                    }
                    // Bound each accepted handshake separately from the time
                    // allowed to enter the code. No idle timeout for USB only.
                    Timer timer = new Timer("HFX-handshake", true);
                    TimerTask timeout = new TimerTask() {
                        @Override public void run() {
                            closeQuietly(control);
                            listener.close();
                            closeQuietly(pendingData);
                        }
                    };
                    timer.schedule(timeout, handshakeTimeoutMs);
                    try {
                        InetAddress local = socket.socket().getLocalAddress();
                        boolean cable = local.isLoopbackAddress() && socket.socket().getInetAddress().isLoopbackAddress()
                                && hasUsb(local, listener.active);
                        int version = acceptVersion(control, cable);
                        if (version == 0) {
                            control.close();
                            continue;
                        }
                        try (SessionAuth auth = version == SessionAuth.VERSION
                                ? SessionAuth.server(control, control, cable, code) : null) {
                            if (deadline != 0 && deadline - System.nanoTime() <= 0) {
                                callback.onPairingExpired();
                                return;
                            }
                            SessionAuth.erase(code);
                            if (code != null) callback.onPairingCode(null);
                            List<ServerNetInterface> offered = tracksForControl(auth == null || auth.usb,
                                    auth == null, listener.active, callback);
                            if (offered.isEmpty() || !acceptTracks(listener, offered, callback, auth)) return;
                        }
                        listener.close();
                        if (!allocateBuffers(localCount, remoteCount, callback)) return;
                        remoteFileSystem = control.readInt();
                        remoteHomeDir = control.readUTF();
                        if (!timeout.cancel() || closed) throw new ClosedChannelException();
                        connected = true;
                        success = true;
                        callback.onConnectSuccess();
                        return;
                    } finally {
                        timer.cancel();
                    }
                }
            }
        } finally {
            SessionAuth.erase(code);
            if (!success) close();
        }
    }

    private static boolean hasUsb(InetAddress local, List<ServerNetInterface> selected) {
        for (ServerNetInterface item : selected) {
            if ("USB_ADB".equals(item.name) && local.equals(item.address)) return true;
        }
        return false;
    }

    private int acceptVersion(DataByteChannel control, boolean cable) throws IOException {
        byte[] expected = CLIENT_HEADER.getBytes(StandardCharsets.UTF_8);
        byte[] header = new byte[expected.length];
        control.readFully(header);
        if (!Arrays.equals(expected, header)) {
            control.writeBytes("protocol error\n");
            return 0;
        }
        int version = control.readInt();
        if (version != SessionAuth.VERSION && !(version == SessionAuth.LEGACY_USB_VERSION && cable)) {
            control.writeBoolean(false);
            control.writeInt(cable ? SessionAuth.LEGACY_USB_VERSION : SessionAuth.VERSION);
            return 0;
        }
        control.writeBoolean(true);
        return version;
    }

    static List<ServerNetInterface> tracksForControl(boolean usb, boolean legacy,
                                                     List<ServerNetInterface> selected, StartServerCallback callback) {
        List<ServerNetInterface> offered = new ArrayList<>();
        for (ServerNetInterface item : selected) {
            boolean cable = "USB_ADB".equals(item.name) && item.address.isLoopbackAddress();
            if ((legacy && !cable) || (!usb && cable)) {
                callback.onSkipped(item);
            } else {
                offered.add(item);
            }
        }
        return offered;
    }

    private boolean acceptTracks(SelectedListeners listener, List<ServerNetInterface> interfaces,
                                 StartServerCallback callback, SessionAuth auth) throws IOException {
        ctChannel.writeInt(interfaces.size());
        List<String> names = new ArrayList<>(interfaces.size());
        for (int i = 0; i < interfaces.size(); i++) {
            ServerNetInterface item = interfaces.get(i);
            names.add(item.name);
            byte[] address = item.address.getAddress();
            ctChannel.writeUTF(item.name);
            ctChannel.writeByte(address.length);
            ctChannel.write(address);
            if (item.clientBindAddress == null) {
                ctChannel.writeByte(0);
            } else {
                byte[] bind = item.clientBindAddress.getAddress();
                ctChannel.writeByte(bind.length);
                ctChannel.write(bind);
            }
            if (auth != null) ctChannel.write(auth.offer(interfaces.size(), i, item));
        }
        for (int i = 0; i < interfaces.size(); i++) {
            ServerNetInterface item = interfaces.get(i);
            String label = TransferConnection.label(names, item.name, item.address);
            boolean accepted = ctChannel.readBoolean();
            String name = ctChannel.readUTF();
            if (!accepted && ("skip:" + item.name).equals(name)
                    && (!connections.isEmpty() || i + 1 < interfaces.size())) {
                ctChannel.writeBoolean(true);
                callback.onSkipped(item);
                continue;
            }
            if (!accepted || !item.name.equals(name)) {
                callback.onAcceptFailed(label);
                try { ctChannel.writeBoolean(false); } catch (IOException ignored) { }
                return false;
            }
            acceptData(listener, item, label, i, auth);
            ctChannel.writeBoolean(true);
            callback.onAccepted(item);
        }
        return !connections.isEmpty();
    }

    private void acceptData(SelectedListeners listener, ServerNetInterface item, String label,
                            int index, SessionAuth auth) throws IOException {
        SocketChannel peer = listener.accept(item.address, 0);
        boolean retained = false;
        try {
            pendingData = peer;
            if (closed || !ctChannel.isOpen()) throw new ClosedChannelException();
            DataByteChannel data = new DataByteChannel(peer);
            if (auth != null) {
                SessionAuth.verify(data, auth.track(index, true));
                data.write(auth.track(index, false));
            }
            synchronized (lifecycle) {
                if (closed) throw new ClosedChannelException();
                connections.add(new TransferConnection(label, data));
                retained = true;
            }
        } finally {
            pendingData = null;
            if (!retained) closeQuietly(peer);
        }
    }

    private boolean allocateBuffers(int localCount, int remoteCount, StartServerCallback callback) throws IOException {
        ctChannel.writeInt(remoteCount);
        if (!ctChannel.readBoolean()) {
            callback.onPcOOM();
            return false;
        }
        for (int i = 0; i < localCount; i++) {
            if (closed) throw new ClosedChannelException();
            try {
                ByteBuffer buffer = memory.allocate(FileBlock.BLOCK_SIZE);
                if (buffer != null) {
                    buffers.add(buffer);
                    continue;
                }
            } catch (OutOfMemoryError ignored) {
                // Both malloc and the Java direct buffer wrapper can run out of memory.
            }
            ctChannel.writeBoolean(false);
            callback.onMeOOM(i, localCount);
            return false;
        }
        ctChannel.writeBoolean(true);
        return true;
    }

    public void disconnect(BackstageTask.BaseEventHandler callback) {
        new DisconnectTask(callback, this).execute();
    }

    public int getRemoteFileSystem() {
        return remoteFileSystem;
    }

    public String getRemoteHomeDir() {
        return remoteHomeDir;
    }

    public void sendFilesToRemote(List<RemoteFile> files, Directory localDir, Directory remoteDir, TransferFileCallback callback) throws IOException {
        command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.REQUEST_RECEIVE);//请求对方接收
            if (!sendFiles(files, localDir, remoteDir, callback)) close();
            return null;
        });
    }

    public void sendFilesToShelf(List<RemoteFile> files, Directory localDir, Directory remoteDir, TransferFileCallback callback) throws IOException {
        command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.REQUEST_SEND);
            ctChannel.writeInt(files.size());
            for (RemoteFile file : files) {
                ctChannel.writeUTF(file.getPath());
            }
            ctChannel.writeUTF(localDir.path);
            ctChannel.writeInt(localDir.fileSystem);
            ctChannel.writeUTF(remoteDir.path);
            receiveRoot = localDir.path;
            if (!receiveFiles(callback)) close();
            return null;
        });
    }

    public List<RemoteFile> listLocalFiles(String path) throws RemoteException {
        return listLocalFiles(ioService, path);
    }

    public boolean deleteLocalFile(String file) throws RemoteException {
        return ioService.deleteFile(file);
    }

    public boolean createLocalDir(String parent, String child) throws RemoteException {
        return ioService.appendAndMkdirs(parent, child);
    }

    public List<RemoteFile> listClientFiles(String path) throws IOException {
        return command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.LIST_FILES);
            ctChannel.writeUTF(path);
            return readClientFiles(ctChannel.readInt());
        });
    }

    private List<RemoteFile> readClientFiles(int listSize) throws IOException {
        if (listSize == -1) return null;
        if (listSize < 0) throw new IOException("Invalid file count");
        ArrayList<RemoteFile> remoteFiles = new ArrayList<>(Math.min(1024, listSize));
        for (int i = 0; i < listSize; i++) {
            remoteFiles.add(new RemoteFile(ctChannel.readUTF(), ctChannel.readUTF(),
                    ctChannel.readLong(), ctChannel.readLong(), ctChannel.readBoolean()));
        }
        return remoteFiles;
    }

    // Older clients treat the empty path as an ordinary (usually inaccessible)
    // directory. Consume the entire response even if they return a non-empty list.
    private boolean negotiateDesktop() throws IOException {
        return command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.LIST_FILES);
            ctChannel.writeUTF("");
            int reply = ctChannel.readInt();
            if (reply == ControllerIdentifiers.DESKTOP_VERSION) return true;
            readClientFiles(reply);
            return false;
        });
    }

    boolean transferDesktop(String root, String path, List<RemoteFile> files) throws IOException {
        if (files == null) {
            receiveRoot = path;
            return receiveFiles(desktop);
        }
        desktopReadRoot = root;
        try {
            return sendFiles(files, new Directory(path, Directory.getCurrentFileSystem()),
                    new Directory(remoteHomeDir, remoteFileSystem), desktop);
        } finally {
            desktopReadRoot = null;
        }
    }

    public boolean deleteRemoteFile(String file) throws IOException {
        return command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.DELETE_FILE);
            ctChannel.writeUTF(file);
            return ctChannel.readBoolean();
        });
    }

    public boolean createRemoteDir(String parent, String child) throws IOException {
        return command(() -> {
            ctChannel.writeShort(ControllerIdentifiers.MKDIR);
            ctChannel.writeUTF(parent);
            ctChannel.writeUTF(child);
            return ctChannel.readBoolean();
        });
    }

    public static List<RemoteFile> listLocalFiles(IIOService ioService, String path) throws RemoteException {
        ArrayList<RemoteFile> result = new ArrayList<>();
        boolean listed = ioService.listFiles(path, new IFileListCallback.Stub() {
            @Override
            public void onFiles(List<ParcelableRemoteFile> files) {
                result.addAll(files);
            }
        });
        return listed ? result : null;
    }

    public List<String> getConnectionListINames() {
        List<String> names = new ArrayList<>(connections.size());
        for (TransferConnection connection : connections) {
            names.add(connection.iName);
        }
        return names;
    }

    // The phone retains command ownership. Only peers which explicitly negotiated
    // the extension get polls, serialized with phone actions on the same socket.
    void watchIdleConnection() throws IOException, InterruptedException {
        boolean enabled = desktop != null && connected && !closed && negotiateDesktop();
        ByteBuffer probe = ByteBuffer.allocate(1);
        while (connected && !closed) {
            if (commands.tryLock()) {
                try {
                    if (closed) return;
                    if (enabled) desktop.poll(ctChannel, this);
                    else checkIdle(probe);
                } finally {
                    commands.unlock();
                }
            }
            synchronized (lifecycle) {
                if (closed) return;
                lifecycle.wait(enabled ? (desktop.active() ? 320 : 1000) : 2000);
            }
        }
    }

    private void checkIdle(ByteBuffer probe) throws IOException {
        controlSocket.configureBlocking(false);
        try {
            int read = controlSocket.read(probe);
            if (read < 0) throw new java.io.EOFException("Peer disconnected");
            if (read > 0) throw new IOException("Unexpected idle control data");
        } finally {
            if (controlSocket.isOpen()) controlSocket.configureBlocking(true);
        }
    }

    private interface Command<T> {
        T run() throws IOException;
    }

    private <T> T command(Command<T> operation) throws IOException {
        commands.lock();
        try {
            if (closed || !connected) throw new ClosedChannelException();
            return operation.run();
        } catch (IOException failure) {
            close();
            throw failure;
        } finally {
            commands.unlock();
        }
    }

    private static void closeQuietly(Closeable socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    public void disconnect() {
        shutdown(true);
    }

    public void close() {
        shutdown(false);
    }

    private void shutdown(boolean graceful) {
        synchronized (lifecycle) {
            if (closed) return;
            closed = true;
            lifecycle.notifyAll();
        }
        closeQuietly(listeners);
        closeQuietly(pendingData);
        if (desktop != null) desktop.close();
        // Never interleave a shutdown frame with a transfer or wait on a blocked read.
        if (graceful && connected && commands.tryLock()) {
            try {
                ctChannel.writeShort(ControllerIdentifiers.SHUTDOWN);
            } catch (IOException ignored) {
            } finally {
                commands.unlock();
            }
        }
        closeQuietly(ctChannel);
        for (TransferConnection connection : connections) closeQuietly(connection.channel);
        stopWorkers();
        awaitWorkers();
        memory.close();
        buffers.clear();
    }

    @Override
    protected WriteFileCall createWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount) {
        return new DroidWriteFileCall(buffers, dequeCount, ioService, receiveRoot);
    }

    @Override
    protected ReadFileCall createReadFileCall(LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount) {
        return new DroidReadFileCall(ioService,buffers,files,localDir,remoteDir,operateThreadCount,desktopReadRoot);
    }
}
