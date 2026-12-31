package top.weixiansen574.hybridfilexfer;

import java.io.IOException;
import java.io.DataInputStream;
import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class AdbTest {
    /** A local stub implements only version and shutdown, with no real ADB or devices. */
    public static void main(String[] args) throws Exception {
        try (ServerSocket listener = new ServerSocket(Integer.parseInt(args[0]), 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(12000);
            while (true) {
                try (Socket request = listener.accept()) {
                    request.setSoTimeout(3000);
                    DataInputStream input = new DataInputStream(request.getInputStream());
                    byte[] size = new byte[4];
                    input.readFully(size);
                    byte[] data = new byte[Integer.parseInt(new String(size, StandardCharsets.US_ASCII), 16)];
                    input.readFully(data);
                    String cmd = new String(data, StandardCharsets.US_ASCII);
                    if (cmd.equals("host:kill")) return;
                    if (!cmd.equals("host:version")) throw new AssertionError(cmd);
                    request.getOutputStream().write("OKAY00040029".getBytes(StandardCharsets.US_ASCII));
                }
            }
        }
    }

    private static AdbServer stub(int port) {
        return new AdbServer("stub", port) {
            @Override ProcessBuilder serverCommand(int privatePort) {
                String bin = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
                return new ProcessBuilder(bin, "-cp", System.getProperty("java.class.path"),
                        AdbTest.class.getName(), Integer.toString(privatePort));
            }
        };
    }

    private static int endpoint(AdbServer adb) throws Exception {
        List<String> options = new ArrayList<>();
        adb.options(options);
        assert options.subList(0, 3).equals(java.util.Arrays.asList("-H", "127.0.0.1", "-P"));
        return Integer.parseInt(options.get(3));
    }

    private static void serverLifecycle() throws Exception {
        assert AdbServer.localPort(null, null, null) == 5037;
        assert AdbServer.localPort(null, "localhost", "5511") == 5511;
        assert AdbServer.localPort("tcp:5522", "remote", "5511") == 5522;
        assert AdbServer.localPort("tcp:localhost:5533", null, null) == 5533;
        assert AdbServer.localPort("tcp:127.0.0.1:5544", null, null) == 5544;
        assert AdbServer.localPort("tcp:localhost", null, null) == 5555;
        assert AdbServer.localPort(null, "remote", "5501") == 0;
        assert AdbServer.localPort("tcp:remote:5037", "localhost", "5501") == 0;
        assert AdbServer.localPort("tcp:65536", null, null) == 0;
        assert AdbServer.localPort("localfilesystem:adb", null, null) == 0;
        try (AdbServer external = stub(0)) {
            List<String> options = new ArrayList<>();
            external.options(options);
            assert options.isEmpty();
        }
        int free;
        try (ServerSocket slot = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            free = slot.getLocalPort();
        }
        AdbServer owner = stub(free);
        int port;
        try {
            port = endpoint(owner);
            assert endpoint(owner) == port;
            // Another program already owns this endpoint. Closing a borrower must
            // not stop it, and closing an unused instance must do nothing.
            try (AdbServer unused = stub(port); AdbServer borrower = stub(port)) {
                assert endpoint(borrower) == port;
            }
            try (AdbServer borrower = stub(port)) {
                assert endpoint(borrower) == port;
            }
        } finally {
            owner.close();
            owner.close();
        }
        try {
            endpoint(owner);
            throw new AssertionError("Closed server restarted");
        } catch (IOException expected) { }
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
            throw new AssertionError("Private server still running");
        } catch (IOException expected) { }
        System.out.println("ADB private server stopped, existing service retained, repeat close and late scan passed");
    }

    public static void verify() throws Exception {
        serverLifecycle();
        List<String> commands = new ArrayList<>();
        Adb adb = new Adb() {
            @Override String run(String... args) {
                String command = String.join(" ", args);
                commands.add(command);
                if (command.contains("--list")) return "phone1 tcp:34512 tcp:5740\nphone2 tcp:8080 tcp:8000";
                if (command.contains("tcp:0")) return "* daemon started successfully\n34512";
                return "";
            }
        };
        assert adb.forward("phone1", 5740) == 34512;
        adb.launch("phone1");
        adb.removeForward("phone2", 34512, 5740);
        adb.removeForward("phone1", 8080, 5740);
        adb.removeForward("phone1", 34512, 5740);
        assert commands.size() == 6 : commands;
        assert commands.get(0).equals("-s phone1 forward tcp:0 tcp:5740");
        assert commands.get(1).equals("-s phone1 shell am start -n top.weixiansen574.hybridfilexfer.local/top.weixiansen574.hybridfilexfer.MainActivity");
        assert commands.get(5).equals("-s phone1 forward --remove tcp:34512");
        for (boolean nonZeroExit : new boolean[]{true, false}) {
            commands.clear();
            new Adb() {
                @Override String run(String... args) throws IOException {
                    commands.add(String.join(" ", args));
                    if (commands.size() > 1) return "Starting: Intent";
                    if (nonZeroExit) throw new IOException("Error type 3");
                    return "Error: Activity class does not exist.";
                }
            }.launch("phone1");
            assert commands.size() == 2 && commands.get(0).contains(".local/") : commands;
            assert commands.get(1).equals("-s phone1 shell am start -n top.weixiansen574.hybridfilexfer/.MainActivity");
        }
        commands.clear();
        try {
            new Adb() {
                @Override String run(String... args) throws IOException {
                    commands.add(String.join(" ", args));
                    throw new IOException("device unauthorized");
                }
            }.launch("phone1");
            throw new AssertionError("Unauthorized device was ignored");
        } catch (IOException expected) {
            assert commands.size() == 1 && expected.getMessage().contains("unauthorized");
        }
        try {
            new Adb() { @Override String run(String... args) { return ""; } }.forward("phone", 5740);
            throw new AssertionError("Missing forwarding port accepted");
        } catch (IOException expected) { }
    }
}
