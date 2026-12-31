package top.weixiansen574.hybridfilexfer;

import java.io.*;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Only invoke adb with an argument vector. No command interpreter or shell interpolation. */
public class Adb implements AutoCloseable {
    private static final String PACKAGE = "top.weixiansen574.hybridfilexfer";
    private static final String LOCAL_ACTIVITY = PACKAGE + ".local/" + PACKAGE + ".MainActivity";
    private final String executable;
    private final AdbServer server;
    private volatile boolean closed;
    private volatile Process client;

    public Adb() {
        this(findExecutable());
    }

    Adb(String executable) {
        this(executable, new AdbServer(executable, AdbServer.configuredPort()));
    }

    Adb(String executable, AdbServer server) {
        this.executable = executable;
        this.server = server;
    }

    private static String findExecutable() {
        String name = File.separatorChar == '\\' ? "adb.exe" : "adb";
        try {
            File location = new File(Adb.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File local = new File(location.isFile() ? location.getParentFile() : location, name);
            if (local.isFile()) return local.getAbsolutePath();
        } catch (URISyntaxException ignored) {
            // A development classpath might not have a file location.
        }
        return name;
    }

    public static final class Device {
        public final String serial, state, model;

        private Device(String serial, String state, String model) {
            this.serial = serial;
            this.state = state;
            this.model = model;
        }

        public boolean ready() { return "device".equals(state); }

        /** ADB also lists emulator and network transports. Leave these for explicit selection. */
        public boolean manualOnly() {
            return serial.startsWith("emulator-") || serial.contains(":") || serial.contains("_adb-tls-connect.");
        }

        @Override public String toString() {
            String description = model.isEmpty() ? serial : model + "  ·  " + serial;
            if (ready()) return description;
            String label = "unauthorized".equals(state) ? "待授权" : "offline".equals(state) ? "离线" : state;
            return description + "  ·  " + label;
        }
    }

    public static List<Device> parseDevices(String output) {
        List<Device> devices = new ArrayList<>();
        boolean header = false;
        for (String line : output.split("\\r?\\n")) {
            line = line.trim();
            if (line.startsWith("List of devices attached")) { header = true; continue; }
            if (!header || line.isEmpty() || line.startsWith("*")) continue;
            String[] parts = line.split("\\s+");
            if (parts.length < 2 || !parts[1].matches("device|offline|unauthorized|recovery|sideload|bootloader|authorizing|no")) continue;
            String model = "";
            for (String part : parts) {
                if (part.startsWith("model:")) model = part.substring(6).replace('_', ' ');
            }
            devices.add(new Device(parts[0], parts[1], model));
        }
        return devices;
    }

    public List<Device> devices() throws IOException, InterruptedException {
        return parseDevices(run("devices", "-l"));
    }

    public void launch(String serial) throws IOException, InterruptedException {
        try {
            startActivity(serial, LOCAL_ACTIVITY);
        } catch (IOException failure) {
            // am reports missing components either on stdout or as a non-zero exit.
            String error = failure.getMessage();
            if (error == null || !(error.contains("Error type 3") ||
                    error.contains("does not exist") || error.contains("unable to resolve Intent"))) {
                throw failure;
            }
            startActivity(serial, PACKAGE + "/.MainActivity");
        }
    }

    private void startActivity(String serial, String component) throws IOException, InterruptedException {
        String result = run("-s", serial, "shell", "am", "start", "-n", component);
        if (result.contains("Error:") || result.contains("Error type") || result.contains("Exception")) {
            throw new IOException(result);
        }
    }

    /** Let adb allocate a free local port, including when another phone already uses 5740. */
    public int forward(String serial, int remotePort) throws IOException, InterruptedException {
        String output = run("-s", serial, "forward", "tcp:0", "tcp:" + remotePort);
        for (String line : output.split("\\r?\\n")) {
            if (line.trim().matches("[0-9]{1,5}")) {
                int port = Integer.parseInt(line.trim());
                if (port > 0 && port <= 65535) return port;
            }
        }
        throw new IOException("ADB 未返回可用端口，请检查版本和手机授权。");
    }

    public void removeForward(String serial, int localPort, int remotePort) throws IOException, InterruptedException {
        String local = "tcp:" + localPort;
        for (String line : run("forward", "--list").split("\\r?\\n")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length == 3 && serial.equals(parts[0]) && local.equals(parts[1])
                    && ("tcp:" + remotePort).equals(parts[2])) {
                run("-s", serial, "forward", "--remove", local);
                return;
            }
        }
    }

    synchronized String run(String... args) throws IOException, InterruptedException {
        if (closed) throw new IOException("ADB 已关闭");
        List<String> command = new ArrayList<>();
        command.add(executable);
        if (!"version".equals(args[0])) server.options(command);
        if (closed) throw new IOException("ADB 已关闭");
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        client = process;
        if (closed) process.destroyForcibly();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream stream = process.getInputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = stream.read(chunk)) != -1) bytes.write(chunk, 0, n);
            } catch (IOException ignored) {
                // A cancelled or timed-out process closes its output pipe.
            }
        }, "adb-output");
        reader.setDaemon(true);
        reader.start();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IOException("ADB 响应超时，请重新连接设备。");
            reader.join(1000);
            String output = new String(bytes.toByteArray(), StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) throw new IOException(output.isEmpty() ? "ADB 命令失败" : output);
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            client = null;
        }
    }

    @Override public void close() {
        closed = true;
        Process scan = client;
        if (scan != null && scan.isAlive()) scan.destroyForcibly();
        synchronized (this) {
            server.close();
        }
    }
}
