package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.Adb;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.TrafficInfo;
import top.weixiansen574.hybridfilexfer.core.callback.ClientCallBack;
import top.weixiansen574.hybridfilexfer.core.callback.ConnectServerCallback;
import top.weixiansen574.hybridfilexfer.jdkcore.JdkHFXClient;
import top.weixiansen574.hybridfilexfer.jdkcore.DesktopControl;
import top.weixiansen574.hybridfilexfer.jdkcore.SharedFolder;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;

/** One lifetime per connection. Swing samples these values, never one EDT task per data block. */
final class ConnectionSession implements Runnable, ConnectServerCallback, ClientCallBack {
    static final int PORT = 5740;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final Adb adb;
    private final String serial, host;
    private final Path directory;
    private final boolean createDefault, lan;
    private final int port, handshakeMillis, usbWaitMillis;
    private long usbDeadline;
    private final ArrayDeque<String> events = new ArrayDeque<>();
    private final Thread worker = new Thread(this, "HFX-session");
    private boolean interruptible;
    private boolean refused;
    private volatile boolean timedOut;
    private volatile boolean cancelled;
    private volatile String problem;
    volatile boolean connected, transferring, done;
    volatile DesktopControl desktop;
    volatile String title = "正在准备连接", detail = "", channels = "", file = "", speed = "";
    volatile boolean failed;

    ConnectionSession(Adb adb, String serial, String host, Path directory, boolean createDefault, boolean lan) {
        this(adb, serial, host, directory, createDefault, PORT, 20000, 60000, lan);
    }

    ConnectionSession(Adb adb, String serial, String host, Path directory, boolean createDefault,
                      int port, int handshakeMillis) {
        this(adb, serial, host, directory, createDefault, port, handshakeMillis, 60000);
    }

    ConnectionSession(Adb adb, String serial, String host, Path directory, boolean createDefault,
                      int port, int handshakeMillis, int usbWaitMillis) {
        this(adb, serial, host, directory, createDefault, port, handshakeMillis, usbWaitMillis, true);
    }

    ConnectionSession(Adb adb, String serial, String host, Path directory, boolean createDefault,
                      int port, int handshakeMillis, int usbWaitMillis, boolean lan) {
        if (serial == null && !lan) throw new IllegalArgumentException("No channel selected");
        this.lan = lan;
        this.adb = adb;
        this.serial = serial;
        this.host = host;
        this.directory = directory;
        this.createDefault = createDefault;
        this.port = port;
        this.handshakeMillis = handshakeMillis;
        this.usbWaitMillis = usbWaitMillis;
    }

    static boolean validIp(String text) {
        if (text == null || text.isEmpty()) return false;
        if (text.contains(":")) {
            if (!text.matches("[a-fA-F0-9:.]+(%[a-zA-Z0-9_.-]+)?")) return false;
        } else if (!text.matches("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")) return false;
        try {
            InetAddress ip = InetAddress.getByName(text);
            return !ip.isAnyLocalAddress() && !ip.isMulticastAddress() && !"255.255.255.255".equals(text);
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private char[] code;

    void pairWith(char[] code) { this.code = code; }

    void start() { worker.start(); }

    synchronized void cancel() {
        cancelled = true;
        // Don't interrupt adb between creating a forwarding and collecting its port number.
        if (interruptible) worker.interrupt();
    }

    private synchronized void log(String text) {
        if (events.size() == 100) events.removeFirst();
        events.addLast(LocalTime.now().format(CLOCK) + "   " + text.replace('\n', ' '));
    }

    synchronized String history() { return String.join("\n", events); }

    private void state(String label, String hint) {
        title = label;
        detail = hint;
        log(label + (hint.isEmpty() ? "" : "    " + hint));
    }

    @Override public void run() {
        int forwarded = 0;
        try {
            if (createDefault) Files.createDirectories(directory);
            SharedFolder share = new SharedFolder(directory);
            if (cancelled) return;
            if (serial != null) {
                state("正在准备 USB 连接", "请保持手机解锁，允许这台电脑进行 USB 调试。");
                forwarded = adb.forward(serial, port);
                log("ADB 本机端口 " + forwarded + " → 手机 " + port);
            } else if (!validIp(host)) {
                throw new IOException("请填写手机上显示的 IP 地址。");
            }
            synchronized (this) {
                if (cancelled) return;
                interruptible = true;
            }
            connect(share, forwarded);
        } catch (Exception e) {
            if (!cancelled) {
                log(e.toString());
                if (!connected && usbTimeLeft() <= 0) problem = "等待手机超时，请启动手机端服务后重试。";
                else if (timedOut) problem = "手机响应超时，请重新启动手机服务并检查所选网卡。";
                else if (problem == null && connected) problem = "与手机的连接已中断，请在手机上重新启动服务。";
                else if (problem == null) problem = friendly(e);
            }
        } finally {
            SessionAuth.erase(code);
            code = null;
            synchronized (this) { interruptible = false; }
            Thread.interrupted();
            if (forwarded != 0) {
                try {
                    adb.removeForward(serial, forwarded, port);
                } catch (IOException | InterruptedException e) {
                    log("未能清理 ADB 端口 " + forwarded + "，" + e.getMessage());
                }
            }
            transferring = false;
            speed = "";
            if (cancelled) {
                failed = false;
                state(connected ? "已断开连接" : "已取消连接", "再次连接前，请确认手机正在等待连接。");
            }
            else if (problem != null) {
                failed = true;
                state(connected ? "连接已中断" : "连接失败", problem);
            } else state("手机已断开连接", "需要再次传输时，在手机上重新启动服务即可。");
            done = true;
        }
    }

    // The USB service wait starts after the launch attempt. Both retries and the
    // final handshake share the same deadline. A connected session has no time limit.
    private long usbTimeLeft() {
        return usbDeadline == 0 ? Long.MAX_VALUE : usbDeadline - System.nanoTime();
    }

    private void connect(SharedFolder share, int forwarded) throws Exception {
        String address = forwarded == 0 ? host : "127.0.0.1";
        while (!cancelled) {
            if (usbTimeLeft() <= 0) throw new IOException("等待手机超时");
            refused = false;
            try (JdkHFXClient client = new JdkHFXClient(address, port, share, forwarded, lan)) {
                if (serial == null) client.pairWith(code);
                if (handshake(client)) {
                    if (!connected) throw new IOException("握手超时");
                    if (!cancelled) {
                        desktop = client.enableDesktopControl();
                        client.start(this);
                    }
                    return;
                }
            }
            if (timedOut) throw new IOException("握手超时");
            if (cancelled || !refused) return;
            // Do not probe a separate TCP connection. The first accepted socket is the control channel.
            if (serial == null) {
                problem = "请确认手机已启动服务，IP 正确，且电脑和手机在同一局域网。";
                return;
            }
            if (usbDeadline == 0) {
                state("等待手机启动服务", "手机选通道，点“启动服务器并等待连接”。授权后若未自动启动，请再点一次。");
                try {
                    adb.launch(serial);
                } catch (IOException e) {
                    log(e.toString());
                    if (e.getMessage() != null && e.getMessage().contains("does not exist")) {
                        problem = "未找到多轨快传，请先在手机上安装兼容的安卓端。";
                        return;
                    }
                    state("请手动打开手机端", "手机打开多轨快传，选择通道并启动服务。授权后若未自动启动，请再点一次。");
                }
                usbDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(usbWaitMillis);
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(1200), usbTimeLeft()));
        }
    }

    private boolean handshake(JdkHFXClient client) throws IOException {
        long remaining = usbTimeLeft();
        if (remaining <= 0) throw new IOException("等待手机超时");
        java.util.Timer timer = new java.util.Timer("HFX-handshake", true);
        TimerTask timeout = new TimerTask() {
            @Override public void run() {
                synchronized (ConnectionSession.this) {
                    if (interruptible && !connected && !cancelled) {
                        timedOut = true;
                        worker.interrupt();
                    }
                }
            }
        };
        timer.schedule(timeout, Math.min(handshakeMillis, 1 + TimeUnit.NANOSECONDS.toMillis(remaining - 1)));
        try {
            return client.connect(this);
        } finally {
            timer.cancel();
        }
    }

    static String friendly(Exception e) {
        if (e instanceof SessionAuth.Rejected) return "配对失败，请在手机重新启动服务并输入新配对码。";
        String message = e.getMessage();
        if (message == null || e instanceof EOFException) return "手机提前断开了连接，请重新启动服务。";
        if (message.contains("unauthorized")) return "请解锁手机，允许这台电脑进行 USB 调试。";
        if (message.contains("offline") || message.contains("not found")) return "设备已离线，请检查数据线并重新选择手机。";
        if (message.contains("Cannot run program")) return "无法运行 ADB。请完整解压程序包，或使用局域网连接。";
        if (e instanceof java.nio.file.FileSystemException) return "无法访问共享文件夹，请重新选择可读写的目录。";
        return message;
    }

    @Override public void onConnectingControlChannel(String address, int port) {
        if (serial == null) state("正在连接手机", address);
    }
    @Override public void onConnectControlFailed() { refused = true; }
    @Override public void onVersionMismatch(int local, int remote) {
        problem = remote == 300 && serial == null ? "旧版不支持局域网配对，请更新手机端或选择仅 USB。"
                : "协议版本不同。电脑为 " + local + "，手机为 " + remote + "，请使用匹配的版本。";
    }
    @Override public void onConnectingTransferChannel(String name, InetAddress address, InetAddress bind) {
        state("正在连接传输通道", name + "   " + address.getHostAddress());
    }
    @Override public void onTransferChannelSkipped(String name, InetAddress address, Exception reason) {
        log("已跳过 " + name + "  " + address.getHostAddress() + "  " + reason.getMessage());
    }
    @Override public void onConnectTransferChannelFailed(String name, InetAddress address, Exception e) {
        log(e.toString());
        problem = "Legacy USB only".equals(e.getMessage()) ? "旧版请在手机选择“仅 USB”后重新启动服务。"
                : !lan ? "请在手机选择“仅 USB”并重新启动服务，或将两端更新到新版。"
                : "USB_ADB".equals(name) && serial == null ? "请在手机取消勾选 USB_ADB，或改用 USB 连接。"
                : name + " 连接失败，请检查这张网卡的地址，或在手机上取消勾选后重试。";
    }
    @Override public void onOOM(int created, int required, long max, String arch) {
        problem = "电脑无法分配 " + required + " MB，请调小手机设置里的电脑缓冲区块数。";
    }
    @Override public void onRemoteOOM() { problem = "手机内存不足，请调小手机的本地缓冲区块数。"; }
    @Override public synchronized void onConnectSuccess(List<String> names) {
        if (cancelled || timedOut || usbTimeLeft() <= 0) return;
        channels = String.join("  +  ", names);
        connected = true;
        state("已连接", "在手机点“传输文件”，长按选择文件后确认发送。");
        log("传输通道    " + channels);
    }
    @Override public void onReceiving() { begin("手机 → 电脑"); }
    @Override public void onSending() { begin("电脑 → 手机"); }
    private void begin(String direction) {
        file = "";
        speed = "";
        problem = null;
        failed = false;
        transferring = true;
        state("正在传输", direction);
    }

    @Override public void onFileUploading(String name, String path, long position, long size) { file = path; }
    @Override public void onFileDownloading(String name, String path, long position, long size) { file = path; }
    @Override public void onSpeedInfo(List<TrafficInfo> stats) {
        long bytes = 0;
        for (TrafficInfo info : stats) bytes += info.downloadTraffic + info.uploadTraffic;
        if (transferring) speed = Utils.formatSpeed(bytes);
    }
    @Override public void onChannelComplete(String name, long bytes, long ms) {
        log(name + "    " + Utils.formatFileSize(bytes) + "    " + Utils.averageSpeed(bytes, ms));
    }
    @Override public void onChannelError(String name, int type, String message) {
        if (cancelled) return;
        log(name + "    通道出错 " + type + "    " + (message == null ? "" : message));
    }
    @Override public void onReadFileError(String message) { transferError("读取文件失败", message); }
    @Override public void onWriteFileError(String message) { transferError("写入文件失败", message); }
    @Override public void onIncomplete() { transferError("传输中断", "请检查手机连接和未传完的文件。"); }
    private void transferError(String label, String message) {
        if (cancelled) return;
        transferring = false;
        failed = true;
        speed = "";
        problem = label + "，" + message;
        state(label, message);
    }
    @Override public void onComplete(boolean sending, long bytes, long ms) {
        transferring = false;
        speed = "";
        state(sending ? "发送完成" : "接收完成", Utils.formatFileSize(bytes) + "    " + Utils.formatTime(Math.max(0, ms))
                + "    平均 " + Utils.averageSpeed(bytes, ms));
    }
    @Override public void onExit() {
        // A previous file error remains in history, but the peer shut down cleanly.
        problem = null;
        failed = false;
    }
}
