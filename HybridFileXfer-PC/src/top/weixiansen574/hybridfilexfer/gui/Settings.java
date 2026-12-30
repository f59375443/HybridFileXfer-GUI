package top.weixiansen574.hybridfilexfer.gui;

import java.io.*;
import java.nio.file.*;
import java.util.Properties;

/** Remember only successful connection choices, never serials, filenames or transfer history. */
final class Settings {
    private final Path file;
    final Path defaultFolder;
    Path folder;
    String address = "";
    boolean usb = true;

    Settings(Path home) {
        file = home.resolve(".hybridfilexfer/desktop.properties");
        Path downloads = home.resolve("Downloads");
        defaultFolder = (Files.isDirectory(downloads) ? downloads : home).resolve("多轨快传");
        folder = defaultFolder;
        Properties saved = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            saved.load(input);
            String ip = saved.getProperty("ip", "");
            if (ConnectionSession.validIp(ip)) address = ip;
            Path path = Paths.get(saved.getProperty("directory", ""));
            if (path.isAbsolute() && path.getParent() != null) folder = path;
            usb = !"lan".equals(saved.getProperty("mode"));
        } catch (IOException | IllegalArgumentException ignored) {
            // No settings yet, or a stale file. A missing custom directory is not silently recreated.
        }
    }

    void save() throws IOException {
        Properties data = new Properties();
        data.setProperty("mode", usb ? "usb" : "lan");
        data.setProperty("ip", address);
        data.setProperty("directory", folder.toString());
        Files.createDirectories(file.getParent());
        try (OutputStream out = Files.newOutputStream(file)) {
            data.store(out, "HybridFileXfer desktop");
        }
    }
}
