package top.weixiansen574.hybridfilexfer.droidcore;

import android.os.RemoteException;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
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
    private final long handshakeTimeoutMs;

    public HFXServer(IIOService ioService) {
        this(ioService, new NativeBufferPool(), 30000);
    }

    HFXServer(IIOService ioService, NativeBufferPool memory, long handshakeTimeoutMs) {
        this.ioService = ioService;
        this.memory = memory;
        this.handshakeTimeoutMs = handshakeTimeoutMs;
        connections = new CopyOnWriteArrayList<>();
    }

    public void startServer(int port, List<ServerNetInterface> interfaces, int localCount,
                            int remoteCount, StartServerCallback callback) throws IOException {
        if (interfaces.isEmpty()) throw new IOException("No connection selected");
        boolean success = false;
        try (ServerSocketChannel listener = ServerSocketChannel.open()) {
            synchronized (lifecycle) {
                if (closed) throw new ClosedChannelException();
                serverSocketChannel = listener;
            }
            // USB forwarding terminates on the phone's loopback interface.
            boolean singleAddress = true;
            for (ServerNetInterface item : interfaces) {
                if (!item.address.equals(interfaces.get(0).address)) singleAddress = false;
            }
            InetSocketAddress endpoint = singleAddress
                    ? new InetSocketAddress(interfaces.get(0).address, port)
                    : new InetSocketAddress(port);
            try {
                listener.bind(endpoint);
            } catch (IOException e) {
                if (!closed) callback.onBindFailed(port);
                return;
            }
            callback.onStatedServer();
            while (!closed) {
                SocketChannel socket = acceptSelected(listener, interfaces);
                DataByteChannel control = new DataByteChannel(socket);
                synchronized (lifecycle) {
                    if (closed) {
                        control.close();
                        throw new ClosedChannelException();
                    }
                    ctChannel = control;
                    controlSocket = socket;
                }
                // Do not time out an idle listener. Bound the handshake once a peer arrives.
                Timer timer = new Timer("HFX-handshake", true);
                TimerTask timeout = new TimerTask() {
                    @Override public void run() {
                        closeQuietly(control);
                        closeQuietly(listener);
                    }
                };
                timer.schedule(timeout, handshakeTimeoutMs);
                try {
                    if (!acceptVersion(control)) {
                        control.close();
                        continue;
                    }
                    if (!acceptTracks(listener, interfaces, callback)) return;
                    if (!allocateBuffers(localCount, remoteCount, callback)) return;
                    remoteFileSystem = control.readInt();
                    remoteHomeDir = control.readUTF();
                    if (!timeout.cancel() || closed) throw new ClosedChannelException();
                    listener.close();
                    connected = true;
                    success = true;
                    callback.onConnectSuccess();
                    return;
                } finally {
                    timer.cancel();
                }
            }
        } finally {
            if (!success) close();
        }
    }

    // A single multi-track listener binds all local addresses. Only admit the selected
    // endpoints, and require each data socket to arrive on the advertised interface.
    static SocketChannel acceptSelected(ServerSocketChannel listener,
                                          List<ServerNetInterface> allowed) throws IOException {
        while (true) {
            SocketChannel channel = listener.accept();
            InetAddress local = channel.socket().getLocalAddress();
            for (ServerNetInterface item : allowed) {
                if (item.address.equals(local)) return channel;
            }
            closeQuietly(channel);
        }
    }

    private boolean acceptVersion(DataByteChannel control) throws IOException {
        byte[] expected = CLIENT_HEADER.getBytes(StandardCharsets.UTF_8);
        byte[] header = new byte[expected.length];
        control.readFully(header);
        if (!Arrays.equals(expected, header)) {
            control.writeBytes("protocol error\n");
            return false;
        }
        if (control.readInt() != VERSION_CODE) {
            control.writeBoolean(false);
            control.writeInt(VERSION_CODE);
            return false;
        }
        control.writeBoolean(true);
        return true;
    }

    private boolean acceptTracks(ServerSocketChannel listener, List<ServerNetInterface> interfaces,
                                 StartServerCallback callback) throws IOException {
        ctChannel.writeInt(interfaces.size());
        List<String> names = new ArrayList<>(interfaces.size());
        for (ServerNetInterface item : interfaces) {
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
        }
        for (ServerNetInterface item : interfaces) {
            String label = TransferConnection.label(names, item.name, item.address);
            boolean accepted = ctChannel.readBoolean();
            String name = ctChannel.readUTF();
            if (!accepted || !item.name.equals(name)) {
                callback.onAcceptFailed(label);
                try { ctChannel.writeBoolean(false); } catch (IOException ignored) { }
                return false;
            }
            DataByteChannel data = new DataByteChannel(acceptSelected(listener, Collections.singletonList(item)));
            synchronized (lifecycle) {
                if (closed) {
                    data.close();
                    throw new ClosedChannelException();
                }
                connections.add(new TransferConnection(label, data));
            }
            ctChannel.writeBoolean(true);
            callback.onAccepted(item);
        }
        return true;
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
        closeQuietly(serverSocketChannel);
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
