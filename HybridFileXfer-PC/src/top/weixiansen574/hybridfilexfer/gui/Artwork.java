package top.weixiansen574.hybridfilexfer.gui;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;

/** Resolution-independent artwork for the window and both connection modes. */
final class Artwork extends JComponent {
    static final Color BLUE = new Color(0x2958D9);
    static final Color INK = new Color(0x152440);
    static final Color MUTED = new Color(0x586884);
    static final Color MINT = new Color(0x0C8A76);
    static final Color WASH = new Color(0xF0F5FF);
    private boolean usb = true, live;

    Artwork() {
        setPreferredSize(new Dimension(292, 174));
    }

    void setMode(boolean usb, boolean live) {
        this.usb = usb;
        this.live = live;
        repaint();
    }

    static void smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    }

    static BufferedImage logo(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        smooth(g);
        g.scale(size / 48d, size / 48d);
        g.setPaint(new GradientPaint(5, 0, new Color(0x507CF7), 36, 44, new Color(0x1841C5)));
        g.fillRoundRect(0, 0, 48, 48, 14, 14);
        g.setStroke(new BasicStroke(4.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(Color.WHITE);
        g.drawLine(11, 18, 35, 18);
        g.drawLine(28, 11, 35, 18);
        g.setColor(new Color(0x89F9DC));
        g.drawLine(13, 30, 37, 30);
        g.drawLine(13, 30, 20, 37);
        g.dispose();
        return image;
    }

    static Icon icon(String name) {
        return new Icon() {
            @Override public int getIconWidth() { return 18; }
            @Override public int getIconHeight() { return 18; }
            @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                smooth(g);
                g.translate(x, y);
                g.setColor(c.isEnabled() ? c.getForeground() : new Color(0x8B99B0));
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                switch (name) {
                    case "usb":
                        g.drawRoundRect(5, 6, 8, 7, 3, 3);
                        g.drawLine(7, 2, 7, 6);
                        g.drawLine(11, 2, 11, 6);
                        g.drawLine(9, 13, 9, 16);
                        break;
                    case "wifi":
                        wifi(g, 9, 15, 1);
                        break;
                    case "folder":
                        g.drawPolygon(new int[]{2, 7, 9, 16, 16, 2}, new int[]{4, 4, 6, 6, 15, 15}, 6);
                        g.drawLine(2, 8, 16, 8);
                        break;
                    case "refresh":
                        g.drawArc(3, 3, 12, 12, 42, 282);
                        g.drawLine(14, 2, 14, 6); g.drawLine(10, 6, 14, 6);
                        break;
                    case "history":
                        g.drawArc(3, 3, 12, 12, -136, 270);
                        g.drawLine(2, 3, 2, 7); g.drawLine(2, 7, 6, 7);
                        g.drawLine(9, 6, 9, 9); g.drawLine(9, 9, 12, 11);
                        break;
                    case "arrow":
                        g.drawLine(2, 9, 15, 9); g.drawLine(10, 4, 15, 9); g.drawLine(10, 14, 15, 9);
                        break;
                }
                g.dispose();
            }
        };
    }

    private static void wifi(Graphics2D g, int x, int y, double scale) {
        Graphics2D p = (Graphics2D) g.create();
        p.translate(x, y);
        p.scale(scale, scale);
        p.drawArc(-11, -11, 22, 22, 46, 88);
        p.drawArc(-7, -7, 14, 14, 47, 86);
        p.fill(new Ellipse2D.Float(-1.6f, -3.2f, 3.2f, 3.2f));
        p.dispose();
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        smooth(g);
        double scale = Math.min(getWidth() / 300d, getHeight() / 180d);
        g.translate((getWidth() - 300 * scale) / 2, (getHeight() - 180 * scale) / 2);
        g.scale(scale, scale);
        Color accent = live ? MINT : BLUE;
        g.setColor(live ? new Color(0xD6F4EB) : new Color(0xDFE9FF));
        g.fillOval(50, 20, 206, 132);
        g.setColor(new Color(0xD6E2F8));
        g.fillOval(13, 135, 269, 16);
        g.setColor(new Color(0x233F76));
        g.fillRoundRect(30, 47, 138, 91, 11, 11);
        g.setPaint(new GradientPaint(35, 45, new Color(0x90B1FF), 132, 135, new Color(0xDFECFF)));
        g.fillRoundRect(35, 52, 128, 79, 6, 6);
        g.setColor(new Color(0x5378B5));
        g.fillRoundRect(17, 132, 164, 10, 10, 10);
        g.setColor(new Color(0xB4C7EB));
        g.fillRoundRect(16, 131, 166, 6, 5, 5);
        g.setColor(new Color(0x7897CE));
        g.fillRoundRect(82, 131, 34, 3, 3, 3);
        // Folder in the laptop display.
        g.setColor(new Color(0x3768DD));
        g.fillRoundRect(76, 73, 21, 14, 6, 6);
        g.fillRoundRect(76, 78, 45, 28, 7, 7);
        g.setColor(Color.WHITE);
        g.fillRoundRect(79, 81, 39, 20, 4, 4);
        g.setPaint(new GradientPaint(73, 84, new Color(0x6899FF), 120, 108, new Color(0x2858DB)));
        g.fillRoundRect(74, 85, 49, 23, 6, 6);
        // Phone.
        g.setColor(new Color(0x233F76));
        g.fillRoundRect(217, 36, 55, 107, 15, 15);
        g.setColor(Color.WHITE);
        g.fillRoundRect(221, 40, 47, 99, 10, 10);
        g.setColor(new Color(0x233F76));
        g.fillRoundRect(237, 43, 15, 3, 3, 3);
        g.setColor(new Color(0xC4D5F9));
        g.fillRoundRect(236, 132, 17, 3, 3, 3);
        g.setColor(accent);
        g.fillOval(231, 74, 27, 27);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        if (live) {
            g.drawLine(238, 88, 243, 93); g.drawLine(243, 93, 251, 83);
        } else if (usb) {
            g.drawRoundRect(240, 85, 9, 7, 3, 3);
            g.drawLine(242, 81, 242, 85); g.drawLine(247, 81, 247, 85); g.drawLine(245, 93, 245, 96);
        } else wifi(g, 245, 94, 1.15);
        g.setColor(accent);
        g.drawLine(180, 81, 205, 81); g.drawLine(199, 75, 205, 81); g.drawLine(199, 87, 205, 81);
        g.setColor(MINT);
        g.drawLine(180, 97, 205, 97); g.drawLine(186, 91, 180, 97); g.drawLine(186, 103, 180, 97);
        g.setColor(new Color(0x88A8E8));
        g.drawLine(191, 26, 191, 36); g.drawLine(186, 31, 196, 31);
        g.fillOval(71, 27, 5, 5);
        g.setColor(new Color(0x47BDA9));
        g.fillOval(279, 112, 6, 6);
        g.dispose();
    }
}
