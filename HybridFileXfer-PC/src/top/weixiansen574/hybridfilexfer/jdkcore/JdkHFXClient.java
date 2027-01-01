package top.weixiansen574.hybridfilexfer.jdkcore;

import top.weixiansen574.hybridfilexfer.core.HFXClient;
import top.weixiansen574.hybridfilexfer.core.ReadFileCall;
import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.WriteFileCall;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.LinkedBlockingDeque;

public class JdkHFXClient extends HFXClient {

    private final SharedFolder folder;
    private final int forwardedPort;
    private final boolean lan;
    private DesktopControl desktop;
    private SharedFolder selection;

    public DesktopControl enableDesktopControl() {
        if (folder == null || desktop != null) throw new IllegalStateException();
        return desktop = new DesktopControl();
    }

    @Override protected boolean supportsDesktop() { return desktop != null; }

    @Override protected boolean handleDesktop(short state) throws IOException {
        if (desktop == null) return super.handleDesktop(state);
        return desktop.poll(state, ctChannel, this);
    }

    boolean sendSelection(List<RemoteFile> files, SharedFolder source, Directory target) throws IOException {
        callBack.onSending();
        selection = source;
        try {
            return sendFiles(files, new Directory(source.root.toString(), Directory.getCurrentFileSystem()), target, callBack);
        } finally {
            selection = null;
        }
    }

    @Override protected String readErrorForPeer(String message) {
        // A desktop selection can live outside the shared folder. Local I/O
        // exceptions often include its absolute source path.
        return selection == null ? message : "电脑端读取所选文件失败。";
    }

    boolean receiveSelection() throws IOException {
        callBack.onReceiving();
        return receiveFiles(callBack);
    }

    public JdkHFXClient(String serverControllerAddress, int serverPort, String homeDir) {
        this(serverControllerAddress, serverPort, homeDir, false);
    }

    public JdkHFXClient(String serverControllerAddress, int serverPort, String homeDir, boolean adb) {
        super(serverControllerAddress, serverPort, homeDir);
        this.folder = null;
        this.forwardedPort = adb ? serverPort : 0;
        this.lan = true;
    }

    public JdkHFXClient(String address, int serverPort, SharedFolder folder, int forwardedPort) {
        this(address, serverPort, folder, forwardedPort, true);
    }

    public JdkHFXClient(String address, int serverPort, SharedFolder folder, int forwardedPort, boolean lan) {
        super(address, serverPort, folder.root.toString());
        this.folder = folder;
        this.forwardedPort = forwardedPort;
        this.lan = lan;
    }

    @Override protected boolean usesAdb() { return forwardedPort != 0; }

    @Override protected int controlPort() {
        return forwardedPort == 0 ? serverPort : forwardedPort;
    }

    @Override protected InetSocketAddress transferAddress(String name, InetAddress address) throws IOException {
        if ("USB_ADB".equals(name)) {
            if (forwardedPort == 0) throw new IOException("请在手机上取消勾选 USB_ADB，或改用 USB 连接。");
            return new InetSocketAddress("127.0.0.1", forwardedPort);
        }
        if (!lan) throw new IOException("电脑已取消勾选局域网");
        // USB control and USB data use adb. Other tracks still use the phone's real port.
        return super.transferAddress(name, address);
    }

    @Override protected boolean pathAllowed(String path) {
        return folder == null || folder.allows(path);
    }

    @Override
    public ByteBuffer createBuffer(int size) {
        return ByteBuffer.allocateDirect(size);
    }

    @Override
    public long getAvailableMemoryMB() {
        return Runtime.getRuntime().maxMemory() / (1024 * 1024);
    }

    @Override
    protected boolean deleteLocalFile(String path) throws Exception {
        if (folder != null) return false;
        File file = new File(path);
        if (!file.exists()) {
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
    }

    @Override
    protected boolean mkdir(String parent, String child) throws Exception {
        return folder == null ? new File(parent, child).mkdirs() : folder.mkdir(parent, child);
    }

    @Override
    protected List<RemoteFile> listFiles(String path) throws Exception {
        return folder == null ? Utils.listRemoteFiles(path) : folder.list(path, false);
    }

    @Override
    protected WriteFileCall createWriteFileCall(LinkedBlockingDeque<ByteBuffer> buffers, int dequeCount) {
        return new JdkWriteFileCall(buffers, dequeCount, folder);
    }

    @Override
    protected ReadFileCall createReadFileCall(LinkedBlockingDeque<ByteBuffer> buffers, List<RemoteFile> files, Directory localDir, Directory remoteDir, int operateThreadCount) {
        return new JdkReadFileCall(buffers, files, localDir, remoteDir, operateThreadCount,
                selection == null ? folder : selection);
    }
}
