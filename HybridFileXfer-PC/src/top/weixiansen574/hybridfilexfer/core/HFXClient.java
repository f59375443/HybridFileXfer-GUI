package top.weixiansen574.hybridfilexfer.core;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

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

    public HFXClient(String serverControllerAddress, int serverPort,String homeDir) {
        this.serverControllerAddress = serverControllerAddress;
        this.serverPort = serverPort;
        this.homeDir = homeDir;
    }

    protected int controlPort() { return serverPort; }

    protected InetSocketAddress transferAddress(String name, InetAddress address) throws IOException {
        return new InetSocketAddress(address, serverPort);
    }

    private SocketChannel open(InetSocketAddress remote, InetAddress bind) throws IOException {
        SocketChannel socket = SocketChannel.open();
        try {
            if (bind != null) socket.bind(new InetSocketAddress(bind, 0));
            socket.socket().connect(remote, 6000);
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    public boolean connect(ConnectServerCallback callback) throws IOException {
        try {
            callback.onConnectingControlChannel(serverControllerAddress, controlPort());
            ctChannel = new DataByteChannel(open(new InetSocketAddress(serverControllerAddress, controlPort()), null));

            ctChannel.write(CLIENT_HEADER.getBytes(StandardCharsets.UTF_8));
            ctChannel.writeInt(VERSION_CODE);
            if (!ctChannel.readBoolean()) {
                //System.out.println("版本不一致，你的版本：" + VERSION_CODE + "，对方版本：" + ctChannel.readInt());
                callback.onVersionMismatch(VERSION_CODE, ctChannel.readInt());
                ctChannel.close();
                return false;
            }
        } catch (IOException e) {
            //System.out.println("控制通道连接到手机失败，请检查手机的服务端是否启动？");
            callback.onConnectControlFailed();
            return false;
        }
        int ipCount = ctChannel.readInt();
        if (ipCount <= 0 || ipCount > 128) throw new IOException("Invalid channel count: " + ipCount);
        String[] names = new String[ipCount];
        InetAddress[] addresses = new InetAddress[ipCount];
        InetAddress[] bindAddresses = new InetAddress[ipCount];

        for (int i = 0; i < ipCount; i++) {
            String name = ctChannel.readUTF();
            int length = ctChannel.readUnsignedByte();
            if (length != 4 && length != 16) throw new IOException("Invalid IP address length");
            byte[] address = new byte[length];
            ctChannel.readFully(address);
            InetAddress inetAddress = InetAddress.getByAddress(address);
            byte l46 = ctChannel.readByte();
            InetAddress bindAddress = null;
            if (l46 != 0) {
                if (l46 != 4 && l46 != 16) throw new IOException("Invalid bind address length");
                byte[] bAddress = new byte[l46];
                ctChannel.readFully(bAddress);
                bindAddress = InetAddress.getByAddress(bAddress);
            }
            names[i] = name;
            addresses[i] = inetAddress;
            bindAddresses[i] = bindAddress;
        }
        connections = new ArrayList<>(ipCount);
        for (int i = 0; i < ipCount; i++) {
            SocketChannel socketChannel;
            String name = names[i];
            InetAddress inetAddress = addresses[i];
            InetAddress bindAddress = bindAddresses[i];
            callback.onConnectingTransferChannel(name, inetAddress, bindAddress);
            try {
                socketChannel = open(transferAddress(name, inetAddress), bindAddress);
                String label = TransferConnection.label(Arrays.asList(names), name, inetAddress);
                connections.add(new TransferConnection(label, new DataByteChannel(socketChannel)));
            } catch (IOException e) {
                callback.onConnectTransferChannelFailed(name,inetAddress, e);
                ctChannel.writeBoolean(false);
                ctChannel.writeUTF(name);
                ctChannel.close();
                return false;
            }
            ctChannel.writeBoolean(true);
            ctChannel.writeUTF(name);
            if (!ctChannel.readBoolean()) throw new IOException("Channel rejected: " + name);
        }
        //初始化缓冲区块
        int bufferCount = ctChannel.readInt();
        if (bufferCount <= 0 || bufferCount > getAvailableMemoryMB()) {
            ctChannel.writeBoolean(false);
            callback.onOOM(0, bufferCount, getAvailableMemoryMB(), System.getProperty("os.arch"));
            return false;
        }
        for (int i = 0; i < bufferCount; i++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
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
        callback.onConnectSuccess(channelNames);
        return true;
    }

    public abstract ByteBuffer createBuffer(int size);

    public abstract long getAvailableMemoryMB();

    public void start(ClientCallBack transferFileCallback) throws Exception {
        this.callBack = transferFileCallback;
        //LOOP
        while (isRun) {
            short id = ctChannel.readShort();
            switch (id) {
                case ControllerIdentifiers.DESKTOP_LOCKED:
                case ControllerIdentifiers.DESKTOP_WAITING:
                case ControllerIdentifiers.DESKTOP_SHARED:
                    isRun = handleDesktop(id);
                    break;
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
            }
        }
    }


    private void handleDeleteFile() throws Exception {
        ctChannel.writeBoolean(deleteLocalFile(ctChannel.readUTF()));
    }

    protected abstract boolean deleteLocalFile(String path) throws Exception;
    /*public boolean deleteLocalFile(String path) {
        File file = new File(path);
        if (!file.exists()) {
            System.out.println("文件或目录不存在: " + path);
            return false;
        }

        // 如果是目录，递归删除
        if (file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) { // 检查是否为空
                for (File subFile : files) {
                    deleteLocalFile(subFile.getAbsolutePath());
                }
            }
        }

        // 删除文件或空目录
        return file.delete();
    }*/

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
        isRun = false;
        stopWorkers();
        if (ctChannel != null) {
            try { ctChannel.close(); } catch (IOException ignored) { }
        }
        if (connections != null) {
            for (TransferConnection connection : connections) {
                try { connection.close(); } catch (IOException ignored) { }
            }
        }
        freeBuffers();
    }

    protected boolean pathAllowed(String path) { return true; }

    protected boolean supportsDesktop() { return false; }

    protected boolean handleDesktop(short state) throws IOException {
        throw new IOException("Unexpected desktop command");
    }

    private void handleListFiles() throws Exception {
        String path = ctChannel.readUTF();
        if (path.isEmpty() && supportsDesktop()) {
            ctChannel.writeInt(ControllerIdentifiers.DESKTOP_VERSION);
            return;
        }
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

    private void handleSendFiles() throws IOException {
        int listSize = ctChannel.readInt();
        if (listSize < 0) throw new IOException("Invalid file count");
        List<RemoteFile> fileList = new ArrayList<>(Math.min(listSize, 1024));
        for (int i = 0; i < listSize; i++) {
            String path = ctChannel.readUTF();
            if (!pathAllowed(path)) throw new IOException("文件位于共享文件夹之外");
            fileList.add(new RemoteFile(new File(path)));
        }
        Directory remoteDir = new Directory(ctChannel.readUTF(), ctChannel.readInt());//对方的localDir
        String source = ctChannel.readUTF();
        if (!pathAllowed(source)) throw new IOException("来源目录不在共享范围内");
        Directory localDir = new Directory(source, Directory.getCurrentFileSystem());
        callBack.onSending();
        isRun = sendFiles(fileList,localDir,remoteDir,callBack);
    }

    protected void freeBuffers(){
        buffers.clear();
    }

}
