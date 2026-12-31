package top.weixiansen574.hybridfilexfer;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Reuse a running local ADB, otherwise keep a handle to a private, non-daemon server. */
class AdbServer implements AutoCloseable {
    private static final String LOOPBACK = "127.0.0.1";
    private final String executable;
    private final int sharedPort;
    private Process owned;
    private int port;
    private boolean closed;
    private Thread shutdown;

    AdbServer(String executable, int sharedPort) {
        this.executable = executable;
        this.sharedPort = sharedPort;
    }

    static int configuredPort() {
        return localPort(System.getenv("ADB_SERVER_SOCKET"), System.getenv("ANDROID_ADB_SERVER_ADDRESS"),
                System.getenv("ANDROID_ADB_SERVER_PORT"));
    }

    // ADB_SERVER_SOCKET takes precedence. A local override can also auto-start
    // a detached daemon. Leave remote or non-TCP endpoints to the user's tools.
    static int localPort(String socket, String host, String value) {
        if (socket != null) {
            if (!socket.startsWith("tcp:")) return 0;
            String address = socket.substring(4);
            int colon = address.lastIndexOf(':');
            host = colon < 0 ? null : address.substring(0, colon);
            value = address.substring(colon + 1);
            if (colon < 0 && ("localhost".equals(address) || LOOPBACK.equals(address))) return 5555;
            if (value.isEmpty()) return 0;
        }
        if (host != null && !host.isEmpty() && !"localhost".equals(host) && !LOOPBACK.equals(host)) return 0;
        if (value == null || value.isEmpty()) return 5037;
        try {
            int number = Integer.parseInt(value);
            return number > 0 && number <= 65535 ? number : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    synchronized void options(List<String> command) throws IOException, InterruptedException {
        if (closed) throw new IOException("ADB 已关闭");
        if (sharedPort == 0) return;
        if (owned != null && !owned.isAlive()) owned = null;
        if (owned == null) {
            port = sharedPort;
            if (!ready(port)) start();
        }
        // Specify a numeric host as well as a port so the client never starts its
        // own detached localhost daemon if the selected server goes away.
        command.addAll(Arrays.asList("-H", LOOPBACK, "-P", Integer.toString(port)));
    }

    ProcessBuilder serverCommand(int port) {
        return new ProcessBuilder(executable, "-L", "tcp:" + port, "server", "nodaemon");
    }

    private void start() throws IOException, InterruptedException {
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK))) {
            port = free.getLocalPort();
        }
        if (shutdown == null) {
            shutdown = new Thread(this::close, "adb-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
        }
        Process process = serverCommand(port).redirectErrorStream(true).start();
        owned = process;
        Thread drain = new Thread(() -> {
            try (InputStream output = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                while (output.read(buffer) != -1) { /* never store ADB logs or device details */ }
            } catch (IOException ignored) { }
        }, "adb-server-output");
        drain.setDaemon(true);
        drain.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (process.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(60);
                if (ready(port) && process.isAlive()) return;
            }
            throw new IOException("ADB 服务未能启动，请重新连接设备。");
        } catch (IOException | InterruptedException error) {
            process.destroyForcibly();
            owned = null;
            throw error;
        }
    }

    private static boolean ready(int port) throws IOException {
        try (Socket socket = new Socket()) {
            try {
                socket.connect(new InetSocketAddress(LOOPBACK, port), 200);
            } catch (IOException absent) {
                return false;
            }
            socket.setSoTimeout(1200);
            socket.getOutputStream().write("000chost:version".getBytes(StandardCharsets.US_ASCII));
            byte[] answer = new byte[12];
            new DataInputStream(socket.getInputStream()).readFully(answer);
            // Reject incompatible servers instead of letting the client replace them.
            if (!"OKAY00040029".equals(new String(answer, StandardCharsets.US_ASCII))) {
                throw new IOException("已有 ADB 服务与随包版本不兼容，请先检查其他调试工具。");
            }
            return true;
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (shutdown != null) {
            try { Runtime.getRuntime().removeShutdownHook(shutdown); }
            catch (IllegalStateException ignored) { /* already shutting down */ }
        }
        if (owned == null || !owned.isAlive()) return;
        // Never send a global kill-server. Only the private server gets an exit request.
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOOPBACK, port), 300);
            if (owned.isAlive()) socket.getOutputStream().write("0009host:kill".getBytes(StandardCharsets.US_ASCII));
        } catch (IOException ignored) { }
        try {
            if (!owned.waitFor(1200, TimeUnit.MILLISECONDS)) {
                owned.destroyForcibly();
                owned.waitFor(1500, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException interrupted) {
            owned.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
