package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.border.EmptyBorder;

/**
 * Relay Air 原生 Swing 组件库：圆角卡片、按钮、胶囊标签、输入框与滚动容器。
 *
 * <p>所有组件都按传入的 {@link RelayAirTheme.Palette} 自绘，不依赖系统主题或
 * 浏览器。切换主题时整页重建，因此这些组件无需支持运行时换色。</p>
 */
final class RelayAirWidgets {
    private RelayAirWidgets() {
    }

    static class RoundPanel extends JPanel {
        final RelayAirTheme.Palette palette;
        final int arc;
        Color fill;
        Color border;
        Color shadow;
        boolean drawShadow;
        boolean drawBorder = true;

        RoundPanel(RelayAirTheme.Palette palette, int arc, Color fill, Color border) {
            this.palette = palette;
            this.arc = arc;
            this.fill = fill;
            this.border = border;
            setOpaque(false);
        }

        RoundPanel withShadow(Color shadow) {
            this.shadow = shadow;
            this.drawShadow = shadow != null;
            return this;
        }

        void setCardColors(Color fill, Color border) {
            this.fill = fill;
            this.border = border;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                int w = getWidth();
                int h = getHeight();
                if (w <= 0 || h <= 0) {
                    return;
                }
                if (drawShadow && shadow != null) {
                    for (int i = 2; i >= 1; i--) {
                        g.setColor(RelayAirTheme.alpha(shadow, Math.max(4, shadow.getAlpha() / (i + 2))));
                        g.fill(new RoundRectangle2D.Double(0, 3.0 + i, w, h - 3.0, arc, arc));
                    }
                }
                if (fill != null) {
                    g.setColor(fill);
                    g.fill(new RoundRectangle2D.Double(0, 0, w, h, arc, arc));
                }
                if (drawBorder && border != null) {
                    g.setColor(border);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(new RoundRectangle2D.Double(0.5, 0.5, w - 1.0, h - 1.0, arc, arc));
                }
            } finally {
                g.dispose();
            }
            super.paintComponent(graphics);
        }
    }

    /** 圆角卡片：默认白/深色卡片背景 + 1px 边框；可单独开启阴影。 */
    static class Card extends RoundPanel {
        Card(RelayAirTheme.Palette palette, int arc) {
            super(palette, arc, palette.card, palette.line);
        }

        Card(RelayAirTheme.Palette palette) {
            this(palette, 20);
        }
    }

    enum ButtonStyle {
        PRIMARY, SECONDARY, GHOST, SOFT, DANGER, WARM
    }

    static final class RelayButton extends JButton {
        private final RelayAirTheme.Palette palette;
        private final ButtonStyle style;
        private final String icon;
        private final int arc;
        private boolean hover;
        private boolean pressed;

        RelayButton(RelayAirTheme.Palette palette, String text, ButtonStyle style, String icon, boolean small) {
            super(text);
            this.palette = palette;
            this.style = style;
            this.icon = icon;
            this.arc = small ? 10 : 12;
            setFont(RelayAirTheme.font(small ? 11.5f : 12.5f, Font.BOLD));
            setBorder(new EmptyBorder(small ? 8 : 11, small ? 12 : 17, small ? 8 : 11, small ? 12 : 17));
            setBorderPainted(false);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    pressed = false;
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    pressed = true;
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    pressed = false;
                    repaint();
                }
            });
        }

        RelayButton(RelayAirTheme.Palette palette, String text, ButtonStyle style, String icon) {
            this(palette, text, style, icon, false);
        }

        RelayButton(RelayAirTheme.Palette palette, String text, ButtonStyle style) {
            this(palette, text, style, null, false);
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            int width = fm.stringWidth(getText()) + in.left + in.right;
            int height = fm.getHeight() + in.top + in.bottom - 2;
            if (icon != null) {
                width += 20;
                height = Math.max(height, 36);
            }
            return new Dimension(width, Math.max(height, 34));
        }

        private Color background() {
            boolean disabled = !isEnabled();
            return switch (style) {
                case PRIMARY -> disabled ? RelayAirTheme.mix(palette.blue, palette.card, 0.55f)
                        : pressed ? palette.blueDark : hover ? RelayAirTheme.mix(palette.blue, Color.WHITE, 0.10f)
                        : palette.blue;
                case SECONDARY -> disabled ? palette.cardSoft : pressed ? palette.cardSoft
                        : hover ? RelayAirTheme.mix(palette.card, palette.ink, 0.035f) : palette.card;
                case GHOST -> hover ? palette.navHover : null;
                case SOFT -> disabled ? palette.cardSoft : hover ? RelayAirTheme.mix(palette.blueSoft, palette.blue, 0.08f)
                        : palette.blueSoft;
                case DANGER -> hover ? palette.redSoft : null;
                case WARM -> disabled ? palette.cardSoft : hover ? RelayAirTheme.mix(palette.warmSoft, palette.warm, 0.06f)
                        : palette.warmSoft;
            };
        }

        private Color foreground() {
            if (!isEnabled()) {
                return palette.faint;
            }
            return switch (style) {
                case PRIMARY -> Color.WHITE;
                case SECONDARY -> palette.ink;
                case GHOST -> palette.text;
                case SOFT -> palette.blue;
                case DANGER -> palette.red;
                case WARM -> palette.warm;
            };
        }

        private Color outline() {
            return switch (style) {
                case SECONDARY -> palette.lineStrong;
                case SOFT -> palette.blueLine;
                case WARM -> RelayAirTheme.alpha(palette.warm, 55);
                default -> null;
            };
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                Color bg = background();
                if (bg != null) {
                    g.setColor(bg);
                    g.fill(new RoundRectangle2D.Double(0, 1, getWidth(), getHeight() - 1, arc, arc));
                }
                Color outline = outline();
                if (outline != null) {
                    g.setColor(outline);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(new RoundRectangle2D.Double(0.5, 1.5, getWidth() - 1.0, getHeight() - 2.0, arc, arc));
                }
                FontMetrics fm = g.getFontMetrics(getFont());
                Color fg = foreground();
                int textWidth = fm.stringWidth(getText());
                int iconWidth = icon == null ? 0 : 16;
                int gap = icon == null ? 0 : 7;
                int total = textWidth + iconWidth + gap;
                int x = (getWidth() - total) / 2;
                int baseline = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                if (icon != null) {
                    RelayAirIcons.paint(g, icon, x, (getHeight() - 16) / 2, 16, fg);
                    x += iconWidth + gap;
                }
                g.setColor(fg);
                g.setFont(getFont());
                g.drawString(getText(), x, baseline);
            } finally {
                g.dispose();
            }
        }
    }

    static final class IconButton extends JButton {
        private final RelayAirTheme.Palette palette;
        private final String icon;
        private final int iconSize;
        private final int boxSize;
        private boolean hover;

        IconButton(RelayAirTheme.Palette palette, String icon, String tooltip, int boxSize, int iconSize) {
            this.palette = palette;
            this.icon = icon;
            this.boxSize = boxSize;
            this.iconSize = iconSize;
            setToolTipText(tooltip);
            setBorder(new EmptyBorder(0, 0, 0, 0));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(boxSize, boxSize));
            setMinimumSize(new Dimension(boxSize, boxSize));
            setMaximumSize(new Dimension(boxSize, boxSize));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                if (hover) {
                    g.setColor(palette.navHover);
                    g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 11, 11));
                }
                RelayAirIcons.paint(g, icon, (getWidth() - iconSize) / 2, (getHeight() - iconSize) / 2,
                        iconSize, isEnabled() ? palette.text : palette.faint);
            } finally {
                g.dispose();
            }
        }
    }

    /** 顶部导航项：未选中灰色，选中深色加底部蓝色短横线。 */
    static final class NavButton extends JButton {
        private final RelayAirTheme.Palette palette;
        private final boolean active;
        private boolean hover;

        NavButton(RelayAirTheme.Palette palette, String text, boolean active) {
            super(text);
            this.palette = palette;
            this.active = active;
            setFont(RelayAirTheme.font(13f, active ? Font.BOLD : Font.PLAIN));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(18, 10, 16, 10));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            return new Dimension(fm.stringWidth(getText()) + in.left + in.right, 64);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                if (active) {
                    g.setColor(palette.blue);
                    g.fill(new RoundRectangle2D.Double(14 + 8, getHeight() - 3.0,
                            getWidth() - 2 * (14 + 8), 3, 3, 3));
                }
                g.setFont(getFont());
                g.setColor(active ? palette.ink : hover ? palette.ink2 : palette.muted);
                FontMetrics fm = g.getFontMetrics();
                int x = (getWidth() - fm.stringWidth(getText())) / 2;
                int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent() - 1;
                g.drawString(getText(), x, y);
            } finally {
                g.dispose();
            }
        }
    }

    /** 圆角胶囊标签，可带状态圆点。 */
    static final class Pill extends JLabel {
        private final RelayAirTheme.Palette palette;
        private final Color bg;
        private final Color fg;
        private final Color border;
        private final boolean dot;
        private final Color dotColor;

        Pill(RelayAirTheme.Palette palette, Color bg, Color fg, Color border, boolean dot, Color dotColor) {
            super();
            this.palette = palette;
            this.bg = bg;
            this.fg = fg;
            this.border = border;
            this.dot = dot;
            this.dotColor = dotColor;
            setFont(RelayAirTheme.font(10.5f, Font.BOLD));
            setForeground(fg);
            setBorder(new EmptyBorder(6, dot ? 22 : 10, 6, 10));
            setOpaque(false);
            setHorizontalAlignment(SwingConstants.CENTER);
        }

        void setPillText(String text) {
            setText(text);
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            Insets in = getInsets();
            String text = getText() == null ? "" : getText();
            return new Dimension(fm.stringWidth(text) + in.left + in.right,
                    Math.max(28, fm.getHeight() + in.top + in.bottom - 2));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(bg);
                g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), getHeight(), getHeight()));
                if (border != null) {
                    g.setColor(border);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1.0, getHeight() - 1.0,
                            getHeight(), getHeight()));
                }
                if (dot) {
                    g.setColor(dotColor == null ? fg : dotColor);
                    g.fill(new java.awt.geom.Ellipse2D.Double(9, getHeight() / 2.0 - 3, 6, 6));
                }
                g.setFont(getFont());
                g.setColor(fg);
                FontMetrics fm = g.getFontMetrics();
                int x = dot ? 20 : (getWidth() - fm.stringWidth(getText())) / 2;
                int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                g.drawString(getText() == null ? "" : getText(), x, y);
            } finally {
                g.dispose();
            }
        }
    }

    static final class RelayTextField extends JTextField {
        private final RelayAirTheme.Palette palette;
        private final String placeholder;
        private boolean hover;

        RelayTextField(RelayAirTheme.Palette palette, String placeholder) {
            this.palette = palette;
            this.placeholder = placeholder;
            setOpaque(false);
            setForeground(palette.ink);
            setCaretColor(palette.blue);
            setSelectionColor(RelayAirTheme.alpha(palette.blue, 80));
            setFont(RelayAirTheme.font(12f, Font.PLAIN));
            setBorder(new EmptyBorder(0, 14, 0, 14));
            setPreferredSize(new Dimension(280, 40));
            setMinimumSize(new Dimension(120, 40));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(palette.inputBg);
                g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 12, 12));
                Color outline = isFocusOwner() ? palette.blue : hover ? palette.lineStrong : palette.line;
                g.setColor(outline);
                g.setStroke(new BasicStroke(isFocusOwner() ? 1.4f : 1f));
                g.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1.0, getHeight() - 1.0, 12, 12));
            } finally {
                g.dispose();
            }
            super.paintComponent(graphics);
            if (getText() == null || getText().isEmpty()) {
                Graphics2D p = (Graphics2D) graphics.create();
                try {
                    RelayAirTheme.antialias(p);
                    p.setColor(palette.faint);
                    p.setFont(getFont());
                    FontMetrics fm = p.getFontMetrics();
                    Insets in = getInsets();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    p.drawString(placeholder, in.left, y);
                } finally {
                    p.dispose();
                }
            }
        }
    }

    static final class RelayPasswordField extends JPasswordField {
        private final RelayAirTheme.Palette palette;
        private final String placeholder;

        RelayPasswordField(RelayAirTheme.Palette palette, String placeholder) {
            this.palette = palette;
            this.placeholder = placeholder;
            setOpaque(false);
            setForeground(palette.ink);
            setCaretColor(palette.blue);
            setFont(RelayAirTheme.mono(12f));
            setBorder(new EmptyBorder(0, 14, 0, 14));
            setPreferredSize(new Dimension(280, 40));
            setEchoChar('•');
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(palette.inputBg);
                g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 12, 12));
                g.setColor(isFocusOwner() ? palette.blue : palette.line);
                g.setStroke(new BasicStroke(isFocusOwner() ? 1.4f : 1f));
                g.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1.0, getHeight() - 1.0, 12, 12));
            } finally {
                g.dispose();
            }
            super.paintComponent(graphics);
            if (getPassword().length == 0) {
                Graphics2D p = (Graphics2D) graphics.create();
                try {
                    RelayAirTheme.antialias(p);
                    p.setColor(palette.faint);
                    p.setFont(RelayAirTheme.font(12f, Font.PLAIN));
                    FontMetrics fm = p.getFontMetrics();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    p.drawString(placeholder, getInsets().left, y);
                } finally {
                    p.dispose();
                }
            }
        }
    }

    static JScrollPane scroll(JComponent view, Color background) {
        JScrollPane pane = new JScrollPane(view);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.setOpaque(false);
        pane.getViewport().setOpaque(false);
        pane.getViewport().setBackground(background);
        pane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        pane.getVerticalScrollBar().setUnitIncrement(16);
        pane.getVerticalScrollBar().setOpaque(false);
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        pane.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        return pane;
    }

    /** 纵向堆叠容器：在 JScrollPane 中横向铺满视口，避免列表被按首选宽度居中/偏移。 */
    static final class VerticalStack extends JPanel implements Scrollable {
        VerticalStack() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(java.awt.Rectangle visibleRect, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(java.awt.Rectangle visibleRect, int orientation, int direction) {
            return 64;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }
}
