package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.Adb;
import top.weixiansen574.hybridfilexfer.core.SessionAuth;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.List;

import static top.weixiansen574.hybridfilexfer.gui.Artwork.*;

/** View only. Also renderable off screen without opening a native window or running adb. */
final class DesktopPanel extends JPanel {
    static final Color SUBTLE = new Color(0xEEF2F8);
    static final Color DANGER = new Color(0xB04032);
    static final Color QUIET = new Color(0x64748D);
    static final Font BASE = new Font("Microsoft YaHei UI", Font.PLAIN, 14);
    final JCheckBox usb = channel("USB 数据线");
    final JCheckBox lan = channel("局域网 (Wi-Fi)");
    final JComboBox<Adb.Device> phones = new JComboBox<>();
    final JTextField ip = new JTextField();
    final JPasswordField pin = new JPasswordField();
    final JTextField folder = new JTextField();
    final JButton change = new JButton("选择…");
    final JButton refresh = link("刷新", "refresh");
    final JButton open = link("打开", "folder");
    final JButton history = link("连接记录", "history");
    final JButton action = new JButton("连接手机", icon("arrow"));
    final JButton files = new JButton("选择文件", icon("folder"));
    final JLabel hint = label("", 13, false, MUTED);
    private final JLabel field = label("手机设备", 14, true, INK);
    private final JLabel badge = label("", 13, true, MUTED);
    private final CardLayout fieldCards = new CardLayout();
    private final JPanel fields = new JPanel(fieldCards);
    private final Artwork artwork = new Artwork();
    private final JLabel headline = label("", 21, true, INK);
    private final JTextArea instructions = new JTextArea();
    private final JLabel channels = label("", 13, true, BLUE);
    private final JLabel transfer = label("", 14, true, INK);
    private final JLabel filename = label("", 13, false, MUTED);
    private final JPanel steps = new JPanel(new GridLayout(3, 1, 0, 7));
    private final JLabel[] rows = new JLabel[3];
    private final CardLayout modes = new CardLayout();
    private final JPanel guide = new JPanel(modes);
    private final JPanel right = new JPanel(new BorderLayout());

    DesktopPanel() {
        super(new BorderLayout());
        action.setModel(new TargetModel());
        setBackground(Color.WHITE);
        setBorder(new EmptyBorder(22, 32, 30, 30));
        add(header(), BorderLayout.NORTH);
        add(form(), BorderLayout.CENTER);
        add(sidebar(), BorderLayout.EAST);
        setPreferredSize(new Dimension(874, 548));
        chooseChannels();
        showTarget(true, false);
    }

    private JPanel header() {
        JPanel bar = row();
        bar.setBorder(new EmptyBorder(0, 0, 22, 0));
        bar.add(new JLabel(new ImageIcon(logo(36))));
        bar.add(Box.createHorizontalStrut(11));
        bar.add(label("多轨快传", 21, true, INK));
        bar.add(Box.createHorizontalStrut(11));
        bar.add(label("HybridFileXfer", 14, false, QUIET));
        bar.add(Box.createHorizontalGlue());
        bar.add(badge);
        bar.add(Box.createHorizontalStrut(18));
        bar.add(history);
        return bar;
    }

    private JPanel form() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        form.setBorder(new EmptyBorder(6, 0, 6, 34));
        int i = 0;
        fieldRow(form, label("传输通道（可多选）", 15, true, INK), i++, 0, 24);
        JPanel switcher = rounded(SUBTLE, 13);
        switcher.setLayout(new GridLayout(1, 2, 4, 0));
        switcher.setBorder(new EmptyBorder(4, 4, 4, 4));
        switcher.add(usb); switcher.add(lan);
        fieldRow(form, switcher, i++, 9, 48);

        fieldRow(form, titled(field, refresh), i++, 18, 30);
        phones.setRenderer(new DeviceRenderer());
        phones.setMaximumRowCount(8);
        phones.getAccessibleContext().setAccessibleName("已连接的 ADB 设备");
        ip.putClientProperty("JTextField.placeholderText", "例如 192.168.1.23");
        ip.getAccessibleContext().setAccessibleName("手机 IP 地址");
        fields.setOpaque(false);
        fields.add(phones, "usb");
        JPanel network = new JPanel(new BorderLayout(8, 0));
        network.setOpaque(false);
        pin.putClientProperty("JTextField.placeholderText", "8 位配对码");
        pin.getAccessibleContext().setAccessibleName("手机显示的 8 位配对码");
        pin.setPreferredSize(new Dimension(136, 42));
        network.add(ip, BorderLayout.CENTER);
        network.add(pin, BorderLayout.EAST);
        fields.add(network, "lan");
        fieldRow(form, fields, i++, 6, 42);
        fieldRow(form, hint, i++, 5, 23);

        fieldRow(form, titled(label("电脑共享文件夹", 14, true, INK), open), i++, 14, 30);
        JPanel directory = new JPanel(new BorderLayout(8, 0));
        directory.setOpaque(false);
        folder.setEditable(false);
        folder.setBackground(new Color(0xF9FAFD));
        folder.setForeground(INK);
        folder.getAccessibleContext().setAccessibleName("电脑共享文件夹");
        folder.putClientProperty("JTextField.leadingIcon", icon("folder"));
        directory.add(folder, BorderLayout.CENTER);
        change.setPreferredSize(new Dimension(80, 42));
        directory.add(change, BorderLayout.EAST);
        fieldRow(form, directory, i++, 6, 42);
        fieldRow(form, label("仅共享此目录。电脑接收重名文件时自动编号。", 13, false, MUTED), i++, 5, 23);
        GridBagConstraints spacer = new GridBagConstraints();
        spacer.gridy = i++;
        spacer.weighty = 1;
        form.add(Box.createVerticalStrut(20), spacer);
        action.setHorizontalTextPosition(SwingConstants.LEFT);
        action.setIconTextGap(10);
        action.setFont(BASE.deriveFont(Font.BOLD, 16f));
        action.setForeground(Color.WHITE);
        action.setBackground(BLUE);
        action.putClientProperty("JButton.buttonType", "roundRect");
        files.setVisible(false);
        files.setPreferredSize(new Dimension(192, 48));
        files.setFont(action.getFont());
        files.setForeground(Color.WHITE);
        files.setBackground(BLUE);
        files.setIconTextGap(9);
        files.putClientProperty("JButton.buttonType", "roundRect");
        JPanel actions = new JPanel(new BorderLayout(10, 0));
        actions.setOpaque(false);
        actions.add(files, BorderLayout.WEST);
        actions.add(action, BorderLayout.CENTER);
        fieldRow(form, actions, i, 0, 48);
        return form;
    }

    private JPanel sidebar() {
        right.setOpaque(false);
        JPanel card = rounded(WASH, 24);
        card.setLayout(new GridBagLayout());
        card.setBorder(new EmptyBorder(14, 24, 22, 24));
        GridBagConstraints image = new GridBagConstraints();
        image.fill = GridBagConstraints.BOTH;
        image.weightx = 1;
        image.weighty = 1;
        image.gridy = 0;
        card.add(artwork, image);
        fieldRow(card, headline, 1, 8, 36);
        steps.setOpaque(false);
        for (int i = 0; i < 3; i++) {
            JPanel line = new JPanel(new BorderLayout(9, 0));
            line.setOpaque(false);
            JLabel number = label(String.valueOf(i + 1), 12, true, BLUE);
            number.setHorizontalAlignment(SwingConstants.CENTER);
            JPanel disc = rounded(new Color(0xDCE7FF), 22);
            disc.setLayout(new BorderLayout());
            disc.add(number);
            disc.setMaximumSize(new Dimension(22, 22));
            disc.setPreferredSize(new Dimension(22, 22));
            JPanel marker = new JPanel(new GridBagLayout());
            marker.setOpaque(false);
            marker.add(disc);
            line.add(marker, BorderLayout.WEST);
            rows[i] = label("", 13, false, INK);
            line.add(rows[i]);
            steps.add(line);
        }
        guide.setOpaque(false);
        guide.add(steps, "steps");
        JPanel progress = new JPanel(new BorderLayout(0, 5));
        progress.setOpaque(false);
        instructions.setOpaque(false);
        instructions.setLineWrap(true);
        instructions.setWrapStyleWord(true);
        instructions.setEditable(false);
        instructions.setBorder(new EmptyBorder(0, 0, 0, 0));
        instructions.setFocusable(false);
        instructions.setForeground(INK);
        instructions.setFont(BASE);
        progress.add(instructions, BorderLayout.CENTER);
        JPanel stats = new JPanel(new GridLayout(3, 1, 0, 4));
        stats.setOpaque(false);
        stats.add(channels); stats.add(transfer); stats.add(filename);
        progress.add(stats, BorderLayout.SOUTH);
        guide.add(progress, "progress");
        fieldRow(card, guide, 2, 10, 142);
        right.add(card);
        right.setPreferredSize(new Dimension(338, 442));
        return right;
    }

    void chooseChannels() {
        boolean cable = usb.isSelected(), network = lan.isSelected();
        usb.setForeground(cable ? BLUE : MUTED);
        lan.setForeground(network ? BLUE : MUTED);
        refresh.setVisible(cable);
        headline.setForeground(INK);
        if (cable && network) {
            headline.setText("USB + 局域网");
            rows[0].setText("插线允许调试，或填 IP 和配对码。");
            rows[1].setText("手机保留全选，点“启动服务器”。");
            rows[2].setText("电脑点“连接手机”，使用可用通道。");
        } else if (cable) {
            headline.setText("用数据线连接");
            rows[0].setText("开启 USB 调试，用数据线连接电脑。");
            rows[1].setText("手机允许调试，电脑点“连接手机”。");
            rows[2].setText("手机选“仅 USB”，启动服务器。");
        } else if (network) {
            headline.setText("通过局域网连接");
            rows[0].setText("手机和电脑接入同一可信局域网。");
            rows[1].setText("手机启动服务，查看局域网 IP。");
            rows[2].setText("输入手机 IP 和配对码，点“连接手机”。");
        } else {
            headline.setText("请选择传输通道");
            rows[0].setText("插了数据线，可选 USB。");
            rows[1].setText("在同一可信网络，可选局域网。");
            rows[2].setText("同时勾选即可使用多通道。");
        }
        modes.show(guide, "steps");
        status("未连接", QUIET);
        button("连接手机", true);
    }

    // One control connection discovers all data tracks. Never guess a target
    // when several phones are listed or a device is waiting for authorization.
    boolean usesUsb() {
        return usb.isSelected() && (!lan.isSelected() || phones.getItemCount() != 0);
    }

    // Discovery still runs while the user holds the mouse button or Space.
    // Cancel a press across a target change, even if the pointer re-enters
    // the button or the previous target reappears before release.
    private final class TargetModel extends DefaultButtonModel {
        private String pressedTarget;
        private boolean invalid;

        private String target() {
            Adb.Device device = (Adb.Device) phones.getSelectedItem();
            return usb.isSelected() + "/" + lan.isSelected() + "/" + (usesUsb()
                    ? "usb/" + (device == null ? "" : device.serial)
                    : "ip/" + ip.getText().trim());
        }

        void checkTarget() {
            if (isPressed() && !target().equals(pressedTarget)) invalid = true;
        }

        @Override public void setPressed(boolean pressed) {
            if (pressed && !isPressed() && isEnabled()) {
                pressedTarget = target();
                invalid = false;
            } else if (!pressed && isPressed()) {
                checkTarget();
                if (invalid) {
                    setArmed(false);
                    hint.setText("连接目标已变化，请核对后重新点击。");
                }
            }
            super.setPressed(pressed);
        }
    }

    boolean hasPin() {
        char[] chars = pin.getPassword();
        try { return SessionAuth.valid(chars); }
        finally { SessionAuth.erase(chars); }
    }

    void showTarget(boolean detecting, boolean adbError) {
        ((TargetModel) action.getModel()).checkTarget();
        boolean cable = usb.isSelected(), network = lan.isSelected();
        boolean byUsb = usesUsb() || (cable && detecting);
        phones.setEnabled(cable);
        ip.setEnabled(network && !byUsb);
        pin.setEnabled(network && !byUsb);
        ip.setVisible(!byUsb);
        pin.setVisible(!byUsb);
        field.setText(byUsb ? "手机设备" : "手机 IP 地址和配对码");
        field.setLabelFor(byUsb ? phones : ip);
        fieldCards.show(fields, byUsb ? "usb" : "lan");
        artwork.setMode(byUsb, false);
        hint.setForeground(MUTED);
        if (!cable && !network) {
            action.setEnabled(false);
            hint.setText("请至少勾选一个传输通道。");
        } else if (cable && detecting) {
            action.setEnabled(false);
            hint.setText("正在检测已连接的设备…");
        } else if (byUsb) {
            if (adbError) {
                action.setEnabled(false);
                hint.setForeground(DANGER);
                hint.setText("ADB 不可用，请完整解压程序包或改用局域网。");
            } else deviceHint();
        } else {
            String address = ip.getText().trim();
            boolean valid = ConnectionSession.validIp(address);
            if (!valid && !address.isEmpty()) {
                hint.setForeground(DANGER);
                hint.setText("请输入完整的 IP 地址，不加端口或网址前缀。");
            } else if (cable) {
                hint.setText((adbError ? "ADB 不可用" : "未检测到 USB 设备") + "，请填手机 IP 和配对码。");
            } else {
                hint.setText("手机启动服务后，输入本次显示的配对码。");
            }
            if (valid && !hasPin()) hint.setText("请填写手机本次启动服务后显示的 8 位配对码。");
            action.setEnabled(valid && hasPin());
        }
    }

    void setFolder(String path) {
        folder.setText(path);
        folder.setToolTipText(path);
        folder.setCaretPosition(path.length());
    }

    void status(String text, Color color) {
        badge.setForeground(color);
        badge.setText("●  " + text);
    }

    void showProgress(boolean live, boolean error, String header, String message,
                      String tracks, String rate, String currentFile) {
        artwork.setMode(usesUsb(), live);
        headline.setForeground(error ? DANGER : INK);
        headline.setText(header);
        if (!message.equals(instructions.getText())) {
            instructions.setText(message);
            instructions.setCaretPosition(0);
        }
        channels.setText(tracks.isEmpty() ? "" : "通道    " + tracks);
        channels.setToolTipText(tracks.isEmpty() ? null : "通道    " + tracks);
        transfer.setText(rate);
        filename.setText(currentFile.substring(Math.max(currentFile.lastIndexOf('/'), currentFile.lastIndexOf('\\')) + 1));
        filename.setToolTipText(currentFile.isEmpty() ? null : "文件    " + currentFile);
        modes.show(guide, "progress");
    }

    void button(String text, boolean connect) {
        action.setText(text);
        action.setBackground(connect ? BLUE : new Color(0x334769));
        action.setIcon(connect ? icon("arrow") : null);
    }

    void lock(boolean busy) {
        usb.setEnabled(!busy); lan.setEnabled(!busy);
        ((TargetModel) action.getModel()).invalid = true;
        phones.setEnabled(!busy); ip.setEnabled(!busy); pin.setEnabled(!busy);
        refresh.setEnabled(!busy); change.setEnabled(!busy);
    }

    static int chooseDevice(List<Adb.Device> list, String previous) {
        int only = -1;
        for (int i = 0; i < list.size(); i++) {
            Adb.Device phone = list.get(i);
            if (phone.ready() && phone.serial.equals(previous)) return i;
            if (phone.ready() && !phone.manualOnly()) only = only == -1 ? i : -2;
        }
        if (list.size() == 1 && !list.get(0).ready()) return 0;
        return Math.max(only, -1);
    }

    private void deviceHint() {
        Adb.Device device = (Adb.Device) phones.getSelectedItem();
        String text = lan.isSelected() ? "通过 USB 获取手机的局域网地址，无需手填 IP。"
                : "请核对设备，连接时会尝试打开手机端。";
        if (device == null) text = phones.getItemCount() == 0 ? "未发现手机，请检查数据线和 USB 调试。" : "请从列表选择要连接的手机。";
        else if ("unauthorized".equals(device.state)) text = "请解锁手机，在弹窗中允许这台电脑调试。";
        else if (!device.ready()) text = "设备尚未就绪，请重新插拔数据线。";
        else if (device.manualOnly()) text = "可能是模拟器或无线设备，请核对后连接。";
        hint.setText(text);
        hint.setForeground(device != null && !device.ready() ? DANGER : MUTED);
        action.setEnabled(device != null && device.ready());
    }

    private static void fieldRow(JPanel parent, JComponent item, int index, int top, int height) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.gridy = index; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(top, 0, 0, 0);
        item.setMinimumSize(new Dimension(0, height));
        item.setPreferredSize(new Dimension(0, height));
        parent.add(item, c);
    }

    private static JPanel titled(JLabel label, JButton button) {
        JPanel container = new JPanel(new BorderLayout());
        container.setOpaque(false);
        container.add(label);
        container.add(button, BorderLayout.EAST);
        return container;
    }

    private static JPanel row() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
        return panel;
    }

    private static JPanel rounded(Color color, int arc) {
        JPanel panel = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                smooth(g);
                g.setColor(color);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
                g.dispose();
            }
        };
        panel.setOpaque(false);
        return panel;
    }

    static JLabel label(String text, int size, boolean bold, Color color) {
        JLabel label = new JLabel(text);
        label.putClientProperty("html.disable", true);
        label.setFont(BASE.deriveFont(bold ? Font.BOLD : Font.PLAIN, (float) size));
        label.setForeground(color);
        return label;
    }

    private static JCheckBox channel(String text) {
        JCheckBox box = new JCheckBox(text, true);
        box.setOpaque(false);
        box.setHorizontalAlignment(SwingConstants.CENTER);
        box.setIconTextGap(8);
        box.setFont(BASE.deriveFont(Font.BOLD));
        return box;
    }

    private static JButton link(String text, String image) {
        JButton button = new JButton(text, icon(image));
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.setFont(BASE.deriveFont(13f));
        button.setForeground(BLUE);
        return button;
    }

    private static final class DeviceRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int i, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, i, selected, focus);
            putClientProperty("html.disable", true);
            if (value == null) {
                setText(list.getModel().getSize() == 0 ? "等待连接设备" : "请选择手机");
                setForeground(QUIET);
            }
            return this;
        }
    }
}
