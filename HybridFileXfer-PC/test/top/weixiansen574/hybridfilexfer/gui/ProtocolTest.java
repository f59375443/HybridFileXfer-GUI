package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.Adb;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;
import top.weixiansen574.hybridfilexfer.core.bean.ServerNetInterface;
import top.weixiansen574.hybridfilexfer.core.FileBlock;
import top.weixiansen574.hybridfilexfer.core.TransferConnection;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.jdkcore.DesktopControl.Upload;
import top.weixiansen574.hybridfilexfer.jdkcore.JdkWriteFileCall;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers.*;
import static top.weixiansen574.hybridfilexfer.core.TransferIdentifiers.*;

/** A loopback peer speaking the Android server's protocol, independent of the PC channel codec. */
final class ProtocolTest {
    private static final String PIN = "08257316";
    private static final String LOCAL = "127.0.0.1";
    private static final int BLOCK = FileBlock.BLOCK_SIZE;
    private static final long MODIFIED = 1700000000000L;

    static void run(Path output) throws Exception {
        Path root = Files.createDirectories(output.resolve("PC 共享")).toRealPath();
        try (ServerSocket phone = listener(); ServerSocket forwarded = listener()) {
            FakeAdb adb = new FakeAdb(forwarded.getLocalPort());
            ConnectionSession session = new ConnectionSession(adb, "phone-1", null, root, false, phone.getLocalPort(), 5000);
            session.start();
            try {
                // Initial refusal before the user starts the app.
                try (Wire control = new Wire(forwarded)) { control.hello(); }
                try (Wire control = new Wire(forwarded)) {
                    control.hello();
                    assert adb.launchCount == 1;
                    control.offer("USB_ADB", "wlan0");
                    try (Wire usb = control.accept(forwarded, "USB_ADB");
                         Wire wifi = control.accept(phone, "wlan0")) {
                        control.finish(root);
                        await(() -> session.connected);
                        assert "USB_ADB  +  wlan0".equals(session.channels);
                        browse(control, root);
                        desktopWindow(control, session, output);
                        transfer(control, usb, wifi, root);
                        control.out.writeShort(SHUTDOWN);
                        await(() -> session.done);
                        assert !session.failed && adb.removed : session.history();
                        assert usb.in.read() == -1 && wifi.in.read() == -1;
                    }
                }
            } catch (Throwable failure) {
                System.err.println(session.history());
                throw failure;
            } finally { if (!session.done) session.cancel(); }
        }
        System.out.println("USB retry + two-track handshake, restricted browsing, duplicate and byte-exact round trip passed");
        pairingChecks(root);
        optionalChannels(root);
        System.out.println("LAN without USB, USB only, unreachable LAN, old peer refusal and empty selection passed");
        lanAndFailures(root);
        System.out.println("LAN, handshake timeout, version, out-of-range buffer count, cancellation and reconnection passed");
        badTransfers(root);
        System.out.println("Missing source, incomplete, duplicate, inconsistent and short blocks, remote error and exact block passed");
        longNames(root);
        legacyFilesAndTimes(root);
        for (String address : new String[]{"127.0.0.1", "127.0.0.2"}) {
            InetAddress ip = InetAddress.getByName(address);
            assert TransferConnection.label(Arrays.asList("wlan0", "wlan0"), "wlan0", ip)
                    .equals("wlan0 · " + address);
            assert TransferConnection.label(Arrays.asList("wlan0", "USB_ADB"), "wlan0", ip).equals("wlan0");
        }
        System.out.println("CLI original files, directory times and multi-address labels passed");
        usbDeadline(root);
        System.out.println("Long name collisions, interrupted data vs disk errors and shared USB deadline passed");
    }

    private static void legacyFilesAndTimes(Path root) throws Exception {
        Path legacy = Files.createDirectory(root.resolve("legacy"));
        Path original = Files.write(legacy.resolve("notes.txt"), new byte[]{9});
        Path fresh = legacy.resolve("folder");
        Path old = Files.createDirectory(legacy.resolve("old"));
        long oldTime = MODIFIED - 60000;
        assert old.toFile().setLastModified(oldTime);
        JdkWriteFileCall writer = new JdkWriteFileCall(new LinkedBlockingDeque<>(), 1);
        writer.putBlock(new FileBlock(true, 0, original.toString(), MODIFIED, 1, 0,
                ByteBuffer.allocate(1).put((byte) 7)), 0);
        // A faster track delivered the child before its parent header.
        writer.putBlock(new FileBlock(true, 2, fresh.resolve("child").toString(), MODIFIED, 1, 0,
                ByteBuffer.allocate(1).put((byte) 8)), 0);
        writer.putBlock(new FileBlock(false, 1, fresh.toString(), MODIFIED, 0, 0, null), 0);
        writer.putBlock(new FileBlock(false, 3, old.toString(), MODIFIED, 0, 0, null), 0);
        writer.finishChannel(0);
        writer.call();
        assert Arrays.equals(Files.readAllBytes(original), new byte[]{9});
        assert Arrays.equals(Files.readAllBytes(legacy.resolve("notes (1).txt")), new byte[]{7});
        assert Arrays.equals(Files.readAllBytes(fresh.resolve("child")), new byte[]{8});
        assert fresh.toFile().lastModified() == MODIFIED && old.toFile().lastModified() == oldTime;
        JdkWriteFileCall conflict = new JdkWriteFileCall(new LinkedBlockingDeque<>(), 1);
        conflict.putBlock(new FileBlock(false, 0, original.toString(), MODIFIED, 0, 0, null), 0);
        conflict.finishChannel(0);
        try {
            conflict.call();
            throw new AssertionError("A directory cannot replace a file");
        } catch (IOException expected) {
            assert Arrays.equals(Files.readAllBytes(original), new byte[]{9});
        }
    }

    private static void pairingChecks(Path root) throws Exception {
        for (String mode : new String[]{"wrong", "legacy", "bad-offer", "bad-track", "excess"}) {
            try (ServerSocket phone = listener()) {
                char[] code = PIN.toCharArray();
                ConnectionSession session = new ConnectionSession(null, null, LOCAL, root, false, phone.getLocalPort(), 5000);
                session.pairWith(code);
                session.start();
                try (Wire control = new Wire(phone)) {
                    control.hello();
                    if (mode.equals("legacy")) {
                        control.out.writeBoolean(false);
                        control.out.writeInt(300);
                    } else if (mode.equals("wrong")) {
                        control.out.writeBoolean(true);
                        try {
                            SessionAuth.server(control.in, control.out, false, "12345678".toCharArray());
                            throw new AssertionError("Wrong pairing code accepted");
                        } catch (SessionAuth.Rejected expected) { }
                    } else if (mode.equals("bad-track")) {
                        control.offer("wlan0");
                        assert control.in.readBoolean() && control.text().equals("wlan0");
                        try (Wire track = new Wire(phone)) {
                            SessionAuth.verify(track.in, control.auth.track(0, true));
                            track.out.write(new byte[32]);
                            control.out.writeBoolean(true);
                            assert track.in.read() == -1;
                        }
                    } else {
                        control.out.writeBoolean(true);
                        try (SessionAuth ignored = SessionAuth.server(control.in, control.out, false, PIN.toCharArray())) {
                            if (mode.equals("excess")) control.out.writeInt(129);
                            else {
                                control.out.writeInt(1);
                                control.text("wlan0");
                                control.out.writeByte(4);
                                control.out.writeInt(0x7f000001);
                                control.out.writeByte(0);
                                control.out.write(new byte[32]);
                            }
                        }
                    }
                    await(() -> session.done);
                    assert session.failed && !session.connected && !session.history().contains(PIN);
                    assert Arrays.equals(code, new char[8]);
                    assert control.in.read() == -1;
                    phone.setSoTimeout(100);
                    try (Socket unexpected = phone.accept()) {
                        throw new AssertionError("Unexpected fallback " + mode);
                    } catch (SocketTimeoutException expected) { }
                } finally { if (!session.done) session.cancel(); }
            }
        }
        try (ServerSocket forwarded = listener()) {
            FakeAdb adb = new FakeAdb(forwarded.getLocalPort());
            ConnectionSession session = new ConnectionSession(adb, "phone-1", null, root, false, 5740, 5000);
            session.start();
            try {
                try (Wire first = new Wire(forwarded)) {
                    first.hello();
                    first.out.writeBoolean(false);
                    first.out.writeInt(300);
                }
                try (Wire legacy = new Wire(forwarded)) {
                    legacy.hello(300);
                    legacy.out.writeBoolean(true);
                    legacy.out.writeInt(1);
                    legacy.text("USB_ADB");
                    legacy.out.writeByte(4);
                    legacy.out.writeInt(0x7f000001);
                    legacy.out.writeByte(0);
                    assert legacy.in.readBoolean() && legacy.text().equals("USB_ADB");
                    try (Wire track = new Wire(forwarded)) {
                        legacy.out.writeBoolean(true);
                        legacy.finish(root);
                        await(() -> session.connected);
                        legacy.out.writeShort(SHUTDOWN);
                        await(() -> session.done);
                        assert !session.failed && track.in.read() == -1;
                    }
                }
            } finally { if (!session.done) session.cancel(); }
        }
        System.out.println("Pairing, wrong code, bad offer/track, channel bound, LAN downgrade refusal and old USB passed");
    }

    private static void optionalChannels(Path root) throws Exception {
        try {
            new ConnectionSession(null, null, LOCAL, root, false, false);
            throw new AssertionError("No channels selected");
        } catch (IllegalArgumentException expected) { }
        try (ServerSocket phone = listener()) {
            ConnectionSession session = new ConnectionSession(null, null, LOCAL, root, false, phone.getLocalPort(), 5000);
            session.pairWith(PIN.toCharArray());
            session.start();
            try (Wire control = new Wire(phone)) {
                control.hello();
                control.offer("USB_ADB", "wlan0");
                assert !control.in.readBoolean() && control.text().equals("skip:USB_ADB");
                control.out.writeBoolean(true);
                try (Wire lan = control.accept(phone, "wlan0")) {
                    control.finish(root);
                    await(() -> session.connected);
                    assert session.channels.equals("wlan0");
                    control.out.writeShort(SHUTDOWN);
                    await(() -> session.done);
                    assert !session.failed && lan.in.read() == -1;
                }
            } finally { if (!session.done) session.cancel(); }
        }
        for (String scenario : new String[]{"usb-only", "unreachable", "older"}) {
            try (ServerSocket forwarded = listener(); ServerSocket phone = listener()) {
                FakeAdb adb = new FakeAdb(forwarded.getLocalPort());
                boolean useLan = scenario.equals("unreachable");
                ConnectionSession session = new ConnectionSession(adb, "phone-1", null, root, false,
                        phone.getLocalPort(), 5000, 10000, useLan);
                if (useLan) phone.close(); // Real, refused local connection.
                session.start();
                try (Wire control = new Wire(forwarded)) {
                    control.hello();
                    control.offer("USB_ADB", "wlan0");
                    try (Wire usb = control.accept(forwarded, "USB_ADB")) {
                        assert !control.in.readBoolean() && control.text().equals("skip:wlan0");
                        boolean accepts = !scenario.equals("older");
                        control.out.writeBoolean(accepts);
                        if (accepts) {
                            control.finish(root);
                            await(() -> session.connected);
                            assert session.channels.equals("USB_ADB") && session.history().contains("已跳过 wlan0");
                            control.out.writeShort(SHUTDOWN);
                        }
                        await(() -> session.done);
                        assert session.failed != accepts && session.connected == accepts : session.history();
                        assert adb.removed && usb.in.read() == -1;
                        if (!useLan) {
                            phone.setSoTimeout(100);
                            try (Socket unexpected = phone.accept()) {
                                throw new AssertionError("Unchecked LAN track was contacted");
                            } catch (SocketTimeoutException expected) { }
                        }
                    }
                } finally { if (!session.done) session.cancel(); }
            }
        }
    }

    private static void usbDeadline(Path root) throws Exception {
        // A short budget must stop before retrying. A longer one must interrupt an
        // already open handshake rather than starting a fresh 20-second timer.
        for (int waitMs : new int[]{250, 2200}) {
            try (ServerSocket phone = listener()) {
                FakeAdb adb = new FakeAdb(phone.getLocalPort());
                ConnectionSession session = new ConnectionSession(adb, "phone-1", null, root, false,
                        ConnectionSession.PORT, 20000, waitMs);
                session.start();
                try {
                    try (Wire control = new Wire(phone)) { control.hello(); }
                    if (waitMs > 1200) {
                        try (Wire stalled = new Wire(phone)) {
                            stalled.hello();
                            assert stalled.in.read() == -1;
                        }
                    }
                    await(() -> session.done);
                    assert session.failed && !session.connected && session.detail.contains("超时") : session.history();
                    assert adb.launchCount == 1 && adb.removed;
                    phone.setSoTimeout(100);
                    try (Socket unexpected = phone.accept()) {
                        throw new AssertionError("Retried past the USB deadline");
                    } catch (SocketTimeoutException expected) { }
                } finally { if (!session.done) session.cancel(); }
            }
        }
    }

    private static void longNames(Path root) throws Exception {
        try (ServerSocket phone = listener()) {
            ConnectionSession session = new ConnectionSession(null, null, LOCAL, root, false, phone.getLocalPort(), 5000);
            session.pairWith(PIN.toCharArray());
            session.start();
            try (Wire control = new Wire(phone)) {
                control.hello();
                control.offer("wlan0");
                try (Wire track = control.accept(phone, "wlan0")) {
                    control.finish(root);
                    String stem = String.join("", java.util.Collections.nCopies(251, "x"));
                    for (int length : new int[]{251, 252, 255}) {
                        Path dir = Files.createDirectory(root.resolve("length-" + length));
                        Path original = dir.resolve(stem.substring(0, length - 4) + ".txt");
                        Files.write(original, new byte[]{7});
                        control.out.writeShort(REQUEST_RECEIVE);
                        track.block(0, original.toString(), new byte[]{31}, 0);
                        track.out.writeShort(EOF);
                        if (!control.in.readBoolean()) throw new AssertionError(control.text());
                        control.out.writeBoolean(true);
                        Path copy = dir.resolve(stem.substring(0, 247) + " (1).txt");
                        assert Files.readAllBytes(original)[0] == 7;
                        assert Files.readAllBytes(copy)[0] == 31 && !hasPartial(dir);
                    }
                    String prefix = stem.substring(0, 246);
                    Path unicode = root.resolve(prefix + "📁z.txt");
                    Files.write(unicode, new byte[]{8});
                    control.out.writeShort(REQUEST_RECEIVE);
                    track.block(0, unicode.toString(), new byte[]{77}, 0);
                    track.out.writeShort(EOF);
                    if (!control.in.readBoolean()) throw new AssertionError(control.text());
                    control.out.writeBoolean(true);
                    assert Files.readAllBytes(unicode)[0] == 8;
                    assert Files.readAllBytes(root.resolve(prefix + " (1).txt"))[0] == 77;
                    control.out.writeShort(SHUTDOWN);
                    await(() -> session.done);
                    assert !session.failed : session.history();
                }
            } finally { if (!session.done) session.cancel(); }
        }
    }

    private static void desktopWindow(Wire control, ConnectionSession session, Path output) throws Exception {
        control.out.writeShort(LIST_FILES);
        control.text("");
        assert control.in.readInt() == DESKTOP_VERSION;
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == DESKTOP_IDLE;
        assert session.desktop.supported();
        session.desktop.open();
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == REQUEST_ACCESS;
        control.out.writeShort(DESKTOP_WAITING);
        assert control.in.readShort() == DESKTOP_IDLE;
        FilePanel[] ui = new FilePanel[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            ui[0] = new FilePanel(session.desktop, Paths.get("D:\\Downloads\\多轨快传"));
            ui[0].update(session);
            try { DesktopTest.image(ui[0], output, "permission", 738, 492); }
            catch (IOException e) { throw new RuntimeException(e); }
        });
        control.out.writeShort(DESKTOP_SHARED);
        assert control.in.readShort() == LIST_FILES && control.text().isEmpty();
        String[] names = {"旅行照片", "项目文档", "海边日落.jpg", "作品集.pdf", "视频剪辑.mp4", "说明.txt"};
        control.out.writeInt(names.length);
        control.text("/storage/emulated/0/Download/多轨快传");
        control.out.writeInt(Directory.FILE_SYSTEM_UNIX);
        for (int i = 0; i < names.length; i++) {
            control.text(names[i]);
            control.out.writeLong(MODIFIED + i * 3600000);
            control.out.writeLong(new long[]{0, 0, 4211057, 1701408, 118257042, 3206}[i]);
            control.out.writeBoolean(i < 2);
        }
        await(() -> session.desktop.listing() != null && session.desktop.idle());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            FilePanel panel = ui[0];
            panel.update(session);
            assert panel.table.getRowCount() == 6;
            panel.table.setRowSelectionInterval(2, 3);
            try { DesktopTest.image(panel, output, "picker", 738, 492); }
            catch (IOException e) { throw new RuntimeException(e); }
            assert panel.table.getSelectedRowCount() == 2;
        });
        session.desktop.close();
        control.out.writeShort(DESKTOP_SHARED);
        assert control.in.readShort() == RELEASE_ACCESS;
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == DESKTOP_IDLE;
        assert session.desktop.listing() == null;

        // The phone can revoke access between records. Discard the partial
        // result and continue with the same control and data connections.
        session.desktop.open();
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == REQUEST_ACCESS;
        control.out.writeShort(DESKTOP_SHARED);
        assert control.in.readShort() == LIST_FILES && control.text().isEmpty();
        control.out.writeInt(2);
        control.text("/phone");
        control.out.writeInt(Directory.FILE_SYSTEM_UNIX);
        control.text("first.txt");
        control.out.writeLong(MODIFIED);
        control.out.writeLong(3);
        control.out.writeBoolean(false);
        control.text("");
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == DESKTOP_IDLE;
        assert session.desktop.listing() == null && !session.desktop.error().isEmpty();
        session.desktop.open();
        control.out.writeShort(DESKTOP_LOCKED);
        assert control.in.readShort() == REQUEST_ACCESS;
        session.desktop.close();
        control.out.writeShort(DESKTOP_WAITING);
        assert control.in.readShort() == RELEASE_ACCESS;
    }

    private static void browse(Wire control, Path root) throws Exception {
        Files.write(root.resolve("保留.txt"), new byte[]{4,5,6});
        Path outside = root.resolveSibling("must remain.txt");
        Files.write(outside, new byte[]{7,8});
        for (String parent : new String[]{"/", root.getParent().toString(), root.resolve("..").toString()}) {
            control.out.writeShort(LIST_FILES);
            control.text(parent);
            assert control.in.readInt() == -1;
        }
        control.out.writeShort(LIST_FILES);
        control.text(root.toString());
        assert control.in.readInt() == 1;
        assert control.text().equals("保留.txt");
        assert control.text().equals(root.resolve("保留.txt").toString());
        control.in.readLong();
        assert control.in.readLong() == 3 && !control.in.readBoolean();
        for (Path protectedPath : new Path[]{root.resolve("保留.txt"), outside, root}) {
            control.out.writeShort(DELETE_FILE);
            control.text(protectedPath.toString());
            assert !control.in.readBoolean() && Files.exists(protectedPath);
        }
        for (String item : new String[]{"..", "../outside", "资料"}) {
            control.out.writeShort(MKDIR);
            control.text(root.toString());
            control.text(item);
            assert control.in.readBoolean() == item.equals("资料");
        }
        assert Files.isDirectory(root.resolve("资料")) && !Files.exists(root.resolveSibling("outside"));
    }

    private static void transfer(Wire control, Wire usb, Wire wifi, Path root) throws Exception {
        byte[] source = new byte[2 * BLOCK + 379];
        new Random(5740).nextBytes(source);
        String original = root.resolve("保留.txt").toString();
        Path copy = root.resolve("保留 (1).txt");
        Path empty = root.resolve("资料/空 文件📁.txt");
        control.out.writeShort(REQUEST_RECEIVE);
        usb.block(0, original, source, 1);
        // Ensure the slower track must reopen an earlier file after another file was written.
        usb.block(1, empty.toString(), new byte[0], 0);
        await(() -> Files.exists(empty));
        assert !Files.exists(copy) && hasPartial(root);
        wifi.block(0, original, source, 0);
        wifi.block(0, original, source, 2);
        usb.out.writeShort(EOF);
        wifi.out.writeShort(EOF);
        if (!control.in.readBoolean()) throw new AssertionError(control.text());
        control.out.writeBoolean(true);
        assert Arrays.equals(Files.readAllBytes(Paths.get(original)), new byte[]{4,5,6});
        assert Arrays.equals(Files.readAllBytes(copy), source);
        assert !hasPartial(root);
        assert Files.size(empty) == 0;
        assert Files.getLastModifiedTime(copy).toMillis() == MODIFIED;
        control.out.writeShort(REQUEST_SEND);
        control.out.writeInt(2);
        control.text(copy.toString());
        control.text(empty.toString());
        control.text("/sdcard/收件箱");
        control.out.writeInt(Directory.FILE_SYSTEM_UNIX);
        control.text(root.toString());
        byte[] received = new byte[source.length];
        FutureTask<Integer> task = new FutureTask<>(() -> usb.collect(received));
        Thread reader = new Thread(task, "TestUSB");
        reader.start();
        int count = wifi.collect(received) + task.get(5, TimeUnit.SECONDS);
        assert count == 4 && Arrays.equals(received, source);
        control.out.writeBoolean(true);
        if (!control.in.readBoolean()) throw new AssertionError(control.text());
    }

    private static boolean hasPartial(Path root) throws IOException {
        try (DirectoryStream<Path> partial = Files.newDirectoryStream(root, ".hfx-*.part")) {
            return partial.iterator().hasNext();
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= end) throw new AssertionError("Session timed out");
            Thread.sleep(12);
        }
    }

    static ServerSocket listener() throws Exception {
        ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName(LOCAL));
        server.setSoTimeout(6000);
        return server;
    }

    private static void lanAndFailures(Path root) throws Exception {
        try (ServerSocket phone = listener()) {
            int port = phone.getLocalPort();
            for (String scenario : new String[]{"version", "timeout", "buffer", "cancel", "USB_ADB", "receive", "read", "outside", "normal"}) {
                ConnectionSession session = new ConnectionSession(null, null, LOCAL, root, false, port,
                        scenario.equals("timeout") ? 400 : 5000);
                session.pairWith(PIN.toCharArray());
                session.start();
                try (Wire control = new Wire(phone)) {
                    control.hello();
                    switch (scenario) {
                        case "version":
                            control.out.writeBoolean(false);
                            control.out.writeInt(200);
                            await(() -> session.done);
                            assert session.failed && session.detail.contains("200");
                            break;
                        case "timeout":
                            await(() -> session.done);
                            assert session.failed && session.detail.contains("超时");
                            break;
                        case "USB_ADB":
                            control.offer("USB_ADB");
                            assert !control.in.readBoolean() && control.text().equals("USB_ADB");
                            await(() -> session.done);
                            assert session.failed && session.detail.contains("USB_ADB");
                            break;
                        case "cancel":
                            session.cancel();
                            await(() -> session.done);
                            assert !session.failed && !session.connected;
                            break;
                        default:
                            control.offer("wlan0");
                            try (Wire track = control.accept(phone, "wlan0")) {
                                if (scenario.equals("buffer")) {
                                    control.out.writeInt(Integer.MAX_VALUE);
                                    assert !control.in.readBoolean();
                                    await(() -> session.done);
                                    assert session.failed && !session.connected;
                                    break;
                                }
                                control.finish(root);
                                await(() -> session.connected);
                                if (scenario.equals("receive")) {
                                    control.out.writeShort(REQUEST_RECEIVE);
                                    await(() -> session.transferring);
                                    session.cancel();
                                } else if (scenario.equals("read")) {
                                    control.out.writeShort(REQUEST_SEND);
                                    control.out.writeInt(1);
                                    control.text(root.resolveSibling("must remain.txt").toString());
                                } else if (scenario.equals("outside")) {
                                    control.out.writeShort(REQUEST_RECEIVE);
                                    Path external = root.resolveSibling("must remain.txt");
                                    track.block(1, external.toString(), new byte[]{1, 2, 3}, 0);
                                    track.out.writeShort(EOF);
                                    assert !control.in.readBoolean();
                                    assert !control.text().isEmpty();
                                    assert Arrays.equals(new byte[]{7, 8}, Files.readAllBytes(external));
                                } else {
                                    control.out.writeShort(SHUTDOWN);
                                }
                                await(() -> session.done);
                                assert session.failed == (scenario.equals("outside") || scenario.equals("read")) : session.history();
                                assert track.in.read() == -1;
                            }
                    }
                } catch (Throwable failure) {
                    System.err.println(scenario + "\n" + session.history());
                    throw failure;
                } finally {
                    if (!session.done) session.cancel();
                }
            }
        }
    }

    private static void badTransfers(Path root) throws Exception {
        try (ServerSocket phone = listener()) {
            for (String scenario : new String[]{"selection", "source", "incomplete", "duplicate", "changed", "short", "remote",
                    "lost", "disk", "exact"}) {
                ConnectionSession session = new ConnectionSession(null, null, LOCAL, root, false, phone.getLocalPort(), 5000);
                session.pairWith(PIN.toCharArray());
                session.start();
                try (Wire control = new Wire(phone)) {
                    control.hello();
                    control.offer("wlan0");
                    try (Wire track = control.accept(phone, "wlan0")) {
                        control.finish(root);
                        await(() -> session.connected);
                        String path = root.resolve(scenario + ".bin").toString();
                        if (scenario.equals("selection")) {
                            // The user selected a file outside the share. Move it between
                            // the local check and the phone accepting the request.
                            Path privateDir = Files.createDirectories(root.resolveSibling("private-folder")).toRealPath();
                            Path picked = Files.write(privateDir.resolve("move-me.dat"), new byte[]{1, 2});
                            control.out.writeShort(DESKTOP_LOCKED);
                            assert control.in.readShort() == DESKTOP_IDLE;
                            session.desktop.open();
                            control.out.writeShort(DESKTOP_LOCKED);
                            assert control.in.readShort() == REQUEST_ACCESS;
                            control.out.writeShort(DESKTOP_SHARED);
                            assert control.in.readShort() == LIST_FILES && control.text().isEmpty();
                            control.out.writeInt(0);
                            control.text("/phone");
                            control.out.writeInt(Directory.FILE_SYSTEM_UNIX);
                            await(() -> session.desktop.listing() != null && session.desktop.idle());
                            // File -> folder during confirmation. A changed item cancels
                            // the whole selection before any request reaches the phone.
                            Upload before = new Upload(new File[]{picked.toFile()});
                            assert before.folderCount() == 0;
                            Path backup = Files.move(picked, privateDir.resolve("backup"));
                            Files.createDirectory(picked);
                            Files.write(picked.resolve("unselected"), new byte[]{9});
                            assert session.desktop.submitUpload(session.desktop.listing(), before);
                            control.out.writeShort(DESKTOP_SHARED);
                            assert control.in.readShort() == DESKTOP_IDLE;
                            await(() -> session.desktop.idle() && !session.desktop.error().isEmpty());
                            // Folder -> file after submission must be rejected too.
                            Upload folder = new Upload(new File[]{picked.toFile()});
                            assert folder.folderCount() == 1;
                            assert session.desktop.submitUpload(session.desktop.listing(), folder);
                            Files.move(picked, privateDir.resolve("archived-folder"));
                            Files.move(backup, picked);
                            control.out.writeShort(DESKTOP_SHARED);
                            assert control.in.readShort() == DESKTOP_IDLE;
                            await(() -> session.desktop.idle() && !session.desktop.error().isEmpty());
                            assert session.desktop.upload(session.desktop.listing(), new File[]{picked.toFile()});
                            control.out.writeShort(DESKTOP_SHARED);
                            assert control.in.readShort() == REQUEST_RECEIVE && control.text().equals("/phone");
                            Files.move(picked, picked.resolveSibling("moved.dat"), StandardCopyOption.REPLACE_EXISTING);
                            control.out.writeBoolean(true);
                            assert track.in.readShort() == END_OF_READ_ERROR;
                            control.out.writeBoolean(true);
                            assert !control.in.readBoolean();
                            String error = control.text();
                            assert !error.isEmpty() && !error.contains("private-folder") && !error.contains("move-me.dat");
                            await(() -> session.history().contains(picked.toString()));
                            control.out.writeShort(SHUTDOWN);
                        } else if (scenario.equals("source")) {
                            control.out.writeShort(REQUEST_SEND);
                            control.out.writeInt(1);
                            control.text(path);
                            control.text("/sdcard/收件箱");
                            control.out.writeInt(Directory.FILE_SYSTEM_UNIX);
                            control.text(root.toString());
                            assert track.in.readShort() == END_OF_READ_ERROR;
                            control.out.writeBoolean(true);
                            assert !control.in.readBoolean() && control.text().contains("source.bin");
                            await(() -> session.failed);
                            control.out.writeShort(SHUTDOWN);
                        } else {
                            control.out.writeShort(REQUEST_RECEIVE);
                            byte[] data = new byte[scenario.equals("exact") ? BLOCK : BLOCK + 2];
                            data[0] = 45;
                            if (scenario.equals("lost")) {
                                track.block(0, path, data, 0);
                                track.socket.shutdownOutput();
                            } else if (scenario.equals("disk")) {
                                // The parent is a regular file. This really is a storage error.
                                Path occupied = Files.write(root.resolve("not-a-directory"), new byte[]{5});
                                track.block(0, occupied.resolve("child").toString(), new byte[]{7}, 0);
                                track.out.writeShort(EOF);
                            } else if (scenario.equals("short")) {
                                track.out.writeShort(FILE);
                                track.out.writeInt(0);
                                track.text(path);
                                track.out.writeLong(MODIFIED);
                                track.out.writeLong(42L);
                                track.out.writeInt(0);
                                track.out.writeInt(3);
                            } else {
                                track.block(0, path, data, scenario.equals("exact") ? 0 : 1);
                                if (scenario.equals("duplicate")) track.block(0, path, data, 1);
                                if (scenario.equals("changed")) track.block(0, path + "x", new byte[0], 0);
                                track.out.writeShort(scenario.equals("remote") ? END_OF_READ_ERROR : EOF);
                            }
                            if (scenario.equals("exact")) {
                                assert control.in.readBoolean();
                                control.out.writeBoolean(true);
                                assert Arrays.equals(data, Files.readAllBytes(Paths.get(path)));
                                await(() -> session.title.equals("接收完成"));
                                control.out.writeShort(SHUTDOWN);
                            } else if (scenario.equals("remote")) {
                                assert control.in.readBoolean();
                                control.out.writeBoolean(false);
                                control.text("phone read error");
                                await(() -> session.failed);
                                assert session.detail.equals("phone read error");
                                control.out.writeShort(SHUTDOWN);
                            } else {
                                assert !control.in.readBoolean();
                                String reason = control.text();
                                if (scenario.equals("lost")) assert reason.contains("EOFException") : reason;
                                else if (!scenario.equals("disk")) assert reason.contains("分块") : reason;
                            }
                        }
                        await(() -> session.done);
                        if (scenario.equals("lost")) {
                            assert session.detail.contains("传输中断") && !session.history().contains("写入文件失败");
                        }
                        if (scenario.equals("disk")) assert session.detail.contains("写入文件失败") : session.history();
                        if (scenario.equals("selection") || scenario.equals("source") || scenario.equals("remote")) {
                            assert !session.failed && session.title.equals("手机已断开连接") : session.history();
                            assert session.history().contains("读取文件失败") : session.history();
                        } else assert session.failed != scenario.equals("exact") : scenario;
                        if (!scenario.equals("exact")) {
                            assert !session.history().contains("完成");
                            assert !Files.exists(Paths.get(path));
                        }
                    }
                } catch (Throwable failure) {
                    System.err.println(scenario + " " + session.history());
                    throw failure;
                } finally { if (!session.done) session.cancel(); }
            }
        }
    }

    private static final class FakeAdb extends Adb {
        private final int local;
        volatile int launchCount;
        volatile boolean removed;

        FakeAdb(int local) { this.local = local; }
        @Override public int forward(String id, int remote) {
            assert id.equals("phone-1") && remote != local;
            return local;
        }
        @Override public void launch(String id) { launchCount++; }
        @Override public void removeForward(String id, int local, int remote) {
            assert this.local == local && id.equals("phone-1");
            removed = true;
        }
    }

    static final class Wire implements Closeable {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;

        Wire(ServerSocket server) throws IOException {
            socket = server.accept();
            socket.setSoTimeout(5000);
            socket.setTcpNoDelay(true);
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());
        }

        private SessionAuth auth;
        private String[] offered;
        void hello() throws IOException { hello(SessionAuth.VERSION); }
        void hello(int version) throws IOException {
            byte[] header = new byte[4];
            in.readFully(header);
            assert new String(header, StandardCharsets.UTF_8).equals("HFXC");
            assert in.readInt() == version;
        }

        void text(String value) throws IOException {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            out.writeShort(bytes.length);
            out.write(bytes);
        }

        String text() throws IOException {
            byte[] bytes = new byte[in.readUnsignedShort()];
            in.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        void offer(String... names) throws IOException {
            out.writeBoolean(true);
            auth = SessionAuth.server(in, out, true, PIN.toCharArray());
            offered = names;
            out.writeInt(names.length);
            for (int i = 0; i < names.length; i++) {
                String name = names[i];
                text(name);
                out.writeByte(4);
                out.write(InetAddress.getByName(LOCAL).getAddress());
                if (name.equals("wlan0")) {
                    out.writeByte(4);
                    out.write(InetAddress.getByName(LOCAL).getAddress());
                } else out.writeByte(0);
                InetAddress local = InetAddress.getByName(LOCAL);
                out.write(auth.offer(names.length, i, new ServerNetInterface(name, local,
                        name.equals("wlan0") ? local : null)));
            }
        }

        Wire accept(ServerSocket server, String expected) throws IOException {
            assert in.readBoolean() && text().equals(expected);
            Wire track = new Wire(server);
            int i = Arrays.asList(offered).indexOf(expected);
            SessionAuth.verify(track.in, auth.track(i, true));
            track.out.write(auth.track(i, false));
            out.writeBoolean(true);
            return track;
        }

        void finish(Path root) throws IOException {
            out.writeInt(6);
            assert in.readBoolean();
            out.writeBoolean(true);
            assert in.readInt() == Directory.getCurrentFileSystem();
            assert text().equals(root.toString());
        }

        void block(int fileId, String name, byte[] source, int index) throws IOException {
            out.writeShort(FILE);
            out.writeInt(fileId);
            text(name);
            out.writeLong(MODIFIED);
            out.writeLong(source.length);
            out.writeInt(index);
            int length = Math.min(BLOCK, source.length - index * BLOCK);
            out.writeInt(length);
            out.write(source, index * BLOCK, length);
        }

        int collect(byte[] result) throws IOException {
            int count = 0;
            while (true) {
                short header = in.readShort();
                if (header == EOF) return count;
                assert header == FILE : header;
                int id = in.readInt();
                String path = text();
                assert path.equals(id == 0 ? "/sdcard/收件箱/保留 (1).txt" : "/sdcard/收件箱/资料/空 文件📁.txt") : path;
                assert in.readLong() == MODIFIED;
                assert in.readLong() == (id == 0 ? result.length : 0);
                int index = in.readInt();
                int length = in.readInt();
                if (id == 1) assert length == 0;
                in.readFully(result, index * BLOCK, length);
                count++;
            }
        }

        @Override public void close() throws IOException {
            if (auth != null) auth.close();
            socket.close();
        }
    }
}
