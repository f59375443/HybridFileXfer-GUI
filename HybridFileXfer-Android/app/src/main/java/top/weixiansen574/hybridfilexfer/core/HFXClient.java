package top.weixiansen574.hybridfilexfer.core;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.core.callback.ClientCallBack;
import top.weixiansen574.hybridfilexfer.core.callback.ConnectServerCallback;
import top.weixiansen574.nio.DataByteChannel;

public abstract class HFXClient extends HFXService implements AutoCloseable {

    protected final String serverControllerAddress;
    protected final int serverPort;
    protected final String homeDir;
    protected volatile boolean isRun = true;
    protected ClientCallBack callBack;
    private volatile SocketChannel opening;
    private volatile boolean closed;

    public HFXClient(String serverControllerAddress, int serverPort,String homeDir) {
        this.serverControllerAddress = serverControllerAddress;
        this.serverPort = serverPort;
        this.homeDir = homeDir;
    }

    private char[] pairingCode;

    /** Takes ownership of this one-time code and clears it after the handshake. */
    public void pairWith(char[] code) {
        SessionAuth.erase(pairingCode);
        pairingCode = code;
    }

    protected boolean usesAdb() { return false; }

    protected int controlPort() { return serverPort; }

    protected InetSocketAddress transferAddress(String name, InetAddress address) throws IOException {
        return new InetSocketAddress(address, serverPort);
    }

    SocketChannel open(InetSocketAddress remote, InetAddress bind, int timeoutMs) throws IOException {
        SocketChannel socket = SocketChannel.open();
        opening = socket;
        try {
            if (closed) throw new IOException("Session closed");
            if (bind != null) socket.bind(new InetSocketAddress(bind, 0));
            socket.socket().connect(remote, timeoutMs);
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    public boolean connect(ConnectServerCallback callback) throws IOException {
        connections = new CopyOnWriteArrayList<>();
        try {
            if (!ClientHandshake.connect(this, callback, pairingCode)) return false;
        } finally {
            SessionAuth.erase(pairingCode);
            pairingCode = null;
        }
        //初始化缓冲区块
        int bufferCount = ctChannel.readInt();
        if (bufferCount <= 0 || bufferCount > getAvailableMemoryMB()) {
            ctChannel.writeBoolean(false);
            callback.onOOM(0, bufferCount, getAvailableMemoryMB(), System.getProperty("os.arch"));
            return false;
        }
        for (int i = 0; i < bufferCount; i++) {
            if (closed || Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            ByteBuffer buffer;
            try {
                buffer = createBuffer(FileBlock.BLOCK_SIZE);
            } catch (OutOfMemoryError outOfMemory) {
                buffer = null;
            }
            if (buffer == null) {
                freeBuffers();
                callback.onOOM(i, bufferCount, getAvailableMemoryMB(), System.getProperty("os.arch"));
                ctChannel.writeBoolean(false);
                return false;
            }
            buffers.add(buffer);
        }
        ctChannel.writeBoolean(true);
        if (!ctChannel.readBoolean()) {
            //System.out.println("连接失败，手机端内存不足，请调小缓存区块数");
            callback.onRemoteOOM();
            return false;
        }
        //返回文件系统信息给对方
        ctChannel.writeInt(Directory.getCurrentFileSystem());
        //返回主路径信息给对方
        ctChannel.writeUTF(homeDir);
        //System.out.println("传输通道已全部连接完成");
        List<String> channelNames = new ArrayList<>(connections.size());
        for (TransferConnection connection : connections) {
            channelNames.add(connection.iName);
        }
        if (closed) return false;
        callback.onConnectSuccess(channelNames);
        return true;
    }

    public abstract ByteBuffer createBuffer(int size);

    public abstract long getAvailableMemoryMB();

    public void start(ClientCallBack transferFileCallback) throws Exception {
        this.callBack = transferFileCallback;
        //LOOP
        while (isRun && !closed) {
            short id = ctChannel.readShort();
            switch (id) {
                case ControllerIdentifiers.LIST_FILES:
                    handleListFiles();
                    break;
                case ControllerIdentifiers.DELETE_FILE:
                    handleDeleteFile();
                    break;
                case ControllerIdentifiers.MKDIR:
                    handleMkdir();
                    break;
                case ControllerIdentifiers.REQUEST_RECEIVE:
                    handleReceiveFiles();
                    break;
                case ControllerIdentifiers.REQUEST_SEND:
                    handleSendFiles();
                    break;
                case ControllerIdentifiers.SHUTDOWN:
                    handleShutdown();
                    break;
                default:
                    throw new IOException("Unknown command: " + id);
            }
        }
    }


    private void handleDeleteFile() throws Exception {
        ctChannel.writeBoolean(deleteLocalFile(ctChannel.readUTF()));
    }

    protected abstract boolean deleteLocalFile(String path) throws Exception;

    private void handleMkdir() throws Exception {
        String parent = ctChannel.readUTF();
        String child = ctChannel.readUTF();
        ctChannel.writeBoolean(mkdir(parent, child));
    }

    protected abstract boolean mkdir(String parent, String child) throws Exception;

    private void handleShutdown() {
        isRun = false;
        callBack.onExit();
    }

    /** Called by the session owner on every exit, including a partial handshake. */
    @Override public void close() {
        SessionAuth.erase(pairingCode);
        closed = true;
        isRun = false;
        SocketChannel pending = opening;
        if (pending != null) {
            try { pending.close(); } catch (IOException ignored) { }
        }
        stopWorkers();
        if (ctChannel != null) {
            try { ctChannel.close(); } catch (IOException ignored) { }
        }
        if (connections != null) {
            for (TransferConnection connection : connections) {
                try { connection.close(); } catch (IOException ignored) { }
            }
        }
        awaitWorkers();
        freeBuffers();
    }

    protected abstract boolean pathAllowed(String path) throws Exception;

    private void handleListFiles() throws Exception {
        String path = ctChannel.readUTF();
        if (!pathAllowed(path)) {
            ctChannel.writeInt(-1);
            return;
        }
        if (!path.equals("/")) {
            List<RemoteFile> files = listFiles(path);
            if (files != null) {
                ctChannel.writeInt(files.size());
                for (RemoteFile file : files) {
                    writeFile(file);
                }
            } else {
                ctChannel.writeInt(-1);
            }
        } else {
            File[] roots = File.listRoots();
            //判断是否是Linux的目录结构，Windows的根目录是C:\\，而不是所有盘符，Linux的根目录是“/”没有盘符概念
            if (roots.length == 1 && roots[0].getAbsolutePath().equals("/")) {
                List<RemoteFile> files = listFiles(roots[0].getPath());
                if (files == null) {
                    ctChannel.writeInt(-1);
                    return;
                }
                ctChannel.writeInt(files.size());
                for (RemoteFile file : files) {
                    writeFile(file);
                }
            } else {//Windows的
                ctChannel.writeInt(roots.length);
                for (File file : roots) {
                    ctChannel.writeUTF(file.getPath());//不要getName，否则空白
                    ctChannel.writeUTF(file.getPath());
                    ctChannel.writeLong(file.lastModified());
                    ctChannel.writeLong(file.length());
                    ctChannel.writeBoolean(file.isDirectory());
                }
            }
        }
        //已弃用ObjectOutputStream
        //| name       | path       | lastModified | size    | isDirectory |
        //| ---------- | ---------- | ------------ | ------- | ----------- |
        //| String:UTF | String:UTF | long:8b      | long:8b | boolean     |
    }

    protected abstract List<RemoteFile> listFiles(String path) throws Exception;

    private void writeFile(RemoteFile file) throws IOException {
        ctChannel.writeUTF(file.getName());
        ctChannel.writeUTF(file.getPath());
        ctChannel.writeLong(file.lastModified());
        ctChannel.writeLong(file.getSize());
        ctChannel.writeBoolean(file.isDirectory());
    }

    private void handleReceiveFiles() throws IOException {
        //System.out.println("准备接收");
        callBack.onReceiving();
        isRun = receiveFiles(callBack);
    }

    protected abstract RemoteFile sharedFileInfo(String path) throws Exception;

    private void handleSendFiles() throws Exception {
        int listSize = ctChannel.readInt();
        if (listSize < 0) throw new IOException("Invalid file count");
        List<RemoteFile> fileList = new ArrayList<>(Math.min(listSize, 1024));
        for (int i = 0; i < listSize; i++) {
            String path = ctChannel.readUTF();
            RemoteFile file = sharedFileInfo(path);
            if (file == null) throw new IOException("文件不存在或不在共享文件夹内");
            fileList.add(file);
        }
        Directory remoteDir = new Directory(ctChannel.readUTF(), ctChannel.readInt());//对方的localDir
        Directory localDir = new Directory(ctChannel.readUTF(), Directory.getCurrentFileSystem());//对方为remoteDir
        callBack.onSending();
        isRun = sendFiles(fileList,localDir,remoteDir,callBack);
    }

    protected void freeBuffers(){
        buffers.clear();
    }

}
