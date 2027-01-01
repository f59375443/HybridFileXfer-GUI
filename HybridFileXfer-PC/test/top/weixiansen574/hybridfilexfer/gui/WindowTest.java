package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.Adb;
import top.weixiansen574.hybridfilexfer.gui.ProtocolTest.Wire;

import javax.swing.SwingUtilities;
import java.awt.event.WindowEvent;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static top.weixiansen574.hybridfilexfer.core.ControllerIdentifiers.SHUTDOWN;

/** Exercise the real EDT, listeners and scan timers without showing a window or invoking adb. */
public final class WindowTest {
    private static final class Phones extends Adb {
        volatile String devices = "first unauthorized";
        final int port;
        volatile int removed;
        volatile int closed;

        Phones(int port) { this.port = port; }
        @Override public List<Device> devices() {
            return parseDevices("List of devices attached\n" + devices);
        }
        @Override public int forward(String id, int remote) {
            assert "second".equals(id) && remote == 5740;
            return port;
        }
        @Override public void launch(String id) { throw new AssertionError("Unexpected launch"); }
        @Override public void close() {
            assert removed == 2;
            super.close();
            closed++;
        }
        @Override public void removeForward(String id, int local, int remote) {
            assert "second".equals(id) && local == port && remote == 5740;
            removed++;
        }
    }

    private static <T> T edt(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    private static void until(Callable<Boolean> action) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!edt(action)) {
            if (System.nanoTime() >= end) throw new AssertionError("UI state timed out");
            Thread.sleep(25);
        }
    }

    public static void main(String[] args) throws Exception {
        if (!WindowTest.class.desiredAssertionStatus()) throw new AssertionError("Run with -ea");
        Path home = Files.createDirectories(Paths.get(args[0])).toRealPath();
        try (ServerSocket server = ProtocolTest.listener()) {
            Phones phones = new Phones(server.getLocalPort());
            Path config = home.resolve(".hybridfilexfer/desktop.properties");
            Files.createDirectories(config.getParent());
            Files.write(config, "mode=lan\nip=192.168.1.23\n".getBytes("US-ASCII"));
            Settings settings = new Settings(home);
            DesktopApp app = edt(() -> {
                DesktopApp.style();
                DesktopApp window = new DesktopApp(settings, phones);
                window.prepare();
                return window;
            });
            DesktopPanel view = app.view;
            try {
                until(() -> view.phones.getItemCount() == 1 && view.refresh.isEnabled());
                edt(() -> {
                    assert !app.window.isVisible() && app.window.isDisplayable();
                    assert !view.action.isEnabled() && view.hint.getText().contains("允许");
                    assert view.usb.isSelected() && view.lan.isSelected();
                    assert !view.ip.isVisible() && view.ip.getText().equals("192.168.1.23");
                    phones.devices = "";
                    view.refresh.doClick(0);
                    return null;
                });
                until(() -> view.phones.getItemCount() == 0 && view.ip.isVisible());
                edt(() -> {
                    assert view.usb.isSelected() && view.lan.isSelected();
                    assert !view.usesUsb() && !view.action.isEnabled();
                    view.pin.setText("01234567");
                    assert view.action.isEnabled();
                    view.ip.setText("");
                    assert !view.action.isEnabled();
                    view.ip.setText("192.168.1.23");
                    assert !view.action.isEnabled() && view.pin.getPassword().length == 0;
                    view.pin.setText("01234567");
                    view.lan.doClick(0);
                    assert view.usb.isSelected() && !view.lan.isSelected();
                    assert !view.action.isEnabled() && !view.ip.isVisible();
                    view.usb.doClick(0);
                    assert !view.action.isEnabled() && !view.usb.isSelected() && !view.lan.isSelected();
                    view.lan.doClick(0);
                    assert view.ip.isVisible() && !view.action.isEnabled();
                    view.ip.setText("192.168.");
                    assert !view.action.isEnabled();
                    view.ip.setText("192.168.3.15");
                    assert !view.action.isEnabled();
                    view.pin.setText("01234567");
                    assert view.action.isEnabled();
                    phones.devices = "first device model:Phone_1\nsecond device model:Phone_2";
                    view.usb.doClick(0);
                    return null;
                });
                until(() -> view.phones.getItemCount() == 2);
                edt(() -> {
                    assert view.usb.isSelected() && view.lan.isSelected();
                    assert view.phones.getSelectedItem() == null && !view.action.isEnabled();
                    view.phones.setSelectedIndex(1);
                    assert view.action.isEnabled();
                    view.refresh.doClick(0);
                    return null;
                });
                until(view.refresh::isEnabled);
                // Keep the real button pressed while the background scan replaces its target.
                for (String next : new String[]{"third device", "", "fourth device"}) {
                    edt(() -> {
                        if (!view.usesUsb()) view.pin.setText("01234567");
                        assert view.action.isEnabled();
                        view.action.getModel().setArmed(true);
                        view.action.getModel().setPressed(true);
                        phones.devices = next;
                        view.refresh.doClick(0);
                        return null;
                    });
                    until(() -> view.refresh.isEnabled() && view.phones.getItemCount() == (next.isEmpty() ? 0 : 1)
                            && (next.isEmpty() || view.phones.getSelectedItem().toString().contains(next.split(" ")[0])));
                    edt(() -> {
                        if (next.isEmpty()) view.pin.setText("01234567");
                        view.action.getModel().setArmed(true);
                        view.action.getModel().setPressed(false);
                        view.action.getModel().setArmed(false);
                        assert view.action.getText().equals("连接手机") && view.usb.isEnabled();
                        return null;
                    });
                }
                edt(() -> {
                    phones.devices = "first device model:Phone_1\nsecond device model:Phone_2";
                    view.refresh.doClick(0);
                    return null;
                });
                until(() -> view.phones.getItemCount() == 2);
                edt(() -> { view.phones.setSelectedIndex(1); return null; });
                System.out.println("Target changed during press: USB to USB, USB to IP, IP to USB cancelled");
                for (int attempt = 1; attempt <= 2; attempt++) {
                    boolean both = attempt == 1;
                    edt(() -> {
                        if (!both) view.lan.doClick(0);
                        assert view.usb.isSelected() && view.lan.isSelected() == both;
                        assert view.phones.getSelectedIndex() == 1;
                        view.action.doClick(0);
                        assert view.action.getText().equals("取消连接");
                        assert !view.lan.isEnabled() && !view.change.isEnabled();
                        return null;
                    });
                    try (Wire control = new Wire(server)) {
                        control.hello();
                        control.offer("USB_ADB");
                        try (Wire usb = control.accept(server, "USB_ADB")) {
                            control.finish(settings.defaultFolder.toRealPath());
                            until(() -> view.action.getText().equals("断开连接"));
                            if (attempt == 1) edt(() -> { view.action.doClick(0); return null; });
                            else control.out.writeShort(SHUTDOWN);
                            until(() -> view.action.getText().equals("连接手机") && view.action.isEnabled());
                            assert usb.in.read() == -1 && phones.removed == attempt;
                            assert Files.isRegularFile(home.resolve(".hybridfilexfer/desktop.properties"));
                            Settings saved = new Settings(home);
                            assert saved.address.equals("192.168.1.23") && saved.folder.equals(settings.defaultFolder);
                            assert edt(() -> view.usb.isSelected() && view.lan.isSelected() == both);
                        }
                    }
                }
                edt(() -> {
                    assert view.lan.isEnabled() && view.change.isEnabled() && !app.window.isVisible();
                    app.window.dispatchEvent(new WindowEvent(app.window, WindowEvent.WINDOW_CLOSING));
                    assert !app.window.isDisplayable();
                    return null;
                });
            } finally {
                edt(() -> { app.dispose(); return null; });
            }
            until(() -> phones.closed == 1);
        }
        System.out.println("Hidden window: authorization, LAN input, multi-device choice, connect, stop and reconnect passed");
    }
}
