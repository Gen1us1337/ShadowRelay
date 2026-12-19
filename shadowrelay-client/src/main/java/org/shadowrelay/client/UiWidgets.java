package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

/** 自绘的圆角卡片、按钮、徽章、统计磁贴和线性图标。 */
final class UiWidgets {
    private UiWidgets() {
    }

    static void aa(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    static class RoundPanel extends JPanel {
        private Color fill;
        private Color line;
        private final int radius;

        RoundPanel(Color fill, Color line, int radius) {
            this.fill = fill;
            this.line = line;
            this.radius = radius;
            setOpaque(false);
        }

        RoundPanel() {
            this(UiTheme.CARD, UiTheme.BORDER_SOFT, 18);
        }

        void setFill(Color fill) {
            this.fill = fill;
            repaint();
        }

        void setLine(Color line) {
            this.line = line;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            aa(g2);
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, radius, radius);
            if (fill != null) {
                g2.setColor(fill);
                g2.fill(shape);
                if (fill.getAlpha() < 250) {
                    g2.setPaint(new GradientPaint(0, 0, UiTheme.GLASS_HIGHLIGHT, 0, Math.max(24, h / 2),
                            new Color(255, 255, 255, 0)));
                    g2.fill(shape);
                }
            }
            if (line != null) {
                g2.setStroke(new BasicStroke(1f));
                g2.setColor(line);
                g2.draw(shape);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static final class GradientPanel extends JPanel {
        private final Color from;
        private final Color to;
        private final Color line;
        private final int radius;

        GradientPanel(Color from, Color to, Color line, int radius) {
            this.from = from;
            this.to = to;
            this.line = line;
            this.radius = radius;
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            aa(g2);
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, radius, radius);
            g2.setPaint(new GradientPaint(0, 0, from, w, h, to));
            g2.fill(shape);
            if (line != null) {
                g2.setColor(line);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(shape);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static class RoundButton extends JButton {
        enum Kind {
            PRIMARY, SECONDARY, GHOST, DANGER
        }

        private Kind kind;

        RoundButton(String text, Kind kind) {
            this(text, kind, 18, 9);
        }

        RoundButton(String text, Kind kind, int padX, int padY) {
            super(text);
            this.kind = kind;
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(padY, padX, padY, padX));
            setFont(UiTheme.font(13, java.awt.Font.BOLD));
            setIconTextGap(8);
            updateForeground();
        }

        void setKind(Kind kind) {
            this.kind = kind;
            updateForeground();
            repaint();
        }

        private void updateForeground() {
            Color color = switch (kind) {
                case PRIMARY -> UiTheme.ON_ACCENT;
                case SECONDARY -> UiTheme.TEXT;
                case GHOST -> UiTheme.ACCENT_BRIGHT;
                case DANGER -> UiTheme.BTN_DANGER_TEXT;
            };
            setForeground(color);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            aa(g2);
            int w = getWidth();
            int h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 14, 14);
            boolean pressed = getModel().isPressed();
            boolean hover = getModel().isRollover() && isEnabled();
            if (!isEnabled()) {
                g2.setColor(UiTheme.alpha(kind == Kind.PRIMARY ? UiTheme.ACCENT : UiTheme.CARD_HOVER, 65));
                g2.fill(shape);
                g2.setColor(UiTheme.alpha(UiTheme.TEXT, 190));
            } else {
                switch (kind) {
                    case PRIMARY -> {
                        Color a = hover ? new Color(0x5EEAD4) : UiTheme.ACCENT;
                        Color b = hover ? new Color(0x7DD3FC) : UiTheme.SKY;
                        if (pressed) {
                            a = a.darker();
                            b = b.darker();
                        }
                        g2.setPaint(new GradientPaint(0, 0, a, w, h, b));
                        g2.fill(shape);
                        g2.setColor(new Color(255, 255, 255, 35));
                        g2.drawLine(14, 1, w - 14, 1);
                    }
                    case SECONDARY -> {
                        g2.setColor(pressed ? UiTheme.INPUT : hover ? UiTheme.BTN_SECONDARY_HOVER : UiTheme.BTN_SECONDARY);
                        g2.fill(shape);
                        g2.setColor(hover ? UiTheme.ACCENT : UiTheme.BTN_SECONDARY_BORDER);
                        g2.draw(shape);
                    }
                    case GHOST -> {
                        if (hover || pressed) {
                            g2.setColor(UiTheme.alpha(UiTheme.ACCENT, pressed ? 42 : 26));
                            g2.fill(shape);
                        }
                    }
                    case DANGER -> {
                        g2.setColor(pressed ? UiTheme.BTN_DANGER_BG : hover ? UiTheme.BTN_DANGER_HOVER : UiTheme.BTN_DANGER_BG);
                        g2.fill(shape);
                        g2.setColor(UiTheme.BTN_DANGER_BORDER);
                        g2.draw(shape);
                    }
                }
            }
            if (isFocusOwner() && isEnabled()) {
                g2.setColor(UiTheme.alpha(UiTheme.ACCENT_BRIGHT, 140));
                g2.draw(new RoundRectangle2D.Float(2f, 2f, w - 4f, h - 4f, 12, 12));
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static final class NavButton extends JButton {
        private final Icons.Kind iconKind;
        private boolean active;

        NavButton(String text, Icons.Kind iconKind) {
            super(text);
            this.iconKind = iconKind;
            setHorizontalAlignment(SwingConstants.LEFT);
            setIconTextGap(12);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(11, 15, 11, 12));
            setFont(UiTheme.font(14, java.awt.Font.PLAIN));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            setIcon(new Icons.Line(iconKind, UiTheme.MUTED));
            setForeground(UiTheme.MUTED);
            addChangeListener(e -> updateStyle());
            updateStyle();
        }

        void setActive(boolean active) {
            this.active = active;
            updateStyle();
        }

        private void updateStyle() {
            Color color = active ? UiTheme.TEXT : getModel().isRollover() ? UiTheme.TEXT_SOFT : UiTheme.MUTED;
            setForeground(color);
            setIcon(new Icons.Line(iconKind, active ? UiTheme.ACCENT : color));
            setFont(UiTheme.font(14, active ? java.awt.Font.BOLD : java.awt.Font.PLAIN));
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            aa(g2);
            int w = getWidth();
            int h = getHeight();
            if (active || getModel().isRollover()) {
                g2.setColor(active ? UiTheme.alpha(UiTheme.ACCENT, 28) : UiTheme.OVERLAY_HOVER);
                g2.fill(new RoundRectangle2D.Float(0, 0, w, h, 13, 13));
            }
            if (active) {
                g2.setColor(UiTheme.ACCENT);
                g2.fill(new RoundRectangle2D.Float(1, 11, 3, h - 22, 3, 3));
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static final class Badge extends JLabel {
        private Color color;

        Badge() {
            setOpaque(false);
            setFont(UiTheme.font(12, java.awt.Font.BOLD));
            setBorder(BorderFactory.createEmptyBorder(6, 11, 6, 13));
            setIconTextGap(7);
            setState("未连接", UiTheme.MUTED);
        }

        void setState(String text, Color color) {
            this.color = color;
            setText(text);
            setForeground(color);
            setIcon(new Icons.Dot(color, 8));
            revalidate();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            aa(g2);
            g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 34));
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), getHeight(), getHeight()));
            g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 85));
            g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f,
                    getHeight() - 1f, getHeight() - 1f));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static final class StatTile extends RoundPanel {
        final JLabel value = new JLabel("0");

        StatTile(String title, Color accent) {
            super(UiTheme.CARD, UiTheme.BORDER_SOFT, 16);
            setLayout(new java.awt.BorderLayout(0, 7));
            setBorder(BorderFactory.createEmptyBorder(14, 16, 13, 16));
            JLabel titleLabel = new JLabel(title);
            titleLabel.setFont(UiTheme.font(12, java.awt.Font.PLAIN));
            titleLabel.setForeground(UiTheme.MUTED);
            add(titleLabel, java.awt.BorderLayout.NORTH);
            JPanel bottom = new JPanel(new java.awt.BorderLayout());
            bottom.setOpaque(false);
            value.setFont(UiTheme.font(26, java.awt.Font.BOLD));
            value.setForeground(UiTheme.TEXT);
            bottom.add(value, java.awt.BorderLayout.WEST);
            JPanel dotWrap = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 0, 8));
            dotWrap.setOpaque(false);
            dotWrap.add(new JLabel(new Icons.Dot(accent, 8)));
            bottom.add(dotWrap, java.awt.BorderLayout.EAST);
            add(bottom, java.awt.BorderLayout.CENTER);
        }
    }

    static final class Icons {
        enum Kind {
            HOME, ROUTES, SETTINGS, LOGS, SHIELD, GLOBE, EXTERNAL, CHECK
        }

        static final class Dot implements Icon {
            private final Color color;
            private final int size;

            Dot(Color color, int size) {
                this.color = color;
                this.size = size;
            }

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                aa(g2);
                g2.setColor(color);
                g2.fill(new Ellipse2D.Float(x, y, size, size));
                g2.dispose();
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        }

        static final class Line implements Icon {
            private final Kind kind;
            private final Color color;
            private final int size;

            Line(Kind kind, Color color) {
                this(kind, color, 18);
            }

            Line(Kind kind, Color color, int size) {
                this.kind = kind;
                this.color = color;
                this.size = size;
            }

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                aa(g2);
                g2.translate(x, y);
                double s = size / 24.0;
                g2.scale(s, s);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                switch (kind) {
                    case HOME -> {
                        g2.draw(new Path2D.Double() {{
                            moveTo(3, 11); lineTo(12, 3); lineTo(21, 11);
                        }});
                        g2.draw(new java.awt.geom.RoundRectangle2D.Double(5.5, 10, 13, 10, 3, 3));
                        g2.drawLine(10, 20, 10, 14);
                        g2.drawLine(14, 20, 14, 14);
                    }
                    case ROUTES -> {
                        g2.drawLine(4, 6, 20, 6);
                        g2.drawLine(4, 12, 20, 12);
                        g2.drawLine(4, 18, 20, 18);
                        g2.fillOval(7, 3, 6, 6);
                        g2.fillOval(13, 9, 6, 6);
                        g2.fillOval(6, 15, 6, 6);
                    }
                    case SETTINGS -> {
                        for (int i = 0; i < 3; i++) {
                            int yy = 5 + i * 7;
                            g2.drawLine(3, yy, 21, yy);
                            int kx = i == 0 ? 9 : i == 1 ? 16 : 11;
                            g2.setColor(UiTheme.CARD);
                            g2.fillOval(kx - 3, yy - 3, 6, 6);
                            g2.setColor(color);
                            g2.drawOval(kx - 3, yy - 3, 6, 6);
                        }
                    }
                    case LOGS -> {
                        g2.draw(new java.awt.geom.RoundRectangle2D.Double(5, 3, 14, 18, 3, 3));
                        g2.drawLine(8, 8, 16, 8);
                        g2.drawLine(8, 12, 16, 12);
                        g2.drawLine(8, 16, 13, 16);
                    }
                    case SHIELD -> drawShield(g2, color);
                    case GLOBE -> {
                        g2.drawOval(3, 3, 18, 18);
                        g2.drawOval(8, 3, 8, 18);
                        g2.drawLine(3, 12, 21, 12);
                        g2.drawLine(5, 7, 19, 7);
                        g2.drawLine(5, 17, 19, 17);
                    }
                    case EXTERNAL -> {
                        g2.drawLine(8, 16, 19, 5);
                        g2.drawLine(11, 5, 19, 5);
                        g2.drawLine(19, 5, 19, 13);
                        g2.draw(new java.awt.geom.RoundRectangle2D.Double(4, 9, 9, 11, 2, 2));
                    }
                    case CHECK -> {
                        g2.drawLine(4, 12, 10, 18);
                        g2.drawLine(10, 18, 20, 6);
                    }
                }
                g2.dispose();
            }

            private static void drawShield(Graphics2D g2, Color color) {
                Path2D shield = new Path2D.Double();
                shield.moveTo(12, 3);
                shield.lineTo(20, 6);
                shield.lineTo(20, 12);
                shield.curveTo(20, 17, 16, 20, 12, 22);
                shield.curveTo(8, 20, 4, 17, 4, 12);
                shield.lineTo(4, 6);
                shield.closePath();
                g2.setColor(color);
                g2.draw(shield);
                Path2D bolt = new Path2D.Double();
                bolt.moveTo(13, 8);
                bolt.lineTo(9, 13);
                bolt.lineTo(12, 13);
                bolt.lineTo(11, 17);
                bolt.lineTo(15, 12);
                bolt.lineTo(12, 12);
                bolt.closePath();
                g2.fill(bolt);
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        }

        static final class Logo implements Icon {
            private final int size;

            Logo(int size) {
                this.size = size;
            }

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                aa(g2);
                g2.translate(x, y);
                RoundRectangle2D base = new RoundRectangle2D.Float(0, 0, size, size, size * 0.34f, size * 0.34f);
                g2.setPaint(new GradientPaint(0, 0, UiTheme.ACCENT, size, size, UiTheme.SKY));
                g2.fill(base);
                g2.setColor(new Color(255, 255, 255, 42));
                g2.draw(new RoundRectangle2D.Float(0.7f, 0.7f, size - 1.4f, size - 1.4f,
                        size * 0.34f, size * 0.34f));
                double s = size / 24.0;
                g2.translate(size * 0.18, size * 0.18);
                g2.scale(s * 0.64, s * 0.64);
                g2.setColor(new Color(0x04201E));
                Path2D shield = new Path2D.Double();
                shield.moveTo(12, 2);
                shield.lineTo(21, 5.5);
                shield.lineTo(21, 12);
                shield.curveTo(21, 17.2, 16.8, 20.5, 12, 22.5);
                shield.curveTo(7.2, 20.5, 3, 17.2, 3, 12);
                shield.lineTo(3, 5.5);
                shield.closePath();
                g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(shield);
                Path2D bolt = new Path2D.Double();
                bolt.moveTo(13, 7);
                bolt.lineTo(9, 13);
                bolt.lineTo(12, 13);
                bolt.lineTo(11, 18);
                bolt.lineTo(15.5, 11.8);
                bolt.lineTo(12.5, 11.8);
                bolt.closePath();
                g2.fill(bolt);
                g2.dispose();
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        }
    }
}
