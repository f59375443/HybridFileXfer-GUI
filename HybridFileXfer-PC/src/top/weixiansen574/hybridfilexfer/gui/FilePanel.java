package top.weixiansen574.hybridfilexfer.gui;

import top.weixiansen574.hybridfilexfer.core.Utils;
import top.weixiansen574.hybridfilexfer.core.bean.RemoteFile;
import top.weixiansen574.hybridfilexfer.jdkcore.DesktopControl;
import top.weixiansen574.hybridfilexfer.jdkcore.DesktopControl.Listing;
import top.weixiansen574.hybridfilexfer.jdkcore.DesktopControl.Upload;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.event.*;
import java.io.File;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static top.weixiansen574.hybridfilexfer.gui.Artwork.*;
import static top.weixiansen574.hybridfilexfer.gui.DesktopPanel.*;

/** Non-modal file browser. A selection belongs to the exact listing shown to the user. */
final class FilePanel extends JPanel {
    private final DesktopControl control;
    private final Path destination;
    private final JLabel path = label("", 14, true, INK);
    private final JLabel status = label("", 13, false, MUTED);
    private final JLabel summary = label("", 13, false, MUTED);
    private final JLabel prompt = label("", 18, true, INK);
    private final JLabel hint = label("", 14, false, MUTED);
    private final JButton retry = new JButton("重新请求共享");
    private final JButton up = new JButton("上一级");
    private final JButton refresh = new JButton("刷新", icon("refresh"));
    private final JButton upload = new JButton("发送到手机…");
    private final JButton download = new JButton("接收到电脑");
    private final CardLayout cards = new CardLayout();
    private final JPanel body = new JPanel(cards);
    private final FilesModel model = new FilesModel();
    final JTable table = new JTable(model);
    private Listing shown;
    private boolean ready;
    private boolean checking;

    FilePanel(DesktopControl control, Path destination) {
        super(new BorderLayout(0, 15));
        this.control = control;
        this.destination = destination;
        setBackground(Color.WHITE);
        setBorder(new EmptyBorder(20, 24, 18, 24));
        setPreferredSize(new Dimension(738, 492));

        JPanel header = line();
        header.add(label("手机文件", 21, true, INK), BorderLayout.WEST);
        header.add(label("关闭此窗口即停止共享", 13, false, MUTED), BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        JPanel browser = new JPanel(new BorderLayout(0, 12));
        browser.setOpaque(false);
        JPanel address = line();
        address.add(up, BorderLayout.WEST);
        path.setIcon(icon("folder"));
        path.setIconTextGap(8);
        address.add(path, BorderLayout.CENTER);
        address.add(refresh, BorderLayout.EAST);
        browser.add(address, BorderLayout.NORTH);

        table.setRowHeight(35);
        table.setShowGrid(false);
        table.setSelectionBackground(new Color(0xE2ECFF));
        table.setSelectionForeground(INK);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(0, 33));
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getAccessibleContext().setAccessibleName("手机文件列表");
        DefaultTableCellRenderer names = new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(t, value, selected, focus, row, column);
                boolean dir = model.entries.get(row).isDirectory();
                setIcon(UIManager.getIcon(dir ? "FileView.directoryIcon" : "FileView.fileIcon"));
                setIconTextGap(10);
                setBorder(new EmptyBorder(0, 10, 0, 3));
                return this;
            }
        };
        names.putClientProperty("html.disable", true);
        table.getColumnModel().getColumn(0).setCellRenderer(names);
        table.getColumnModel().getColumn(0).setPreferredWidth(360);
        table.getColumnModel().getColumn(1).setPreferredWidth(105);
        table.getColumnModel().getColumn(2).setPreferredWidth(160);
        table.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 2
                        && table.rowAtPoint(event.getPoint()) >= 0) enter();
            }
        });
        table.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "openDirectory");
        table.getActionMap().put("openDirectory", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { enter(); }
        });
        table.getSelectionModel().addListSelectionListener(event -> selection());
        JScrollPane scroll = new JScrollPane(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.getViewport().setBackground(Color.WHITE);
        browser.add(scroll, BorderLayout.CENTER);
        browser.add(summary, BorderLayout.SOUTH);

        JPanel waiting = new JPanel(new GridBagLayout());
        waiting.setBackground(WASH);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.insets = new Insets(7, 0, 7, 0);
        waiting.add(new JLabel(new ImageIcon(logo(52))), c);
        waiting.add(prompt, c);
        waiting.add(hint, c);
        waiting.add(retry, c);
        body.setOpaque(false);
        body.add(waiting, "waiting");
        body.add(browser, "browse");
        add(body);

        JPanel footer = new JPanel(new BorderLayout(0, 10));
        footer.setOpaque(false);
        JPanel actions = line();
        JLabel folder = label("电脑接收至    " + destination, 13, false, MUTED);
        folder.setToolTipText(folder.getText());
        actions.add(folder, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new GridLayout(1, 2, 8, 0));
        buttons.setOpaque(false);
        buttons.setPreferredSize(new Dimension(346, 42));
        upload.setBackground(BLUE);
        upload.setToolTipText("选择电脑上的文件或文件夹，发送到手机当前目录");
        upload.setForeground(Color.WHITE);
        download.setForeground(BLUE);
        buttons.add(upload);
        buttons.add(download);
        actions.add(buttons, BorderLayout.EAST);
        footer.add(status, BorderLayout.NORTH);
        footer.add(actions);
        add(footer, BorderLayout.SOUTH);

        up.addActionListener(event -> control.up(shown));
        refresh.addActionListener(event -> control.refresh(shown));
        retry.addActionListener(event -> control.open());
        upload.addActionListener(event -> send());
        download.addActionListener(event -> receive());
    }

    private static JPanel line() {
        JPanel panel = new JPanel(new BorderLayout(12, 0));
        panel.setOpaque(false);
        return panel;
    }

    void update(ConnectionSession session) {
        Listing current = control.listing();
        boolean idle = !checking && control.idle() && !session.transferring;
        if (shown != current) {
            shown = current;
            model.entries = current == null ? Collections.emptyList() : current.files;
            model.fireTableDataChanged();
            path.setText(current == null ? "" : current.path);
            path.setToolTipText(current == null ? null : "手机目录    " + current.path);
            if (current != null) table.scrollRectToVisible(new Rectangle(0, 0, 1, 1));
            cards.show(body, current == null ? "waiting" : "browse");
        }
        String error = control.error();
        if (current == null) {
            prompt.setText(error.isEmpty() ? "请在手机上允许本次共享" : error);
            hint.setText(error.isEmpty() ? "回到多轨快传首页，确认要共享的文件夹。" : "可以重试，也可以关闭窗口，继续用手机选文件。");
            retry.setVisible(!error.isEmpty() && idle);
        }
        ready = current != null && idle;
        up.setEnabled(ready && current.parent != null);
        refresh.setEnabled(ready);
        table.setEnabled(ready);
        upload.setEnabled(ready);
        selection();
        String message = "双击打开文件夹，按 Ctrl 或 Shift 多选。要发送电脑文件，点“发送到手机”。";
        if (current == null) message = "只访问手机本次允许的文件夹及其子目录。";
        else if (checking) message = "正在核对选中的文件和文件夹…";
        else if (!error.isEmpty()) message = error;
        else if (session.transferring) message = "正在传输    " + session.detail + "    " + session.speed;
        else if (!idle) message = "正在处理…";
        else if (session.failed || session.title.endsWith("完成")) message = session.title + "    " + session.detail;
        status.setForeground(session.failed || !error.isEmpty() ? DANGER : MUTED);
        status.setText(message);
        status.setToolTipText(message);
    }

    private void selection() {
        int selected = table.getSelectedRowCount();
        download.setEnabled(ready && selected > 0);
        int count = model.entries.size();
        summary.setText(count == 0 ? "此文件夹为空，可以从电脑发送文件。"
                : "共 " + count + " 项" + (selected == 0 ? "" : "    已选 " + selected + " 项"));
    }

    private void enter() {
        if (!ready || table.getSelectedRowCount() != 1) return;
        RemoteFile file = shown.files.get(table.getSelectedRow());
        if (file.isDirectory()) control.enter(shown, file);
    }

    private void send() {
        Listing target = shown;
        if (!ready) return;
        JFileChooser picker = new JFileChooser(destination.toFile());
        picker.setMultiSelectionEnabled(true);
        picker.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        picker.setDialogTitle("选择要发到手机的文件或文件夹");
        if (picker.showDialog(this, "选择") != JFileChooser.APPROVE_OPTION || target != shown) return;
        File[] items = picker.getSelectedFiles();
        if (items.length == 0 && picker.getSelectedFile() != null) items = new File[]{picker.getSelectedFile()};
        if (items.length == 0) return;
        // Reading metadata on removable or network drives must not block Swing.
        File[] selected = items;
        checking = true;
        ready = false;
        new SwingWorker<Upload, Void>() {
            @Override protected Upload doInBackground() throws Exception { return new Upload(selected); }

            @Override protected void done() {
                try {
                    if (!isShowing() || target != control.listing()) return;
                    Upload snapshot = get();
                    if (confirm("发送到手机", selected.length, selected[0].getName(), snapshot.folderCount(), target.path)
                            && !control.submitUpload(target, snapshot)) stale();
                } catch (ExecutionException unavailable) {
                    JOptionPane.showMessageDialog(FilePanel.this, "所选项目无法读取，请重新选择普通文件或文件夹，不能选择磁盘或链接。");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    checking = false;
                }
            }
        }.execute();
    }

    private void receive() {
        if (!ready) return;
        Listing source = shown;
        List<RemoteFile> files = new ArrayList<>();
        for (int row : table.getSelectedRows()) files.add(source.files.get(row));
        int folders = (int) files.stream().filter(RemoteFile::isDirectory).count();
        if (!files.isEmpty() && confirm("接收到电脑", files.size(), files.get(0).getName(), folders, destination.toString())) {
            if (!control.download(source, files)) stale();
        }
    }

    private boolean confirm(String title, int count, String first, int folders, String target) {
        JTextArea text = new JTextArea("已选    " + first + (count > 1 ? " 等 " + count + " 项" : "")
                + (folders == 0 ? "" : "\n包含 " + folders + " 个文件夹，将一并传输其中的内容。")
                + "\n保存到    " + target + "\n同名文件会自动编号。");
        text.setEditable(false);
        text.setOpaque(false);
        text.setFont(BASE);
        text.setColumns(32);
        text.setLineWrap(true);
        return JOptionPane.showOptionDialog(this, text, title, JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, new Object[]{title, "取消"}, title) == 0;
    }

    private void stale() {
        if (isShowing()) JOptionPane.showMessageDialog(this, "当前目录或共享状态已改变，请重新选择。");
    }

    private static final class FilesModel extends AbstractTableModel {
        private final SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        private final String[] columns = {"名称", "大小", "修改时间"};
        List<RemoteFile> entries = Collections.emptyList();

        @Override public int getRowCount() { return entries.size(); }
        @Override public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }

        @Override public Object getValueAt(int row, int column) {
            RemoteFile file = entries.get(row);
            if (column == 0) return file.getName();
            if (column == 1) return file.isDirectory() ? "文件夹" : Utils.formatFileSize(file.getSize());
            return file.lastModified() > 0 ? date.format(new Date(file.lastModified())) : "";
        }
    }
}
