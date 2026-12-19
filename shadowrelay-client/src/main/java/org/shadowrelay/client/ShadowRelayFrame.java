package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.AlphaComposite;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.Shape;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Line2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.awt.geom.Path2D;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSeparator;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Scrollable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.client.UiWidgets.Badge;
import org.shadowrelay.client.UiWidgets.Icons;
import org.shadowrelay.client.UiWidgets.NavButton;
import org.shadowrelay.client.UiWidgets.RoundButton;
import org.shadowrelay.client.UiWidgets.RoundPanel;
import org.shadowrelay.client.UiWidgets.StatTile;

/**
 * ShadowRelay Windows 图形界面。只负责交互与展示；所有配置、隧道与系统代理逻辑都委托给 ClientApp/核心模块。
 */
final class ShadowRelayFrame {
    private static final String PAGE_OVERVIEW = "overview";
    private static final String PAGE_RULES = "rules";
    private static final String PAGE_SETTINGS = "settings";
    private static final String PAGE_LOGS = "logs";
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final ClientApp app;
    private JFrame frame;
    private CardLayout cardLayout;
    private JPanel cardPanel;
    private final Map<String, NavButton> navButtons = new LinkedHashMap<>();
    private String currentPage = PAGE_OVERVIEW;
    private boolean busy;
    private boolean loading = true;
    private Boolean editingEnabled;

    // 概览
    private Badge statusBadge;
    private JLabel heroTitle;
    private JLabel heroSubtitle;
    private RoundButton connectButton;
    private RoundButton overviewTestButton;
    private RoundButton openPixivButton;
    private StatTile activeStat;
    private StatTile totalStat;
    private StatTile upStat;
    private StatTile downStat;
    private JLabel nodeAddressValue;
    private JLabel proxyAddressValue;
    private JLabel latencyValue;
    private JLabel protectionSummaryLabel;

    // 分流规则
    private JTextField ruleInput;
    private RoundButton addRuleButton;
    private JLabel ruleStatusLabel;
    private JLabel rulesSummaryLabel;
    private JPanel ruleRows;
    private JScrollPane rulesScroll;
    private final List<RoundButton> ruleRemoveButtons = new ArrayList<>();
    private JTextField ipInput;
    private RoundButton addIpButton;
    private JLabel ipStatusLabel;
    private JLabel ipSummaryLabel;
    private JPanel ipRows;
    private JScrollPane ipScroll;
    private final List<RoundButton> ipRemoveButtons = new ArrayList<>();
    private JTextField portsField;
    private RoundButton applyPortsButton;
    private JLabel portsStatusLabel;
    private RoundButton importRulesButton;
    private RoundButton exportRulesButton;
    private JLabel rulesFileStatusLabel;
    private JCheckBox transparentEnabledCheck;
    private boolean ruleBusy;

    // 连接设置
    private JTextField hostField;
    private JTextField portField;
    private JTextField pinField;
    private JPasswordField tokenField;
    private JCheckBox showTokenCheck;
    private JTextField localPortField;
    private JCheckBox autoProxyCheck;
    private JLabel nodeStatusLabel;
    private JLabel settingsStatusLabel;
    private RoundButton importConfigButton;
    private RoundButton settingsTestButton;

    // 运行日志
    private JTextArea logArea;
    private Log.Listener logListener;
    private Timer statsTimer;
    private Timer saveTimer;
    private Timer splashTimer;
    private boolean exiting;
    private UiPreferences uiPreferences = new UiPreferences();
    private boolean showSplash = true;
    private boolean splashActive;
    private boolean transitioning;
    private boolean probing;
    private boolean sidebarUserCollapsed;
    private boolean sidebarForcedOpen;
    private boolean sidebarVisibleNow = true;
    private JComponent sidebarComponent;
    private JPanel rootPanel;
    private JPanel topBar;
    private RoundButton menuToggle;
    private JProgressBar activityBar;
    private JPanel statsPanel;
    private JPanel bottomCardsPanel;
    private HeroArt heroArt;
    private int statsCols = 4;
    private int bottomCols = 2;
    private String initialPage = PAGE_OVERVIEW;
    private RoundButton themeNeonButton;
    private RoundButton themeFrostButton;
    private RoundButton themeNoirButton;
    private RoundButton themeLilacButton;

    ShadowRelayFrame(ClientApp app) {
        this.app = app;
    }

    void show() {
        SwingUtilities.invokeLater(() -> {
            uiPreferences = UiPreferences.load(app.configDir());
            UiTheme.install(uiPreferences);
            try {
                buildFrame();
            } catch (Throwable t) {
                JOptionPane.showMessageDialog(null, "界面初始化失败：\n" + message(t),
                        "ShadowRelay", JOptionPane.ERROR_MESSAGE);
                app.close();
                System.exit(2);
            }
        });
    }

    private void buildFrame() {
        if (uiPreferences == null) {
            uiPreferences = UiPreferences.load(app.configDir());
            UiTheme.install(uiPreferences);
        }
        frame = new JFrame("ShadowRelay · 安全 · 轻量 · 透明");
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.setBackground(UiTheme.BG);
        frame.setMinimumSize(new Dimension(440, 500));
        List<BufferedImage> icons = new ArrayList<>();
        for (int size : new int[]{16, 32, 48, 64, 128, 256}) {
            icons.add(MascotAssets.appIcon(size));
        }
        frame.setIconImages(icons);

        rootPanel = new BackdropPanel();
        rootPanel.setLayout(new BorderLayout());
        sidebarComponent = buildSidebar();
        rootPanel.add(sidebarComponent, BorderLayout.WEST);
        cardLayout = new CardLayout();
        cardPanel = new JPanel(cardLayout);
        cardPanel.setOpaque(false);
        cardPanel.setBorder(BorderFactory.createEmptyBorder(18, 22, 16, 22));
        cardPanel.add(buildOverviewPage(), PAGE_OVERVIEW);
        cardPanel.add(buildRulesPage(), PAGE_RULES);
        cardPanel.add(buildSettingsPage(), PAGE_SETTINGS);
        cardPanel.add(buildLogsPage(), PAGE_LOGS);

        topBar = new JPanel(new BorderLayout());
        topBar.setOpaque(false);
        topBar.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 10));
        menuToggle = new RoundButton("☰", RoundButton.Kind.GHOST, 13, 5);
        menuToggle.setToolTipText("显示/隐藏侧边栏");
        menuToggle.addActionListener(e -> toggleSidebar());
        topBar.add(menuToggle, BorderLayout.WEST);
        activityBar = new JProgressBar();
        activityBar.setIndeterminate(true);
        activityBar.setBorderPainted(false);
        activityBar.setOpaque(false);
        activityBar.setPreferredSize(new Dimension(120, 4));
        activityBar.setVisible(false);
        JPanel activityHolder = new JPanel(new BorderLayout());
        activityHolder.setOpaque(false);
        activityHolder.setBorder(BorderFactory.createEmptyBorder(12, 10, 12, 10));
        activityHolder.add(activityBar, BorderLayout.CENTER);
        topBar.add(activityHolder, BorderLayout.CENTER);
        topBar.setVisible(false);
        JPanel contentWrap = new JPanel(new BorderLayout());
        contentWrap.setOpaque(false);
        contentWrap.add(topBar, BorderLayout.NORTH);
        contentWrap.add(cardPanel, BorderLayout.CENTER);
        rootPanel.add(contentWrap, BorderLayout.CENTER);
        frame.setContentPane(rootPanel);

        syncFormFromConfig();
        rebuildRuleRows();
        rebuildIpRuleRows();
        updateSummaryLabels();
        attachLogs();
        showPage(initialPage);
        updateStateVisual();
        refreshLive();
        if (isConfigured()) {
            setNodeStatus("连接配置已就绪，可以测试节点或直接启动安全通道。", UiTheme.MUTED);
        }
        Log.info("ShadowRelay 图形界面已就绪，配置文件：" + app.configPath());

        saveTimer = new Timer(650, e -> saveSettingsFromForm());
        saveTimer.setRepeats(false);
        statsTimer = new Timer(1000, e -> refreshLive());
        statsTimer.start();

        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                onWindowClosing();
            }
        });
        frame.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                applyResponsiveLayout();
            }
        });
        frame.pack();
        frame.setSize(1180, 810);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        applyResponsiveLayout();
        if (showSplash) {
            startSplashAnimation();
        }
        SwingUtilities.invokeLater(() -> hostField.requestFocusInWindow());
    }

    // ---------------------------------------------------------------- sidebar

    private JComponent buildSidebar() {
        JPanel sidebar = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setPaint(new GradientPaint(0, 0, UiTheme.SIDEBAR_TOP, 0, getHeight(), UiTheme.SIDEBAR_BOTTOM));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(UiTheme.BORDER_SOFT);
                g2.drawLine(getWidth() - 1, 0, getWidth() - 1, getHeight());
                g2.dispose();
            }
        };
        sidebar.setOpaque(false);
        sidebar.setPreferredSize(new Dimension(224, 760));
        sidebar.setLayout(new BorderLayout());

        JPanel top = boxY();
        top.setBorder(BorderFactory.createEmptyBorder(24, 18, 12, 18));
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        brand.setOpaque(false);
        brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        brand.add(new JLabel(new Icons.Logo(42)));
        JPanel names = boxY();
        names.setBorder(BorderFactory.createEmptyBorder(1, 10, 0, 0));
        JLabel name = textLabel("ShadowRelay", 19, Font.BOLD, UiTheme.TEXT);
        JLabel tag = textLabel("SECURE RELAY", 10, Font.BOLD, UiTheme.ACCENT);
        tag.setBorder(BorderFactory.createEmptyBorder(3, 1, 0, 0));
        names.add(name);
        names.add(tag);
        brand.add(names);
        top.add(brand);
        top.add(Box.createVerticalStrut(30));
        JLabel navTitle = textLabel("导航", 11, Font.BOLD, UiTheme.DIM);
        navTitle.setBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0));
        top.add(navTitle);
        top.add(Box.createVerticalStrut(8));
        addNav(top, PAGE_OVERVIEW, "概览", Icons.Kind.HOME);
        addNav(top, PAGE_RULES, "分流规则", Icons.Kind.ROUTES);
        addNav(top, PAGE_SETTINGS, "连接设置", Icons.Kind.SETTINGS);
        addNav(top, PAGE_LOGS, "运行日志", Icons.Kind.LOGS);
        top.add(Box.createVerticalGlue());
        sidebar.add(top, BorderLayout.CENTER);

        JPanel bottom = boxY();
        bottom.setBorder(BorderFactory.createEmptyBorder(10, 18, 20, 18));
        bottom.add(new MascotStrip());
        bottom.add(Box.createVerticalStrut(8));
        RoundPanel privacy = new RoundPanel(UiTheme.CARD_ALT, UiTheme.BORDER_SOFT, 14);
        privacy.setLayout(new BoxLayout(privacy, BoxLayout.Y_AXIS));
        privacy.setBorder(BorderFactory.createEmptyBorder(12, 13, 12, 13));
        privacy.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel privacyTitle = textLabel("端到端加密", 12, Font.BOLD, UiTheme.ACCENT_BRIGHT);
        JLabel privacyText = textLabel(
                "<html>HTTPS 加密始终到目标网站，<br>ShadowRelay 不解密网页内容。</html>",
                11, Font.PLAIN, UiTheme.MUTED);
        privacyText.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        privacy.add(privacyTitle);
        privacy.add(privacyText);
        privacy.setMaximumSize(new Dimension(Integer.MAX_VALUE, 86));
        bottom.add(privacy);
        bottom.add(Box.createVerticalStrut(9));
        RoundButton collapse = new RoundButton("« 收起侧栏", RoundButton.Kind.GHOST, 8, 4);
        collapse.setFont(UiTheme.font(11, Font.BOLD));
        collapse.setAlignmentX(Component.LEFT_ALIGNMENT);
        collapse.addActionListener(e -> {
            sidebarUserCollapsed = true;
            sidebarForcedOpen = false;
            applyResponsiveLayout();
        });
        bottom.add(collapse);
        bottom.add(Box.createVerticalStrut(8));
        JLabel version = textLabel("v0.1.0  ·  Browser Proxy MVP", 11, Font.PLAIN, UiTheme.DIM);
        version.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 0));
        bottom.add(version);
        sidebar.add(bottom, BorderLayout.SOUTH);
        return sidebar;
    }

    private void addNav(JPanel parent, String key, String text, Icons.Kind kind) {
        NavButton button = new NavButton(text, kind);
        button.addActionListener(e -> showPage(key));
        navButtons.put(key, button);
        parent.add(button);
        parent.add(Box.createVerticalStrut(5));
    }

    private void showPage(String key) {
        boolean animate = !key.equals(currentPage) && frame != null && frame.isVisible() && !splashActive
                && cardPanel.getWidth() > 0 && cardPanel.getHeight() > 0 && !transitioning;
        BufferedImage snapshot = null;
        java.awt.Point origin = null;
        if (animate) {
            snapshot = snapshotOf(cardPanel);
            origin = SwingUtilities.convertPoint(cardPanel, 0, 0, frame.getGlassPane());
        }
        currentPage = key;
        cardLayout.show(cardPanel, key);
        for (Map.Entry<String, NavButton> entry : navButtons.entrySet()) {
            entry.getValue().setActive(entry.getKey().equals(key));
        }
        if (PAGE_RULES.equals(key)) {
            rebuildRuleRows();
            rebuildIpRuleRows();
        } else if (PAGE_LOGS.equals(key)) {
            SwingUtilities.invokeLater(() -> {
                if (logArea != null) {
                    logArea.setCaretPosition(logArea.getDocument().getLength());
                }
            });
        } else if (PAGE_OVERVIEW.equals(key)) {
            refreshLive();
        }
        if (animate && snapshot != null) {
            playPageTransition(snapshot, origin.x, origin.y);
        }
    }

    private BufferedImage snapshotOf(JComponent component) {
        BufferedImage image = new BufferedImage(component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = image.createGraphics();
        g2.setColor(UiTheme.BG);
        g2.fillRect(0, 0, image.getWidth(), image.getHeight());
        component.paint(g2);
        g2.dispose();
        return image;
    }

    private void playPageTransition(BufferedImage snapshot, int x, int y) {
        transitioning = true;
        TransitionGlass glass = new TransitionGlass(snapshot, x, y);
        frame.setGlassPane(glass);
        glass.setVisible(true);
        Timer timer = new Timer(16, null);
        long started = System.nanoTime();
        timer.addActionListener(e -> {
            float progress = Math.min(1f, (System.nanoTime() - started) / 230_000_000f);
            glass.setProgress(progress);
            glass.repaint();
            if (progress >= 1f) {
                timer.stop();
                glass.setVisible(false);
                transitioning = false;
            }
        });
        timer.start();
    }

    // ---------------------------------------------------------------- overview

    private JComponent buildOverviewPage() {
        JPanel page = new JPanel(new BorderLayout(0, 16));
        page.setOpaque(false);
        statusBadge = new Badge();
        page.add(pageHeader("概览", "安全通道与实时流量", statusBadge), BorderLayout.NORTH);

        ScrollablePanel body = new ScrollablePanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setOpaque(false);
        UiWidgets.GradientPanel hero = new UiWidgets.GradientPanel(
                UiTheme.HERO_FROM, UiTheme.HERO_TO, UiTheme.HERO_BORDER, 22);
        hero.setLayout(new BorderLayout(10, 0));
        hero.setBorder(BorderFactory.createEmptyBorder(21, 24, 19, 12));
        hero.setAlignmentX(Component.LEFT_ALIGNMENT);
        hero.setMaximumSize(new Dimension(Integer.MAX_VALUE, 196));
        hero.setPreferredSize(new Dimension(800, 196));
        JPanel heroLeft = boxY();
        JLabel overline = textLabel("TLS 1.3  ·  PINNED CERTIFICATE  ·  HONG KONG NODE",
                10, Font.BOLD, UiTheme.ACCENT_BRIGHT);
        heroLeft.add(overline);
        heroLeft.add(Box.createVerticalStrut(8));
        heroTitle = textLabel("连接你的香港节点", 25, Font.BOLD, UiTheme.TEXT);
        heroLeft.add(heroTitle);
        heroLeft.add(Box.createVerticalStrut(7));
        heroSubtitle = textLabel("启动后，仅规则中的域名会通过加密隧道，其他网站保持直连。",
                13, Font.PLAIN, UiTheme.TEXT_SOFT);
        heroLeft.add(heroSubtitle);
        heroLeft.add(Box.createVerticalStrut(17));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        actions.setOpaque(false);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        connectButton = new RoundButton("启动安全通道", RoundButton.Kind.PRIMARY);
        connectButton.addActionListener(e -> onConnectClicked());
        overviewTestButton = new RoundButton("测试节点", RoundButton.Kind.SECONDARY);
        overviewTestButton.addActionListener(e -> runProbe(false));
        openPixivButton = new RoundButton("打开 pixiv 验证 ↗", RoundButton.Kind.GHOST);
        openPixivButton.addActionListener(e -> openPixiv());
        actions.add(connectButton);
        actions.add(Box.createHorizontalStrut(10));
        actions.add(overviewTestButton);
        actions.add(Box.createHorizontalStrut(4));
        actions.add(openPixivButton);
        heroLeft.add(actions);
        hero.add(heroLeft, BorderLayout.CENTER);
        heroArt = new HeroArt();
        hero.add(heroArt, BorderLayout.EAST);
        body.add(hero);
        body.add(Box.createVerticalStrut(15));

        statsPanel = new JPanel(new GridLayout(1, 4, 12, 12));
        statsPanel.setOpaque(false);
        statsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        statsPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 98));
        statsPanel.setPreferredSize(new Dimension(800, 98));
        activeStat = new StatTile("活跃连接", UiTheme.ACCENT);
        totalStat = new StatTile("累计连接", UiTheme.SKY);
        upStat = new StatTile("上行流量", UiTheme.VIOLET);
        downStat = new StatTile("下行流量", UiTheme.SUCCESS);
        statsPanel.add(activeStat);
        statsPanel.add(totalStat);
        statsPanel.add(upStat);
        statsPanel.add(downStat);
        body.add(statsPanel);
        body.add(Box.createVerticalStrut(15));

        bottomCardsPanel = new JPanel(new GridLayout(1, 2, 14, 14));
        bottomCardsPanel.setOpaque(false);
        bottomCardsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        bottomCardsPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 232));
        bottomCardsPanel.setPreferredSize(new Dimension(800, 232));
        bottomCardsPanel.add(buildNodeCard());
        bottomCardsPanel.add(buildQuickStartCard());
        body.add(bottomCardsPanel);
        body.add(Box.createVerticalGlue());
        page.add(transparentScroll(body), BorderLayout.CENTER);
        return page;
    }

    private JScrollPane transparentScroll(JComponent view) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    private JComponent buildNodeCard() {
        RoundPanel card = card();
        card.setLayout(new BorderLayout(0, 12));
        card.add(sectionTitle("节点与本地代理"), BorderLayout.NORTH);
        JPanel grid = new JPanel(new GridLayout(2, 2, 18, 14));
        grid.setOpaque(false);
        nodeAddressValue = miniMetric(grid, "香港节点", "未配置");
        latencyValue = miniMetric(grid, "节点延迟", "—");
        proxyAddressValue = miniMetric(grid, "本地代理", "未启动");
        miniMetric(grid, "安全层", "TLS 1.3 · 指纹固定");
        card.add(grid, BorderLayout.CENTER);
        return card;
    }

    private JLabel miniMetric(JPanel grid, String title, String initial) {
        JPanel cell = boxY();
        JLabel caption = textLabel(title, 11, Font.PLAIN, UiTheme.MUTED);
        JLabel value = textLabel(initial, 13, Font.BOLD, UiTheme.TEXT);
        value.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
        cell.add(caption);
        cell.add(value);
        grid.add(cell);
        return value;
    }

    private JComponent buildQuickStartCard() {
        RoundPanel card = card();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.add(sectionTitle("快速开始"));
        card.add(Box.createVerticalStrut(12));
        card.add(quickStep("01", "在“连接设置”导入服务端生成的 client-bootstrap.json"));
        card.add(Box.createVerticalStrut(9));
        card.add(quickStep("02", "点击“启动安全通道”，Edge 会自动使用 PAC 分流"));
        card.add(Box.createVerticalStrut(9));
        card.add(quickStep("03", "点击上方“打开 pixiv 验证”，HTTPS 保持端到端加密"));
        card.add(Box.createVerticalGlue());
        protectionSummaryLabel = textLabel("", 11, Font.PLAIN, UiTheme.ACCENT_BRIGHT);
        protectionSummaryLabel.setBorder(BorderFactory.createEmptyBorder(11, 0, 0, 0));
        card.add(protectionSummaryLabel);
        return card;
    }

    private JComponent quickStep(String number, String text) {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel index = textLabel(number, 11, Font.BOLD, UiTheme.ACCENT);
        index.setPreferredSize(new Dimension(24, 20));
        JLabel label = textLabel(text, 12, Font.PLAIN, UiTheme.TEXT_SOFT);
        row.add(index, BorderLayout.WEST);
        row.add(label, BorderLayout.CENTER);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        return row;
    }

    private final class HeroArt extends JPanel {
        HeroArt() {
            setOpaque(false);
            setPreferredSize(new Dimension(230, 150));
            setToolTipText("ChatGPT 龙娘 与 Claude 大小姐 · 守护你的端到端加密");
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            int cx = getWidth() / 2 + 8;
            int cy = getHeight() / 2;
            for (int i = 0; i < 4; i++) {
                int r = 24 + i * 17;
                g2.setColor(UiTheme.alpha(UiTheme.ACCENT_BRIGHT, 34 - i * 6));
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(new Ellipse2D.Float(cx - r, cy - r, r * 2, r * 2));
            }
            g2.setColor(UiTheme.alpha(UiTheme.ACCENT_BRIGHT, 26));
            g2.fill(new Ellipse2D.Float(cx - 42, cy - 48, 84, 84));
            for (int i = 0; i < 8; i++) {
                double angle = i * Math.PI / 4;
                int r = 58;
                int nx = cx + (int) Math.round(Math.cos(angle) * r);
                int ny = cy + (int) Math.round(Math.sin(angle) * r);
                g2.setColor(UiTheme.alpha(i % 2 == 0 ? UiTheme.ACCENT : UiTheme.VIOLET, 135));
                g2.fillOval(nx - 2, ny - 2, 5, 5);
            }
            MascotAssets.drawFull(g2, MascotAssets.dragon(), cx - 54, cy + 21, 96);
            MascotAssets.drawFull(g2, MascotAssets.claude(), cx + 54, cy + 21, 96);
            new Icons.Logo(44).paintIcon(this, g2, cx - 22, cy - 46);
            g2.dispose();
        }
    }

    // ---------------------------------------------------------------- rules

    private JComponent buildRulesPage() {
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setOpaque(false);
        page.add(pageHeader("分流规则", "命中域名的浏览器请求走香港节点，其余保持直连。连接中修改会即时热同步到服务器并生效。", null),
                BorderLayout.NORTH);
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setOpaque(false);

        RoundPanel portsCard = card();
        portsCard.setLayout(new BoxLayout(portsCard, BoxLayout.X_AXIS));
        portsCard.setBorder(BorderFactory.createEmptyBorder(10, 16, 10, 16));
        portsCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        JLabel portCaption = textLabel("允许端口", 12, Font.BOLD, UiTheme.TEXT_SOFT);
        portCaption.setPreferredSize(new Dimension(72, 36));
        portCaption.setVerticalAlignment(SwingConstants.CENTER);
        portsCard.add(portCaption);
        portsCard.add(Box.createHorizontalStrut(8));
        portsField = UiTheme.field("");
        portsField.putClientProperty("JTextField.placeholderText", "443,80");
        portsField.setToolTipText("规则域名允许连接的目标端口；逗号分隔，改完按回车或点击“应用端口”");
        portsField.setPreferredSize(new Dimension(160, 38));
        portsField.setMaximumSize(new Dimension(160, 38));
        portsField.addActionListener(e -> applyPortsFromField());
        portsCard.add(portsField);
        portsCard.add(Box.createHorizontalStrut(8));
        applyPortsButton = new RoundButton("应用端口", RoundButton.Kind.SECONDARY, 14, 8);
        applyPortsButton.addActionListener(e -> applyPortsFromField());
        portsCard.add(applyPortsButton);
        portsCard.add(Box.createHorizontalStrut(12));
        portsStatusLabel = textLabel("规则域名允许的目标端口；连接中修改会立即热同步到服务端。", 11, Font.PLAIN, UiTheme.DIM);
        portsStatusLabel.setVerticalAlignment(SwingConstants.CENTER);
        portsCard.add(portsStatusLabel);
        portsCard.add(Box.createHorizontalGlue());

        JPanel topCards = boxY();
        topCards.add(buildRulesFileCard());
        topCards.add(Box.createVerticalStrut(10));
        topCards.add(portsCard);
        content.add(topCards, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(UiTheme.font(13, Font.BOLD));
        tabs.setOpaque(false);
        tabs.setFocusable(false);
        tabs.putClientProperty("JTabbedPane.tabHeight", 38);
        tabs.putClientProperty("JTabbedPane.tabInsets", new Insets(8, 16, 8, 16));
        tabs.putClientProperty("JTabbedPane.showTabSeparators", true);
        tabs.addTab("浏览器域名  ·  实时热同步", buildDomainRulesTab());
        content.add(tabs, BorderLayout.CENTER);
        page.add(content, BorderLayout.CENTER);
        return page;
    }

    private JComponent buildRulesFileCard() {
        RoundPanel fileCard = card();
        fileCard.setLayout(new BoxLayout(fileCard, BoxLayout.Y_AXIS));
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        head.add(sectionTitle("独立规则文件"), BorderLayout.WEST);
        head.add(textLabel("rules.json · 不含令牌", 11, Font.PLAIN, UiTheme.DIM), BorderLayout.EAST);
        fileCard.add(head);
        JLabel note = textLabel("<html>域名、端口与透明 IP/CIDR 独立保存为 <b>rules.json</b>，每次修改自动写入；<br>"
                + "支持导入规则文件，或导入 client-bootstrap.json（只提取规则，不修改服务器地址、证书指纹与令牌）。</html>",
                11, Font.PLAIN, UiTheme.MUTED);
        note.setBorder(BorderFactory.createEmptyBorder(5, 0, 7, 0));
        note.setToolTipText("独立规则文件位置：" + app.rulesPath());
        fileCard.add(note);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        actions.setOpaque(false);
        actions.setAlignmentX(Component.LEFT_ALIGNMENT);
        importRulesButton = new RoundButton("导入规则 JSON…", RoundButton.Kind.SECONDARY, 14, 8);
        importRulesButton.addActionListener(e -> importRuleFile());
        exportRulesButton = new RoundButton("导出当前规则…", RoundButton.Kind.GHOST, 14, 8);
        exportRulesButton.addActionListener(e -> exportRuleFile());
        actions.add(importRulesButton);
        actions.add(Box.createHorizontalStrut(6));
        actions.add(exportRulesButton);
        actions.add(Box.createHorizontalStrut(10));
        rulesFileStatusLabel = textLabel("独立保存于配置目录 · rules.json", 11, Font.PLAIN, UiTheme.MUTED);
        rulesFileStatusLabel.setToolTipText(app.rulesPath().toString());
        actions.add(rulesFileStatusLabel);
        fileCard.add(actions);
        return fileCard;
    }

    private JComponent buildDomainRulesTab() {
        JPanel tab = new JPanel(new BorderLayout(0, 10));
        tab.setOpaque(false);
        tab.setBorder(BorderFactory.createEmptyBorder(12, 10, 6, 10));
        JPanel north = boxY();
        RoundPanel addCard = card();
        addCard.setLayout(new BoxLayout(addCard, BoxLayout.X_AXIS));
        addCard.setBorder(BorderFactory.createEmptyBorder(13, 18, 13, 18));
        addCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 66));
        JLabel caption = textLabel("添加域名后缀", 12, Font.BOLD, UiTheme.TEXT_SOFT);
        caption.setPreferredSize(new Dimension(108, 38));
        caption.setVerticalAlignment(SwingConstants.CENTER);
        addCard.add(caption);
        addCard.add(Box.createHorizontalStrut(10));
        ruleInput = UiTheme.field("");
        ruleInput.putClientProperty("JTextField.placeholderText", "例如 fanbox.cc 或 www.example.com");
        ruleInput.setToolTipText("支持精确主机名或域名后缀；添加 pixiv.net 会同时匹配其所有子域名");
        ruleInput.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        ruleInput.addActionListener(e -> addRuleFromInput());
        addCard.add(ruleInput);
        addCard.add(Box.createHorizontalStrut(10));
        addRuleButton = new RoundButton("添加", RoundButton.Kind.PRIMARY, 18, 8);
        addRuleButton.setPreferredSize(new Dimension(82, 38));
        addRuleButton.addActionListener(e -> addRuleFromInput());
        addCard.add(addRuleButton);
        north.add(addCard);
        north.add(Box.createVerticalStrut(8));
        ruleStatusLabel = textLabel(" ", 12, Font.PLAIN, UiTheme.MUTED);
        ruleStatusLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        north.add(ruleStatusLabel);
        tab.add(north, BorderLayout.NORTH);

        RoundPanel rulesCard = card();
        rulesCard.setLayout(new BorderLayout(0, 10));
        JPanel rulesHead = new JPanel(new BorderLayout());
        rulesHead.setOpaque(false);
        rulesHead.add(sectionTitle("已启用规则"), BorderLayout.WEST);
        rulesSummaryLabel = textLabel("", 12, Font.PLAIN, UiTheme.MUTED);
        rulesHead.add(rulesSummaryLabel, BorderLayout.EAST);
        rulesCard.add(rulesHead, BorderLayout.NORTH);
        ruleRows = boxY();
        rulesScroll = new JScrollPane(ruleRows);
        rulesScroll.setBorder(null);
        rulesScroll.setOpaque(false);
        rulesScroll.getViewport().setOpaque(false);
        rulesScroll.getVerticalScrollBar().setUnitIncrement(14);
        rulesCard.add(rulesScroll, BorderLayout.CENTER);
        JLabel footnote = textLabel(
                "<html>域名规则决定浏览器 PAC 是否交给本地代理。连接中新增/移除会先以 RULE_SYNC 帧热同步到服务端，"
                        + "<br>成功后才更新本机配置与 PAC；HTTPS 仍由浏览器到目标端到端加密。</html>",
                11, Font.PLAIN, UiTheme.DIM);
        footnote.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        rulesCard.add(footnote, BorderLayout.SOUTH);
        tab.add(rulesCard, BorderLayout.CENTER);
        return tab;
    }

    private JComponent buildIpRulesTab() {
        JPanel tab = new JPanel(new BorderLayout(0, 10));
        tab.setOpaque(false);
        tab.setBorder(BorderFactory.createEmptyBorder(12, 10, 6, 10));
        JPanel north = boxY();
        JPanel toggleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        toggleRow.setOpaque(false);
        toggleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        toggleRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        transparentEnabledCheck = new JCheckBox("连接时启用透明 IP 拦截（WinDivert，需要管理员权限）");
        transparentEnabledCheck.setOpaque(false);
        transparentEnabledCheck.setForeground(UiTheme.TEXT_SOFT);
        transparentEnabledCheck.setFont(UiTheme.font(13, Font.PLAIN));
        transparentEnabledCheck.setFocusPainted(false);
        transparentEnabledCheck.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        transparentEnabledCheck.addActionListener(e -> onTransparentToggle());
        toggleRow.add(transparentEnabledCheck);
        north.add(toggleRow);
        north.add(Box.createVerticalStrut(3));
        JLabel transparentHint = textLabel(
                "仅 Windows 客户端支持透明模式。添加规则会先更新本机 NAT 规则，再以 RULE_SYNC 数据帧热同步到 Linux 服务端；无需重启服务端。",
                11, Font.PLAIN, UiTheme.DIM);
        north.add(transparentHint);
        north.add(Box.createVerticalStrut(9));
        RoundPanel addCard = card();
        addCard.setLayout(new BoxLayout(addCard, BoxLayout.X_AXIS));
        addCard.setBorder(BorderFactory.createEmptyBorder(13, 18, 13, 18));
        addCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 66));
        JLabel caption = textLabel("添加 IP / CIDR", 12, Font.BOLD, UiTheme.TEXT_SOFT);
        caption.setPreferredSize(new Dimension(118, 38));
        caption.setVerticalAlignment(SwingConstants.CENTER);
        addCard.add(caption);
        addCard.add(Box.createHorizontalStrut(10));
        ipInput = UiTheme.field("");
        ipInput.putClientProperty("JTextField.placeholderText", "例如 1.1.1.1 或 1.1.1.0/24");
        ipInput.setToolTipText("只接受公网 IPv4 地址或 /8–/32 CIDR；私有、回环、链路本地、文档与保留地址会被拒绝");
        ipInput.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        ipInput.addActionListener(e -> addIpRuleFromInput());
        addCard.add(ipInput);
        addCard.add(Box.createHorizontalStrut(10));
        addIpButton = new RoundButton("添加", RoundButton.Kind.PRIMARY, 18, 8);
        addIpButton.setPreferredSize(new Dimension(82, 38));
        addIpButton.addActionListener(e -> addIpRuleFromInput());
        addCard.add(addIpButton);
        north.add(addCard);
        north.add(Box.createVerticalStrut(7));
        ipStatusLabel = textLabel(" ", 12, Font.PLAIN, UiTheme.MUTED);
        ipStatusLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        north.add(ipStatusLabel);
        tab.add(north, BorderLayout.NORTH);

        RoundPanel ipCard = card();
        ipCard.setLayout(new BorderLayout(0, 10));
        JPanel ipHead = new JPanel(new BorderLayout());
        ipHead.setOpaque(false);
        ipHead.add(sectionTitle("IP / CIDR 规则"), BorderLayout.WEST);
        ipSummaryLabel = textLabel("", 12, Font.PLAIN, UiTheme.MUTED);
        ipHead.add(ipSummaryLabel, BorderLayout.EAST);
        ipCard.add(ipHead, BorderLayout.NORTH);
        ipRows = boxY();
        ipScroll = new JScrollPane(ipRows);
        ipScroll.setBorder(null);
        ipScroll.setOpaque(false);
        ipScroll.getViewport().setOpaque(false);
        ipScroll.getVerticalScrollBar().setUnitIncrement(14);
        ipCard.add(ipScroll, BorderLayout.CENTER);
        JLabel ipFootnote = textLabel(
                "<html>透明模式拦截命中这些公网 IPv4/CIDR 的 TCP 新连接并改道香港服务器；其他目标流量原样放行。"
                        + "<br>IP/CIDR 规则改动立即热生效，已建立的连接不会中断。切换上方开关需重新连接生效。</html>",
                11, Font.PLAIN, UiTheme.DIM);
        ipFootnote.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));
        ipCard.add(ipFootnote, BorderLayout.SOUTH);
        tab.add(ipCard, BorderLayout.CENTER);
        return tab;
    }

    private void rebuildRuleRows() {
        if (ruleRows == null) {
            return;
        }
        ruleRows.removeAll();
        ruleRemoveButtons.clear();
        List<String> domains = app.config().rules.domains;
        for (int i = 0; i < domains.size(); i++) {
            String domain = domains.get(i);
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setBorder(BorderFactory.createEmptyBorder(10, 2, 10, 2));
            row.setPreferredSize(new Dimension(600, 46));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            left.setOpaque(false);
            JLabel icon = new JLabel(new Icons.Line(Icons.Kind.GLOBE, UiTheme.ACCENT, 18));
            JLabel domainLabel = textLabel(domain, 14, Font.BOLD, UiTheme.TEXT);
            JLabel suffix = textLabel("含所有子域名", 11, Font.PLAIN, UiTheme.DIM);
            suffix.setBorder(BorderFactory.createEmptyBorder(2, 3, 0, 0));
            left.add(icon);
            left.add(domainLabel);
            left.add(suffix);
            row.add(left, BorderLayout.CENTER);
            RoundButton remove = new RoundButton("移除", RoundButton.Kind.GHOST, 10, 4);
            remove.setFont(UiTheme.font(12, Font.BOLD));
            remove.setForeground(UiTheme.DANGER);
            remove.setToolTipText("从本机 PAC 分流规则中移除 " + domain);
            remove.addActionListener(e -> removeRule(domain));
            ruleRemoveButtons.add(remove);
            row.add(remove, BorderLayout.EAST);
            ruleRows.add(row);
            if (i < domains.size() - 1) {
                JPanel sep = new JPanel();
                sep.setOpaque(false);
                sep.setLayout(new BoxLayout(sep, BoxLayout.X_AXIS));
                sep.setAlignmentX(Component.LEFT_ALIGNMENT);
                sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
                JSeparator line = new JSeparator();
                line.setForeground(UiTheme.BORDER_SOFT);
                line.setBackground(UiTheme.BORDER_SOFT);
                sep.add(line);
                ruleRows.add(sep);
            }
        }
        ruleRows.add(Box.createVerticalGlue());
        applyEditingForState();
        ruleRows.revalidate();
        ruleRows.repaint();
    }

    private void rebuildIpRuleRows() {
        if (ipRows == null) {
            return;
        }
        ipRows.removeAll();
        ipRemoveButtons.clear();
        List<String> cidrs = app.config().transparent.ipCidrs;
        if (cidrs.isEmpty()) {
            JLabel empty = textLabel("尚未添加 IP / CIDR 规则。添加后连接时按规则拦截透明流量。",
                    12, Font.PLAIN, UiTheme.DIM);
            empty.setBorder(BorderFactory.createEmptyBorder(14, 4, 14, 4));
            ipRows.add(empty);
        }
        for (int i = 0; i < cidrs.size(); i++) {
            String cidr = cidrs.get(i);
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setOpaque(false);
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setBorder(BorderFactory.createEmptyBorder(10, 2, 10, 2));
            row.setPreferredSize(new Dimension(600, 46));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            left.setOpaque(false);
            left.add(new JLabel(new Icons.Line(Icons.Kind.GLOBE, UiTheme.VIOLET, 18)));
            left.add(textLabel(cidr, 14, Font.BOLD, UiTheme.TEXT));
            JLabel suffix = textLabel("透明 IP 拦截", 11, Font.PLAIN, UiTheme.DIM);
            suffix.setBorder(BorderFactory.createEmptyBorder(2, 3, 0, 0));
            left.add(suffix);
            row.add(left, BorderLayout.CENTER);
            RoundButton remove = new RoundButton("移除", RoundButton.Kind.GHOST, 10, 4);
            remove.setFont(UiTheme.font(12, Font.BOLD));
            remove.setForeground(UiTheme.DANGER);
            remove.setToolTipText("移除透明 IP 规则 " + cidr);
            remove.addActionListener(e -> removeIpRule(cidr));
            ipRemoveButtons.add(remove);
            row.add(remove, BorderLayout.EAST);
            ipRows.add(row);
            if (i < cidrs.size() - 1) {
                JPanel sep = new JPanel();
                sep.setOpaque(false);
                sep.setLayout(new BoxLayout(sep, BoxLayout.X_AXIS));
                sep.setAlignmentX(Component.LEFT_ALIGNMENT);
                sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
                JSeparator line = new JSeparator();
                line.setForeground(UiTheme.BORDER_SOFT);
                line.setBackground(UiTheme.BORDER_SOFT);
                sep.add(line);
                ipRows.add(sep);
            }
        }
        ipRows.add(Box.createVerticalGlue());
        applyEditingForState();
        ipRows.revalidate();
        ipRows.repaint();
    }

    private void addRuleFromInput() {
        if (busy || ruleBusy) {
            return;
        }
        String raw = ruleInput.getText();
        if (raw == null || raw.isBlank()) {
            setRuleStatus("请输入要添加的域名，例如 fanbox.cc", UiTheme.WARNING);
            return;
        }
        try {
            String domain = HostRules.normalizeDomain(raw);
            ClientConfig candidate = app.copyConfig();
            if (candidate.rules.domains.contains(domain)) {
                setRuleStatus("规则已存在：" + domain, UiTheme.WARNING);
                return;
            }
            candidate.rules.domains.add(domain);
            submitRuleChange(candidate, "已添加域名 " + domain, true, false, ruleStatusLabel);
        } catch (IllegalArgumentException e) {
            setRuleStatus("未保存：" + message(e), UiTheme.DANGER);
        }
    }

    private void removeRule(String domain) {
        if (busy || ruleBusy) {
            return;
        }
        ClientConfig candidate = app.copyConfig();
        if (!candidate.rules.domains.contains(domain)) {
            return;
        }
        if (candidate.rules.domains.size() <= 1 && candidate.transparent.ipCidrs.isEmpty()) {
            setRuleStatus("至少保留一个域名或 IP/CIDR 目标，不能移除最后一条规则。", UiTheme.DANGER);
            return;
        }
        candidate.rules.domains.remove(domain);
        submitRuleChange(candidate, "已移除域名 " + domain, false, false, ruleStatusLabel);
    }

    private void addIpRuleFromInput() {
        if (busy || ruleBusy) {
            return;
        }
        String raw = ipInput.getText();
        if (raw == null || raw.isBlank()) {
            setIpStatus("请输入公网 IPv4 地址或 CIDR，例如 1.1.1.1 或 1.1.1.0/24", UiTheme.WARNING);
            return;
        }
        try {
            String cidr = IpRules.normalizeCidr(raw);
            ClientConfig candidate = app.copyConfig();
            if (candidate.transparent.ipCidrs.contains(cidr)) {
                setIpStatus("IP 规则已存在：" + cidr, UiTheme.WARNING);
                return;
            }
            candidate.transparent.ipCidrs.add(cidr);
            submitRuleChange(candidate, "已添加 IP 规则 " + cidr, false, true, ipStatusLabel);
        } catch (IllegalArgumentException e) {
            setIpStatus("未保存：" + message(e), UiTheme.DANGER);
        }
    }

    private void removeIpRule(String cidr) {
        if (busy || ruleBusy) {
            return;
        }
        ClientConfig candidate = app.copyConfig();
        if (!candidate.transparent.ipCidrs.contains(cidr)) {
            return;
        }
        if (candidate.rules.domains.isEmpty() && candidate.transparent.ipCidrs.size() <= 1) {
            setIpStatus("至少保留一个域名或 IP/CIDR 目标，不能移除最后一条规则。", UiTheme.DANGER);
            return;
        }
        candidate.transparent.ipCidrs.remove(cidr);
        submitRuleChange(candidate, "已移除 IP 规则 " + cidr, false, false, ipStatusLabel);
    }

    private void applyPortsFromField() {
        if (busy || ruleBusy) {
            return;
        }
        TreeSet<Integer> parsed = new TreeSet<>();
        try {
            for (String part : portsField.getText().trim().split("[,\\s]+")) {
                if (part.isBlank()) {
                    continue;
                }
                int port;
                try {
                    port = Integer.parseInt(part);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("端口必须是数字：" + part);
                }
                ClientConfig.checkPort(port, "目标端口");
                parsed.add(port);
            }
            if (parsed.isEmpty()) {
                throw new IllegalArgumentException("至少需要填写一个端口");
            }
            if (new ArrayList<>(parsed).equals(app.config().rules.ports)) {
                setPortsStatus("端口未变化", UiTheme.MUTED);
                return;
            }
            ClientConfig candidate = app.copyConfig();
            candidate.rules.ports = new ArrayList<>(parsed);
            submitRuleChange(candidate, "允许端口已更新为 " + candidate.rules.ports, false, false, portsStatusLabel);
        } catch (IllegalArgumentException e) {
            setPortsStatus("未应用：" + message(e), UiTheme.DANGER);
        }
    }

    private void onTransparentToggle() {
        if (loading) {
            return;
        }
        boolean want = transparentEnabledCheck.isSelected();
        if (busy || ruleBusy || app.state() == ClientApp.State.CONNECTED
                || app.state() == ClientApp.State.CONNECTING) {
            loading = true;
            transparentEnabledCheck.setSelected(app.config().transparent.enabled);
            loading = false;
            return;
        }
        ClientConfig candidate = app.copyConfig();
        candidate.transparent.enabled = want;
        try {
            app.applyRuleChanges(candidate);
            setIpStatus(want ? "透明 IP 模式已启用；下次连接会自动启动 WinDivert（需要管理员权限）"
                    : "透明 IP 模式已关闭；下次连接只启用浏览器代理", UiTheme.SUCCESS);
            updateSummaryLabels();
            refreshLive();
        } catch (IllegalArgumentException | IOException e) {
            loading = true;
            transparentEnabledCheck.setSelected(app.config().transparent.enabled);
            loading = false;
            setIpStatus("未保存：" + message(e), UiTheme.DANGER);
        }
    }

    private void submitRuleChange(ClientConfig candidate, String successText, boolean clearDomain,
                                  boolean clearIp, JLabel statusLabel) {
        if (busy || ruleBusy) {
            return;
        }
        if (app.state() == ClientApp.State.CONNECTED) {
            ruleBusy = true;
            statusLabel.setText("正在通过 RULE_SYNC 热同步到香港服务器…");
            statusLabel.setForeground(UiTheme.MUTED);
            updateStateVisual();
            new SwingWorker<Void, Void>() {
                @Override
                protected Void doInBackground() throws Exception {
                    app.applyRuleChanges(candidate);
                    return null;
                }

                @Override
                protected void done() {
                    ruleBusy = false;
                    try {
                        get();
                        loading = true;
                        if (clearDomain) {
                            ruleInput.setText("");
                        }
                        if (clearIp) {
                            ipInput.setText("");
                        }
                        loading = false;
                        statusLabel.setText(successText + " · 服务端已热同步并生效");
                        statusLabel.setForeground(UiTheme.SUCCESS);
                    } catch (Exception e) {
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                        statusLabel.setText("未应用：" + message(cause));
                        statusLabel.setForeground(UiTheme.DANGER);
                    }
                    rebuildRuleRows();
                    rebuildIpRuleRows();
                    updateSummaryLabels();
                    applyEditingForState();
                    refreshLive();
                }
            }.execute();
            return;
        }
        try {
            app.applyRuleChanges(candidate);
            loading = true;
            if (clearDomain) {
                ruleInput.setText("");
            }
            if (clearIp) {
                ipInput.setText("");
            }
            loading = false;
            statusLabel.setText(successText + "（已保存本机；连接时自动同步服务端）");
            statusLabel.setForeground(UiTheme.SUCCESS);
        } catch (IllegalArgumentException | IOException e) {
            statusLabel.setText("未保存：" + message(e));
            statusLabel.setForeground(UiTheme.DANGER);
        }
        rebuildRuleRows();
        rebuildIpRuleRows();
        updateSummaryLabels();
        applyEditingForState();
        refreshLive();
    }

    private void importRuleFile() {
        if (busy || ruleBusy) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择规则文件（rules.json / shadowrelay-rules.json / client-bootstrap.json）");
        chooser.setFileFilter(new FileNameExtensionFilter("ShadowRelay 规则或连接配置 (*.json)", "json"));
        chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path selected = chooser.getSelectedFile().toPath();
        if (app.state() == ClientApp.State.CONNECTED) {
            ruleBusy = true;
            rulesFileStatusLabel.setText("正在通过 RULE_SYNC 热同步导入的规则…");
            rulesFileStatusLabel.setForeground(UiTheme.MUTED);
            updateStateVisual();
            new SwingWorker<Void, Void>() {
                @Override
                protected Void doInBackground() throws Exception {
                    app.importRules(selected);
                    return null;
                }

                @Override
                protected void done() {
                    ruleBusy = false;
                    try {
                        get();
                        afterRuleFileImported(selected, true);
                    } catch (Exception e) {
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                        rulesFileStatusLabel.setText("未应用：" + message(cause));
                        rulesFileStatusLabel.setForeground(UiTheme.DANGER);
                    }
                    updateSummaryLabels();
                    applyEditingForState();
                    refreshLive();
                }
            }.execute();
            return;
        }
        try {
            app.importRules(selected);
            afterRuleFileImported(selected, false);
        } catch (Exception e) {
            rulesFileStatusLabel.setText("未应用：" + message(e));
            rulesFileStatusLabel.setForeground(UiTheme.DANGER);
            updateSummaryLabels();
            applyEditingForState();
            refreshLive();
        }
    }

    private void afterRuleFileImported(Path file, boolean live) {
        syncFormFromConfig();
        rebuildRuleRows();
        rebuildIpRuleRows();
        updateSummaryLabels();
        applyEditingForState();
        refreshLive();
        ClientConfig cfg = app.config();
        String how = live ? "已热同步服务器并生效" : "已保存本机，连接时自动同步服务器";
        rulesFileStatusLabel.setText("已导入 " + file.getFileName() + " · " + cfg.rules.domains.size()
                + " 个域名 · 端口 " + cfg.rules.ports + " · " + how);
        rulesFileStatusLabel.setForeground(UiTheme.SUCCESS);
        rulesFileStatusLabel.setToolTipText(file.toAbsolutePath().toString());
    }

    private void exportRuleFile() {
        if (busy || ruleBusy) {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("导出当前分流规则 JSON");
        chooser.setFileFilter(new FileNameExtensionFilter("ShadowRelay 规则文件 (*.json)", "json"));
        chooser.setCurrentDirectory(new File(System.getProperty("user.home", ".")));
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), "shadowrelay-rules.json"));
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = chooser.getSelectedFile().toPath();
        if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json")) {
            target = target.resolveSibling(target.getFileName() + ".json");
        }
        if (Files.exists(target) && !target.toAbsolutePath().normalize().equals(app.rulesPath())) {
            int answer = JOptionPane.showConfirmDialog(frame,
                    "文件已存在，是否覆盖？\n" + target.toAbsolutePath().normalize(),
                    "ShadowRelay", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                return;
            }
        }
        try {
            app.exportRules(target);
            rulesFileStatusLabel.setText("已导出当前规则：" + target.getFileName() + "（不含令牌）");
            rulesFileStatusLabel.setForeground(UiTheme.SUCCESS);
            rulesFileStatusLabel.setToolTipText(target.toAbsolutePath().normalize().toString());
        } catch (IOException | IllegalArgumentException e) {
            rulesFileStatusLabel.setText("导出失败：" + message(e));
            rulesFileStatusLabel.setForeground(UiTheme.DANGER);
            JOptionPane.showMessageDialog(frame, "导出失败：\n" + message(e), "ShadowRelay",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private void setRuleStatus(String text, Color color) {
        ruleStatusLabel.setText(text);
        ruleStatusLabel.setForeground(color);
    }

    private void setIpStatus(String text, Color color) {
        ipStatusLabel.setText(text);
        ipStatusLabel.setForeground(color);
    }

    private void setPortsStatus(String text, Color color) {
        portsStatusLabel.setText(text);
        portsStatusLabel.setForeground(color);
    }

    // ---------------------------------------------------------------- settings

    private JComponent buildSettingsPage() {
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setOpaque(false);
        page.add(pageHeader("连接设置", "修改后自动保存；连接期间设置会锁定，断开后可继续编辑。", null),
                BorderLayout.NORTH);
        ScrollablePanel content = new ScrollablePanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);
        content.setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 8));

        // --- 香港节点
        RoundPanel serverCard = card();
        serverCard.setLayout(new BoxLayout(serverCard, BoxLayout.Y_AXIS));
        JPanel serverHead = new JPanel(new BorderLayout());
        serverHead.setOpaque(false);
        serverHead.setAlignmentX(Component.LEFT_ALIGNMENT);
        serverHead.add(sectionTitle("香港节点"), BorderLayout.WEST);
        JLabel serverHint = textLabel("只接受服务端生成的导入配置或正确填写的凭据", 11, Font.PLAIN, UiTheme.DIM);
        serverHead.add(serverHint, BorderLayout.EAST);
        serverCard.add(serverHead);
        serverCard.add(Box.createVerticalStrut(11));
        JPanel hostPortRow = new JPanel();
        hostPortRow.setLayout(new BoxLayout(hostPortRow, BoxLayout.X_AXIS));
        hostPortRow.setOpaque(false);
        hostPortRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        hostPortRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 63));
        JPanel hostCol = fieldColumn("服务器地址（IP 或域名）");
        hostField = UiTheme.field("");
        hostField.putClientProperty("JTextField.placeholderText", "例如 203.0.113.10");
        addDocumentListener(hostField, this::scheduleSave);
        hostCol.add(hostField);
        hostPortRow.add(hostCol);
        hostPortRow.add(Box.createHorizontalStrut(12));
        JPanel portCol = fieldColumn("端口");
        portCol.setPreferredSize(new Dimension(108, 63));
        portCol.setMaximumSize(new Dimension(108, 63));
        portField = UiTheme.field("8443");
        portField.setPreferredSize(new Dimension(108, 38));
        portField.setMaximumSize(new Dimension(108, 38));
        addDocumentListener(portField, this::scheduleSave);
        portCol.add(portField);
        hostPortRow.add(portCol);
        serverCard.add(hostPortRow);
        serverCard.add(Box.createVerticalStrut(9));
        JPanel pinCol = fieldColumn("服务器证书 SHA-256 指纹（64 位十六进制）");
        pinCol.setAlignmentX(Component.LEFT_ALIGNMENT);
        pinField = UiTheme.field("");
        pinField.putClientProperty("JTextField.placeholderText", "导入连接配置后自动填写；也支持冒号分隔格式");
        addDocumentListener(pinField, this::scheduleSave);
        pinCol.add(pinField);
        serverCard.add(pinCol);
        serverCard.add(Box.createVerticalStrut(12));
        JPanel serverActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        serverActions.setOpaque(false);
        serverActions.setAlignmentX(Component.LEFT_ALIGNMENT);
        importConfigButton = new RoundButton("导入连接配置…", RoundButton.Kind.SECONDARY, 15, 8);
        importConfigButton.addActionListener(e -> importBootstrap());
        settingsTestButton = new RoundButton("测试节点", RoundButton.Kind.GHOST, 14, 8);
        settingsTestButton.addActionListener(e -> runProbe(true));
        serverActions.add(importConfigButton);
        serverActions.add(Box.createHorizontalStrut(6));
        serverActions.add(settingsTestButton);
        serverActions.add(Box.createHorizontalStrut(10));
        nodeStatusLabel = textLabel("导入连接配置后，可在这里测试节点。", 12, Font.PLAIN, UiTheme.MUTED);
        serverActions.add(nodeStatusLabel);
        serverCard.add(serverActions);
        content.add(serverCard);
        content.add(Box.createVerticalStrut(12));

        // --- 身份认证
        RoundPanel tokenCard = card();
        tokenCard.setLayout(new BoxLayout(tokenCard, BoxLayout.Y_AXIS));
        tokenCard.add(sectionTitle("身份认证"));
        tokenCard.add(Box.createVerticalStrut(9));
        JPanel tokenRow = new JPanel();
        tokenRow.setLayout(new BoxLayout(tokenRow, BoxLayout.X_AXIS));
        tokenRow.setOpaque(false);
        tokenRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        tokenRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        tokenField = new JPasswordField("");
        tokenField.setEchoChar('•');
        UiTheme.styleField(tokenField);
        tokenField.putClientProperty("JTextField.placeholderText", "粘贴客户端令牌，或在导入配置时自动写入");
        addDocumentListener(tokenField, this::scheduleSave);
        tokenRow.add(tokenField);
        tokenRow.add(Box.createHorizontalStrut(10));
        showTokenCheck = new JCheckBox("显示");
        showTokenCheck.setOpaque(false);
        showTokenCheck.setForeground(UiTheme.MUTED);
        showTokenCheck.setFont(UiTheme.font(12, Font.PLAIN));
        showTokenCheck.setFocusPainted(false);
        showTokenCheck.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        showTokenCheck.addActionListener(e -> tokenField.setEchoChar(showTokenCheck.isSelected() ? (char) 0 : '•'));
        tokenRow.add(showTokenCheck);
        tokenCard.add(tokenRow);
        tokenCard.add(Box.createVerticalStrut(7));
        JLabel tokenNote = textLabel("令牌只保存在本机受保护文件，不写入 client.json，也不会显示在日志中。",
                11, Font.PLAIN, UiTheme.DIM);
        tokenNote.setAlignmentX(Component.LEFT_ALIGNMENT);
        tokenCard.add(tokenNote);
        content.add(tokenCard);
        content.add(Box.createVerticalStrut(12));

        // --- 本地代理
        RoundPanel localCard = card();
        localCard.setLayout(new BoxLayout(localCard, BoxLayout.Y_AXIS));
        localCard.add(sectionTitle("本地代理与浏览器"));
        localCard.add(Box.createVerticalStrut(9));
        JPanel localRow = new JPanel();
        localRow.setLayout(new BoxLayout(localRow, BoxLayout.X_AXIS));
        localRow.setOpaque(false);
        localRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        localRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        JLabel localLabel = textLabel("本地回环端口", 12, Font.PLAIN, UiTheme.MUTED);
        localLabel.setPreferredSize(new Dimension(128, 38));
        localLabel.setMaximumSize(new Dimension(128, 38));
        localRow.add(localLabel);
        localPortField = UiTheme.field("17890");
        localPortField.setPreferredSize(new Dimension(108, 38));
        localPortField.setMaximumSize(new Dimension(108, 38));
        addDocumentListener(localPortField, this::scheduleSave);
        localRow.add(localPortField);
        localRow.add(Box.createHorizontalStrut(16));
        autoProxyCheck = new JCheckBox("自动设置 Windows 系统代理（PAC 分流）");
        autoProxyCheck.setOpaque(false);
        autoProxyCheck.setForeground(UiTheme.TEXT_SOFT);
        autoProxyCheck.setFont(UiTheme.font(13, Font.PLAIN));
        autoProxyCheck.setFocusPainted(false);
        autoProxyCheck.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        autoProxyCheck.addActionListener(e -> scheduleSave());
        localRow.add(autoProxyCheck);
        localCard.add(localRow);
        localCard.add(Box.createVerticalStrut(7));
        JLabel localNote = textLabel(
                "本地代理只监听 127.0.0.1，不会暴露给局域网；退出或断开时会自动恢复原来的系统代理设置。",
                11, Font.PLAIN, UiTheme.DIM);
        localNote.setAlignmentX(Component.LEFT_ALIGNMENT);
        localCard.add(localNote);
        content.add(localCard);
        content.add(Box.createVerticalStrut(12));

        RoundPanel appearanceCard = card();
        appearanceCard.setLayout(new BoxLayout(appearanceCard, BoxLayout.Y_AXIS));
        JPanel appearanceHead = new JPanel(new BorderLayout());
        appearanceHead.setOpaque(false);
        appearanceHead.setAlignmentX(Component.LEFT_ALIGNMENT);
        appearanceHead.add(sectionTitle("外观主题"), BorderLayout.WEST);
        appearanceHead.add(textLabel("实时切换 · 独立保存 · 不影响连接", 11, Font.PLAIN, UiTheme.DIM), BorderLayout.EAST);
        appearanceCard.add(appearanceHead);
        appearanceCard.add(Box.createVerticalStrut(9));
        JPanel themeRow = new JPanel(new GridLayout(2, 2, 8, 8));
        themeRow.setOpaque(false);
        themeRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        themeRow.setPreferredSize(new Dimension(800, 88));
        themeRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 88));
        themeNeonButton = new RoundButton("01  霓虹玻璃 · iQOO 控制台", RoundButton.Kind.SECONDARY, 18, 10);
        themeFrostButton = new RoundButton("02  晴空霜光 · Apple 亮色", RoundButton.Kind.SECONDARY, 18, 10);
        themeNoirButton = new RoundButton("03  绯月典藏 · 动漫杂志", RoundButton.Kind.SECONDARY, 18, 10);
        themeLilacButton = new RoundButton("04  紫罗兰星轨 · 极光玻璃", RoundButton.Kind.SECONDARY, 18, 10);
        themeNeonButton.addActionListener(e -> applyThemeMode("neon"));
        themeFrostButton.addActionListener(e -> applyThemeMode("frost"));
        themeNoirButton.addActionListener(e -> applyThemeMode("noir"));
        themeLilacButton.addActionListener(e -> applyThemeMode("lilac"));
        themeRow.add(themeNeonButton);
        themeRow.add(themeFrostButton);
        themeRow.add(themeNoirButton);
        themeRow.add(themeLilacButton);
        appearanceCard.add(themeRow);
        appearanceCard.add(Box.createVerticalStrut(6));
        JLabel themeHint = textLabel("点击即保存并热切换整套界面；不会断开安全通道，也不会影响分流规则与服务端热同步。",
                11, Font.PLAIN, UiTheme.DIM);
        themeHint.setAlignmentX(Component.LEFT_ALIGNMENT);
        appearanceCard.add(themeHint);
        content.add(appearanceCard);
        content.add(Box.createVerticalStrut(11));
        refreshThemeButtons();
        settingsStatusLabel = textLabel(" ", 12, Font.PLAIN, UiTheme.MUTED);
        settingsStatusLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        settingsStatusLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
        content.add(settingsStatusLabel);
        content.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        page.add(scroll, BorderLayout.CENTER);
        return page;
    }

    private JPanel fieldColumn(String captionText) {
        JPanel column = boxY();
        JLabel label = textLabel(captionText, 11, Font.PLAIN, UiTheme.MUTED);
        label.setBorder(BorderFactory.createEmptyBorder(0, 0, 5, 0));
        column.add(label);
        return column;
    }

    private void syncFormFromConfig() {
        ClientConfig cfg = app.config();
        loading = true;
        try {
            hostField.setText(cfg.server.host == null ? "" : cfg.server.host);
            portField.setText(String.valueOf(cfg.server.port));
            pinField.setText(cfg.server.tlsCertSha256 == null ? "" : cfg.server.tlsCertSha256);
            tokenField.setText(app.loadToken());
            localPortField.setText(String.valueOf(cfg.proxy.listenPort));
            autoProxyCheck.setSelected(cfg.proxy.autoConfigureSystemProxy);
            portsField.setText(cfg.rules.ports.stream().map(String::valueOf)
                    .reduce((a, b) -> a + "," + b).orElse(""));
            if (transparentEnabledCheck != null) {
                transparentEnabledCheck.setSelected(cfg.transparent != null && cfg.transparent.enabled);
            }
            showTokenCheck.setSelected(false);
            tokenField.setEchoChar('•');
        } finally {
            loading = false;
        }
    }

    private void scheduleSave() {
        if (loading || saveTimer == null) {
            return;
        }
        saveTimer.restart();
    }

    private void saveSettingsFromForm() {
        if (loading || busy || (editingEnabled != null && !editingEnabled)) {
            return;
        }
        String token = new String(tokenField.getPassword()).trim();
        try {
            if (!token.isEmpty() && !token.equals(app.loadToken())) {
                app.saveToken(token);
            }
        } catch (IllegalArgumentException | IOException e) {
            setSettingsStatus("未保存：" + message(e), UiTheme.DANGER);
            return;
        }
        ClientConfig candidate;
        try {
            candidate = collectFormConfig();
        } catch (IllegalArgumentException e) {
            setSettingsStatus("未保存：" + e.getMessage(), UiTheme.DANGER);
            return;
        }
        try {
            app.updateConfig(candidate);
            setSettingsStatus("已自动保存 · " + LocalTime.now().format(CLOCK), UiTheme.SUCCESS);
            updateSummaryLabels();
            refreshLive();
        } catch (IllegalArgumentException | IOException | IllegalStateException e) {
            setSettingsStatus("未保存：" + message(e), UiTheme.DANGER);
        }
    }

    private ClientConfig collectFormConfig() {
        ClientConfig candidate = app.copyConfig();
        candidate.server.host = hostField.getText().trim();
        candidate.server.port = parsePort(portField.getText(), "节点端口");
        candidate.server.tlsCertSha256 = pinField.getText().trim();
        candidate.proxy.listenPort = parsePort(localPortField.getText(), "本地代理端口");
        candidate.proxy.autoConfigureSystemProxy = autoProxyCheck.isSelected();
        candidate.validate();
        return candidate;
    }

    private static int parsePort(String text, String label) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须是数字");
        }
    }

    private void setSettingsStatus(String text, Color color) {
        settingsStatusLabel.setText(text);
        settingsStatusLabel.setForeground(color);
    }

    private void importBootstrap() {
        if (busy || app.state() == ClientApp.State.CONNECTED || app.state() == ClientApp.State.CONNECTING) {
            JOptionPane.showMessageDialog(frame, "请先断开连接，再导入新的连接配置。",
                    "ShadowRelay", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择服务端生成的 client-bootstrap.json");
        chooser.setFileFilter(new FileNameExtensionFilter("ShadowRelay 连接配置 (*.json)", "json"));
        Path suggested = Path.of(System.getProperty("user.home", "."));
        chooser.setCurrentDirectory(suggested.toFile());
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File selected = chooser.getSelectedFile();
        try {
            app.importBootstrap(selected.toPath());
            syncFormFromConfig();
            rebuildRuleRows();
            rebuildIpRuleRows();
            updateSummaryLabels();
            setNodeStatus("已导入连接配置：" + app.config().server.host + ":" + app.config().server.port, UiTheme.SUCCESS);
            setSettingsStatus("导入成功并已保存 · " + LocalTime.now().format(CLOCK), UiTheme.SUCCESS);
            refreshLive();
            JOptionPane.showMessageDialog(frame,
                    "连接配置导入成功。\n\n节点：" + app.config().server.host + ":" + app.config().server.port
                            + "\n分流域名：" + String.join("、", app.config().rules.domains)
                            + "\n透明 IP/CIDR：" + (app.config().transparent.ipCidrs.isEmpty()
                                    ? "（未配置）" : String.join("、", app.config().transparent.ipCidrs))
                            + "\n\n现在可以回到“概览”启动安全通道。",
                    "导入成功", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "导入失败：\n" + message(e), "ShadowRelay",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    // ---------------------------------------------------------------- logs

    private JComponent buildLogsPage() {
        JPanel page = new JPanel(new BorderLayout(0, 16));
        page.setOpaque(false);
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.add(pageHeader("运行日志", "只记录连接元数据，不记录网页内容、令牌或证书私钥。", null),
                BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        RoundButton openLogFolder = new RoundButton("打开日志目录", RoundButton.Kind.SECONDARY, 13, 7);
        openLogFolder.addActionListener(e -> openLogFolder());
        RoundButton clear = new RoundButton("清空显示", RoundButton.Kind.GHOST, 12, 7);
        clear.addActionListener(e -> logArea.setText(""));
        buttons.add(openLogFolder);
        buttons.add(Box.createHorizontalStrut(4));
        buttons.add(clear);
        JPanel rightWrap = new JPanel(new BorderLayout());
        rightWrap.setOpaque(false);
        rightWrap.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
        rightWrap.add(buttons, BorderLayout.EAST);
        header.add(rightWrap, BorderLayout.EAST);
        page.add(header, BorderLayout.NORTH);

        RoundPanel card = card();
        card.setLayout(new BorderLayout(0, 10));
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        JLabel live = textLabel("LIVE LOG", 10, Font.BOLD, UiTheme.ACCENT);
        head.add(live, BorderLayout.WEST);
        JLabel path = textLabel(app.configDir().resolve(app.config().logging.file).normalize().toString(),
                11, Font.PLAIN, UiTheme.DIM);
        head.add(path, BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(UiTheme.mono(12));
        logArea.setForeground(UiTheme.LOG_TEXT);
        logArea.setBackground(UiTheme.LOG_BG);
        logArea.setCaretColor(UiTheme.ACCENT);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(false);
        logArea.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setBackground(UiTheme.LOG_BG);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        card.add(scroll, BorderLayout.CENTER);
        page.add(card, BorderLayout.CENTER);
        return page;
    }

    private void attachLogs() {
        try {
            Path file = app.configDir().resolve(app.config().logging.file).normalize();
            if (Files.exists(file)) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                int from = Math.max(0, lines.size() - 250);
                StringBuilder builder = new StringBuilder();
                for (int i = from; i < lines.size(); i++) {
                    builder.append(lines.get(i)).append('\n');
                }
                logArea.setText(builder.toString());
            }
        } catch (IOException ignored) {
        }
        logArea.setCaretPosition(logArea.getDocument().getLength());
        logListener = (level, line) -> {
            Runnable append = () -> {
                if (logArea == null) {
                    return;
                }
                logArea.append(line + "\n");
                if (logArea.getDocument().getLength() > 300_000) {
                    try {
                        logArea.getDocument().remove(0, logArea.getDocument().getLength() - 250_000);
                    } catch (javax.swing.text.BadLocationException ignored) {
                    }
                }
                logArea.setCaretPosition(logArea.getDocument().getLength());
            };
            if (SwingUtilities.isEventDispatchThread()) {
                append.run();
            } else {
                SwingUtilities.invokeLater(append);
            }
        };
        Log.addListener(logListener);
    }

    private void openLogFolder() {
        try {
            Path dir = app.configDir().resolve(app.config().logging.file).normalize().getParent();
            Files.createDirectories(dir);
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
            } else {
                JOptionPane.showMessageDialog(frame, "日志目录：\n" + dir, "ShadowRelay",
                        JOptionPane.INFORMATION_MESSAGE);
            }
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "无法打开日志目录：\n" + message(e), "ShadowRelay",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    // ---------------------------------------------------------------- actions & state

    private void onConnectClicked() {
        if (busy) {
            return;
        }
        if (app.state() == ClientApp.State.CONNECTED) {
            runLifecycle(false);
            return;
        }
        if (!isConfigured()) {
            showPage(PAGE_SETTINGS);
            setSettingsStatus("请先导入连接配置，或完整填写服务器地址、64 位证书指纹和客户端令牌。",
                    UiTheme.WARNING);
            hostField.requestFocusInWindow();
            return;
        }
        runLifecycle(true);
    }

    private void runLifecycle(boolean connect) {
        busy = true;
        setSettingsStatus(connect ? "正在验证节点并启动安全通道…" : "正在断开并恢复系统代理…", UiTheme.MUTED);
        updateStateVisual();
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                if (connect) {
                    app.start();
                } else {
                    app.stop();
                }
                return null;
            }

            @Override
            protected void done() {
                busy = false;
                try {
                    get();
                    if (connect) {
                        setSettingsStatus("已连接并自动保存。", UiTheme.SUCCESS);
                    } else {
                        setSettingsStatus("已断开，系统代理已恢复。", UiTheme.MUTED);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    String error = message(cause);
                    setSettingsStatus((connect ? "连接失败：" : "断开失败：") + error, UiTheme.DANGER);
                    JOptionPane.showMessageDialog(frame, (connect ? "连接失败：\n" : "断开时出现问题：\n") + error,
                            "ShadowRelay", JOptionPane.ERROR_MESSAGE);
                }
                updateStateVisual();
                refreshLive();
            }
        }.execute();
    }

    private void runProbe(boolean fromSettings) {
        if (busy) {
            return;
        }
        ClientConfig candidate;
        String token;
        if (fromSettings) {
            try {
                candidate = collectFormConfig();
            } catch (IllegalArgumentException e) {
                setNodeStatus("无法测试：" + e.getMessage(), UiTheme.DANGER);
                return;
            }
            String typed = new String(tokenField.getPassword()).trim();
            token = typed.isEmpty() ? app.loadToken() : typed;
        } else {
            candidate = app.copyConfig();
            token = app.loadToken();
        }
        setNodeStatus("正在测试 " + candidate.server.host + ":" + candidate.server.port + " …", UiTheme.MUTED);
        overviewTestButton.setEnabled(false);
        settingsTestButton.setEnabled(false);
        probing = true;
        updateTopBar();
        new SwingWorker<ClientApp.ProbeResult, Void>() {
            @Override
            protected ClientApp.ProbeResult doInBackground() {
                return ClientApp.probe(candidate, token);
            }

            @Override
            protected void done() {
                probing = false;
                overviewTestButton.setEnabled(!busy && isConfigured());
                settingsTestButton.setEnabled(!busy && editingEnabled != null && editingEnabled);
                try {
                    ClientApp.ProbeResult result = get();
                    setNodeStatus(result.message(), result.ok() ? UiTheme.SUCCESS : UiTheme.DANGER);
                    if (result.ok()) {
                        latencyValue.setText(result.latencyMs() + " ms");
                    }
                    if (!fromSettings) {
                        JOptionPane.showMessageDialog(frame, result.message(), "节点测试",
                                result.ok() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception e) {
                    setNodeStatus("测试失败：" + message(e), UiTheme.DANGER);
                }
                updateStateVisual();
            }
        }.execute();
    }

    private void openPixiv() {
        if (app.state() != ClientApp.State.CONNECTED) {
            JOptionPane.showMessageDialog(frame, "请先启动安全通道，再打开 pixiv 验证。", "ShadowRelay",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (!HostRules.matchesAny(app.config().rules.domains, "www.pixiv.net")) {
            JOptionPane.showMessageDialog(frame, "当前分流规则中没有匹配 www.pixiv.net 的域名，请先在“分流规则”中添加 pixiv.net。",
                    "ShadowRelay", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                throw new IOException("系统不支持自动打开浏览器，请手动打开 Edge 访问 https://www.pixiv.net/");
            }
            Desktop.getDesktop().browse(new URI("https://www.pixiv.net/"));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(frame, "无法打开浏览器：\n" + message(e), "ShadowRelay",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private boolean isConfigured() {
        ClientConfig c = app.config();
        return c.server.host != null && !c.server.host.isBlank()
                && c.server.tlsCertSha256 != null && c.server.tlsCertSha256.matches("[0-9a-f]{64}")
                && !app.loadToken().isBlank();
    }

    private void refreshLive() {
        RelayStats.Snapshot snapshot = app.stats();
        activeStat.value.setText(Long.toString(snapshot.active()));
        totalStat.value.setText(Long.toString(snapshot.total()));
        upStat.value.setText(formatBytes(snapshot.bytesUp()));
        downStat.value.setText(formatBytes(snapshot.bytesDown()));
        ClientConfig cfg = app.config();
        nodeAddressValue.setText(cfg.server.host == null || cfg.server.host.isBlank() ? "未配置"
                : cfg.server.host + ":" + cfg.server.port);
        proxyAddressValue.setText(app.state() == ClientApp.State.CONNECTED
                ? cfg.proxy.listenHost + ":" + app.localProxyPort() : "未启动");
        if (app.lastLatencyMs() >= 0) {
            latencyValue.setText(app.lastLatencyMs() + " ms");
        } else {
            latencyValue.setText("—");
        }
        updateStateVisual();
    }

    private void updateStateVisual() {
        if (statusBadge == null) {
            return;
        }
        ClientApp.State state = app.state();
        boolean ready = isConfigured();
        if (busy && state != ClientApp.State.CONNECTED && state != ClientApp.State.ERROR) {
            statusBadge.setState("正在连接", UiTheme.WARNING);
            heroTitle.setText("正在建立安全通道…");
            heroSubtitle.setText("正在验证 TLS 证书指纹和客户端令牌，请稍候。");
            connectButton.setKind(RoundButton.Kind.PRIMARY);
            connectButton.setText("正在连接…");
            connectButton.setEnabled(false);
        } else {
            switch (state) {
                case CONNECTED -> {
                    statusBadge.setState("已连接", UiTheme.SUCCESS);
                    heroTitle.setText("安全通道已连接");
                    heroSubtitle.setText("香港节点在线 · 往返约 " + Math.max(0, app.lastLatencyMs())
                            + " ms · 只有规则中的域名经过加密隧道");
                    connectButton.setKind(RoundButton.Kind.DANGER);
                    connectButton.setText(busy ? "正在断开…" : "断开连接");
                    connectButton.setEnabled(!busy && !ruleBusy);
                }
                case CONNECTING -> {
                    statusBadge.setState("正在连接", UiTheme.WARNING);
                    heroTitle.setText("正在建立安全通道…");
                    heroSubtitle.setText("正在验证 TLS 证书指纹和客户端令牌，请稍候。");
                    connectButton.setKind(RoundButton.Kind.PRIMARY);
                    connectButton.setText("正在连接…");
                    connectButton.setEnabled(false);
                }
                case ERROR -> {
                    statusBadge.setState("连接失败", UiTheme.DANGER);
                    heroTitle.setText("安全通道没有建立");
                    heroSubtitle.setText("上次尝试失败：" + app.lastError());
                    connectButton.setKind(RoundButton.Kind.PRIMARY);
                    connectButton.setText("重新连接");
                    connectButton.setEnabled(!busy && ready);
                }
                case DISCONNECTED -> {
                    if (!ready) {
                        statusBadge.setState("待配置", UiTheme.WARNING);
                        heroTitle.setText("还差一步：导入连接配置");
                        heroSubtitle.setText("请到“连接设置”导入服务端生成的 client-bootstrap.json，然后启动安全通道。");
                        connectButton.setKind(RoundButton.Kind.PRIMARY);
                        connectButton.setText("去完成配置");
                        connectButton.setEnabled(!busy);
                    } else {
                        statusBadge.setState("未连接", UiTheme.MUTED);
                        heroTitle.setText("连接你的香港节点");
                        heroSubtitle.setText("启动后，命中分流规则的域名会通过加密隧道，其他网站保持直连。");
                        connectButton.setKind(RoundButton.Kind.PRIMARY);
                        connectButton.setText(busy ? "正在断开…" : "启动安全通道");
                        connectButton.setEnabled(!busy);
                    }
                }
            }
        }
        overviewTestButton.setEnabled(!busy && ready);
        openPixivButton.setEnabled(state == ClientApp.State.CONNECTED && !busy);
        applyEditingForState();
        updateSummaryLabels();
        updateTopBar();
    }

    private void applyEditingForState() {
        if (hostField == null) {
            return;
        }
        boolean allowSettings = !busy && app.state() != ClientApp.State.CONNECTED
                && app.state() != ClientApp.State.CONNECTING;
        if (editingEnabled == null || editingEnabled != allowSettings) {
            boolean hadValue = editingEnabled != null;
            editingEnabled = allowSettings;
            hostField.setEnabled(allowSettings);
            portField.setEnabled(allowSettings);
            pinField.setEnabled(allowSettings);
            tokenField.setEnabled(allowSettings);
            showTokenCheck.setEnabled(allowSettings);
            localPortField.setEnabled(allowSettings);
            autoProxyCheck.setEnabled(allowSettings);
            importConfigButton.setEnabled(allowSettings);
            settingsTestButton.setEnabled(allowSettings);
        if (transparentEnabledCheck != null) {
            transparentEnabledCheck.setEnabled(allowSettings);
        }
            if (hadValue) {
                if (!allowSettings) {
                    setSettingsStatus("连接期间连接设置已锁定；分流规则仍可在“分流规则”页实时热更新。", UiTheme.MUTED);
                } else if (settingsStatusLabel != null
                        && settingsStatusLabel.getText().startsWith("连接期间连接设置已锁定")) {
                    setSettingsStatus("", UiTheme.MUTED);
                }
            }
        }
        boolean allowRules = !busy && !ruleBusy;
        ruleInput.setEnabled(allowRules);
        addRuleButton.setEnabled(allowRules);
        if (ipInput != null) {
            ipInput.setEnabled(allowRules);
        }
        if (addIpButton != null) {
            addIpButton.setEnabled(allowRules);
        }
        portsField.setEnabled(allowRules);
        applyPortsButton.setEnabled(allowRules);
        if (importRulesButton != null) {
            importRulesButton.setEnabled(allowRules);
        }
        if (exportRulesButton != null) {
            exportRulesButton.setEnabled(allowRules);
        }
        for (RoundButton button : ruleRemoveButtons) {
            button.setEnabled(allowRules);
        }
        for (RoundButton button : ipRemoveButtons) {
            button.setEnabled(allowRules);
        }
    }

    private void updateSummaryLabels() {
        ClientConfig cfg = app.config();
        String ports = cfg.rules.ports.stream().map(String::valueOf)
                .reduce((a, b) -> a + " / " + b).orElse("—");
        if (rulesSummaryLabel != null) {
            rulesSummaryLabel.setText(cfg.rules.domains.size() + " 条域名规则  ·  端口 " + ports);
        }
        if (ipSummaryLabel != null) {
            ipSummaryLabel.setText(cfg.transparent.ipCidrs.size() + " 条规则  ·  透明模式"
                    + (cfg.transparent.enabled ? "已启用" : "关闭"));
        }
        if (protectionSummaryLabel != null) {
            protectionSummaryLabel.setText("已启用 " + cfg.rules.domains.size() + " 个域名后缀  ·  目标端口 " + ports);
        }
        if (nodeAddressValue != null) {
            nodeAddressValue.setText(cfg.server.host == null || cfg.server.host.isBlank() ? "未配置"
                    : cfg.server.host + ":" + cfg.server.port);
        }
        if (proxyAddressValue != null && app.state() != ClientApp.State.CONNECTED) {
            proxyAddressValue.setText("未启动");
        }
    }

    private void setNodeStatus(String text, Color color) {
        nodeStatusLabel.setText(text);
        nodeStatusLabel.setForeground(color);
        nodeStatusLabel.setToolTipText(text);
    }

    private void onWindowClosing() {
        if (exiting) {
            return;
        }
        if (app.state() == ClientApp.State.CONNECTED) {
            int answer = JOptionPane.showConfirmDialog(frame,
                    "安全通道仍在运行。\n退出会断开所有连接，并恢复原来的 Windows 系统代理设置。\n\n确定要退出吗？",
                    "退出 ShadowRelay", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                return;
            }
        }
        exiting = true;
        if (statsTimer != null) {
            statsTimer.stop();
        }
        if (saveTimer != null) {
            saveTimer.stop();
        }
        if (splashTimer != null) {
            splashTimer.stop();
        }
        if (logListener != null) {
            Log.removeListener(logListener);
        }
        frame.dispose();
        Thread exitThread = new Thread(() -> {
            app.close();
            System.exit(0);
        }, "shadowrelay-exit");
        exitThread.setDaemon(false);
        exitThread.start();
    }

    // ---------------------------------------------------------------- theme, responsive & motion

    private void refreshThemeButtons() {
        if (themeNeonButton == null) {
            return;
        }
        themeNeonButton.setKind("neon".equals(uiPreferences.theme) ? RoundButton.Kind.PRIMARY : RoundButton.Kind.SECONDARY);
        themeFrostButton.setKind("frost".equals(uiPreferences.theme) ? RoundButton.Kind.PRIMARY : RoundButton.Kind.SECONDARY);
        themeNoirButton.setKind("noir".equals(uiPreferences.theme) ? RoundButton.Kind.PRIMARY : RoundButton.Kind.SECONDARY);
        themeLilacButton.setKind("lilac".equals(uiPreferences.theme) ? RoundButton.Kind.PRIMARY : RoundButton.Kind.SECONDARY);
    }

    private void applyThemeMode(String mode) {
        if (!"neon".equals(mode) && !"frost".equals(mode) && !"noir".equals(mode) && !"lilac".equals(mode)) {
            return;
        }
        uiPreferences.theme = mode;
        uiPreferences.save(app.configDir());
        rebuildUiForTheme();
    }

    /** 主题切换：仅重建界面，不停止/重连本地代理与隧道；应用状态由 ClientApp 保持。 */
    private void rebuildUiForTheme() {
        if (frame == null) {
            return;
        }
        String pageToRestore = currentPage;
        cleanupUiBeforeRebuild();
        UiTheme.install(uiPreferences);
        ShadowRelayFrame next = new ShadowRelayFrame(app);
        next.uiPreferences = uiPreferences;
        next.showSplash = false;
        next.initialPage = pageToRestore;
        next.sidebarUserCollapsed = sidebarUserCollapsed;
        next.sidebarForcedOpen = sidebarForcedOpen;
        try {
            next.buildFrame();
        } catch (Throwable t) {
            JOptionPane.showMessageDialog(null, "主题切换失败：\n" + message(t),
                    "ShadowRelay", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void cleanupUiBeforeRebuild() {
        if (statsTimer != null) {
            statsTimer.stop();
        }
        if (saveTimer != null) {
            saveTimer.stop();
        }
        if (splashTimer != null) {
            splashTimer.stop();
        }
        if (logListener != null) {
            Log.removeListener(logListener);
            logListener = null;
        }
        if (frame != null) {
            frame.dispose();
        }
    }

    private void toggleSidebar() {
        if (sidebarVisibleNow) {
            sidebarUserCollapsed = true;
            sidebarForcedOpen = false;
        } else {
            sidebarUserCollapsed = false;
            sidebarForcedOpen = true;
        }
        applyResponsiveLayout();
    }

    private void applyResponsiveLayout() {
        if (frame == null || rootPanel == null || sidebarComponent == null) {
            return;
        }
        int width = frame.getWidth();
        boolean showSidebar = !sidebarUserCollapsed && (width >= 920 || sidebarForcedOpen);
        boolean attached = sidebarComponent.getParent() == rootPanel;
        if (showSidebar != attached) {
            if (showSidebar) {
                rootPanel.add(sidebarComponent, BorderLayout.WEST);
            } else {
                rootPanel.remove(sidebarComponent);
            }
            sidebarVisibleNow = showSidebar;
            rootPanel.revalidate();
            rootPanel.repaint();
        } else {
            sidebarVisibleNow = showSidebar;
        }
        int padding = width < 600 ? 14 : (width < 920 ? 18 : 24);
        if (cardPanel != null) {
            cardPanel.setBorder(BorderFactory.createEmptyBorder(14, padding, 12, padding));
        }
        if (statsPanel != null) {
            int cols = width >= 980 ? 4 : (width >= 560 ? 2 : 1);
            if (cols != statsCols) {
                statsCols = cols;
                int rows = (int) Math.ceil(4.0 / cols);
                int height = rows * 96 + (rows - 1) * 12;
                statsPanel.setLayout(new GridLayout(rows, cols, 12, 12));
                statsPanel.setPreferredSize(new Dimension(800, height));
                statsPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
                statsPanel.revalidate();
            }
        }
        if (bottomCardsPanel != null) {
            int cols = width >= 760 ? 2 : 1;
            if (cols != bottomCols) {
                bottomCols = cols;
                int rows = cols == 1 ? 2 : 1;
                int height = cols == 1 ? 438 : 232;
                bottomCardsPanel.setLayout(new GridLayout(rows, cols, 14, 14));
                bottomCardsPanel.setPreferredSize(new Dimension(800, height));
                bottomCardsPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
                bottomCardsPanel.revalidate();
            }
        }
        if (heroArt != null) {
            heroArt.setVisible(width >= 860);
        }
        if (overviewTestButton != null) {
            overviewTestButton.setVisible(width >= 540);
        }
        if (openPixivButton != null) {
            openPixivButton.setVisible(width >= 640);
        }
        updateTopBar();
        if (cardPanel != null) {
            cardPanel.revalidate();
            cardPanel.repaint();
        }
    }

    private void updateTopBar() {
        if (topBar == null) {
            return;
        }
        boolean active = busy || ruleBusy || probing || app.state() == ClientApp.State.CONNECTING;
        if (activityBar != null) {
            activityBar.setVisible(active);
        }
        if (menuToggle != null) {
            menuToggle.setVisible(!sidebarVisibleNow);
            menuToggle.setToolTipText(sidebarVisibleNow ? "收起侧栏" : "显示侧栏");
        }
        topBar.setVisible(!sidebarVisibleNow || active);
        topBar.revalidate();
        topBar.repaint();
    }

    /** 启动时的连笔彩墨描边动画：先沿字形轮廓逐笔显现，再定格并渐隐。 */
    private void startSplashAnimation() {
        if (frame == null || splashActive) {
            return;
        }
        SplashOverlay overlay = new SplashOverlay();
        splashActive = true;
        frame.setGlassPane(overlay);
        overlay.setOpaque(false);
        overlay.setVisible(true);
        final long started = System.nanoTime();
        splashTimer = new Timer(16, e -> {
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            overlay.update(elapsedMs);
            overlay.repaint();
            if (elapsedMs >= 3500) {
                ((Timer) e.getSource()).stop();
                splashActive = false;
                overlay.setVisible(false);
                frame.getGlassPane().setVisible(false);
                updateTopBar();
            }
        });
        splashTimer.start();
    }

    // ---------------------------------------------------------------- helpers

    private JPanel pageHeader(String title, String subtitle, JComponent right) {
        JPanel header = new JPanel(new BorderLayout(16, 0));
        header.setOpaque(false);
        JPanel titles = boxY();
        JLabel titleLabel = textLabel(title, 24, Font.BOLD, UiTheme.TEXT);
        JLabel subtitleLabel = textLabel(subtitle, 12.5f, Font.PLAIN, UiTheme.MUTED);
        subtitleLabel.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
        titles.add(titleLabel);
        titles.add(subtitleLabel);
        header.add(titles, BorderLayout.WEST);
        if (right != null) {
            JPanel wrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));
            wrap.setOpaque(false);
            wrap.add(right);
            header.add(wrap, BorderLayout.EAST);
        }
        return header;
    }

    private JPanel boxY() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setOpaque(false);
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        return panel;
    }

    private RoundPanel card() {
        RoundPanel card = new RoundPanel(UiTheme.CARD, UiTheme.BORDER_SOFT, 18);
        card.setBorder(BorderFactory.createEmptyBorder(15, 18, 15, 18));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        return card;
    }

    private JLabel sectionTitle(String text) {
        return textLabel(text, 15, Font.BOLD, UiTheme.TEXT);
    }

    private JLabel textLabel(String text, float size, int style, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(UiTheme.font(size, style));
        label.setForeground(color);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private void addDocumentListener(JTextField field, Runnable changed) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                changed.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                changed.run();
            }
        });
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024.0;
            unit++;
        }
        return (value >= 100 ? String.format(Locale.ROOT, "%.0f ", value) : String.format(Locale.ROOT, "%.1f ", value))
                + units[unit];
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }

    /** 切页时旧页面快照向左滑出并渐隐，露出新页面。 */
    private static final class TransitionGlass extends JComponent {
        private final BufferedImage image;
        private final int x;
        private final int y;
        private float progress;

        TransitionGlass(BufferedImage image, int x, int y) {
            this.image = image;
            this.x = x;
            this.y = y;
            setOpaque(false);
        }

        void setProgress(float progress) {
            this.progress = Math.max(0f, Math.min(1f, progress));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            float eased = 1f - (1f - progress) * (1f - progress);
            g2.setComposite(AlphaComposite.SrcOver.derive(Math.max(0f, 1f - eased * 0.95f)));
            g2.drawImage(image, x - Math.round(eased * 58), y, null);
            g2.dispose();
        }
    }

    /** iQOO / Apple 融合视觉：深空渐变 + 极光光斑 + 细网格，让半透明玻璃卡片透出层次。 */
    private static final class BackdropPanel extends JPanel {
        BackdropPanel() {
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            int w = getWidth();
            int h = getHeight();
            g2.setPaint(new GradientPaint(0, 0, UiTheme.BG_DEEP, w, h, UiTheme.BG));
            g2.fillRect(0, 0, w, h);
            paintGlow(g2, w * 0.78f, h * 0.05f, Math.max(w, h) * 0.50f, UiTheme.ACCENT,
                    UiTheme.LIGHT ? 34 : 58);
            paintGlow(g2, w * 0.12f, h * 0.92f, Math.max(w, h) * 0.48f, UiTheme.VIOLET,
                    UiTheme.LIGHT ? 28 : 60);
            paintGlow(g2, w * 0.48f, h * 0.48f, Math.max(w, h) * 0.36f, UiTheme.SKY,
                    UiTheme.LIGHT ? 18 : 30);
            // 细腻光束和网格线，模拟磨砂玻璃后的控制台光效。
            g2.setStroke(new BasicStroke(1f));
            g2.setColor(UiTheme.alpha(UiTheme.TEXT, UiTheme.LIGHT ? 8 : 10));
            for (int x = 0; x < w; x += 64) {
                g2.drawLine(x, 0, x, h);
            }
            for (int y = 0; y < h; y += 64) {
                g2.drawLine(0, y, w, y);
            }
            g2.setColor(new Color(255, 255, 255, UiTheme.LIGHT ? 46 : 18));
            for (int i = 0; i < 5; i++) {
                int sx = (int) (w * (0.08 + i * 0.19));
                g2.drawLine(sx, 0, sx - h / 3, h);
            }
            g2.dispose();
        }

        private static void paintGlow(Graphics2D g2, float cx, float cy, float radius, Color color, int alpha) {
            g2.setPaint(new RadialGradientPaint(new java.awt.geom.Point2D.Float(cx, cy), radius,
                    new float[]{0f, 0.55f, 1f},
                    new Color[]{UiTheme.alpha(color, alpha), UiTheme.alpha(color, alpha / 3),
                            UiTheme.alpha(color, 0)}));
            g2.fillRect(0, 0, g2.getDeviceConfiguration().getBounds().width,
                    g2.getDeviceConfiguration().getBounds().height);
        }
    }

    /** 原创矢量看板娘组合：龙角少女 RYŪ 与优雅大小姐 REI（不抓取受版权保护的第三方素材）。 */
    private static final class MascotStrip extends JPanel {
        MascotStrip() {
            setOpaque(false);
            setPreferredSize(new Dimension(188, 60));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setToolTipText("ShadowRelay 原创看板娘：龙角少女 RYŪ 与优雅大小姐 REI");
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            MascotAssets.drawAvatar(g2, true, 36, 27, 48);
            MascotAssets.drawAvatar(g2, false, getWidth() - 36, 27, 48);
            g2.setFont(UiTheme.font(10, Font.BOLD));
            g2.setColor(UiTheme.MUTED);
            g2.drawString("龙娘", 23, 58);
            g2.drawString("大小姐", getWidth() - 55, 58);
            g2.dispose();
        }
    }

    private static final class Mascots {
        static void paintDragon(Graphics2D g, int cx, int cy, int size) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            g2.translate(cx, cy);
            double s = size / 100.0;
            g2.scale(s, s);
            g2.setColor(UiTheme.alpha(UiTheme.ACCENT, 44));
            g2.fillOval(-48, -48, 96, 96);
            // 龙翼
            Path2D.Double wing = new Path2D.Double();
            wing.moveTo(-26, 10); wing.lineTo(-47, -4); wing.lineTo(-40, 18); wing.lineTo(-30, 26); wing.closePath();
            g2.setColor(UiTheme.alpha(UiTheme.SKY, 220)); g2.fill(wing);
            Path2D.Double wing2 = new Path2D.Double();
            wing2.moveTo(26, 10); wing2.lineTo(47, -4); wing2.lineTo(40, 18); wing2.lineTo(30, 26); wing2.closePath();
            g2.fill(wing2);
            // 后发
            g2.setPaint(new GradientPaint(0, -38, new Color(0x0C4A5B), 0, 38, new Color(0x14224A)));
            g2.fillOval(-31, -31, 62, 62);
            // 龙角
            Path2D.Double horn = new Path2D.Double();
            horn.moveTo(-23, -22); horn.curveTo(-40, -34, -42, -46, -34, -48);
            horn.curveTo(-31, -39, -20, -34, -13, -30); horn.closePath();
            g2.setPaint(new GradientPaint(-35, -46, new Color(0xFFE08A), -15, -25, new Color(0xFF9F43)));
            g2.fill(horn);
            Path2D.Double horn2 = new Path2D.Double();
            horn2.moveTo(23, -22); horn2.curveTo(40, -34, 42, -46, 34, -48);
            horn2.curveTo(31, -39, 20, -34, 13, -30); horn2.closePath();
            g2.fill(horn2);
            // 脸
            g2.setColor(new Color(0xFFE5D6));
            g2.fillOval(-21, -15, 42, 38);
            // 刘海
            g2.setColor(new Color(0x0D3C55));
            Path2D.Double bangs = new Path2D.Double();
            bangs.moveTo(-24, -2); bangs.curveTo(-28, -24, 28, -24, 24, -2);
            bangs.curveTo(16, -8, 12, -11, 7, -5); bangs.curveTo(3, -13, -7, -13, -11, -4);
            bangs.curveTo(-15, -10, -20, -6, -24, -2); bangs.closePath();
            g2.fill(bangs);
            // 眼睛、腮红、微笑
            g2.setColor(new Color(0x0B2239));
            g2.fill(new Ellipse2D.Float(-13, 0, 7, 11));
            g2.fill(new Ellipse2D.Float(6, 0, 7, 11));
            g2.setColor(UiTheme.ACCENT_BRIGHT);
            g2.fillOval(-11, 2, 2, 3); g2.fillOval(8, 2, 2, 3);
            g2.setColor(new Color(255, 150, 165, 120));
            g2.fillOval(-18, 10, 8, 4); g2.fillOval(10, 10, 8, 4);
            g2.setColor(new Color(0xB94B60));
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawArc(-3, 11, 6, 4, 195, 150);
            // 围巾
            g2.setColor(UiTheme.VIOLET);
            g2.fillRoundRect(-16, 24, 32, 11, 7, 7);
            g2.dispose();
        }

        static void paintOjou(Graphics2D g, int cx, int cy, int size) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            g2.translate(cx, cy);
            double s = size / 100.0;
            g2.scale(s, s);
            g2.setColor(UiTheme.alpha(UiTheme.VIOLET, 50));
            g2.fillOval(-48, -48, 96, 96);
            // 后长发
            g2.setPaint(new GradientPaint(0, -36, new Color(0x5B376C), 0, 42, new Color(0x2B2147)));
            g2.fill(new RoundRectangle2D.Float(-30, -32, 60, 76, 30, 30));
            // 双螺旋卷发
            g2.setColor(new Color(0x6A4181));
            g2.setStroke(new BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int side : new int[]{-1, 1}) {
                Path2D.Double drill = new Path2D.Double();
                drill.moveTo(side * 26, -13);
                drill.curveTo(side * 45, -3, side * 18, 8, side * 35, 18);
                drill.curveTo(side * 48, 26, side * 21, 32, side * 29, 42);
                g2.draw(drill);
                g2.setColor(UiTheme.alpha(UiTheme.VIOLET, 150));
                g2.setStroke(new BasicStroke(1.5f));
                Path2D.Double shine = new Path2D.Double();
                shine.moveTo(side * 30, -10);
                shine.curveTo(side * 38, -1, side * 25, 7, side * 32, 15);
                g2.draw(shine);
                g2.setColor(new Color(0x6A4181));
                g2.setStroke(new BasicStroke(7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            }
            // 脸
            g2.setColor(new Color(0xFFEADA));
            g2.fillOval(-20, -15, 40, 36);
            // 刘海
            g2.setPaint(new GradientPaint(0, -28, new Color(0x744693), 0, 2, new Color(0x3C285D)));
            Path2D.Double bangs = new Path2D.Double();
            bangs.moveTo(-23, 0); bangs.curveTo(-27, -25, 27, -25, 23, 0);
            bangs.curveTo(19, -7, 12, -3, 9, -10); bangs.curveTo(4, -4, 1, -3, -2, -10);
            bangs.curveTo(-9, -4, -17, -6, -23, 0); bangs.closePath();
            g2.fill(bangs);
            // 蕾丝发箍
            g2.setColor(new Color(255, 249, 255, 235));
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawArc(-22, -28, 44, 24, 10, 160);
            // 玫瑰发饰
            g2.setColor(new Color(0xE64B77));
            g2.fillOval(14, -27, 14, 14);
            g2.setColor(new Color(0xFFA6BE));
            g2.fillOval(18, -24, 7, 7);
            // 眼睛
            g2.setColor(new Color(0x35214C));
            g2.fill(new Ellipse2D.Float(-12, 1, 7, 10));
            g2.fill(new Ellipse2D.Float(5, 1, 7, 10));
            g2.setColor(Color.WHITE);
            g2.fillOval(-10, 3, 2, 3); g2.fillOval(7, 3, 2, 3);
            g2.setColor(new Color(255, 145, 165, 125));
            g2.fillOval(-17, 10, 8, 4); g2.fillOval(9, 10, 8, 4);
            g2.setColor(new Color(0xA64066));
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawArc(-3, 12, 6, 4, 195, 150);
            // 领结
            g2.setColor(UiTheme.ACCENT);
            g2.fillOval(-5, 24, 10, 8);
            g2.dispose();
        }
    }

    /** 启动画面：深色磨砂玻璃覆盖，连笔英文彩墨逐笔显现 + 底部进度。 */
    private final class SplashOverlay extends JComponent {
        private static final String WORD = "ShadowRelay";
        private long elapsedMs;
        private GlyphCache cache;

        void update(long elapsedMs) {
            this.elapsedMs = elapsedMs;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            UiWidgets.aa(g2);
            int w = getWidth();
            int h = getHeight();
            float fade = elapsedMs <= 2950 ? 1f : Math.max(0f, 1f - (elapsedMs - 2950) / 500f);
            float progress = Math.min(1f, elapsedMs / 2400f);
            g2.setColor(UiTheme.alpha(UiTheme.BG_DEEP, (int) (244 * fade)));
            g2.fillRect(0, 0, w, h);
            g2.setPaint(new RadialGradientPaint(new java.awt.geom.Point2D.Float(w * 0.72f, h * 0.24f),
                    Math.max(w, h) * 0.55f, new float[]{0f, 1f},
                    new Color[]{UiTheme.alpha(UiTheme.ACCENT, (int) (46 * fade)),
                            UiTheme.alpha(UiTheme.ACCENT, 0)}));
            g2.fillRect(0, 0, w, h);
            g2.setPaint(new RadialGradientPaint(new java.awt.geom.Point2D.Float(w * 0.25f, h * 0.8f),
                    Math.max(w, h) * 0.45f, new float[]{0f, 1f},
                    new Color[]{UiTheme.alpha(UiTheme.VIOLET, (int) (55 * fade)),
                            UiTheme.alpha(UiTheme.VIOLET, 0)}));
            g2.fillRect(0, 0, w, h);
            g2.setComposite(AlphaComposite.SrcOver.derive(fade));

            GlyphCache c = cache(w, h);
            if (c != null) {
                float[] fractions = {0f, 0.24f, 0.48f, 0.72f, 1f};
                Color[] colors = {UiTheme.ACCENT, UiTheme.ACCENT_BRIGHT, UiTheme.SKY, UiTheme.VIOLET,
                        new Color(0xF472B6)};
                LinearGradientPaint ink = new LinearGradientPaint((float) c.bounds.getMinX(),
                        (float) c.bounds.getMinY(), (float) c.bounds.getMaxX(), (float) c.bounds.getMinY(),
                        fractions, colors);
                // 霓虹光晕先画，再沿字形轮廓逐段描出彩墨。
                g2.setStroke(new BasicStroke((float) Math.max(9.0, c.bounds.getHeight() * 0.10),
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.setColor(UiTheme.alpha(UiTheme.ACCENT, 42));
                trace(g2, c, progress);
                g2.setStroke(new BasicStroke((float) Math.max(2.4, c.bounds.getHeight() * 0.028),
                        BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.setPaint(ink);
                if (progress >= 1f) {
                    g2.setComposite(AlphaComposite.SrcOver.derive(0.94f * fade));
                    g2.fill(c.shape);
                    g2.setComposite(AlphaComposite.SrcOver.derive(fade));
                }
                trace(g2, c, progress);
                String overline = "S E C U R E   R E L A Y   ·   E D G E   C O N N E C T I O N";
                g2.setFont(UiTheme.font(11, Font.BOLD));
                g2.setColor(UiTheme.ACCENT_BRIGHT);
                drawCentered(g2, overline, w / 2, Math.max(34, (int) c.bounds.getMinY() - 26));
                int subtitleY = Math.min(h - 92, (int) c.bounds.getMaxY() + 50);
                g2.setFont(UiTheme.font(14, Font.PLAIN));
                g2.setColor(UiTheme.TEXT_SOFT);
                drawCentered(g2, "安全 · 轻量 · 透明  /  正在编织你的加密通道", w / 2, subtitleY);
                int barW = Math.min(280, (int) (w * 0.48));
                int barX = (w - barW) / 2;
                int barY = subtitleY + 24;
                g2.setColor(UiTheme.alpha(UiTheme.TEXT, 35));
                g2.fillRoundRect(barX, barY, barW, 4, 4, 4);
                g2.setPaint(ink);
                g2.fillRoundRect(barX, barY, Math.max(4, (int) (barW * progress)), 4, 4, 4);
                g2.setFont(UiTheme.mono(10));
                g2.setColor(UiTheme.alpha(UiTheme.MUTED, Math.round(255 * fade)));
                drawCentered(g2, String.format(Locale.ROOT, "%03d%%  ·  STARTING SECURE RELAY", (int) (progress * 100)),
                        w / 2, barY + 24);
            }
            g2.dispose();
        }

        private void trace(Graphics2D g2, GlyphCache c, float progress) {
            double budget = c.total * progress;
            for (double[] s : c.segments) {
                if (budget <= 0) {
                    break;
                }
                double dx = s[2] - s[0];
                double dy = s[3] - s[1];
                double len = Math.hypot(dx, dy);
                if (len < 0.0001) {
                    continue;
                }
                double f = Math.min(1.0, budget / len);
                g2.draw(new Line2D.Double(s[0], s[1], s[0] + dx * f, s[1] + dy * f));
                budget -= len;
            }
        }

        private void drawCentered(Graphics2D g2, String text, int cx, int y) {
            java.awt.FontMetrics fm = g2.getFontMetrics();
            g2.drawString(text, cx - fm.stringWidth(text) / 2, y);
        }

        private GlyphCache cache(int w, int h) {
            if (cache != null && cache.w == w && cache.h == h) {
                return cache;
            }
            if (w < 100 || h < 100) {
                return null;
            }
            float size = (float) Math.max(34.0, Math.min(92.0, w * 0.083));
            Font font = UiTheme.script(size);
            GlyphVector gv = font.createGlyphVector(new FontRenderContext(null, true, true), WORD);
            Shape raw = gv.getOutline();
            Rectangle2D rb = raw.getBounds2D();
            double availW = w * 0.80;
            double availH = h * 0.25;
            double scale = Math.min(1.25, Math.min(availW / rb.getWidth(), availH / rb.getHeight()));
            AffineTransform at = AffineTransform.getTranslateInstance(w / 2.0 - rb.getCenterX() * scale,
                    h * 0.42 - rb.getCenterY() * scale);
            at.scale(scale, scale);
            Shape shape = at.createTransformedShape(gv.getOutline());
            List<double[]> segs = new ArrayList<>();
            flatten(shape, segs);
            double total = 0;
            for (double[] s : segs) {
                total += Math.hypot(s[2] - s[0], s[3] - s[1]);
            }
            cache = new GlyphCache(w, h, shape, shape.getBounds2D(), segs, total);
            return cache;
        }

        private static void flatten(Shape shape, List<double[]> out) {
            PathIterator it = shape.getPathIterator(null);
            double[] coords = new double[6];
            double cx = 0;
            double cy = 0;
            double sx = 0;
            double sy = 0;
            while (!it.isDone()) {
                int type = it.currentSegment(coords);
                if (type == PathIterator.SEG_MOVETO) {
                    cx = sx = coords[0];
                    cy = sy = coords[1];
                } else if (type == PathIterator.SEG_LINETO) {
                    addSegment(out, cx, cy, coords[0], coords[1]);
                    cx = coords[0];
                    cy = coords[1];
                } else if (type == PathIterator.SEG_QUADTO) {
                    double px = cx;
                    double py = cy;
                    for (int i = 1; i <= 8; i++) {
                        double t = i / 8.0;
                        double qx = (1 - t) * (1 - t) * cx + 2 * (1 - t) * t * coords[0] + t * t * coords[2];
                        double qy = (1 - t) * (1 - t) * cy + 2 * (1 - t) * t * coords[1] + t * t * coords[3];
                        addSegment(out, px, py, qx, qy);
                        px = qx;
                        py = qy;
                    }
                    cx = coords[2];
                    cy = coords[3];
                } else if (type == PathIterator.SEG_CUBICTO) {
                    double px = cx;
                    double py = cy;
                    for (int i = 1; i <= 12; i++) {
                        double t = i / 12.0;
                        double u = 1 - t;
                        double qx = u * u * u * cx + 3 * u * u * t * coords[0] + 3 * u * t * t * coords[2]
                                + t * t * t * coords[4];
                        double qy = u * u * u * cy + 3 * u * u * t * coords[1] + 3 * u * t * t * coords[3]
                                + t * t * t * coords[5];
                        addSegment(out, px, py, qx, qy);
                        px = qx;
                        py = qy;
                    }
                    cx = coords[4];
                    cy = coords[5];
                } else if (type == PathIterator.SEG_CLOSE) {
                    addSegment(out, cx, cy, sx, sy);
                    cx = sx;
                    cy = sy;
                }
                it.next();
            }
        }

        private static void addSegment(List<double[]> out, double x1, double y1, double x2, double y2) {
            if (Math.hypot(x2 - x1, y2 - y1) > 0.0001) {
                out.add(new double[]{x1, y1, x2, y2});
            }
        }
    }

    private static final class GlyphCache {
        final int w;
        final int h;
        final Shape shape;
        final Rectangle2D bounds;
        final List<double[]> segments;
        final double total;

        GlyphCache(int w, int h, Shape shape, Rectangle2D bounds, List<double[]> segments, double total) {
            this.w = w;
            this.h = h;
            this.shape = shape;
            this.bounds = bounds;
            this.segments = segments;
            this.total = total;
        }
    }

    /** 随视口宽度伸展的纵向内容面板，用于连接设置页的滚动区域。 */
    private static final class ScrollablePanel extends JPanel implements Scrollable {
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
            return 120;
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
