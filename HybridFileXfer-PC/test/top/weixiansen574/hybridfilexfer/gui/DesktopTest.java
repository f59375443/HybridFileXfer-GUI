package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.Adb;
import top.weixiansen574.hybridfilexfer.AdbTest;
import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.Directory;
import top.weixiansen574.hybridfilexfer.jdkcore.SharedFolder;
import top.weixiansen574.nio.DataByteChannel;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;

public final class DesktopTest {
    public static void main(String[] args) throws Exception {
        Path output = Paths.get(args[0]).toAbsolutePath();
        if (!DesktopTest.class.desiredAssertionStatus()) throw new AssertionError("Run with -ea");
        AdbTest.verify();
        devicesAndSettings(output);
        sharedDirectory(output);
        relativePaths(output);
        partialWrites();
        System.out.println("ADB, IP, saved preferences, short writes and speed tests passed");
        SwingUtilities.invokeAndWait(DesktopApp::style);
        ProtocolTest.run(output);
        SwingUtilities.invokeAndWait(() -> {
            try { render(output); } catch (IOException e) { throw new RuntimeException(e); }
        });
        System.out.println("Offscreen UI renders passed");
    }

    private static void devicesAndSettings(Path output) throws IOException {
        List<Adb.Device> phones = Adb.parseDevices("* daemon started successfully\r\nList of devices attached\r\n" +
                "A1 device product:x model:Pixel_9 transport_id:1\r\nB2\tunauthorized\r\nC3 offline\n");
        assert phones.size() == 3 && phones.get(0).model.equals("Pixel 9");
        assert phones.get(0).ready() && !phones.get(1).ready() && !phones.get(2).ready();
        assert DesktopPanel.chooseDevice(phones, null) == 0;
        assert DesktopPanel.chooseDevice(phones, "B2") == 0;
        phones.add(phones.get(0));
        assert DesktopPanel.chooseDevice(phones, null) == -1;
        phones = Adb.parseDevices("List of devices attached\nemulator-5554 device\n192.168.1.1:5555 device\n");
        assert DesktopPanel.chooseDevice(phones, null) == -1;
        assert DesktopPanel.chooseDevice(phones, "emulator-5554") == 0;
        assert DesktopPanel.chooseDevice(phones.subList(1,2), null) == -1;
        for (String valid : new String[]{"192.168.10.2", "10.0.0.1", "fd00::2", "127.0.0.1"}) {
            assert ConnectionSession.validIp(valid) : valid;
        }
        for (String invalid : new String[]{"", "123", "192.168.01.2", "192.168.0.257", "host", "1.2.3.4:5740",
                "1..3.4", "0.0.0.0", "224.1.1.1", "::", "abc:def", "file://phone"}) {
            assert !ConnectionSession.validIp(invalid) : invalid;
        }
        Path home = output.resolve("test settings");
        Settings settings = new Settings(home);
        assert !Files.exists(settings.defaultFolder);
        settings.folder = home.resolve("中文 目录");
        settings.address = "192.168.5.100";
        settings.save();
        Path preferences = home.resolve(".hybridfilexfer/desktop.properties");
        assert !new String(Files.readAllBytes(preferences), "ISO-8859-1").contains("mode=");
        Files.write(preferences, "mode=lan\n".getBytes("US-ASCII"), StandardOpenOption.APPEND);
        Settings reload = new Settings(home);
        assert reload.folder.equals(settings.folder) && reload.address.equals(settings.address);
        assert Utils.averageSpeed(1, 0).equals("—") && Utils.averageSpeed(1, 10).equals("100B/s");
    }

    private static void sharedDirectory(Path output) throws IOException {
        try {
            new SharedFolder(output.getRoot());
            throw new AssertionError("Drive root was accepted");
        } catch (IOException expected) { }
        Path target = Files.createDirectories(output.resolve("link-target"));
        Path link = output.resolve("linked-root");
        try {
            if (!Files.exists(link, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            System.out.println("Directory link test skipped, OS denied link creation: " + e);
            return;
        }
        try {
            new SharedFolder(link);
            throw new AssertionError("Directory link was accepted as the share");
        } catch (IOException expected) { }
        System.out.println("Drive root and directory link excluded");
    }

    private static void relativePaths(Path output) {
        Directory destination = new Directory("/phone", Directory.FILE_SYSTEM_UNIX);
        Path root = output.resolve("MyShare");
        Path file = root.resolve("资料/Report.txt");
        if (Directory.getCurrentFileSystem() == Directory.FILE_SYSTEM_WINDOWS) {
            String original = root.toString();
            for (String jump : new String[]{original, original.toLowerCase(java.util.Locale.ROOT),
                    original.replace('\\', '/'), original + "\\\\", original.replace("\\MyShare", "\\\\MyShare")}) {
                Directory current = new Directory(jump, Directory.FILE_SYSTEM_WINDOWS);
                assert current.generateTransferPath(file.toString(), destination).equals("/phone/资料/Report.txt");
            }
        }
        Directory current = new Directory(root.toString(), Directory.getCurrentFileSystem());
        Directory windows = new Directory("D:\\Share", Directory.FILE_SYSTEM_WINDOWS);
        assert current.generateTransferPath(root.resolve("文件夹./备忘录.").toString(), windows)
                .equals("D:\\Share\\文件夹_\\备忘录_");
        assert current.generateTransferPath(root.resolve("文件夹./.nomedia").toString(), destination)
                .equals("/phone/文件夹./.nomedia");
        try {
            current.generateTransferPath(root.resolveSibling("MyShare-other/file").toString(), destination);
            throw new AssertionError("A sibling path was sent as a relative path");
        } catch (IllegalArgumentException expected) { }
    }

    private static void partialWrites() throws IOException {
        ByteBuffer data = ByteBuffer.allocate(300);
        DataByteChannel channel = new DataByteChannel(new ByteChannel() {
            public boolean isOpen() { return true; }
            public void close() { }
            public int write(ByteBuffer src) { data.put(src.get()); return 1; }
            public int read(ByteBuffer dst) { dst.put(data.get()); return 1; }
        });
        channel.writeShort(123);
        channel.writeInt(123456);
        channel.writeLong(Long.MAX_VALUE);
        channel.writeUTF("往返📁");
        channel.writeFully(ByteBuffer.wrap(new byte[]{1, 2, 3}));
        data.flip();
        assert channel.readShort() == 123 && channel.readInt() == 123456 && channel.readLong() == Long.MAX_VALUE;
        assert channel.readUTF().equals("往返📁");
        assert channel.readByte() == 1 && channel.readByte() == 2 && channel.readByte() == 3 && !data.hasRemaining();
    }

    private static void render(Path output) throws IOException {
        DesktopPanel panel = new DesktopPanel();
        panel.setFolder("D:\\Downloads\\多轨快传");
        assert panel.usb.isSelected() && panel.lan.isSelected();
        assert !panel.action.isEnabled() && !panel.ip.isEnabled();
        panel.showTarget(false, false);
        assert panel.ip.isVisible() && !panel.usesUsb() && !panel.action.isEnabled();
        panel.ip.setText("192.168.1.23");
        for (String invalid : new String[]{"", "123", "123456789", "1234abcd"}) {
            panel.pin.setText(invalid);
            panel.showTarget(false, true);
            assert !panel.action.isEnabled();
        }
        panel.pin.setText("01234567");
        panel.showTarget(false, true);
        assert panel.action.isEnabled() && panel.ip.isVisible() && panel.hint.getText().contains("ADB");
        panel.showTarget(false, false);
        image(panel, output, "both-lan", 874, 548);
        panel.phones.addItem(Adb.parseDevices("List of devices attached\nXYZ12345\tdevice model:Pixel_9").get(0));
        panel.showTarget(false, false);
        assert panel.usesUsb() && panel.action.isEnabled() && !panel.ip.isVisible();
        image(panel, output, "both", 874, 548);
        panel.lan.setSelected(false);
        panel.chooseChannels();
        panel.showTarget(false, false);
        assert panel.action.isEnabled() && panel.usesUsb();
        image(panel, output, "usb", 874, 548);
        panel.lock(true);
        panel.status("连接中", Artwork.BLUE);
        panel.button("取消连接", false);
        panel.showProgress(false, false, "等待手机启动服务", "手机选通道，点“启动服务器并等待连接”。授权后若未自动启动，请再点一次。", "", "", "");
        image(panel, output, "waiting", 790, 516);
        panel.lock(false);
        panel.usb.setSelected(false);
        panel.chooseChannels();
        panel.showTarget(false, false);
        assert !panel.action.isEnabled() && !panel.ip.isEnabled() && !panel.phones.isEnabled();
        panel.lan.setSelected(true);
        panel.chooseChannels();
        panel.showTarget(false, false);
        assert !panel.usesUsb() && panel.ip.isEnabled() && panel.action.isEnabled();
        image(panel, output, "lan", 790, 516);
        panel.usb.setSelected(true);
        panel.chooseChannels();
        panel.showTarget(false, false);
        panel.lock(true);
        panel.hint.setText("点击“选择文件”，在手机上允许本次共享。");
        panel.files.setVisible(true);
        panel.status("已连接", Artwork.MINT);
        panel.button("断开连接", false);
        panel.showProgress(true, false, "已连接", "在电脑点“选择文件”即可收发，也可以在手机点“传输文件”。",
                "USB_ADB  +  wlan0", "", "");
        image(panel, output, "connected", 874, 548);
        panel.status("传输中", Artwork.MINT);
        panel.button("断开连接", false);
        panel.showProgress(true, false, "正在传输", "手机 → 电脑", "USB_ADB  +  wlan0",
                "48.90 MB/s", "D:\\Downloads\\多轨快传\\旅行照片.jpg");
        image(panel, output, "live", 874, 548);
        ImageIO.write(Artwork.logo(256), "png", output.resolve("icon.png").toFile());
    }

    static void image(JPanel panel, Path output, String name, int width, int height) throws IOException {
        panel.setSize(width, height);
        layout(panel);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        panel.paint(g);
        g.dispose();
        ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) if (child instanceof Container) layout((Container) child);
    }
}
