package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;
import org.shadowrelay.core.api.ApiMessages;

/**
 * Relay Air 原生 Swing 界面。
 *
 * <p>不依赖浏览器/WebView/Edge：窗口、导航、卡片、流图、表单与主题全部由 Java2D
 * 与 Swing 在本机绘制。页面在切换或连接状态变化时重建，每秒只刷新指标文本；
 * 业务动作通过 {@link RelayUiSource} 在后台线程完成，不阻塞 EDT。</p>
 */
final class RelayAirFrame extends JFrame {
    private static final String[] NAV_KEYS = {"connect", "rules", "config", "channels", "activity"};
    private static final String[] NAV_LABELS = {"连接", "分流规则", "节点配置", "通道", "活动"};

    private final RelayUiSource source;
    private final Runnable onExit;
    private RelayAirTheme.Palette p;
    private String theme;
    private String currentPage = "connect";
    private RelayController.State lastState;
    private boolean busy;
    private boolean closing;
    private JPanel root;
    private JPanel topbarPanel;
    private JPanel contentHost;
    private Page activePage;
    private Timer ticker;
    private JLabel topLatency;
    private JLabel topUp;
    private JLabel topDown;
    private StatusChip statusChip;
    private List<RelayController.ChannelView> channelCache;
    private boolean channelsLoading;
    private String channelsError;

    RelayAirFrame(RelayUiSource source, Runnable onExit) {
        this.source = Objects.requireNonNull(source, "source");
        this.onExit = onExit;
        this.theme = normalizeTheme(source.theme());
        this.lastState = source.state();
        RelayAirTheme.install(theme);
        this.p = RelayAirTheme.palette(theme);
        setTitle("ShadowRelay · Relay Air");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setIconImage(loadWindowIcon());
        getContentPane().setPreferredSize(new Dimension(1220, 800));
        root = new JPanel(new BorderLayout());
        root.setBackground(p.bg);
        contentHost = new JPanel(new BorderLayout());
        contentHost.setOpaque(false);
        root.add(contentHost, BorderLayout.CENTER);
        root.setPreferredSize(new Dimension(1220, 800));
        setContentPane(root);
        rebuildTopbar();
        rebuildContent();
        pack();
        Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        if (usable.width > 0 && usable.height > 0) {
            setSize(Math.min(getWidth(), usable.width), Math.min(getHeight(), usable.height));
            setMinimumSize(new Dimension(Math.min(1120, usable.width), Math.min(780, usable.height)));
        } else {
            setMinimumSize(new Dimension(1120, 780));
        }
        setLocationRelativeTo(null);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                requestExit();
            }
        });
        ticker = new Timer(1000, e -> tick());
        ticker.start();
    }

    // ------------------------------------------------------------------
    // 顶层结构与刷新
    // ------------------------------------------------------------------

    void showPage(String key) {
        String next = "rules".equals(key) || "config".equals(key) || "channels".equals(key)
                || "activity".equals(key) || "preferences".equals(key) ? key : "connect";
        if ("channels".equals(next)) {
            channelCache = null;
            channelsError = null;
            channelsLoading = false;
        }
        currentPage = next;
        rebuildTopbar();
        rebuildContent();
    }

    String currentPage() {
        return currentPage;
    }

    /** 仅用于离屏视觉回归：停止定时器并释放窗口，不触发退出流程。 */
    void disposeForPreview() {
        if (ticker != null) {
            ticker.stop();
        }
        dispose();
    }

    private void tick() {
        if (closing) {
            return;
        }
        String actualTheme = normalizeTheme(source.theme());
        if (!actualTheme.equals(theme)) {
            applyTheme(actualTheme);
            return;
        }
        updateTopbar();
        RelayController.State state = source.state();
        if (state != lastState) {
            lastState = state;
            rebuildContent();
            return;
        }
        if (activePage != null) {
            activePage.refreshLive();
        }
    }

    private void applyTheme(String requested) {
        String next = normalizeTheme(requested);
        theme = next;
        RelayAirTheme.install(next);
        p = RelayAirTheme.palette(next);
        root.setBackground(p.bg);
        lastState = source.state();
        rebuildTopbar();
        rebuildContent();
    }

    private static String normalizeTheme(String value) {
        return RelayAirTheme.DARK.equalsIgnoreCase(value) ? RelayAirTheme.DARK : RelayAirTheme.LIGHT;
    }

    private void rebuildTopbar() {
        if (topbarPanel != null) {
            root.remove(topbarPanel);
        }
        topbarPanel = new TopBar();
        root.add(topbarPanel, BorderLayout.NORTH);
        root.revalidate();
        root.repaint();
        updateTopbar();
    }

    private void rebuildContent() {
        Page next;
        switch (currentPage) {
            case "rules" -> next = new RulesPage();
            case "config" -> next = new ConfigPage();
            case "channels" -> next = new ChannelsPage();
            case "activity" -> next = new ActivityPage();
            case "preferences" -> next = new PreferencesPage();
            default -> next = new ConnectPage();
        }
        activePage = next;
        contentHost.removeAll();
        contentHost.add(RelayAirWidgets.scroll(next, p.bg), BorderLayout.CENTER);
        contentHost.revalidate();
        contentHost.repaint();
    }

    private void updateTopbar() {
        if (topLatency == null) {
            return;
        }
        topLatency.setText(RelayAirTheme.fmtLatency(source.latencyMs()));
        boolean hasTraffic = source.state() == RelayController.State.CONNECTED || source.latencyMs() >= 0;
        topUp.setText(hasTraffic ? RelayAirTheme.fmtRate(source.speedUpBps()) : "—");
        topDown.setText(hasTraffic ? RelayAirTheme.fmtRate(source.speedDownBps()) : "—");
        statusChip.update(source.state(), source.mode());
    }

    private BufferedImage loadWindowIcon() {
        try (var in = RelayAirFrame.class.getResourceAsStream(
                "/org/shadowrelay/client/assets/icon-256.png")) {
            return in == null ? null : ImageIO.read(in);
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 顶栏
    // ------------------------------------------------------------------

    private final class TopBar extends JPanel {
        TopBar() {
            setOpaque(false);
            setLayout(new BorderLayout());
            setBorder(new EmptyBorder(0, 22, 0, 12));
            setPreferredSize(new Dimension(1200, 64));
            JPanel left = transparentX();
            BrandMark mark = new BrandMark();
            left.add(mark);
            left.add(Box.createHorizontalStrut(10));
            JPanel brandText = transparentY();
            brandText.add(Box.createVerticalGlue());
            brandText.add(label("ShadowRelay", 16f, Font.BOLD, p.ink));
            brandText.add(Box.createVerticalStrut(1));
            brandText.add(monoLabel("WINDOWS VPN", 8f, p.muted));
            brandText.add(Box.createVerticalGlue());
            left.add(brandText);
            left.add(Box.createHorizontalStrut(22));
            for (int i = 0; i < NAV_KEYS.length; i++) {
                String key = NAV_KEYS[i];
                RelayAirWidgets.NavButton nav = new RelayAirWidgets.NavButton(p, NAV_LABELS[i],
                        currentPage.equals(key));
                nav.addActionListener(e -> showPage(key));
                left.add(nav);
            }
            add(left, BorderLayout.WEST);

            JPanel right = transparentX();
            right.add(new MetricChip("bolt", "延迟", topLatency = label("—", 10.5f, Font.BOLD, p.ink)));
            right.add(Box.createHorizontalStrut(6));
            right.add(new MetricChip("up", "上行", topUp = label("—", 10.5f, Font.BOLD, p.ink)));
            right.add(Box.createHorizontalStrut(6));
            right.add(new MetricChip("down", "下行", topDown = label("—", 10.5f, Font.BOLD, p.ink)));
            right.add(Box.createHorizontalStrut(8));
            statusChip = new StatusChip();
            right.add(statusChip);
            right.add(Box.createHorizontalStrut(6));
            RelayAirWidgets.IconButton gear = new RelayAirWidgets.IconButton(p, "gear", "偏好设置", 34, 18);
            gear.addActionListener(e -> showPage("preferences"));
            right.add(gear);
            add(right, BorderLayout.EAST);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(p.topbar);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(p.line);
                g.fillRect(0, getHeight() - 1, getWidth(), 1);
            } finally {
                g.dispose();
            }
        }
    }

    private final class MetricChip extends RelayAirWidgets.RoundPanel {
        MetricChip(String icon, String name, JLabel value) {
            super(p, 12, p.card, p.line);
            setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
            setBorder(new EmptyBorder(6, 9, 6, 10));
            setAlignmentY(Component.CENTER_ALIGNMENT);
            IconCanvas iconCanvas = new IconCanvas(icon, 13, p.muted);
            iconCanvas.setAlignmentY(Component.CENTER_ALIGNMENT);
            add(iconCanvas);
            add(Box.createHorizontalStrut(5));
            JLabel nameLabel = label(name, 10f, Font.PLAIN, p.muted);
            nameLabel.setAlignmentY(Component.CENTER_ALIGNMENT);
            add(nameLabel);
            add(Box.createHorizontalStrut(6));
            value.setAlignmentY(Component.CENTER_ALIGNMENT);
            add(value);
            setMaximumSize(new Dimension(240, 38));
        }
    }

    private final class StatusChip extends RelayAirWidgets.RoundPanel {
        private final JLabel text = label("未连接", 10.5f, Font.BOLD, p.muted);
        private final Dot dot = new Dot(6, p.faint);

        StatusChip() {
            super(p, 12, p.card, p.line);
            setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
            setBorder(new EmptyBorder(6, 9, 6, 12));
            setAlignmentY(Component.CENTER_ALIGNMENT);
            dot.setAlignmentY(Component.CENTER_ALIGNMENT);
            text.setAlignmentY(Component.CENTER_ALIGNMENT);
            add(dot);
            add(Box.createHorizontalStrut(7));
            add(text);
            setMaximumSize(new Dimension(220, 38));
        }

        void update(RelayController.State state, String mode) {
            Color bg;
            Color fg;
            Color border;
            Color dotColor;
            String label;
            if (state == RelayController.State.CONNECTED) {
                bg = p.greenSoft;
                fg = p.greenInk;
                border = RelayAirTheme.alpha(p.green, 70);
                dotColor = p.green;
                label = "已连接 · " + RelayAirTheme.modeLabel(mode, true);
            } else if (state == RelayController.State.CONNECTING) {
                bg = p.warmSoft;
                fg = p.warm;
                border = RelayAirTheme.alpha(p.warm, 60);
                dotColor = p.warm;
                label = "正在连接…";
            } else if (state == RelayController.State.ERROR) {
                bg = p.redSoft;
                fg = p.redInk;
                border = RelayAirTheme.alpha(p.red, 60);
                dotColor = p.red;
                label = "连接失败";
            } else {
                bg = p.card;
                fg = p.muted;
                border = p.line;
                dotColor = p.faint;
                label = "未连接";
            }
            setCardColors(bg, border);
            text.setForeground(fg);
            text.setText(label);
            dot.setColor(dotColor);
        }
    }

    private final class BrandMark extends JComponent {
        BrandMark() {
            setPreferredSize(new Dimension(38, 38));
            setMinimumSize(new Dimension(38, 38));
            setMaximumSize(new Dimension(38, 38));
            setAlignmentY(Component.CENTER_ALIGNMENT);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                int s = Math.min(getWidth(), getHeight());
                g.setPaint(new GradientPaint(0, 0, p.blue, s, s, p.violet));
                g.fill(new RoundRectangle2D.Double(0, 0, s, s, 12, 12));
                RelayAirIcons.paint(g, "bolt", (s - 22) / 2, (s - 22) / 2, 22, Color.WHITE);
            } finally {
                g.dispose();
            }
        }
    }

    // ------------------------------------------------------------------
    // 原生基础组件
    // ------------------------------------------------------------------

    private static final class Dot extends JComponent {
        private final int size;
        private Color color;

        Dot(int size, Color color) {
            this.size = size;
            this.color = color;
            setOpaque(false);
            setPreferredSize(new Dimension(size, size));
            setMinimumSize(new Dimension(size, size));
            setMaximumSize(new Dimension(size, size));
        }

        void setColor(Color color) {
            this.color = color;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(color);
                g.fill(new Ellipse2D.Double((getWidth() - size) / 2.0, (getHeight() - size) / 2.0, size, size));
            } finally {
                g.dispose();
            }
        }
    }

    private static final class IconCanvas extends JComponent {
        private final String icon;
        private final int size;
        private final Color color;

        IconCanvas(String icon, int size, Color color) {
            this.icon = icon;
            this.size = size;
            this.color = color;
            setOpaque(false);
            setPreferredSize(new Dimension(size, size));
            setMinimumSize(new Dimension(size, size));
            setMaximumSize(new Dimension(size, size));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirIcons.paint(g, icon, 0, 0, size, color);
            } finally {
                g.dispose();
            }
        }
    }

    private static final class IconBadge extends JComponent {
        private final String icon;
        private final Color bg;
        private final Color fg;
        private final int box;
        private final int iconSize;

        IconBadge(String icon, Color bg, Color fg, int box) {
            this(icon, bg, fg, box, Math.round(box * 0.48f));
        }

        IconBadge(String icon, Color bg, Color fg, int box, int iconSize) {
            this.icon = icon;
            this.bg = bg;
            this.fg = fg;
            this.box = box;
            this.iconSize = iconSize;
            setOpaque(false);
            setPreferredSize(new Dimension(box, box));
            setMinimumSize(new Dimension(box, box));
            setMaximumSize(new Dimension(box, box));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setColor(bg);
                g.fill(new RoundRectangle2D.Double(0, 0, box, box, box * 0.34, box * 0.34));
                RelayAirIcons.paint(g, icon, (box - iconSize) / 2, (box - iconSize) / 2, iconSize, fg);
            } finally {
                g.dispose();
            }
        }
    }

    private final class RadioDot extends JComponent {
        private final boolean selected;

        RadioDot(boolean selected) {
            this.selected = selected;
            setOpaque(false);
            setPreferredSize(new Dimension(20, 20));
            setMinimumSize(new Dimension(20, 20));
            setMaximumSize(new Dimension(20, 20));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                g.setStroke(new BasicStroke(selected ? 2f : 1.3f));
                g.setColor(selected ? p.blue : p.lineStrong);
                g.draw(new Ellipse2D.Double(3, 3, 14, 14));
                if (selected) {
                    g.setColor(p.blue);
                    g.fill(new Ellipse2D.Double(7, 7, 6, 6));
                }
            } finally {
                g.dispose();
            }
        }
    }

    private JComponent letterChip(String letter, boolean ip) {
        JComponent chip = new JComponent() {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    RelayAirTheme.antialias(g);
                    g.setColor(ip ? p.violetSoft : p.blueSoft);
                    g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 9, 9));
                    if (ip) {
                        RelayAirIcons.paint(g, "server", 8, 8, 14, p.violet);
                    } else {
                        g.setFont(RelayAirTheme.font(12f, Font.BOLD));
                        g.setColor(p.blue);
                        FontMetrics fm = g.getFontMetrics();
                        g.drawString(letter, (getWidth() - fm.stringWidth(letter)) / 2,
                                (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                    }
                } finally {
                    g.dispose();
                }
            }
        };
        chip.setOpaque(false);
        chip.setPreferredSize(new Dimension(30, 30));
        chip.setMinimumSize(new Dimension(30, 30));
        chip.setMaximumSize(new Dimension(30, 30));
        return chip;
    }

    // ------------------------------------------------------------------
    // 页面基类与公共片段
    // ------------------------------------------------------------------

    private abstract class Page extends JPanel implements Scrollable {
        Page() {
            setOpaque(false);
            setLayout(new BorderLayout(0, 16));
            setBorder(new EmptyBorder(16, 32, 18, 32));
        }

        void refreshLive() {
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 120;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            java.awt.Container parent = getParent();
            return parent instanceof javax.swing.JViewport viewport
                    && getPreferredSize().height <= viewport.getHeight();
        }
    }

    private JPanel buildHeader(String breadcrumb, String title, String subtitle, JComponent right) {
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JPanel left = transparentY();
        left.add(label(breadcrumb, 9f, Font.PLAIN, p.muted));
        left.add(Box.createVerticalStrut(4));
        left.add(label(title, 24f, Font.BOLD, p.ink));
        left.add(Box.createVerticalStrut(3));
        left.add(label(subtitle, 11f, Font.PLAIN, p.muted));
        header.add(left, BorderLayout.WEST);
        if (right != null) {
            header.add(right, BorderLayout.EAST);
        }
        return header;
    }

    private JPanel serverMetaPill(boolean configured, String extra) {
        JPanel right = transparentY();
        right.setAlignmentX(Component.RIGHT_ALIGNMENT);
        String host = configured ? source.serverHost() + ":" + source.serverPort() : "未配置服务器";
        RelayAirWidgets.Pill pill = new RelayAirWidgets.Pill(p, p.card, p.ink2, p.line, true,
                configured ? p.green : p.faint);
        pill.setText(host + (extra == null || extra.isBlank() ? "" : " · " + extra));
        pill.setAlignmentX(Component.RIGHT_ALIGNMENT);
        pill.setMaximumSize(pill.getPreferredSize());
        right.add(pill);
        right.add(Box.createVerticalStrut(6));
        JLabel line1 = label(configured ? "服务器配置已同步" : "尚未配置连接", 9.5f, Font.PLAIN, p.muted);
        line1.setAlignmentX(Component.RIGHT_ALIGNMENT);
        right.add(line1);
        JLabel line2 = label(configured ? "规则保存在服务器" : "请导入 bootstrap 或手动填写", 9.5f,
                Font.PLAIN, p.faint);
        line2.setAlignmentX(Component.RIGHT_ALIGNMENT);
        right.add(line2);
        return right;
    }

    private JTextArea para(String text, int columns, float px, Color color, int rows) {
        JTextArea area = new JTextArea(text);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setEditable(false);
        area.setFocusable(false);
        area.setOpaque(false);
        area.setBorder(null);
        area.setFont(RelayAirTheme.font(px, Font.PLAIN));
        area.setForeground(color);
        area.setColumns(columns);
        area.setRows(rows);
        area.setAlignmentX(Component.LEFT_ALIGNMENT);
        area.setMaximumSize(new Dimension(1800, Math.round(px * 1.55f * rows) + 6));
        return area;
    }

    private static JPanel transparentX() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
        return panel;
    }

    private static JPanel transparentY() {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        return panel;
    }

    private static JLabel label(String text, float px, int style, Color color) {
        return RelayAirTheme.label(text, px, style, color);
    }

    private static JLabel monoLabel(String text, float px, Color color) {
        return RelayAirTheme.monoLabel(text, px, color);
    }

    private static Component gap(int height) {
        return Box.createRigidArea(new Dimension(0, height));
    }

    /** BoxLayout 默认会按 alignmentX 居中/右对齐子组件；需要整列左对齐时显式统一。 */
    private static void leftAlign(JPanel panel) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JComponent component) {
                component.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
        }
    }

    /** 锁住一列子组件的首选高度，避免 BoxLayout 在固定高度卡片里把文字/步骤拉开。 */
    private static void lockHeights(JPanel panel) {
        for (Component child : panel.getComponents()) {
            if (child instanceof JComponent component) {
                component.setMaximumSize(new Dimension(Integer.MAX_VALUE, component.getPreferredSize().height));
            }
        }
    }

    /** 给复合卡片（含标签/图标子组件）整块安装点击，避免点到文字时丢失事件。 */
    private static void addClickListener(Component component, MouseAdapter listener) {
        component.addMouseListener(listener);
        if (component instanceof java.awt.Container container) {
            for (Component child : container.getComponents()) {
                addClickListener(child, listener);
            }
        }
    }

    // ------------------------------------------------------------------
    // 异步操作与弹窗
    // ------------------------------------------------------------------

    private <T> void runAsync(Callable<T> task, Consumer<T> success, Consumer<Throwable> failure) {
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                try {
                    T value = get();
                    if (success != null) {
                        success.accept(value);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    if (failure != null) {
                        failure.accept(e);
                    }
                } catch (ExecutionException e) {
                    if (failure != null) {
                        failure.accept(e.getCause() == null ? e : e.getCause());
                    } else {
                        showError("操作失败", message(e.getCause() == null ? e : e.getCause()));
                    }
                }
            }
        }.execute();
    }

    private static String message(Throwable error) {
        if (error == null) {
            return "未知错误";
        }
        String text = error.getMessage();
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }

    private void showError(String title, String text) {
        JOptionPane.showMessageDialog(this, text, title, JOptionPane.ERROR_MESSAGE);
    }

    private void showElevateInfo() {
        JOptionPane.showMessageDialog(this, source.elevateMessage(), "需要管理员权限",
                JOptionPane.INFORMATION_MESSAGE);
    }

    private void toast(String text) {
        if (!isShowing()) {
            return;
        }
        try {
            JWindow window = new JWindow(this);
            RelayAirWidgets.RoundPanel panel = new RelayAirWidgets.RoundPanel(p, 14, p.card, p.line)
                    .withShadow(p.shadow);
            panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
            panel.setBorder(new EmptyBorder(10, 14, 10, 16));
            IconCanvas check = new IconCanvas("check", 16, p.green);
            check.setAlignmentY(Component.CENTER_ALIGNMENT);
            panel.add(check);
            panel.add(Box.createHorizontalStrut(8));
            JLabel label = label(text, 11f, Font.PLAIN, p.ink);
            panel.add(label);
            window.setContentPane(panel);
            window.pack();
            Point base = getLocationOnScreen();
            window.setLocation(base.x + getWidth() - window.getWidth() - 30,
                    base.y + getHeight() - window.getHeight() - 28);
            window.setAlwaysOnTop(true);
            window.setFocusableWindowState(false);
            window.setVisible(true);
            Timer hide = new Timer(2600, e -> window.dispose());
            hide.setRepeats(false);
            hide.start();
        } catch (RuntimeException ignored) {
        }
    }

    private void showBootstrapDialog() {
        if (source.state() == RelayController.State.CONNECTED
                || source.state() == RelayController.State.CONNECTING) {
            showError("导入失败", "请先断开 VPN 再导入连接配置");
            return;
        }
        JFileChooser chooser = new JFileChooser(source.configDir().toFile());
        chooser.setDialogTitle("选择 client-bootstrap.json");
        chooser.setFileFilter(new FileNameExtensionFilter("ShadowRelay bootstrap (*.json)", "json"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path file = chooser.getSelectedFile().toPath();
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            runAsync(() -> {
                source.importBootstrap(content);
                return null;
            }, ignored -> {
                channelCache = null;
                channelsError = null;
                toast("bootstrap 配置已导入");
                rebuildTopbar();
                rebuildContent();
            }, error -> showError("导入失败", message(error)));
        } catch (IOException e) {
            showError("导入失败", message(e));
        }
    }

    private void showManualDialog() {
        if (source.state() == RelayController.State.CONNECTED
                || source.state() == RelayController.State.CONNECTING) {
            showError("无法修改", "请先断开 VPN 再修改连接配置");
            return;
        }
        JDialog dialog = new JDialog(this, "连接服务器", true);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        RelayAirTheme.Palette dp = p;
        JPanel content = new JPanel();
        content.setBackground(dp.bg);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(new EmptyBorder(20, 24, 20, 24));

        content.add(label("连接服务器", 19f, Font.BOLD, dp.ink));
        content.add(gap(4));
        content.add(para("手动填写服务器地址与证书指纹。规则与网络配置仍由服务器提供，不会保存到本机。",
                36, 10.5f, dp.muted, 2));
        content.add(gap(14));
        RelayAirWidgets.RelayTextField host = new RelayAirWidgets.RelayTextField(dp, "例如 203.0.113.10 或 vpn.example.com");
        host.setText(source.serverHost() == null ? "" : source.serverHost());
        RelayAirWidgets.RelayTextField port = new RelayAirWidgets.RelayTextField(dp, "例如 19443");
        port.setText(source.serverPort() > 0 ? String.valueOf(source.serverPort()) : "19443");
        RelayAirWidgets.RelayTextField pin = new RelayAirWidgets.RelayTextField(dp, "64 位证书 SHA-256 指纹");
        pin.setText(source.serverPin() == null ? "" : source.serverPin());
        RelayAirWidgets.RelayPasswordField token = new RelayAirWidgets.RelayPasswordField(dp, "客户端令牌");
        token.setText(source.loadToken() == null ? "" : source.loadToken());
        content.add(field(dp, "服务器地址", host));
        content.add(gap(10));
        content.add(field(dp, "端口", port));
        content.add(gap(10));
        content.add(field(dp, "证书 SHA-256 指纹", pin));
        content.add(gap(10));
        content.add(field(dp, "客户端令牌", token));
        content.add(gap(8));
        JLabel error = label(" ", 10f, Font.PLAIN, dp.red);
        content.add(error);
        content.add(gap(8));
        JPanel actions = transparentX();
        actions.add(Box.createHorizontalGlue());
        RelayAirWidgets.RelayButton cancel = new RelayAirWidgets.RelayButton(dp, "取消",
                RelayAirWidgets.ButtonStyle.SECONDARY, null, true);
        cancel.addActionListener(e -> dialog.dispose());
        RelayAirWidgets.RelayButton save = new RelayAirWidgets.RelayButton(dp, "保存并应用",
                RelayAirWidgets.ButtonStyle.PRIMARY, null, false);
        save.addActionListener(e -> {
            String hostText = host.getText().trim();
            int portNumber;
            try {
                portNumber = Integer.parseInt(port.getText().trim());
            } catch (NumberFormatException ex) {
                error.setText("端口必须是数字");
                return;
            }
            String pinText = pin.getText().trim();
            String tokenText = new String(token.getPassword());
            if (tokenText.isBlank()) {
                tokenText = source.loadToken();
            }
            String finalToken = tokenText;
            save.setEnabled(false);
            cancel.setEnabled(false);
            error.setText("正在保存…");
            runAsync(() -> {
                source.updateConnection(hostText, portNumber, pinText, finalToken);
                return null;
            }, ignored -> {
                dialog.dispose();
                channelCache = null;
                channelsError = null;
                toast("连接配置已保存");
                rebuildTopbar();
                rebuildContent();
            }, ex -> {
                save.setEnabled(true);
                cancel.setEnabled(true);
                error.setText(message(ex));
            });
        });
        actions.add(cancel);
        actions.add(Box.createHorizontalStrut(8));
        actions.add(save);
        content.add(actions);
        dialog.setContentPane(content);
        dialog.getContentPane().setPreferredSize(new Dimension(520, 560));
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private JPanel field(RelayAirTheme.Palette dp, String name, JComponent field) {
        JPanel row = transparentY();
        row.add(label(name, 10.5f, Font.BOLD, dp.text));
        row.add(gap(5));
        field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        row.add(field);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private void requestExit() {
        if (closing) {
            return;
        }
        boolean live = source.state() == RelayController.State.CONNECTED
                || source.state() == RelayController.State.CONNECTING;
        if (live) {
            int choice = JOptionPane.showConfirmDialog(this,
                    "正在使用 VPN。退出会断开连接并恢复系统网络，确定退出？",
                    "ShadowRelay", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (choice != JOptionPane.YES_OPTION) {
                return;
            }
        }
        closing = true;
        if (ticker != null) {
            ticker.stop();
        }
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() {
                try {
                    source.disconnect();
                } catch (RuntimeException ignored) {
                }
                try {
                    source.close();
                } catch (RuntimeException ignored) {
                }
                return null;
            }

            @Override
            protected void done() {
                dispose();
                if (onExit != null) {
                    onExit.run();
                }
            }
        }.execute();
    }

    // ------------------------------------------------------------------
    // 连接页
    // ------------------------------------------------------------------

    private final class ConnectPage extends Page {
        private Sparkline spark;
        private JLabel durationLabel;
        private JLabel latencyLabel;
        private JLabel upLabel;
        private JLabel downLabel;
        private ServerHeldCard serverHeldCard;
        private RecentCard recentCard;
        private FlowDiagram flowDiagram;
        private StagePanel stage;

        ConnectPage() {
            JComponent right = serverMetaPill(source.serverConfigured(),
                    source.serverConfig() == null ? "" : RelayAirTheme.fmtConfigVersion(
                            source.serverConfig().configVersion()));
            add(buildHeader("CONNECTION  /  连接", "连接",
                    "所有应用的流量先进入 Windows VPN，再由它决定从哪里出口。", right), BorderLayout.NORTH);

            JPanel body = transparentY();
            JPanel modes = new JPanel(new GridLayout(1, 2, 14, 0));
            modes.setOpaque(false);
            boolean global = "global".equalsIgnoreCase(source.mode());
            modes.add(new ModeCard(false, !global));
            modes.add(new ModeCard(true, global));
            modes.setAlignmentX(Component.LEFT_ALIGNMENT);
            modes.setMaximumSize(new Dimension(Integer.MAX_VALUE, 118));
            modes.setPreferredSize(new Dimension(1100, 118));
            body.add(modes);
            body.add(gap(12));

            JComponent hero;
            if (!source.serverConfigured()) {
                hero = new SetupHero();
            } else {
                stage = new StagePanel();
                hero = stage;
            }
            hero.setAlignmentX(Component.LEFT_ALIGNMENT);
            hero.setMaximumSize(new Dimension(Integer.MAX_VALUE, 262));
            hero.setPreferredSize(new Dimension(1100, 262));
            body.add(hero);
            body.add(gap(12));

            JPanel bottom = new JPanel(new GridLayout(1, 3, 14, 0));
            bottom.setOpaque(false);
            bottom.setAlignmentX(Component.LEFT_ALIGNMENT);
            bottom.setMaximumSize(new Dimension(Integer.MAX_VALUE, 204));
            bottom.setPreferredSize(new Dimension(1100, 204));
            serverHeldCard = new ServerHeldCard();
            bottom.add(serverHeldCard);
            bottom.add(new CaptureCard());
            recentCard = new RecentCard();
            bottom.add(recentCard);
            body.add(bottom);

            add(body, BorderLayout.CENTER);
        }

        @Override
        void refreshLive() {
            if (stage != null) {
                stage.refreshLive();
            }
            if (serverHeldCard != null) {
                serverHeldCard.refreshLive();
            }
            if (recentCard != null) {
                recentCard.refreshLive();
            }
        }
    }

    private final class ModeCard extends RelayAirWidgets.RoundPanel {
        private final boolean global;
        private final boolean selected;
        private boolean hover;

        ModeCard(boolean global, boolean selected) {
            super(p, 18, selected ? p.cardBlue : p.card, selected ? p.blue : p.line);
            this.global = global;
            this.selected = selected;
            setLayout(new BorderLayout(0, 7));
            setBorder(new EmptyBorder(13, 16, 11, 16));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            JPanel top = transparentX();
            IconBadge badge = new IconBadge(global ? "globe" : "split",
                    global ? p.violetSoft : p.blueSoft, global ? p.violet : p.blue, 42);
            badge.setAlignmentY(Component.CENTER_ALIGNMENT);
            top.add(badge);
            top.add(Box.createHorizontalStrut(12));
            JPanel texts = transparentY();
            texts.add(Box.createVerticalGlue());
            texts.add(monoLabel(global ? "02 / GLOBAL" : "01 / SMART", 8.5f, p.muted));
            texts.add(Box.createVerticalStrut(2));
            texts.add(label(global ? "全局模式" : "智能模式", 17.5f, Font.BOLD, p.ink));
            texts.add(Box.createVerticalStrut(2));
            texts.add(label(global ? "忽略规则，所有应用和流量都经服务器出去。" : "规则命中走服务器，其余保持本机直连。",
                    10f, Font.PLAIN, p.text));
            texts.add(Box.createVerticalGlue());
            top.add(texts);
            top.add(Box.createHorizontalGlue());
            RadioDot radio = new RadioDot(selected);
            radio.setAlignmentY(Component.CENTER_ALIGNMENT);
            top.add(radio);
            add(top, BorderLayout.CENTER);

            JPanel foot = transparentX();
            foot.add(label(global ? "所有流量 → 服务器" : "规则内 → 服务器  其余 → 直连", 9f, Font.PLAIN, p.muted));
            foot.add(Box.createHorizontalGlue());
            RelayAirWidgets.Pill tag = global
                    ? new RelayAirWidgets.Pill(p, p.warmSoft, p.warm, RelayAirTheme.alpha(p.warm, 45), false, null)
                    : new RelayAirWidgets.Pill(p, p.blueSoft, p.blue, p.blueLine, false, null);
            tag.setText(global ? "全流量" : "推荐");
            tag.setFont(RelayAirTheme.font(9f, Font.BOLD));
            tag.setBorder(new EmptyBorder(3, 8, 3, 8));
            foot.add(tag);
            add(foot, BorderLayout.SOUTH);
            addClickListener(this, new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    chooseMode(global ? "global" : "smart");
                }

                @Override
                public void mouseEntered(MouseEvent e) {
                    hover = true;
                    if (!selected) {
                        setCardColors(p.cardSoft, p.lineStrong);
                    }
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hover = false;
                    if (!selected) {
                        setCardColors(p.card, p.line);
                    }
                }
            });
        }
    }

    private void chooseMode(String next) {
        if (busy) {
            return;
        }
        if (next.equalsIgnoreCase(source.mode())) {
            return;
        }
        busy = true;
        runAsync(() -> source.setMode(next), mode -> {
            busy = false;
            lastState = source.state();
            toast("已切换到" + RelayAirTheme.modeLabel(mode, false));
            rebuildTopbar();
            rebuildContent();
        }, error -> {
            busy = false;
            showError("切换模式失败", message(error));
        });
    }

    private void connectNow() {
        if (busy) {
            return;
        }
        busy = true;
        runAsync(() -> {
            source.connect();
            return null;
        }, ignored -> {
            busy = false;
            lastState = source.state();
            rebuildTopbar();
            rebuildContent();
        }, error -> {
            busy = false;
            lastState = source.state();
            showError("连接失败", message(error));
            rebuildTopbar();
            rebuildContent();
        });
    }

    private void disconnectNow() {
        if (busy) {
            return;
        }
        busy = true;
        runAsync(() -> {
            source.disconnect();
            return null;
        }, ignored -> {
            busy = false;
            lastState = source.state();
            toast("已断开 VPN，系统网络已恢复");
            rebuildTopbar();
            rebuildContent();
        }, error -> {
            busy = false;
            lastState = source.state();
            showError("断开失败", message(error));
            rebuildTopbar();
            rebuildContent();
        });
    }

    private final class StagePanel extends RelayAirWidgets.RoundPanel {
        private JLabel durationLabel;
        private JLabel latencyLabel;
        private JLabel upLabel;
        private JLabel downLabel;
        private Sparkline spark;
        private FlowDiagram flowDiagram;

        StagePanel() {
            super(p, 22, p.card, p.line);
            withShadow(p.shadow);
            setLayout(new BorderLayout(12, 0));
            setBorder(new EmptyBorder(15, 21, 13, 16));
            boolean connected = source.state() == RelayController.State.CONNECTED;
            buildLeft(connected);
            flowDiagram = new FlowDiagram();
            flowDiagram.setPreferredSize(new Dimension(620, 220));
            add(flowDiagram, BorderLayout.CENTER);
            if (connected) {
                refreshLive();
            }
        }

        private void buildLeft(boolean connected) {
            JPanel left = transparentY();
            left.setPreferredSize(new Dimension(420, 0));
            if (connected) {
                JPanel stateRow = transparentX();
                Dot dot = new Dot(7, p.green);
                dot.setAlignmentY(Component.CENTER_ALIGNMENT);
                stateRow.add(dot);
                stateRow.add(Box.createHorizontalStrut(7));
                JLabel live = label("已连接", 10f, Font.BOLD, p.text);
                stateRow.add(live);
                stateRow.add(Box.createHorizontalStrut(10));
                durationLabel = monoLabel("00:00:00", 10f, p.muted);
                stateRow.add(durationLabel);
                stateRow.add(Box.createHorizontalStrut(10));
                stateRow.add(label("主通道 01", 9.5f, Font.PLAIN, p.faint));
                left.add(stateRow);
                left.add(gap(5));
                boolean global = "global".equalsIgnoreCase(source.mode());
                left.add(label(global ? "全局转发中" : "智能分流中", 24f, Font.BOLD, p.ink));
                left.add(gap(2));
                left.add(para(global
                        ? "所有公网 TCP 流量都经服务器；本机与私网目标保持直连。"
                        : "命中规则的连接去你的服务器，其余的留在本机——所有应用都先过 Windows VPN 这一道门。",
                        45, 10.5f, p.text, 2));
                left.add(gap(4));
                RelayAirWidgets.RoundPanel stats = new RelayAirWidgets.RoundPanel(p, 14, p.cardSoft, p.line);
                stats.setLayout(new BoxLayout(stats, BoxLayout.Y_AXIS));
                stats.setBorder(new EmptyBorder(7, 11, 6, 11));
                stats.setAlignmentX(Component.LEFT_ALIGNMENT);
                stats.setMaximumSize(new Dimension(Integer.MAX_VALUE, 82));
                JPanel metrics = new JPanel(new GridLayout(1, 3, 8, 0));
                metrics.setOpaque(false);
                latencyLabel = metricBox(metrics, "延迟", "—");
                upLabel = metricBox(metrics, "上行", "—");
                downLabel = metricBox(metrics, "下行", "—");
                stats.add(metrics);
                spark = new Sparkline(p);
                spark.setPreferredSize(new Dimension(320, 18));
                spark.setMinimumSize(new Dimension(120, 18));
                spark.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
                spark.setAlignmentX(Component.LEFT_ALIGNMENT);
                stats.add(Box.createVerticalStrut(2));
                stats.add(spark);
                left.add(stats);
                left.add(Box.createVerticalStrut(8));
                JPanel actionRow = transparentX();
                RelayAirWidgets.RelayButton disconnect = new RelayAirWidgets.RelayButton(p, "断开 VPN",
                        RelayAirWidgets.ButtonStyle.PRIMARY, "power");
                disconnect.addActionListener(e -> disconnectNow());
                actionRow.add(disconnect);
                actionRow.add(Box.createHorizontalStrut(10));
                JLabel hint = label("切换模式会重启接管约 1 秒", 9.3f, Font.PLAIN, p.faint);
                hint.setAlignmentY(Component.CENTER_ALIGNMENT);
                actionRow.add(hint);
                left.add(actionRow);
                left.add(Box.createVerticalGlue());
            } else {
                RelayController.State state = source.state();
                Color dotColor = state == RelayController.State.ERROR ? p.red
                        : state == RelayController.State.CONNECTING ? p.warm : p.faint;
                String stateText = state == RelayController.State.ERROR ? "连接失败"
                        : state == RelayController.State.CONNECTING ? "正在连接…" : "尚未连接";
                JPanel stateRow = transparentX();
                Dot dot = new Dot(7, dotColor);
                dot.setAlignmentY(Component.CENTER_ALIGNMENT);
                stateRow.add(dot);
                stateRow.add(Box.createHorizontalStrut(7));
                stateRow.add(label(stateText, 10f, Font.BOLD, p.text));
                left.add(stateRow);
                left.add(gap(5));
                String title = state == RelayController.State.CONNECTING ? "正在接管 Windows 网络…"
                        : state == RelayController.State.ERROR ? "连接没有成功" : "让 Windows VPN 接管流量";
                left.add(label(title, 23f, Font.BOLD, p.ink));
                left.add(gap(2));
                String desc;
                if (state == RelayController.State.ERROR) {
                    desc = source.lastError() == null || source.lastError().isBlank()
                            ? "连接被中断，请检查服务器与管理员权限后重试。" : source.lastError();
                } else if (state == RelayController.State.CONNECTING) {
                    desc = "正在启动 Wintun 虚拟网卡与本地代理；第一次接管通常需要 2–5 秒。";
                } else {
                    desc = "开启后所有应用的 TCP 流量都先经过 Windows VPN：命中规则走服务器，其余本机直连。";
                }
                left.add(para(desc, 45, 10.5f, state == RelayController.State.ERROR ? p.redInk : p.text, 2));
                left.add(gap(10));
                JPanel actionRow = transparentX();
                if (state == RelayController.State.CONNECTING) {
                    RelayAirWidgets.RelayButton button = new RelayAirWidgets.RelayButton(p, "正在连接…",
                            RelayAirWidgets.ButtonStyle.PRIMARY, "refresh");
                    button.setEnabled(false);
                    actionRow.add(button);
                } else {
                    RelayAirWidgets.RelayButton connect = new RelayAirWidgets.RelayButton(p,
                            state == RelayController.State.ERROR ? "重试连接" : "开启 Windows VPN",
                            RelayAirWidgets.ButtonStyle.PRIMARY, "power");
                    connect.addActionListener(e -> connectNow());
                    actionRow.add(connect);
                }
                if (!source.isAdministrator() || !source.engineAvailable()) {
                    actionRow.add(Box.createHorizontalStrut(8));
                    RelayAirWidgets.RelayButton help = new RelayAirWidgets.RelayButton(p, "查看处理办法",
                            RelayAirWidgets.ButtonStyle.SECONDARY, null, true);
                    help.addActionListener(e -> showElevateInfo());
                    actionRow.add(help);
                }
                left.add(actionRow);
                left.add(gap(8));
                if (!source.isAdministrator()) {
                    left.add(label("需要管理员权限：请通过 ShadowRelay.cmd 启动。", 9.5f, Font.PLAIN, p.warm));
                } else if (!source.engineAvailable()) {
                    left.add(label("未找到引擎组件：" + source.engineDir(), 9.5f, Font.PLAIN, p.redInk));
                } else {
                    left.add(label("网络接管：Wintun 虚拟网卡 · 系统路由与 DNS", 9.5f, Font.PLAIN, p.faint));
                }
                left.add(Box.createVerticalGlue());
            }
            leftAlign(left);
            add(left, BorderLayout.WEST);
        }

        private JLabel metricBox(JPanel parent, String name, String value) {
            JPanel cell = transparentY();
            cell.add(label(name, 8.5f, Font.PLAIN, p.muted));
            JLabel valueLabel = label(value, 11f, Font.BOLD, p.ink2);
            cell.add(Box.createVerticalStrut(1));
            cell.add(valueLabel);
            parent.add(cell);
            return valueLabel;
        }

        void refreshLive() {
            if (latencyLabel == null) {
                return;
            }
            durationLabel.setText(RelayAirTheme.fmtDuration(source.connectedSeconds()));
            latencyLabel.setText(RelayAirTheme.fmtLatency(source.latencyMs()));
            upLabel.setText(RelayAirTheme.fmtRate(source.speedUpBps()));
            downLabel.setText(RelayAirTheme.fmtRate(source.speedDownBps()));
            spark.add(source.latencyMs());
            flowDiagram.repaint();
        }
    }

    private final class Sparkline extends JComponent {
        private final List<Long> samples = new ArrayList<>();
        private final RelayAirTheme.Palette tp;

        Sparkline(RelayAirTheme.Palette tp) {
            this.tp = tp;
            setOpaque(false);
        }

        void add(long latencyMs) {
            samples.add(Math.max(0L, latencyMs));
            while (samples.size() > 40) {
                samples.remove(0);
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            if (samples.isEmpty() || getWidth() <= 0) {
                return;
            }
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                long min = Long.MAX_VALUE;
                long max = Long.MIN_VALUE;
                for (Long value : samples) {
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                }
                if (max == min) {
                    max = min + 1;
                }
                Path2D path = new Path2D.Double();
                for (int i = 0; i < samples.size(); i++) {
                    double x = samples.size() == 1 ? getWidth() / 2.0
                            : i * (getWidth() - 1.0) / (samples.size() - 1);
                    double y = getHeight() - 2 - (samples.get(i) - min) * (getHeight() - 4.0) / (max - min);
                    if (i == 0) {
                        path.moveTo(x, y);
                    } else {
                        path.lineTo(x, y);
                    }
                }
                g.setColor(tp.blue);
                g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(path);
            } finally {
                g.dispose();
            }
        }
    }

    private final class FlowDiagram extends JComponent {
        FlowDiagram() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                int w = getWidth();
                int h = getHeight();
                if (w < 260 || h < 100) {
                    return;
                }
                boolean connected = source.state() == RelayController.State.CONNECTED;
                boolean global = "global".equalsIgnoreCase(source.mode());
                Color fg = connected ? p.ink2 : p.muted;
                Color sub = connected ? p.muted : p.faint;
                Color line = connected ? p.lineStrong : p.line;
                int appW = Math.min(124, Math.max(112, w / 6));
                int appH = 98;
                int vpnW = 158;
                int vpnH = 110;
                int gapA = 22;
                int gapB = 24;
                int appX = 0;
                int appY = (h - appH) / 2;
                int vpnX = appW + gapA;
                int vpnY = (h - vpnH) / 2;
                int lanesX = vpnX + vpnW + gapB;
                int lanesW = Math.max(120, w - lanesX);
                int cy = h / 2;

                // 应用卡片
                drawCard(g, appX, appY, appW, appH, 14, p.cardSoft, p.line);
                g.setFont(RelayAirTheme.mono(8f));
                g.setColor(sub);
                g.drawString("FROM PC", appX + 11, appY + 18);
                g.setFont(RelayAirTheme.font(12.5f, Font.BOLD));
                g.setColor(fg);
                g.drawString("所有应用", appX + 11, appY + 40);
                String[] chips = {"浏览器", "终端"};
                int chipX = appX + 9;
                int chipY = appY + 51;
                g.setFont(RelayAirTheme.font(8f, Font.PLAIN));
                FontMetrics chipMetrics = g.getFontMetrics();
                for (String chip : chips) {
                    int cw = chipMetrics.stringWidth(chip) + 12;
                    g.setColor(p.card);
                    g.fill(new RoundRectangle2D.Double(chipX, chipY, cw, 20, 10, 10));
                    g.setColor(p.line);
                    g.draw(new RoundRectangle2D.Double(chipX + .5, chipY + .5, cw - 1, 19, 10, 10));
                    g.setColor(p.muted);
                    g.drawString(chip, chipX + 6, chipY + 14);
                    chipX += cw + 4;
                }
                g.setColor(sub);
                g.setFont(RelayAirTheme.font(8.5f, Font.PLAIN));
                g.drawString("先进入虚拟网卡", appX + 11, appY + 88);

                // VPN 卡片
                drawCard(g, vpnX, vpnY, vpnW, vpnH, 16, p.cardBlue, p.blueLine);
                g.setFont(RelayAirTheme.mono(8f));
                g.setColor(sub);
                g.drawString("CAPTURE", vpnX + 14, vpnY - 8);
                g.setColor(connected ? p.blue : p.faint);
                g.fill(new RoundRectangle2D.Double(vpnX + 12, vpnY + 14, 32, 32, 11, 11));
                RelayAirIcons.paint(g, "shield", vpnX + 20, vpnY + 22, 16, Color.WHITE);
                g.setFont(RelayAirTheme.font(12f, Font.BOLD));
                g.setColor(fg);
                g.drawString("Windows VPN", vpnX + 50, vpnY + 30);
                g.setFont(RelayAirTheme.font(8.5f, Font.PLAIN));
                g.setColor(sub);
                g.drawString("Wintun · 全局流量", vpnX + 50, vpnY + 46);
                g.setColor(connected ? p.green : p.faint);
                g.fill(new Ellipse2D.Double(vpnX + 14, vpnY + 73, 6, 6));
                g.setColor(connected ? p.greenInk : sub);
                g.setFont(RelayAirTheme.font(9f, Font.PLAIN));
                g.drawString(connected ? "接管正常" : "尚未接管", vpnX + 25, vpnY + 79);
                g.setColor(sub);
                g.setFont(RelayAirTheme.font(8.5f, Font.PLAIN));
                g.drawString(global ? "规则不参与分流" : "智能分流 · 规则优先", vpnX + 14, vpnY + 99);

                // 箭头：应用 → VPN
                drawArrow(g, appX + appW + 5, cy, vpnX - 5, cy, line);
                String host = source.serverConfigured() ? source.serverHost() : "未配置服务器";

                if (!global) {
                    int laneH = 54;
                    int laneGap = 10;
                    int total = laneH * 2 + laneGap;
                    int y1 = (h - total) / 2;
                    int y2 = y1 + laneH + laneGap;
                    drawBranch(g, vpnX + vpnW + 4, cy, lanesX - 8, y1 + laneH / 2, line);
                    drawBranch(g, vpnX + vpnW + 4, cy, lanesX - 8, y2 + laneH / 2, line);
                    drawLane(g, lanesX, y1, lanesW, laneH, p.cardBlue, p.blueLine,
                            "命中规则 " + (source.domains().size() + source.ipCidrs().size()),
                            connected ? "服务器 " + shortHost(host, lanesW < 270 ? 6 : 20) : "等待连接",
                            connected ? p.blue : p.faint, connected);
                    drawLane(g, lanesX, y2, lanesW, laneH, p.cardSoft, p.line,
                            "未命中规则 " + Math.max(0, source.directConnections()),
                            connected ? "本机直连" : "等待连接", connected ? p.muted : p.faint, connected);
                } else {
                    int laneH = 78;
                    int y1 = (h - laneH) / 2;
                    drawArrow(g, vpnX + vpnW + 4, cy, lanesX - 8, cy, line);
                    drawLane(g, lanesX, y1, lanesW, laneH, p.cardBlue, p.blueLine,
                            "全部 TCP 流量", connected ? "服务器 " + shortHost(host, lanesW < 270 ? 6 : 20) : "等待连接",
                            connected ? p.blue : p.faint, connected);
                }
            } finally {
                g.dispose();
            }
        }

        private void drawLane(Graphics2D g, int x, int y, int w, int h, Color fill, Color border,
                              String title, String right, Color rightColor, boolean active) {
            drawCard(g, x, y, w, h, 12, fill, border);
            boolean twoLines = h > 60;
            g.setFont(RelayAirTheme.font(10.5f, Font.BOLD));
            g.setColor(active ? p.ink2 : p.muted);
            g.drawString(title, x + 13, y + (twoLines ? 30 : 23));
            if (twoLines) {
                g.setFont(RelayAirTheme.font(8.8f, Font.PLAIN));
                g.setColor(active ? p.muted : p.faint);
                g.drawString("经服务器转发", x + 13, y + 48);
            }
            FontMetrics fm = g.getFontMetrics(RelayAirTheme.font(9f, Font.BOLD));
            g.setFont(RelayAirTheme.font(9f, Font.BOLD));
            int rightWidth = fm.stringWidth(right);
            int rx = x + w - 13 - rightWidth;
            g.setColor(rightColor);
            g.fill(new Ellipse2D.Double(rx - 10, y + (twoLines ? 19 : 15), 5, 5));
            g.drawString(right, rx, y + (twoLines ? 27 : 23));
            if (twoLines) {
                g.setColor(p.faint);
                g.setFont(RelayAirTheme.font(8.5f, Font.PLAIN));
                g.drawString("智能规则已暂时忽略", x + 13, y + 66);
            }
        }

        private void drawCard(Graphics2D g, double x, double y, double w, double h, double arc,
                              Color fill, Color border) {
            g.setColor(fill);
            g.fill(new RoundRectangle2D.Double(x, y, w, h, arc, arc));
            g.setColor(border);
            g.setStroke(new BasicStroke(1f));
            g.draw(new RoundRectangle2D.Double(x + .5, y + .5, w - 1, h - 1, arc, arc));
        }

        private void drawArrow(Graphics2D g, double x1, double y1, double x2, double y2, Color color) {
            g.setColor(color);
            g.setStroke(new BasicStroke(1.4f));
            g.draw(new Line2D.Double(x1, y1, x2, y2));
            g.draw(new Line2D.Double(x2 - 5, y2 - 4, x2, y2));
            g.draw(new Line2D.Double(x2 - 5, y2 + 4, x2, y2));
        }

        private void drawBranch(Graphics2D g, double x1, double y1, double x2, double y2, Color color) {
            g.setColor(color);
            g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            double mid = x1 + 12;
            Path2D path = new Path2D.Double();
            path.moveTo(x1, y1);
            path.lineTo(mid, y1);
            path.lineTo(mid + 8, y2);
            path.lineTo(x2 - 5, y2);
            g.draw(path);
            g.draw(new Line2D.Double(x2 - 10, y2 - 4, x2, y2));
            g.draw(new Line2D.Double(x2 - 10, y2 + 4, x2, y2));
        }

        private String shortHost(String host, int maxChars) {
            if (host == null) {
                return "";
            }
            return host.length() > maxChars ? host.substring(0, Math.max(1, maxChars - 1)) + "…" : host;
        }
    }

    private final class SetupHero extends RelayAirWidgets.RoundPanel {
        SetupHero() {
            super(p, 22, p.cardBlue, p.blueLine);
            setLayout(new BorderLayout(20, 0));
            setBorder(new EmptyBorder(20, 22, 18, 22));
            JPanel left = transparentY();
            left.add(label("FIRST RUN / 首次启用", 9f, Font.PLAIN, p.blue));
            left.add(gap(6));
            left.add(label("先连接一台服务器", 23f, Font.BOLD, p.ink));
            left.add(gap(4));
            left.add(para("规则、端口与网络配置由服务器统一保存。导入服务端生成的 client-bootstrap.json，"
                    + "或手动填写服务器地址、证书指纹与令牌。", 42, 10.5f, p.text, 2));
            left.add(gap(10));
            JPanel steps = transparentX();
            steps.add(stepChip("1", "导入 bootstrap"));
            steps.add(Box.createHorizontalStrut(7));
            steps.add(stepChip("2", "连接服务器"));
            steps.add(Box.createHorizontalStrut(7));
            steps.add(stepChip("3", "开启 Windows VPN"));
            left.add(steps);
            left.add(gap(8));
            JPanel status = transparentX();
            if (!source.isAdministrator()) {
                status.add(label("需要管理员权限：请通过 ShadowRelay.cmd 启动。", 9.5f, Font.PLAIN, p.warm));
            } else if (!source.engineAvailable()) {
                status.add(label("未找到引擎组件：" + source.engineDir(), 9.5f, Font.PLAIN, p.redInk));
            } else {
                status.add(label("运行环境正常：管理员权限 · Wintun 引擎可用", 9.5f, Font.PLAIN, p.greenInk));
            }
            left.add(status);
            leftAlign(left);
            lockHeights(left);
            add(left, BorderLayout.CENTER);

            JPanel actions = transparentY();
            actions.add(Box.createVerticalGlue());
            RelayAirWidgets.RelayButton bootstrap = new RelayAirWidgets.RelayButton(p, "导入 bootstrap…",
                    RelayAirWidgets.ButtonStyle.PRIMARY, "file");
            bootstrap.addActionListener(e -> showBootstrapDialog());
            actions.add(bootstrap);
            actions.add(Box.createVerticalStrut(8));
            RelayAirWidgets.RelayButton manual = new RelayAirWidgets.RelayButton(p, "手动填写连接信息…",
                    RelayAirWidgets.ButtonStyle.SECONDARY, "config");
            manual.addActionListener(e -> showManualDialog());
            actions.add(manual);
            actions.add(Box.createVerticalStrut(10));
            JLabel hint = label("导入内容只包含地址、端口、证书指纹与令牌；\n本机不会保存 rules.json。", 9.2f, Font.PLAIN, p.muted);
            hint.setAlignmentX(Component.LEFT_ALIGNMENT);
            actions.add(hint);
            actions.add(Box.createVerticalGlue());
            add(actions, BorderLayout.EAST);
        }

        private JComponent stepChip(String number, String text) {
            RelayAirWidgets.RoundPanel chip = new RelayAirWidgets.RoundPanel(p, 10, p.card, p.line);
            chip.setLayout(new BoxLayout(chip, BoxLayout.X_AXIS));
            chip.setBorder(new EmptyBorder(5, 8, 5, 10));
            JLabel num = monoLabel(number, 9f, p.blue);
            chip.add(num);
            chip.add(Box.createHorizontalStrut(6));
            chip.add(label(text, 9f, Font.PLAIN, p.text));
            chip.setMaximumSize(chip.getPreferredSize());
            return chip;
        }
    }

    private final class ServerHeldCard extends RelayAirWidgets.Card {
        private JLabel rulesVersion;
        private JLabel ports;
        private JLabel configVersion;

        ServerHeldCard() {
            super(p);
            setLayout(new BorderLayout(0, 5));
            setBorder(new EmptyBorder(13, 17, 11, 17));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("SERVER-HELD", 8.2f, p.muted));
            title.add(gap(2));
            title.add(label("配置只存在服务器。", 14f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.Pill pill = new RelayAirWidgets.Pill(p, p.blueSoft, p.blue, p.blueLine,
                    true, p.blue);
            pill.setText("服务器保存");
            pill.setFont(RelayAirTheme.font(9f, Font.BOLD));
            pill.setBorder(new EmptyBorder(4, 20, 4, 8));
            pill.setAlignmentY(Component.CENTER_ALIGNMENT);
            head.add(pill, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);
            add(para("规则、端口与网络配置由服务器统一保存；本机不保留可编辑的配置副本，"
                    + "每次连接都先读取服务器。", 37, 9.5f, p.text, 2), BorderLayout.CENTER);

            JPanel stats = new JPanel(new GridLayout(1, 3, 8, 0));
            stats.setOpaque(false);
            stats.add(statCell("规则版本", rulesVersion = label("—", 10.5f, Font.BOLD, p.ink2)));
            stats.add(statCell("允许端口", ports = label("—", 10.5f, Font.BOLD, p.ink2)));
            stats.add(statCell("配置版本", configVersion = label("—", 10.5f, Font.BOLD, p.ink2)));
            add(stats, BorderLayout.SOUTH);
            refreshLive();
        }

        private JPanel statCell(String name, JLabel value) {
            JPanel cell = transparentY();
            cell.add(label(name, 8.2f, Font.PLAIN, p.muted));
            cell.add(Box.createVerticalStrut(2));
            cell.add(value);
            return cell;
        }

        void refreshLive() {
            if (rulesVersion == null) {
                return;
            }
            rulesVersion.setText(RelayAirTheme.fmtVersion(source.rulesVersion()));
            ports.setText(RelayAirTheme.fmtPorts(source.ports()));
            ApiMessages.ConfigData cfg = source.serverConfig();
            configVersion.setText(cfg == null ? "—" : RelayAirTheme.fmtConfigVersion(cfg.configVersion()));
        }
    }

    private final class CaptureCard extends RelayAirWidgets.Card {
        CaptureCard() {
            super(p);
            setLayout(new BorderLayout(0, 4));
            setBorder(new EmptyBorder(13, 17, 11, 17));
            boolean connected = source.state() == RelayController.State.CONNECTED;
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("CAPTURE LAYER", 8.2f, p.muted));
            title.add(gap(2));
            title.add(label("接管链路", 14f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.Pill pill = new RelayAirWidgets.Pill(p,
                    connected ? p.greenSoft : p.cardSoft,
                    connected ? p.greenInk : p.muted,
                    connected ? RelayAirTheme.alpha(p.green, 70) : p.line, true,
                    connected ? p.green : p.faint);
            pill.setText(connected ? "全部正常" : "未接管");
            pill.setFont(RelayAirTheme.font(9f, Font.BOLD));
            pill.setBorder(new EmptyBorder(4, 20, 4, 8));
            pill.setAlignmentY(Component.CENTER_ALIGNMENT);
            head.add(pill, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);

            JPanel rows = transparentY();
            rows.add(captureRow("server", "Wintun 虚拟网卡", connected ? "已启用 · IPv4 接管" : "等待连接",
                    connected));
            rows.add(captureRow("split", "Windows 系统路由", connected ? "所有应用已接管" : "等待连接",
                    connected));
            rows.add(captureRow("globe", "DNS 解析", connected ? "由虚拟网卡接管" : "等待连接",
                    connected));
            add(rows, BorderLayout.CENTER);
            JLabel foot = label(connected ? "断开后系统路由与 DNS 将自动恢复。" : "连接后将接管系统路由与 DNS。",
                    8.8f, Font.PLAIN, p.faint);
            add(foot, BorderLayout.SOUTH);
        }

        private JPanel captureRow(String icon, String name, String detail, boolean active) {
            JPanel row = transparentX();
            row.setBorder(new EmptyBorder(4, 0, 4, 0));
            IconBadge badge = new IconBadge(icon, active ? p.blueSoft : p.cardSoft,
                    active ? p.blue : p.faint, 26, 13);
            badge.setAlignmentY(Component.CENTER_ALIGNMENT);
            row.add(badge);
            row.add(Box.createHorizontalStrut(8));
            JPanel texts = transparentY();
            texts.setAlignmentY(Component.CENTER_ALIGNMENT);
            texts.add(label(name, 9.8f, Font.BOLD, active ? p.ink2 : p.muted));
            texts.add(label(detail, 8.2f, Font.PLAIN, p.faint));
            row.add(texts);
            row.add(Box.createHorizontalGlue());
            JLabel status = label(active ? "正常" : "—", 9f, Font.BOLD, active ? p.greenInk : p.faint);
            status.setAlignmentY(Component.CENTER_ALIGNMENT);
            row.add(status);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            return row;
        }
    }

    private final class RecentCard extends RelayAirWidgets.Card {
        private final RecentEvents events;

        RecentCard() {
            super(p);
            setLayout(new BorderLayout(0, 4));
            setBorder(new EmptyBorder(13, 17, 10, 15));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("HOT UPDATE", 8.2f, p.muted));
            title.add(gap(2));
            title.add(label("最近热更新", 14f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.RelayButton all = new RelayAirWidgets.RelayButton(p, "全部活动 →",
                    RelayAirWidgets.ButtonStyle.GHOST, null, true);
            all.setFont(RelayAirTheme.font(9.2f, Font.PLAIN));
            all.setBorder(new EmptyBorder(4, 6, 4, 4));
            all.addActionListener(e -> showPage("activity"));
            head.add(all, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);
            events = new RecentEvents();
            add(events, BorderLayout.CENTER);
            JLabel foot = label("规则修改由服务器保存并实时广播。", 8.8f, Font.PLAIN, p.faint);
            add(foot, BorderLayout.SOUTH);
        }

        void refreshLive() {
            events.refresh();
        }
    }

    private final class RecentEvents extends JPanel {
        private String signature = "";

        RecentEvents() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            refresh();
        }

        void refresh() {
            List<RelayController.ActivityEvent> activity = source.activity();
            List<RelayController.ActivityEvent> picked = new ArrayList<>();
            for (RelayController.ActivityEvent event : activity) {
                String type = event.type() == null ? "" : event.type();
                if ("rules".equals(type) || "system".equals(type) || "handshake".equals(type)) {
                    picked.add(event);
                }
                if (picked.size() >= 4) {
                    break;
                }
            }
            StringBuilder sig = new StringBuilder();
            for (RelayController.ActivityEvent event : picked) {
                sig.append(event.time()).append('|').append(event.text()).append('\n');
            }
            String next = sig.toString();
            if (next.equals(signature)) {
                return;
            }
            signature = next;
            removeAll();
            if (picked.isEmpty()) {
                JLabel empty = label("暂无热更新记录", 9.5f, Font.PLAIN, p.faint);
                empty.setBorder(new EmptyBorder(8, 2, 0, 0));
                add(empty);
            } else {
                for (RelayController.ActivityEvent event : picked) {
                    JPanel row = transparentX();
                    row.setBorder(new EmptyBorder(4, 0, 4, 0));
                    Color dotColor = "rules".equals(event.type()) ? p.blue : p.green;
                    Dot dot = new Dot(6, dotColor);
                    dot.setAlignmentY(Component.CENTER_ALIGNMENT);
                    row.add(dot);
                    row.add(Box.createHorizontalStrut(7));
                    JLabel text = label(event.text() == null ? "" : event.text(), 9.2f, Font.PLAIN, p.text);
                    text.setAlignmentY(Component.CENTER_ALIGNMENT);
                    row.add(text);
                    row.add(Box.createHorizontalGlue());
                    JLabel time = monoLabel(RelayAirTheme.fmtClock(event.time()), 8.2f, p.faint);
                    time.setAlignmentY(Component.CENTER_ALIGNMENT);
                    row.add(time);
                    row.setAlignmentX(Component.LEFT_ALIGNMENT);
                    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
                    add(row);
                }
            }
            revalidate();
            repaint();
        }
    }

    // ------------------------------------------------------------------
    // 规则页
    // ------------------------------------------------------------------

    private final class RulesPage extends Page {
        private final JPanel list = new RelayAirWidgets.VerticalStack();
        private final JLabel countLabel = label("0 条", 9.5f, Font.BOLD, p.blue);
        private final JLabel flash = label(" ", 9.5f, Font.PLAIN, p.muted);
        private final JTextField input = new RelayAirWidgets.RelayTextField(p, "添加域名或后缀，例如 fanbox.cc");
        private boolean ruleBusy;
        private long shownVersion;
        private long lastReloadAttempt;

        RulesPage() {
            shownVersion = source.rulesVersion();
            JPanel right = serverMetaPill(source.serverConfigured(),
                    "当前：" + RelayAirTheme.modeLabel(source.mode(), true) + " · 规则生效");
            add(buildHeader("SERVER RULES  /  分流规则", "分流规则",
                    "规则与配置保存在服务器；在这里添加或移除，立即热更新到每个通道。", right), BorderLayout.NORTH);
            JPanel body = new JPanel(new BorderLayout(14, 0));
            body.setOpaque(false);
            body.add(buildRulesLeft(), BorderLayout.CENTER);
            JPanel side = transparentY();
            side.setPreferredSize(new Dimension(380, 0));
            RelayAirWidgets.Card hot = hotUpdatesCard();
            hot.setAlignmentX(Component.LEFT_ALIGNMENT);
            hot.setMaximumSize(new Dimension(Integer.MAX_VALUE, 310));
            hot.setPreferredSize(new Dimension(380, 310));
            side.add(hot);
            side.add(Box.createVerticalStrut(14));
            RelayAirWidgets.Card info = rulesInfoCard();
            info.setAlignmentX(Component.LEFT_ALIGNMENT);
            info.setMaximumSize(new Dimension(Integer.MAX_VALUE, 230));
            info.setPreferredSize(new Dimension(380, 230));
            side.add(info);
            side.add(Box.createVerticalGlue());
            body.add(side, BorderLayout.EAST);
            add(body, BorderLayout.CENTER);
        }

        private JComponent buildRulesLeft() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p, 20);
            card.setLayout(new BorderLayout(0, 7));
            card.setBorder(new EmptyBorder(15, 18, 12, 18));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("SERVER RULE LIBRARY", 8.5f, p.muted));
            title.add(gap(2));
            JPanel titleRow = transparentX();
            titleRow.add(label("服务器规则库", 16f, Font.BOLD, p.ink));
            titleRow.add(Box.createHorizontalStrut(8));
            RelayAirWidgets.Pill count = new RelayAirWidgets.Pill(p, p.blueSoft, p.blue, p.blueLine,
                    false, null);
            count.setText((source.domains().size() + source.ipCidrs().size()) + " 条");
            count.setFont(RelayAirTheme.font(9f, Font.BOLD));
            count.setBorder(new EmptyBorder(3, 8, 3, 8));
            titleRow.add(count);
            titleRow.add(Box.createHorizontalGlue());
            title.add(titleRow);
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.IconButton refresh = new RelayAirWidgets.IconButton(p, "refresh", "刷新规则", 30, 16);
            refresh.addActionListener(e -> reloadRules(true));
            head.add(refresh, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);

            JPanel addRow = transparentX();
            input.setMaximumSize(new Dimension(520, 40));
            input.setPreferredSize(new Dimension(420, 40));
            addRow.add(input);
            addRow.add(Box.createHorizontalStrut(8));
            RelayAirWidgets.RelayButton add = new RelayAirWidgets.RelayButton(p, "添加到服务器",
                    RelayAirWidgets.ButtonStyle.PRIMARY, "plus");
            add.addActionListener(e -> addRule());
            input.addActionListener(e -> addRule());
            addRow.add(add);
            addRow.add(Box.createHorizontalStrut(8));
            JLabel hint = label("保存后立即热更新", 9.2f, Font.PLAIN, p.faint);
            hint.setAlignmentY(Component.CENTER_ALIGNMENT);
            addRow.add(hint);
            addRow.add(Box.createHorizontalGlue());
            flash.setText("规则保存成功后才会更新列表；失败时不会改动本机显示。");

            JPanel topArea = transparentY();
            topArea.add(addRow);
            topArea.add(Box.createVerticalStrut(4));
            JPanel flashRow = transparentX();
            flashRow.add(flash);
            flashRow.add(Box.createHorizontalGlue());
            topArea.add(flashRow);
            topArea.add(Box.createVerticalStrut(4));
            buildList();
            JScrollPane scroll = RelayAirWidgets.scroll(list, p.card);
            JPanel center = new JPanel(new BorderLayout());
            center.setOpaque(false);
            center.add(topArea, BorderLayout.NORTH);
            center.add(scroll, BorderLayout.CENTER);
            card.add(center, BorderLayout.CENTER);
            JPanel foot = transparentX();
            foot.setBorder(new EmptyBorder(4, 2, 0, 2));
            JLabel sum = label("共 " + (source.domains().size() + source.ipCidrs().size())
                    + " 条规则 · 域名由服务器保存，IP/CIDR 由控制台管理", 9f, Font.PLAIN, p.faint);
            foot.add(sum);
            foot.add(Box.createHorizontalGlue());
            card.add(foot, BorderLayout.SOUTH);
            return card;
        }

        private void buildList() {
            list.removeAll();
            for (String domain : source.domains()) {
                list.add(ruleRow(domain, false));
                list.add(Box.createVerticalStrut(6));
            }
            for (String cidr : source.ipCidrs()) {
                list.add(ruleRow(cidr, true));
                list.add(Box.createVerticalStrut(6));
            }
            if (source.domains().isEmpty() && source.ipCidrs().isEmpty()) {
                JLabel empty = label("服务器上还没有规则。添加一个域名开始分流。", 10f, Font.PLAIN, p.muted);
                empty.setBorder(new EmptyBorder(14, 4, 0, 0));
                list.add(empty);
            }
            list.revalidate();
            list.repaint();
        }

        private JPanel ruleRow(String rule, boolean ip) {
            RelayAirWidgets.RoundPanel row = new RelayAirWidgets.RoundPanel(p, 13, p.card, p.line);
            row.setLayout(new BorderLayout(10, 0));
            row.setBorder(new EmptyBorder(7, 10, 7, 8));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 54));
            row.setPreferredSize(new Dimension(600, 54));
            JComponent chip = letterChip(ip ? "" : rule.substring(0, 1).toUpperCase(), ip);
            row.add(chip, BorderLayout.WEST);
            JPanel texts = transparentY();
            texts.add(Box.createVerticalGlue());
            texts.add(label(rule, 11.5f, Font.BOLD, p.ink2));
            JLabel sub = label(ip ? "IP/CIDR · 由服务器控制台管理" : "命中 " + rule + " 及其全部子域 · 经服务器",
                    8.8f, Font.PLAIN, p.muted);
            texts.add(sub);
            texts.add(Box.createVerticalGlue());
            row.add(texts, BorderLayout.CENTER);
            JPanel tail = transparentX();
            RelayAirWidgets.Pill badge = new RelayAirWidgets.Pill(p, p.cardSoft, p.muted, p.line, false, null);
            badge.setText(ip ? "IP 规则" : "服务器保存");
            badge.setFont(RelayAirTheme.font(8.5f, Font.BOLD));
            badge.setBorder(new EmptyBorder(3, 8, 3, 8));
            badge.setAlignmentY(Component.CENTER_ALIGNMENT);
            tail.add(badge);
            if (!ip) {
                tail.add(Box.createHorizontalStrut(6));
                RelayAirWidgets.RelayButton remove = new RelayAirWidgets.RelayButton(p, "移除",
                        RelayAirWidgets.ButtonStyle.DANGER, "trash", true);
                remove.setFont(RelayAirTheme.font(9f, Font.BOLD));
                remove.setBorder(new EmptyBorder(5, 7, 5, 7));
                remove.addActionListener(e -> removeRule(rule));
                tail.add(remove);
            }
            row.add(tail, BorderLayout.EAST);
            return row;
        }

        private void addRule() {
            if (ruleBusy) {
                return;
            }
            String domain = input.getText() == null ? "" : input.getText().trim();
            if (domain.isEmpty()) {
                flash.setForeground(p.redInk);
                flash.setText("请输入要添加的域名，例如 fanbox.cc");
                return;
            }
            ruleBusy = true;
            flash.setForeground(p.muted);
            flash.setText("正在保存到服务器…");
            runAsync(() -> source.addRule(domain), snapshot -> {
                ruleBusy = false;
                input.setText("");
                toast(domain + " 已保存到服务器");
                rebuildTopbar();
                rebuildContent();
            }, error -> {
                ruleBusy = false;
                flash.setForeground(p.redInk);
                flash.setText("添加失败，服务器规则未改变：" + message(error));
            });
        }

        private void removeRule(String domain) {
            if (ruleBusy) {
                return;
            }
            ruleBusy = true;
            flash.setForeground(p.muted);
            flash.setText("正在从服务器移除 " + domain + " …");
            runAsync(() -> source.removeRule(domain), snapshot -> {
                ruleBusy = false;
                toast(domain + " 已从服务器移除");
                rebuildTopbar();
                rebuildContent();
            }, error -> {
                ruleBusy = false;
                flash.setForeground(p.redInk);
                flash.setText("移除失败，服务器规则未改变：" + message(error));
            });
        }

        private void reloadRules(boolean manual) {
            if (ruleBusy) {
                return;
            }
            long now = System.currentTimeMillis();
            if (!manual && now - lastReloadAttempt < 3000) {
                return;
            }
            lastReloadAttempt = now;
            ruleBusy = true;
            if (manual) {
                flash.setForeground(p.muted);
                flash.setText("正在从服务器刷新规则…");
            }
            runAsync(() -> source.refreshRules(), snapshot -> {
                ruleBusy = false;
                if (manual) {
                    toast("规则已刷新 · " + RelayAirTheme.fmtVersion(snapshot.rulesVersion()));
                }
                rebuildTopbar();
                rebuildContent();
            }, error -> {
                ruleBusy = false;
                if (manual) {
                    flash.setForeground(p.redInk);
                    flash.setText("刷新失败：" + message(error));
                }
            });
        }

        @Override
        void refreshLive() {
            if (!ruleBusy && source.rulesVersion() != shownVersion) {
                reloadRules(false);
            }
        }

        private RelayAirWidgets.Card hotUpdatesCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 6));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("HOT-UPDATE LOG", 8.3f, p.muted));
            title.add(gap(2));
            title.add(label("热更新记录", 15f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.Pill live = new RelayAirWidgets.Pill(p, p.greenSoft, p.greenInk,
                    RelayAirTheme.alpha(p.green, 60), true, p.green);
            live.setText("实时");
            live.setFont(RelayAirTheme.font(8.8f, Font.BOLD));
            live.setBorder(new EmptyBorder(3, 19, 3, 7));
            live.setAlignmentY(Component.CENTER_ALIGNMENT);
            head.add(live, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);
            JPanel rows = new RelayAirWidgets.VerticalStack();
            List<RelayController.ActivityEvent> acts = source.activity();
            int shown = 0;
            for (RelayController.ActivityEvent event : acts) {
                if (!"rules".equals(event.type())) {
                    continue;
                }
                JPanel row = transparentY();
                JPanel meta = transparentX();
                Dot dot = new Dot(6, p.blue);
                dot.setAlignmentY(Component.CENTER_ALIGNMENT);
                meta.add(dot);
                meta.add(Box.createHorizontalStrut(6));
                meta.add(monoLabel(RelayAirTheme.fmtClock(event.time()), 8.2f, p.faint));
                meta.add(Box.createHorizontalStrut(6));
                meta.add(monoLabel("RULES", 7.8f, p.blue));
                meta.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.add(meta);
                row.add(Box.createVerticalStrut(2));
                row.add(para(event.text() == null ? "" : event.text(), 30, 9.2f, p.text, 2));
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.setBorder(new EmptyBorder(5, 0, 5, 0));
                rows.add(row);
                shown++;
                if (shown >= 5) {
                    break;
                }
            }
            if (shown == 0) {
                JLabel empty = label("暂无规则热更新记录", 9.5f, Font.PLAIN, p.faint);
                empty.setBorder(new EmptyBorder(8, 2, 0, 0));
                rows.add(empty);
            }
            JScrollPane scroll = RelayAirWidgets.scroll(rows, p.card);
            card.add(scroll, BorderLayout.CENTER);
            JLabel foot = label("服务器保存成功后才会广播；失败时不会改动本机或服务器。", 8.5f, Font.PLAIN, p.faint);
            card.add(foot, BorderLayout.SOUTH);
            return card;
        }

        private RelayAirWidgets.Card rulesInfoCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("WHERE IT LIVES", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("规则存在服务器，不在本机。", 15f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            JPanel body = transparentY();
            body.add(para("服务器保存规则并负责热更新；本机不保存 rules.json，也没有本地规则文件导入入口。",
                    32, 9.5f, p.text, 3));
            body.add(gap(8));
            JPanel flow = transparentX();
            JPanel client = miniInfo("server", "本机客户端", "保存 / 提交变更");
            JPanel arrow = new JPanel(new FlowLayout(FlowLayout.CENTER));
            arrow.setOpaque(false);
            arrow.add(new IconCanvas("arrow", 22, p.faint));
            JPanel server = miniInfo("channels", "服务器", "rules + 配置");
            flow.add(client);
            flow.add(arrow);
            flow.add(server);
            flow.setAlignmentX(Component.LEFT_ALIGNMENT);
            body.add(flow);
            card.add(body, BorderLayout.CENTER);
            return card;
        }

        private JPanel miniInfo(String icon, String title, String detail) {
            RelayAirWidgets.RoundPanel box = new RelayAirWidgets.RoundPanel(p, 13, p.cardSoft, p.line);
            box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
            box.setBorder(new EmptyBorder(8, 12, 8, 12));
            IconBadge badge = new IconBadge(icon, p.blueSoft, p.blue, 28, 14);
            badge.setAlignmentX(Component.LEFT_ALIGNMENT);
            box.add(badge);
            box.add(Box.createVerticalStrut(4));
            box.add(label(title, 9.5f, Font.BOLD, p.ink2));
            box.add(label(detail, 8.5f, Font.PLAIN, p.muted));
            box.setMaximumSize(new Dimension(150, 92));
            box.setPreferredSize(new Dimension(150, 92));
            return box;
        }
    }

    // ------------------------------------------------------------------
    // 配置页
    // ------------------------------------------------------------------

    private final class ConfigPage extends Page {
        private boolean loading;
        private Throwable error;
        private boolean requested;

        ConfigPage() {
            ApiMessages.ConfigData cfg = source.serverConfig();
            JPanel right = serverMetaPill(source.serverConfigured(),
                    cfg == null ? "" : RelayAirTheme.fmtConfigVersion(cfg.configVersion()));
            add(buildHeader("NODE CONFIG  /  节点配置", "节点配置",
                    "配置保存在服务器，客户端只读；规则与网络参数由服务器统一下发。", right), BorderLayout.NORTH);
            JPanel body = new JPanel(new BorderLayout(14, 0));
            body.setOpaque(false);
            body.add(configCard(cfg), BorderLayout.CENTER);
            JPanel side = new JPanel(new GridLayout(2, 1, 0, 14));
            side.setOpaque(false);
            side.setPreferredSize(new Dimension(360, 0));
            RelayAirWidgets.Card who = whoCard();
            side.add(who);
            RelayAirWidgets.Card local = localCard();
            side.add(local);
            body.add(side, BorderLayout.EAST);
            add(body, BorderLayout.CENTER);
            if (cfg == null && source.serverConfigured() && !requested) {
                requested = true;
                loading = true;
                SwingUtilities.invokeLater(this::loadConfig);
            }
        }

        private void loadConfig() {
            loading = true;
            runAsync(() -> source.refreshConfig(), cfg -> {
                loading = false;
                error = null;
                rebuildTopbar();
                rebuildContent();
            }, ex -> {
                loading = false;
                error = ex;
                rebuildTopbar();
                rebuildContent();
            });
        }

        private JComponent configCard(ApiMessages.ConfigData cfg) {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(16, 20, 14, 20));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("SERVER CONFIG", 8.5f, p.muted));
            title.add(gap(2));
            title.add(label("服务器下发的节点与网络配置", 16f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.Pill pill = new RelayAirWidgets.Pill(p, p.blueSoft, p.blue, p.blueLine,
                    true, p.blue);
            pill.setText(cfg == null ? "等待读取" : "服务器保存");
            pill.setFont(RelayAirTheme.font(9f, Font.BOLD));
            pill.setBorder(new EmptyBorder(4, 20, 4, 8));
            head.add(pill, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);

            if (!source.serverConfigured()) {
                JPanel empty = transparentY();
                empty.add(label("尚未配置服务器连接。", 13f, Font.BOLD, p.ink2));
                empty.add(gap(4));
                empty.add(para("在“连接”页导入 client-bootstrap.json 或手动填写服务器信息后，"
                        + "这里会显示服务器下发的只读配置。", 40, 10f, p.text, 2));
                RelayAirWidgets.RelayButton go = new RelayAirWidgets.RelayButton(p, "前往连接页",
                        RelayAirWidgets.ButtonStyle.PRIMARY, "arrow", true);
                go.addActionListener(e -> showPage("connect"));
                go.setAlignmentX(Component.LEFT_ALIGNMENT);
                empty.add(gap(8));
                empty.add(go);
                card.add(empty, BorderLayout.CENTER);
                return card;
            }
            if (cfg == null) {
                JPanel empty = transparentY();
                empty.add(label(loading ? "正在从服务器读取配置…" : "尚未读取服务器配置",
                        13f, Font.BOLD, p.ink2));
                empty.add(gap(4));
                empty.add(para(error == null ? "连接服务器后会自动读取；也可以手动刷新。"
                        : "读取失败：" + message(error), 40, 10f, error == null ? p.text : p.redInk, 2));
                RelayAirWidgets.RelayButton retry = new RelayAirWidgets.RelayButton(p, "从服务器刷新",
                        RelayAirWidgets.ButtonStyle.PRIMARY, "refresh", true);
                retry.addActionListener(e -> loadConfig());
                retry.setAlignmentX(Component.LEFT_ALIGNMENT);
                empty.add(gap(8));
                empty.add(retry);
                card.add(empty, BorderLayout.CENTER);
                return card;
            }
            JPanel rows = new RelayAirWidgets.VerticalStack();
            rows.add(kvRow("默认模式", RelayAirTheme.modeLabel(cfg.defaultMode(), false)));
            rows.add(kvRow("规则版本 / 配置版本",
                    RelayAirTheme.fmtVersion(cfg.rulesVersion()) + "  /  "
                            + RelayAirTheme.fmtConfigVersion(cfg.configVersion())));
            rows.add(kvRow("允许端口", RelayAirTheme.fmtPorts(cfg.ports())));
            rows.add(kvRow("域名规则", cfg.domains().size() + " 个"));
            rows.add(kvRow("IP/CIDR 规则", cfg.ipCidrs().isEmpty() ? "无" : String.join("，", cfg.ipCidrs())));
            rows.add(kvRow("公网入口", (cfg.publicHost() == null || cfg.publicHost().isBlank() ? "自动" : cfg.publicHost())
                    + ":" + cfg.publicPort()));
            if (cfg.limits() != null) {
                rows.add(kvRow("最大连接 / 帧上限",
                        cfg.limits().maxConnections() + "  /  " + cfg.limits().frameBytes() + " B"));
            }
            if (cfg.timeouts() != null) {
                rows.add(kvRow("连接超时 / 空闲超时",
                        cfg.timeouts().connectMs() + " ms  /  " + cfg.timeouts().idleMs() + " ms"));
            }
            JScrollPane scroll = RelayAirWidgets.scroll(rows, p.card);
            card.add(scroll, BorderLayout.CENTER);
            JPanel foot = transparentX();
            RelayAirWidgets.RelayButton refresh = new RelayAirWidgets.RelayButton(p, "从服务器刷新",
                    RelayAirWidgets.ButtonStyle.SECONDARY, "refresh", true);
            refresh.addActionListener(e -> loadConfig());
            foot.add(refresh);
            foot.add(Box.createHorizontalGlue());
            foot.add(label("客户端只读；修改配置请在服务器控制台操作。", 9f, Font.PLAIN, p.faint));
            card.add(foot, BorderLayout.SOUTH);
            return card;
        }

        private JPanel kvRow(String name, String value) {
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(7, 2, 7, 2));
            JLabel key = label(name, 10.2f, Font.PLAIN, p.muted);
            JLabel val = label(value == null ? "—" : value, 10.5f, Font.BOLD, p.ink2);
            val.setHorizontalAlignment(SwingConstants.RIGHT);
            row.add(key, BorderLayout.WEST);
            row.add(val, BorderLayout.EAST);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            return row;
        }

        private RelayAirWidgets.Card whoCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 6));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("WHO CAN EDIT", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("谁可以修改？", 15f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            card.add(para("只有服务器控制台可以改网络配置、默认模式与端口。客户端界面里的"
                    + "“节点配置”是只读快照；规则例外——规则可在本机增删并由服务器保存。",
                    30, 9.5f, p.text, 4), BorderLayout.CENTER);
            return card;
        }

        private RelayAirWidgets.Card localCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 6));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("LOCAL FILES", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("本机只保存连接信息", 15f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            JPanel rows = transparentY();
            rows.add(kvRow("服务器", source.serverConfigured()
                    ? source.serverHost() + ":" + source.serverPort() : "未配置"));
            rows.add(kvRow("证书指纹", source.serverPinMasked()));
            rows.add(kvRow("连接配置", shortPath(source.configPath())));
            rows.add(kvRow("令牌文件", "secrets/client.token"));
            rows.add(kvRow("引擎目录", shortPath(source.engineDir())));
            card.add(rows, BorderLayout.CENTER);
            return card;
        }

        private String shortPath(Path path) {
            if (path == null) {
                return "—";
            }
            Path fileName = path.getFileName();
            Path parent = path.getParent();
            if (fileName == null) {
                return path.toString();
            }
            if (parent == null) {
                return fileName.toString();
            }
            Path parentName = parent.getFileName();
            return (parentName == null ? "" : parentName + "/") + fileName;
        }
    }

    // ------------------------------------------------------------------
    // 通道页
    // ------------------------------------------------------------------

    private final class ChannelsPage extends Page {
        ChannelsPage() {
            JPanel right = serverMetaPill(source.serverConfigured(),
                    source.serverConfig() == null ? "" : RelayAirTheme.fmtConfigVersion(
                            source.serverConfig().configVersion()));
            add(buildHeader("CHANNELS  /  通道", "通道",
                    "当前与服务器建立的控制会话，以及系统 VPN 的接管状态。", right), BorderLayout.NORTH);
            JPanel body = new JPanel(new BorderLayout(14, 0));
            body.setOpaque(false);
            body.add(channelsCard(), BorderLayout.CENTER);
            JPanel side = transparentY();
            side.setPreferredSize(new Dimension(360, 0));
            RelayAirWidgets.Card notes = new RelayAirWidgets.Card(p);
            notes.setLayout(new BorderLayout(0, 6));
            notes.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("APP CHANNELS", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("应用通道仍在演进", 15f, Font.BOLD, p.ink));
            notes.add(head, BorderLayout.NORTH);
            notes.add(para("当前版本展示的是真实的控制会话（每个客户端一条主通道）与 Wintun 接管状态。"
                    + "应用级画廊通道、多通道 API 已具备协议与通道登记基础，但尚未开放真实应用通道注册。",
                    30, 9.5f, p.text, 5), BorderLayout.CENTER);
            notes.setAlignmentX(Component.LEFT_ALIGNMENT);
            notes.setMaximumSize(new Dimension(Integer.MAX_VALUE, 300));
            notes.setPreferredSize(new Dimension(360, 300));
            side.add(notes);
            side.add(Box.createVerticalGlue());
            body.add(side, BorderLayout.EAST);
            add(body, BorderLayout.CENTER);
            if (!source.serverConfigured()) {
                channelsError = "请先配置服务器连接";
            } else if (channelCache == null && !channelsLoading) {
                channelsLoading = true;
                runAsync(() -> source.channels(), list -> {
                    channelsLoading = false;
                    channelCache = list;
                    channelsError = null;
                    if ("channels".equals(currentPage)) {
                        rebuildContent();
                    }
                }, ex -> {
                    channelsLoading = false;
                    channelsError = message(ex);
                    if ("channels".equals(currentPage)) {
                        rebuildContent();
                    }
                });
            }
        }

        private JComponent channelsCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(15, 18, 12, 18));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("CONTROL SESSIONS", 8.3f, p.muted));
            title.add(gap(2));
            title.add(label("已连接的通道", 16f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.IconButton refresh = new RelayAirWidgets.IconButton(p, "refresh", "刷新通道", 30, 16);
            refresh.addActionListener(e -> {
                channelCache = null;
                channelsError = null;
                channelsLoading = false;
                rebuildContent();
            });
            head.add(refresh, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);
            JPanel list = new RelayAirWidgets.VerticalStack();
            if (channelCache == null && channelsError == null) {
                JLabel loading = label("正在读取通道…", 10f, Font.PLAIN, p.muted);
                loading.setBorder(new EmptyBorder(12, 4, 0, 0));
                list.add(loading);
            } else if (channelsError != null) {
                JLabel err = label("读取通道失败：" + channelsError, 10f, Font.PLAIN, p.redInk);
                err.setBorder(new EmptyBorder(12, 4, 0, 0));
                list.add(err);
            } else if (channelCache.isEmpty()) {
                JLabel empty = label("当前没有已连接的控制会话。", 10f, Font.PLAIN, p.muted);
                empty.setBorder(new EmptyBorder(12, 4, 0, 0));
                list.add(empty);
            } else {
                for (RelayController.ChannelView channel : channelCache) {
                    list.add(channelRow(channel));
                    list.add(Box.createVerticalStrut(8));
                }
            }
            card.add(RelayAirWidgets.scroll(list, p.card), BorderLayout.CENTER);
            JPanel foot = transparentX();
            foot.add(label("主通道由当前客户端与服务器的持久控制连接维护。", 9f, Font.PLAIN, p.faint));
            card.add(foot, BorderLayout.SOUTH);
            return card;
        }

        private JPanel channelRow(RelayController.ChannelView channel) {
            RelayAirWidgets.RoundPanel row = new RelayAirWidgets.RoundPanel(p, 14, p.cardSoft, p.line);
            row.setLayout(new BorderLayout(10, 0));
            row.setBorder(new EmptyBorder(10, 12, 10, 12));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 76));
            IconBadge badge = new IconBadge("channels", p.blueSoft, p.blue, 36, 18);
            row.add(badge, BorderLayout.WEST);
            JPanel texts = transparentY();
            texts.add(Box.createVerticalGlue());
            texts.add(label(channel.name() == null ? channel.id() : channel.name(), 12f, Font.BOLD, p.ink2));
            texts.add(label((channel.kind() == null ? "control" : channel.kind()) + " · "
                    + (channel.mode() == null ? "—" : RelayAirTheme.modeLabel(channel.mode(), true))
                    + " · " + (channel.detail() == null ? "" : channel.detail()), 8.8f, Font.PLAIN, p.muted));
            texts.add(Box.createVerticalGlue());
            row.add(texts, BorderLayout.CENTER);
            JPanel tail = transparentX();
            RelayAirWidgets.Pill status = new RelayAirWidgets.Pill(p, p.greenSoft, p.greenInk,
                    RelayAirTheme.alpha(p.green, 60), true, p.green);
            status.setText(channel.status() == null ? "已连接" : channel.status());
            status.setFont(RelayAirTheme.font(8.8f, Font.BOLD));
            status.setBorder(new EmptyBorder(4, 19, 4, 8));
            tail.add(status);
            row.add(tail, BorderLayout.EAST);
            return row;
        }
    }

    // ------------------------------------------------------------------
    // 活动页
    // ------------------------------------------------------------------

    private final class ActivityPage extends Page {
        private final JPanel list = new RelayAirWidgets.VerticalStack();
        private String signature = "";

        ActivityPage() {
            JPanel right = serverMetaPill(source.serverConfigured(), "活动时间线");
            add(buildHeader("ACTIVITY  /  活动", "活动",
                    "连接、规则热更新与系统事件的时间线；每次状态变化都会记录在这里。", right), BorderLayout.NORTH);
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(15, 18, 12, 18));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            JPanel title = transparentY();
            title.add(monoLabel("EVENT TIMELINE", 8.3f, p.muted));
            title.add(gap(2));
            title.add(label("全部活动", 16f, Font.BOLD, p.ink));
            head.add(title, BorderLayout.WEST);
            RelayAirWidgets.Pill live = new RelayAirWidgets.Pill(p, p.greenSoft, p.greenInk,
                    RelayAirTheme.alpha(p.green, 60), true, p.green);
            live.setText("实时刷新");
            live.setFont(RelayAirTheme.font(8.8f, Font.BOLD));
            live.setBorder(new EmptyBorder(4, 19, 4, 8));
            head.add(live, BorderLayout.EAST);
            card.add(head, BorderLayout.NORTH);
            JScrollPane scroll = RelayAirWidgets.scroll(list, p.card);
            card.add(scroll, BorderLayout.CENTER);
            JLabel foot = label("本地活动历史上限 120 条；不包含网络载荷与令牌。", 9f, Font.PLAIN, p.faint);
            card.add(foot, BorderLayout.SOUTH);
            add(card, BorderLayout.CENTER);
            buildRows();
        }

        private void buildRows() {
            List<RelayController.ActivityEvent> events = source.activity();
            StringBuilder sig = new StringBuilder();
            for (RelayController.ActivityEvent event : events) {
                sig.append(event.time()).append('|').append(event.type()).append('|')
                        .append(event.text()).append('\n');
            }
            signature = sig.toString();
            list.removeAll();
            if (events.isEmpty()) {
                JLabel empty = label("暂无活动记录。", 10f, Font.PLAIN, p.muted);
                empty.setBorder(new EmptyBorder(12, 4, 0, 0));
                list.add(empty);
            } else {
                for (RelayController.ActivityEvent event : events) {
                    JPanel row = new JPanel(new BorderLayout(10, 0));
                    row.setOpaque(false);
                    row.setBorder(new EmptyBorder(7, 2, 7, 2));
                    Color color = "rules".equals(event.type()) ? p.blue
                            : "handshake".equals(event.type()) ? p.green
                            : "system".equals(event.type()) ? p.warm : p.faint;
                    Dot dot = new Dot(7, color);
                    dot.setAlignmentY(Component.CENTER_ALIGNMENT);
                    row.add(dot, BorderLayout.WEST);
                    JPanel texts = transparentY();
                    texts.add(label(event.text() == null ? "" : event.text(), 10.2f, Font.PLAIN, p.ink2));
                    texts.add(label((event.type() == null ? "system" : event.type()), 8.2f, Font.PLAIN, p.faint));
                    row.add(texts, BorderLayout.CENTER);
                    JLabel time = monoLabel(RelayAirTheme.fmtClock(event.time()), 8.8f, p.faint);
                    time.setAlignmentY(Component.CENTER_ALIGNMENT);
                    row.add(time, BorderLayout.EAST);
                    row.setAlignmentX(Component.LEFT_ALIGNMENT);
                    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
                    list.add(row);
                }
            }
            list.revalidate();
            list.repaint();
        }

        @Override
        void refreshLive() {
            List<RelayController.ActivityEvent> events = source.activity();
            StringBuilder sig = new StringBuilder();
            for (RelayController.ActivityEvent event : events) {
                sig.append(event.time()).append('|').append(event.type()).append('|')
                        .append(event.text()).append('\n');
            }
            if (!sig.toString().equals(signature)) {
                buildRows();
            }
        }
    }

    // ------------------------------------------------------------------
    // 偏好页
    // ------------------------------------------------------------------

    private final class PreferencesPage extends Page {
        PreferencesPage() {
            JPanel right = serverMetaPill(source.serverConfigured(), "Relay Air 原生界面");
            add(buildHeader("PREFERENCES  /  偏好", "偏好",
                    "外观与连接配置。规则和节点配置不在这里，它们在服务器。", right), BorderLayout.NORTH);
            JPanel body = new JPanel(new BorderLayout(14, 0));
            body.setOpaque(false);
            JPanel left = transparentY();
            JComponent themes = themeCard();
            themes.setAlignmentX(Component.LEFT_ALIGNMENT);
            themes.setMaximumSize(new Dimension(Integer.MAX_VALUE, 365));
            themes.setPreferredSize(new Dimension(760, 365));
            left.add(themes);
            left.add(Box.createVerticalGlue());
            body.add(left, BorderLayout.CENTER);
            JPanel side = transparentY();
            side.setPreferredSize(new Dimension(420, 0));
            RelayAirWidgets.Card conn = connectionCard();
            conn.setAlignmentX(Component.LEFT_ALIGNMENT);
            conn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 300));
            conn.setPreferredSize(new Dimension(420, 300));
            side.add(conn);
            side.add(Box.createVerticalStrut(14));
            RelayAirWidgets.Card env = environmentCard();
            env.setAlignmentX(Component.LEFT_ALIGNMENT);
            env.setMaximumSize(new Dimension(Integer.MAX_VALUE, 230));
            env.setPreferredSize(new Dimension(420, 230));
            side.add(env);
            side.add(Box.createVerticalGlue());
            body.add(side, BorderLayout.EAST);
            add(body, BorderLayout.CENTER);
        }

        private JComponent themeCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 12));
            card.setBorder(new EmptyBorder(16, 20, 16, 20));
            JPanel head = transparentY();
            head.add(monoLabel("APPEARANCE", 8.5f, p.muted));
            head.add(gap(2));
            head.add(label("外观主题", 16f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            JPanel options = new JPanel(new GridLayout(2, 1, 0, 10));
            options.setOpaque(false);
            options.add(new ThemeChoice(false, RelayAirTheme.LIGHT.equals(theme)));
            options.add(new ThemeChoice(true, RelayAirTheme.DARK.equals(theme)));
            card.add(options, BorderLayout.CENTER);
            JPanel foot = transparentY();
            foot.add(label("主题只保存在本机：%APPDATA%\\ShadowRelay\\relay-ui.json；不会同步到服务器。",
                    9.2f, Font.PLAIN, p.muted));
            foot.add(gap(4));
            foot.add(label("界面全部由本机 Java2D / Swing 绘制，不依赖 Edge 或其他浏览器。",
                    9.2f, Font.PLAIN, p.faint));
            card.add(foot, BorderLayout.SOUTH);
            return card;
        }

        private RelayAirWidgets.Card connectionCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("CONNECTION", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("连接配置", 15f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            JPanel rows = transparentY();
            rows.add(infoRow("服务器", source.serverConfigured()
                    ? source.serverHost() + ":" + source.serverPort() : "未配置"));
            rows.add(infoRow("证书指纹", source.serverPinMasked()));
            rows.add(infoRow("令牌", "独立令牌文件"));
            rows.add(infoRow("规则/节点配置", "由服务器提供，不存本机"));
            card.add(rows, BorderLayout.CENTER);
            JPanel actions = transparentX();
            boolean connected = source.state() == RelayController.State.CONNECTED
                    || source.state() == RelayController.State.CONNECTING;
            RelayAirWidgets.RelayButton bootstrap = new RelayAirWidgets.RelayButton(p, "导入 bootstrap…",
                    RelayAirWidgets.ButtonStyle.PRIMARY, "file", true);
            bootstrap.setEnabled(!connected);
            bootstrap.addActionListener(e -> showBootstrapDialog());
            actions.add(bootstrap);
            actions.add(Box.createHorizontalStrut(8));
            RelayAirWidgets.RelayButton manual = new RelayAirWidgets.RelayButton(p, "手动填写…",
                    RelayAirWidgets.ButtonStyle.SECONDARY, "config", true);
            manual.setEnabled(!connected);
            manual.addActionListener(e -> showManualDialog());
            actions.add(manual);
            actions.add(Box.createHorizontalGlue());
            card.add(actions, BorderLayout.SOUTH);
            return card;
        }

        private JPanel infoRow(String name, String value) {
            JPanel row = new JPanel(new BorderLayout(8, 0));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(5, 2, 5, 2));
            row.add(label(name, 9.8f, Font.PLAIN, p.muted), BorderLayout.WEST);
            JLabel val = label(value, 9.8f, Font.BOLD, p.ink2);
            val.setHorizontalAlignment(SwingConstants.RIGHT);
            row.add(val, BorderLayout.EAST);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            return row;
        }

        private RelayAirWidgets.Card environmentCard() {
            RelayAirWidgets.Card card = new RelayAirWidgets.Card(p);
            card.setLayout(new BorderLayout(0, 8));
            card.setBorder(new EmptyBorder(14, 17, 12, 17));
            JPanel head = transparentY();
            head.add(monoLabel("RUNTIME", 8.3f, p.muted));
            head.add(gap(2));
            head.add(label("运行环境", 15f, Font.BOLD, p.ink));
            card.add(head, BorderLayout.NORTH);
            JPanel rows = transparentY();
            rows.add(envRow("管理员权限", source.isAdministrator(), source.isAdministrator() ? "已具备" : "未具备"));
            rows.add(envRow("Wintun 引擎组件", source.engineAvailable(),
                    source.engineAvailable() ? "可用" : "未找到"));
            rows.add(infoRow("引擎目录", String.valueOf(source.engineDir())));
            card.add(rows, BorderLayout.CENTER);
            JPanel actions = transparentX();
            RelayAirWidgets.RelayButton guide = new RelayAirWidgets.RelayButton(p, "管理员引导",
                    RelayAirWidgets.ButtonStyle.SECONDARY, "shield", true);
            guide.addActionListener(e -> showElevateInfo());
            actions.add(guide);
            actions.add(Box.createHorizontalStrut(8));
            RelayAirWidgets.RelayButton retest = new RelayAirWidgets.RelayButton(p, "重新检测",
                    RelayAirWidgets.ButtonStyle.GHOST, "refresh", true);
            retest.addActionListener(e -> rebuildContent());
            actions.add(retest);
            actions.add(Box.createHorizontalGlue());
            card.add(actions, BorderLayout.SOUTH);
            return card;
        }

        private JPanel envRow(String name, boolean ok, String value) {
            JPanel row = new JPanel(new BorderLayout(8, 0));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(5, 2, 5, 2));
            row.add(label(name, 9.8f, Font.PLAIN, p.muted), BorderLayout.WEST);
            JPanel tail = transparentX();
            Dot dot = new Dot(6, ok ? p.green : p.warm);
            dot.setAlignmentY(Component.CENTER_ALIGNMENT);
            tail.add(dot);
            tail.add(Box.createHorizontalStrut(5));
            tail.add(label(value, 9.8f, Font.BOLD, ok ? p.greenInk : p.warm));
            row.add(tail, BorderLayout.EAST);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
            return row;
        }
    }

    private final class ThemeChoice extends RelayAirWidgets.RoundPanel {
        private final boolean dark;
        private final boolean selected;

        ThemeChoice(boolean dark, boolean selected) {
            super(p, 16, selected ? p.cardBlue : p.card, selected ? p.blue : p.line);
            this.dark = dark;
            this.selected = selected;
            setLayout(new BorderLayout(12, 0));
            setBorder(new EmptyBorder(10, 12, 10, 14));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            JPanel previewWrap = transparentY();
            previewWrap.add(Box.createVerticalGlue());
            previewWrap.add(new ThemePreview(dark));
            previewWrap.add(Box.createVerticalGlue());
            previewWrap.setPreferredSize(new Dimension(104, 66));
            add(previewWrap, BorderLayout.WEST);
            JPanel texts = transparentY();
            texts.add(Box.createVerticalGlue());
            texts.add(label(dark ? "暗色 · Dark" : "浅色 · Light", 13f, Font.BOLD, p.ink));
            texts.add(gap(2));
            texts.add(label(dark ? "深色背景与柔和蓝光，适合夜间与长时间盯屏。" : "浅灰背景与白色卡片，接近 Windows 11 原生观感。",
                    9.5f, Font.PLAIN, p.muted));
            texts.add(Box.createVerticalGlue());
            add(texts, BorderLayout.CENTER);
            RadioDot radio = new RadioDot(selected);
            radio.setAlignmentY(Component.CENTER_ALIGNMENT);
            add(radio, BorderLayout.EAST);
            addClickListener(this, new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    changeTheme(dark ? RelayAirTheme.DARK : RelayAirTheme.LIGHT);
                }
            });
        }
    }

    private final class ThemePreview extends JComponent {
        private final boolean dark;

        ThemePreview(boolean dark) {
            this.dark = dark;
            setPreferredSize(new Dimension(104, 66));
            setMinimumSize(new Dimension(104, 66));
            setMaximumSize(new Dimension(104, 66));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                RelayAirTheme.antialias(g);
                RelayAirTheme.Palette tp = RelayAirTheme.palette(dark ? RelayAirTheme.DARK : RelayAirTheme.LIGHT);
                g.setColor(tp.bg);
                g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 11, 11));
                g.setColor(tp.topbar);
                g.fill(new RoundRectangle2D.Double(0, 0, getWidth(), 15, 11, 11));
                g.setColor(tp.line);
                g.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, 11, 11));
                g.setColor(tp.blue);
                g.fill(new RoundRectangle2D.Double(8, 5, 10, 5, 2, 2));
                g.setColor(tp.card);
                g.fill(new RoundRectangle2D.Double(8, 22, getWidth() - 16, 16, 4, 4));
                g.fill(new RoundRectangle2D.Double(8, 42, (getWidth() - 22) / 2.0, 14, 4, 4));
                g.setColor(tp.blueSoft);
                g.fill(new RoundRectangle2D.Double(getWidth() / 2.0 + 3, 42, (getWidth() - 22) / 2.0, 14, 4, 4));
                g.setColor(tp.blue);
                g.fill(new RoundRectangle2D.Double(8, 59, 28, 3, 2, 2));
            } finally {
                g.dispose();
            }
        }
    }

    private void changeTheme(String next) {
        String normalized = normalizeTheme(next);
        if (normalized.equals(theme)) {
            return;
        }
        source.setTheme(normalized);
        applyTheme(normalized);
    }
}
