package top.weixiansen574.hybridfilexfer.gui;

import com.formdev.flatlaf.FlatLightLaf;
import top.weixiansen574.hybridfilexfer.Adb;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static top.weixiansen574.hybridfilexfer.gui.Artwork.*;
import static top.weixiansen574.hybridfilexfer.gui.DesktopPanel.DANGER;

public final class DesktopApp {
    final JFrame window = new JFrame("多轨快传");
    final DesktopPanel view = new DesktopPanel();
    private final Settings settings;
    private final Adb adb;
    private final Timer discovery = new Timer(3000, e -> scan());
    private final Timer updates = new Timer(180, e -> update());
    private ConnectionSession session;
    private JDialog fileWindow;
    private FilePanel filePanel;
    private boolean scanning, changing, closing, stopping, saved;
    private boolean disposed;
    private String deviceSnapshot = null;
    private String lastScanError = null;
    private String saveError;
    private Path directory;

    DesktopApp(Settings settings, Adb adb) {
        this.settings = settings;
        this.adb = adb;
        directory = settings.folder;
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            style();
            DesktopApp app = new DesktopApp(new Settings(Paths.get(System.getProperty("user.home"))), new Adb());
            app.prepare();
            app.window.setVisible(true);
        });
    }

    /** Verify native window initialization without displaying it or querying connected phones. */
    public static void check() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            style();
            JFrame frame = new JFrame();
            try {
                frame.setContentPane(new DesktopPanel());
                frame.pack();
                if (frame.getWidth() < 1) throw new IllegalStateException("Window initialization failed");
            } finally {
                frame.dispose();
            }
        });
    }

    static void style() {
        // Stick to Swing so a read-only or restricted temporary directory is sufficient.
        System.setProperty("flatlaf.useNativeLibrary", "false");
        FlatLightLaf.setup();
        UIManager.put("defaultFont", DesktopPanel.BASE);
        UIManager.put("Component.arc", 11);
        UIManager.put("Button.arc", 11);
        UIManager.put("TextComponent.arc", 11);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Component.focusColor", BLUE);
        UIManager.put("Component.borderColor", new Color(0xD1DAE9));
        UIManager.put("Button.background", Color.WHITE);
        UIManager.put("Button.foreground", INK);
        UIManager.put("Button.default.background", BLUE);
        UIManager.put("Button.default.foreground", Color.WHITE);
        UIManager.put("Button.disabledBackground", new Color(0xE2E9F5));
        UIManager.put("Button.disabledText", new Color(0x64748D));
        UIManager.put("TextField.margin", new Insets(5, 10, 5, 10));
        UIManager.put("ComboBox.padding", new Insets(5, 10, 5, 8));
        UIManager.put("Component.hideMnemonics", false);
    }

    void prepare() {
        window.setIconImages(Arrays.asList(logo(16), logo(32), logo(64), logo(128)));
        window.setContentPane(view);
        window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (busy()) stop(true);
                else dispose();
            }
        });
        view.setFolder(directory.toString());
        view.ip.setText(settings.address);
        view.usb.addActionListener(e -> channelsChanged());
        view.lan.addActionListener(e -> channelsChanged());
        view.change.addActionListener(e -> selectDirectory());
        view.open.addActionListener(e -> openDirectory());
        view.refresh.addActionListener(e -> scan());
        view.history.addActionListener(e -> history());
        view.files.addActionListener(e -> chooseFiles());
        view.phones.addActionListener(e -> {
            if (!changing) updateTarget();
        });
        view.ip.getDocument().addDocumentListener(new DocumentListener() {
            private void changed() {
                if (view.pin.getDocument().getLength() > 0) view.pin.setText("");
                updateTarget();
            }
            @Override public void insertUpdate(DocumentEvent e) { changed(); }
            @Override public void removeUpdate(DocumentEvent e) { changed(); }
            @Override public void changedUpdate(DocumentEvent e) { changed(); }
        });
        view.pin.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { updateTarget(); }
            @Override public void removeUpdate(DocumentEvent e) { updateTarget(); }
            @Override public void changedUpdate(DocumentEvent e) { updateTarget(); }
        });
        view.action.addActionListener(e -> {
            if (busy()) stop(false);
            else connect();
        });
        window.getRootPane().setDefaultButton(view.action);
        window.pack();
        window.setMinimumSize(new Dimension(802, 555));
        window.setLocationRelativeTo(null);
        channelsChanged();
    }

    private void channelsChanged() {
        view.chooseChannels();
        updateTarget();
        if (view.usb.isSelected()) {
            scan();
            discovery.start();
        } else {
            discovery.stop();
            if (view.lan.isSelected()) view.ip.requestFocusInWindow();
        }
    }

    private void updateTarget() {
        if (busy() || disposed) return;
        if (view.usesUsb() && view.pin.getDocument().getLength() > 0) view.pin.setText("");
        view.showTarget(deviceSnapshot == null && lastScanError == null, lastScanError != null);
    }

    private boolean busy() { return updates.isRunning(); }

    private void scan() {
        if (disposed || scanning || busy() || !view.usb.isSelected() || view.phones.isPopupVisible()) return;
        scanning = true;
        view.refresh.setEnabled(false);
        new SwingWorker<List<Adb.Device>, Void>() {
            @Override protected List<Adb.Device> doInBackground() throws Exception { return adb.devices(); }
            @Override protected void done() {
                scanning = false;
                if (disposed || busy()) return;
                view.refresh.setEnabled(true);
                if (!view.usb.isSelected() || view.phones.isPopupVisible()) return;
                try {
                    List<Adb.Device> list = get();
                    String snapshot = list.toString();
                    lastScanError = null;
                    if (!snapshot.equals(deviceSnapshot)) {
                        Adb.Device old = (Adb.Device) view.phones.getSelectedItem();
                        int choice = DesktopPanel.chooseDevice(list, old != null && old.ready() ? old.serial : null);
                        changing = true;
                        view.phones.setModel(new DefaultComboBoxModel<>(list.toArray(new Adb.Device[0])));
                        view.phones.setSelectedIndex(choice);
                        changing = false;
                        deviceSnapshot = snapshot;
                    }
                    updateTarget();
                } catch (ExecutionException | InterruptedException e) {
                    lastScanError = String.valueOf(e.getCause() == null ? e : e.getCause());
                    deviceSnapshot = null;
                    view.phones.removeAllItems();
                    updateTarget();
                }
            }
        }.execute();
    }

    private void connect() {
        if (!view.action.isEnabled() || (!view.usb.isSelected() && !view.lan.isSelected())) return;
        boolean usb = view.usesUsb();
        Adb.Device device = (Adb.Device) view.phones.getSelectedItem();
        String ip = view.ip.getText().trim();
        if (usb ? device == null || !device.ready() : !ConnectionSession.validIp(ip) || !view.hasPin()) return;
        discovery.stop();
        saved = stopping = false;
        saveError = null;
        view.lock(true);
        view.button("取消连接", false);
        view.status("连接中", BLUE);
        session = new ConnectionSession(adb, usb ? device.serial : null, ip, directory,
                directory.equals(settings.defaultFolder), view.lan.isSelected());
        if (!usb) session.pairWith(view.pin.getPassword());
        updates.start();
        view.pin.setText("");
        update();
        session.start();
    }

    private void update() {
        boolean done = session.done;
        boolean live = session.connected && !done;
        boolean active = session.transferring && live;
        if (session.connected && !saved) {
            saved = true;
            settings.folder = directory;
            if (!view.usesUsb()) settings.address = view.ip.getText().trim();
            try { settings.save(); }
            catch (IOException e) { saveError = "偏好设置保存失败，" + e.getMessage(); }
            view.hint.setText("若要在电脑选择文件，请将两端更新至新版。");
            view.button("断开连接", false);
        }
        boolean picker = live && session.desktop != null && session.desktop.supported();
        if (picker != view.files.isVisible()) {
            view.files.setVisible(picker);
            window.getRootPane().setDefaultButton(picker ? view.files : view.action);
            if (picker) view.hint.setText("点击“选择文件”，在手机上允许本次共享。");
        }
        view.files.setEnabled(!stopping && (!active || fileWindow != null));
        if (fileWindow != null) {
            if (done || stopping) closeFiles();
            else filePanel.update(session);
        }
        if (!stopping || done) {
            String detail = picker && "已连接".equals(session.title)
                    ? "在电脑点“选择文件”即可收发，也可以在手机点“传输文件”。" : session.detail;
            view.showProgress(live, session.failed, session.title, detail,
                    live ? session.channels : "", active ? session.speed : "", active ? session.file : "");
            if (live) view.status(active ? "传输中" : "已连接", MINT);
        }
        if (done) {
            updates.stop();
            if (closing) { dispose(); return; }
            view.lock(false);
            view.status(session.failed ? "连接异常" : "未连接", session.failed ? DANGER : DesktopPanel.QUIET);
            view.button(session.failed ? "重新连接" : "连接手机", true);
            updateTarget();
            if (view.usb.isSelected()) {
                scan();
                discovery.start();
            }
        }
    }

    private void chooseFiles() {
        if (fileWindow != null) {
            fileWindow.toFront();
            return;
        }
        if (stopping || session == null || session.done || session.transferring
                || session.desktop == null || !session.desktop.supported()) return;
        fileWindow = new JDialog(window, "选择文件 · 多轨快传", false);
        fileWindow.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        fileWindow.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (!session.desktop.idle() || session.transferring) {
                    JOptionPane.showMessageDialog(fileWindow, "请等当前操作完成。要中止传输，可在主窗口断开连接。");
                    return;
                }
                closeFiles();
            }
        });
        session.desktop.open();
        filePanel = new FilePanel(session.desktop, directory);
        filePanel.update(session);
        fileWindow.setContentPane(filePanel);
        fileWindow.setMinimumSize(new Dimension(620, 425));
        fileWindow.pack();
        fileWindow.setLocationRelativeTo(window);
        fileWindow.setVisible(true);
    }

    private void closeFiles() {
        session.desktop.close();
        fileWindow.dispose();
        fileWindow = null;
        filePanel = null;
    }

    private void stop(boolean closeWindow) {
        if (stopping) { closing |= closeWindow; return; }
        if (session.transferring) {
            int answer = JOptionPane.showOptionDialog(window, "正在传输文件，断开后可能留下未传完的文件。\n电脑端的未完成文件以 .part 结尾。",
                    "中断传输", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null,
                    new Object[]{"继续传输", "断开连接"}, "继续传输");
            if (answer != 1) return;
            // While the modal dialog was open, the phone may already have disconnected.
            if (!busy()) {
                if (closeWindow) dispose();
                return;
            }
        }
        closing = closeWindow;
        stopping = true;
        session.cancel();
        view.action.setEnabled(false);
        view.status("正在断开", MUTED);
        view.button("正在断开…", false);
    }

    private void selectDirectory() {
        JFileChooser picker = new JFileChooser(directory.toFile());
        picker.setDialogTitle("选择手机可以访问的文件夹");
        picker.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        picker.setAcceptAllFileFilterUsed(false);
        if (picker.showDialog(window, "选择文件夹") == JFileChooser.APPROVE_OPTION) {
            Path selected = picker.getSelectedFile().toPath().toAbsolutePath().normalize();
            if (selected.getParent() == null) {
                JOptionPane.showMessageDialog(window, "请选择具体文件夹，不能共享整个磁盘。");
                return;
            }
            directory = selected;
            view.setFolder(directory.toString());
        }
    }

    private void openDirectory() {
        try {
            if (directory.equals(settings.defaultFolder)) Files.createDirectories(directory);
            if (!Files.isDirectory(directory)) throw new IOException("目录不存在");
            Desktop.getDesktop().open(directory.toFile());
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException e) {
            JOptionPane.showMessageDialog(window, "打开失败，请重新选择文件夹。", "共享文件夹", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void history() {
        String log = session == null ? "" : session.history();
        if (lastScanError != null) log += "\n" + lastScanError;
        if (saveError != null) log += "\n" + saveError;
        if (log.trim().isEmpty()) log = "还没有连接记录。这里只显示最近一次连接，退出后自动清空。";
        JTextArea text = new JTextArea(log.trim(), 13, 43);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setMargin(new Insets(10, 10, 10, 10));
        text.setCaretPosition(text.getDocument().getLength());
        JOptionPane.showMessageDialog(window, new JScrollPane(text), "连接记录", JOptionPane.PLAIN_MESSAGE);
    }

    void dispose() {
        if (disposed) return;
        disposed = true;
        discovery.stop();
        updates.stop();
        window.dispose();
        // A final device scan may still be running. Do not block Swing, but keep
        // the launcher alive until the owned ADB process has released its files.
        Thread cleanup = new Thread(adb::close, "adb-cleanup");
        cleanup.setDaemon(false);
        cleanup.start();
    }
}
