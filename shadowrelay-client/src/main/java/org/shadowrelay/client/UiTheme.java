package org.shadowrelay.client;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;

/**
 * ShadowRelay 现代主题：暗色（iQOO 风格电光青）、亮色（Apple 风格清透白蓝）和自定义。
 * 颜色是动态静态字段；切换主题后重建界面即可整体应用。
 */
final class UiTheme {
    static Color BG = new Color(0x040913);
    static Color BG_DEEP = new Color(0x02050B);
    static Color SIDEBAR_TOP = new Color(0x071224);
    static Color SIDEBAR_BOTTOM = new Color(0x030812);
    static Color CARD = new Color(0x0E1B2E);
    static Color CARD_ALT = new Color(0x0B1728);
    static Color CARD_HOVER = new Color(0x172B45);
    static Color INPUT = new Color(0x0A1627);
    static Color BORDER = new Color(0x24405C);
    static Color BORDER_SOFT = new Color(0x19314B);
    static Color TEXT = new Color(0xF4F8FF);
    static Color TEXT_SOFT = new Color(0xC7D7E8);
    static Color MUTED = new Color(0x8FA6BF);
    static Color DIM = new Color(0x607890);
    static Color ACCENT = new Color(0x00E5FF);
    static Color ACCENT_BRIGHT = new Color(0x7DF9FF);
    static Color SKY = new Color(0x3B82F6);
    static Color VIOLET = new Color(0x8B5CF6);
    static Color SUCCESS = new Color(0x34D399);
    static Color WARNING = new Color(0xFBBF24);
    static Color DANGER = new Color(0xFD6B85);
    static Color ON_ACCENT = new Color(0x03161C);
    static Color HERO_FROM = new Color(0x0B3146);
    static Color HERO_TO = new Color(0x12153A);
    static Color HERO_BORDER = new Color(0x2A5A7A);
    static Color LOG_BG = new Color(0x040B16);
    static Color LOG_TEXT = new Color(0xC2D6EB);
    static Color BTN_SECONDARY = new Color(0x122239);
    static Color BTN_SECONDARY_HOVER = new Color(0x1B3452);
    static Color BTN_SECONDARY_BORDER = new Color(0x2A4968);
    static Color BTN_DANGER_BG = new Color(0x3A1525);
    static Color BTN_DANGER_HOVER = new Color(0x4D1B30);
    static Color BTN_DANGER_BORDER = new Color(0x723048);
    static Color BTN_DANGER_TEXT = new Color(0xFFE4E9);
    static Color OVERLAY_HOVER = new Color(255, 255, 255, 12);
    static Color GLASS_HIGHLIGHT = new Color(255, 255, 255, 34);
    static Color BADGE_BG = new Color(255, 255, 255, 18);
    static boolean LIGHT;
    static String MODE = "dark";
    private static String family;
    private static boolean familyInitialized;

    private UiTheme() {
    }

    /** 供快照/测试或没有配置文件时使用：默认暗色。 */
    static synchronized void install() {
        install(new UiPreferences());
    }

    static synchronized void install(UiPreferences prefs) {
        UiPreferences safe = prefs == null ? new UiPreferences() : prefs.sanitized();
        if (!familyInitialized) {
            familyInitialized = true;
            Set<String> available = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String candidate : new String[]{"Microsoft YaHei UI", "Microsoft YaHei", "Segoe UI", "PingFang SC", "Noto Sans CJK SC"}) {
                if (available.contains(candidate)) {
                    family = candidate;
                    break;
                }
            }
            if (family == null) {
                family = Font.DIALOG;
            }
        }
        MODE = safe.theme;
        switch (safe.theme) {
            case "frost" -> applyFrost();
            case "noir" -> applyNoir();
            case "lilac" -> applyLilac();
            default -> applyNeon();
        }
        if (LIGHT) {
            FlatLightLaf.setup();
        } else {
            FlatDarkLaf.setup();
        }
        Font base = new Font(family, Font.PLAIN, 13);
        UIManager.put("defaultFont", base);
        UIManager.put("Panel.background", BG);
        UIManager.put("Label.foreground", TEXT_SOFT);
        UIManager.put("Label.disabledForeground", DIM);
        UIManager.put("Component.arc", 12);
        UIManager.put("Button.arc", 14);
        UIManager.put("TextComponent.arc", 12);
        UIManager.put("Component.focusWidth", 0);
        UIManager.put("Component.innerFocusWidth", 1);
        UIManager.put("Component.borderColor", BORDER);
        UIManager.put("Component.disabledBorderColor", BORDER_SOFT);
        UIManager.put("TextField.background", INPUT);
        UIManager.put("TextField.foreground", TEXT);
        UIManager.put("TextField.caretForeground", ACCENT);
        UIManager.put("TextField.disabledBackground", CARD_ALT);
        UIManager.put("TextField.disabledForeground", MUTED);
        UIManager.put("PasswordField.background", INPUT);
        UIManager.put("PasswordField.foreground", TEXT);
        UIManager.put("PasswordField.caretForeground", ACCENT);
        UIManager.put("PasswordField.disabledBackground", CARD_ALT);
        UIManager.put("PasswordField.disabledForeground", MUTED);
        UIManager.put("CheckBox.foreground", TEXT_SOFT);
        UIManager.put("CheckBox.background", CARD);
        UIManager.put("CheckBox.icon.background", INPUT);
        UIManager.put("CheckBox.icon.checkmarkColor", LIGHT ? Color.WHITE : ON_ACCENT);
        UIManager.put("CheckBox.icon.selectedBackground", ACCENT);
        UIManager.put("CheckBox.icon.borderColor", BORDER);
        UIManager.put("ScrollPane.background", CARD);
        UIManager.put("ScrollPane.border", BorderFactory.createEmptyBorder());
        UIManager.put("Viewport.background", CARD);
        UIManager.put("OptionPane.background", mix(BG, TEXT, LIGHT ? 0.04 : 0.05));
        UIManager.put("OptionPane.messageForeground", TEXT);
        UIManager.put("OptionPane.messageFont", font(13, Font.PLAIN));
        UIManager.put("OptionPane.buttonFont", font(13, Font.BOLD));
        UIManager.put("Button.background", BTN_SECONDARY);
        UIManager.put("Button.foreground", TEXT);
        UIManager.put("Button.hoverBackground", BTN_SECONDARY_HOVER);
        UIManager.put("Button.default.background", BTN_SECONDARY);
        UIManager.put("FileChooser.background", LIGHT ? new Color(0xF7FAFF) : CARD);
        UIManager.put("FileChooser.listViewBackground", INPUT);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.thumbInsets", new java.awt.Insets(2, 2, 2, 2));
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("ScrollBar.track", new Color(0, 0, 0, 0));
        UIManager.put("ScrollBar.thumb", alpha(MUTED, 80));
        UIManager.put("ScrollBar.hoverThumbColor", alpha(ACCENT, 150));
        UIManager.put("ToolTip.background", mix(BG, TEXT, LIGHT ? 0.06 : 0.12));
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("TabbedPane.selectedForeground", TEXT);
        UIManager.put("TabbedPane.foreground", MUTED);
        UIManager.put("TabbedPane.selectedBackground", alpha(ACCENT, 26));
        UIManager.put("TabbedPane.hoverColor", alpha(ACCENT, 18));
        UIManager.put("TabbedPane.focusColor", alpha(ACCENT, 30));
        UIManager.put("TabbedPane.underlineColor", ACCENT);
        UIManager.put("TabbedPane.tabSeparators", true);
        UIManager.put("TabbedPane.tabHeight", 38);
        UIManager.put("ProgressBar.foreground", ACCENT);
        UIManager.put("ProgressBar.background", alpha(ACCENT, 36));
    }

    private static void applyNeon() {
        LIGHT = false;
        BG = new Color(0x040913);
        BG_DEEP = new Color(0x02050B);
        SIDEBAR_TOP = new Color(0x071224);
        SIDEBAR_BOTTOM = new Color(0x030812);
        CARD = new Color(14, 27, 46, 205);
        CARD_ALT = new Color(11, 23, 40, 190);
        CARD_HOVER = new Color(23, 43, 69, 232);
        INPUT = new Color(10, 22, 39, 235);
        BORDER = new Color(37, 66, 96, 220);
        BORDER_SOFT = new Color(25, 49, 75, 200);
        TEXT = new Color(0xF4F8FF);
        TEXT_SOFT = new Color(0xC7D7E8);
        MUTED = new Color(0x8FA6BF);
        DIM = new Color(0x607890);
        ACCENT = new Color(0x00E5FF);
        ACCENT_BRIGHT = new Color(0x7DF9FF);
        SKY = new Color(0x3B82F6);
        VIOLET = new Color(0x8B5CF6);
        SUCCESS = new Color(0x34D399);
        WARNING = new Color(0xFBBF24);
        DANGER = new Color(0xFD6B85);
        ON_ACCENT = new Color(0x03161C);
        HERO_FROM = new Color(0x0B3146);
        HERO_TO = new Color(0x12153A);
        HERO_BORDER = new Color(0x2A5A7A);
        LOG_BG = new Color(0x040B16);
        LOG_TEXT = new Color(0xC2D6EB);
        BTN_SECONDARY = new Color(0x122239);
        BTN_SECONDARY_HOVER = new Color(0x1B3452);
        BTN_SECONDARY_BORDER = new Color(0x2A4968);
        BTN_DANGER_BG = new Color(0x3A1525);
        BTN_DANGER_HOVER = new Color(0x4D1B30);
        BTN_DANGER_BORDER = new Color(0x723048);
        BTN_DANGER_TEXT = new Color(0xFFE4E9);
        OVERLAY_HOVER = new Color(255, 255, 255, 12);
        GLASS_HIGHLIGHT = new Color(255, 255, 255, 38);
        BADGE_BG = new Color(255, 255, 255, 18);
    }

    private static void applyFrost() {
        LIGHT = true;
        BG = new Color(0xF2F7FF);
        BG_DEEP = new Color(0xE6F0FF);
        SIDEBAR_TOP = new Color(0xFAFCFF);
        SIDEBAR_BOTTOM = new Color(0xE9F2FF);
        CARD = new Color(255, 255, 255, 198);
        CARD_ALT = new Color(247, 251, 255, 190);
        CARD_HOVER = new Color(255, 255, 255, 240);
        INPUT = new Color(248, 252, 255, 245);
        BORDER = new Color(0xB9CDE5);
        BORDER_SOFT = new Color(0xD2E0F1);
        TEXT = new Color(0x0A1D33);
        TEXT_SOFT = new Color(0x294761);
        MUTED = new Color(0x5D7691);
        DIM = new Color(0x7E93AA);
        ACCENT = new Color(0x0066FF);
        ACCENT_BRIGHT = new Color(0x008AE6);
        SKY = new Color(0x0EA5E9);
        VIOLET = new Color(0x7C5CFC);
        SUCCESS = new Color(0x0E9F6E);
        WARNING = new Color(0xC77700);
        DANGER = new Color(0xE11D48);
        ON_ACCENT = Color.WHITE;
        HERO_FROM = new Color(0xE9F4FF);
        HERO_TO = new Color(0xE1E8FF);
        HERO_BORDER = new Color(0xA9C8EE);
        LOG_BG = new Color(0xF6FAFF);
        LOG_TEXT = new Color(0x1C3550);
        BTN_SECONDARY = new Color(0xE4EFFF);
        BTN_SECONDARY_HOVER = new Color(0xD4E5FF);
        BTN_SECONDARY_BORDER = new Color(0xAFC8E8);
        BTN_DANGER_BG = new Color(0xFFE8ED);
        BTN_DANGER_HOVER = new Color(0xFFD8E1);
        BTN_DANGER_BORDER = new Color(0xF1AAB9);
        BTN_DANGER_TEXT = new Color(0x9F1239);
        OVERLAY_HOVER = new Color(0, 0, 0, 12);
        GLASS_HIGHLIGHT = new Color(255, 255, 255, 160);
        BADGE_BG = new Color(0, 0, 0, 12);
    }

    /** 03 绯月典藏：象牙纸感、勃艮第红与暖金，衬线标题。 */
    private static void applyNoir() {
        LIGHT = true;
        BG = new Color(0xF6EEE2);
        BG_DEEP = new Color(0xE9D9C6);
        SIDEBAR_TOP = new Color(0xFCF6ED);
        SIDEBAR_BOTTOM = new Color(0xEFE2D1);
        CARD = new Color(255, 250, 242, 218);
        CARD_ALT = new Color(246, 235, 221, 208);
        CARD_HOVER = new Color(255, 247, 236, 242);
        INPUT = new Color(255, 249, 240, 240);
        BORDER = new Color(0xC9AC92);
        BORDER_SOFT = new Color(0xDDC8B3);
        TEXT = new Color(0x2A1B1B);
        TEXT_SOFT = new Color(0x5C4640);
        MUTED = new Color(0x8C756C);
        DIM = new Color(0xA98F82);
        ACCENT = new Color(0xB33A31);
        ACCENT_BRIGHT = new Color(0xA32737);
        SKY = new Color(0x9C4A5D);
        VIOLET = new Color(0x8B5E83);
        SUCCESS = new Color(0x2E8B6D);
        WARNING = new Color(0xBE8122);
        DANGER = new Color(0xB53A4B);
        ON_ACCENT = new Color(0xFFF8EE);
        HERO_FROM = new Color(0xFAF2E7);
        HERO_TO = new Color(0xEAD1C2);
        HERO_BORDER = new Color(0xD9B79A);
        LOG_BG = new Color(0xFCF3E7);
        LOG_TEXT = new Color(0x4A2E2C);
        BTN_SECONDARY = new Color(0xF7E9D9);
        BTN_SECONDARY_HOVER = new Color(0xEFD9C2);
        BTN_SECONDARY_BORDER = new Color(0xCFAF92);
        BTN_DANGER_BG = new Color(0xFBE0DC);
        BTN_DANGER_HOVER = new Color(0xF5CDC7);
        BTN_DANGER_BORDER = new Color(0xDA9A90);
        BTN_DANGER_TEXT = new Color(0x8F1F2C);
        OVERLAY_HOVER = new Color(60, 30, 20, 14);
        GLASS_HIGHLIGHT = new Color(255, 255, 255, 170);
        BADGE_BG = new Color(80, 40, 30, 16);
    }

    /** 04 紫罗兰星轨：暮紫星云、虹彩粉蓝、梦幻玻璃桌面。 */
    private static void applyLilac() {
        LIGHT = false;
        BG = new Color(0x14102E);
        BG_DEEP = new Color(0x0B0A1E);
        SIDEBAR_TOP = new Color(0x2A2358);
        SIDEBAR_BOTTOM = new Color(0x171438);
        CARD = new Color(46, 39, 94, 155);
        CARD_ALT = new Color(42, 36, 85, 150);
        CARD_HOVER = new Color(68, 59, 122, 210);
        INPUT = new Color(25, 21, 49, 228);
        BORDER = new Color(0x7C72B5);
        BORDER_SOFT = new Color(0x4E477E);
        TEXT = new Color(0xFFFAFF);
        TEXT_SOFT = new Color(0xDAD2F5);
        MUTED = new Color(0xA9A0CD);
        DIM = new Color(0x7E76A8);
        ACCENT = new Color(0xFFB1EC);
        ACCENT_BRIGHT = new Color(0x9BE8FF);
        SKY = new Color(0x8FA7FF);
        VIOLET = new Color(0xC4B5FD);
        SUCCESS = new Color(0x7CF7C8);
        WARNING = new Color(0xFFDD8F);
        DANGER = new Color(0xFF8CA8);
        ON_ACCENT = new Color(0x23133E);
        HERO_FROM = new Color(0x4B3B8A);
        HERO_TO = new Color(0x1B244C);
        HERO_BORDER = new Color(0xB8A8FF);
        LOG_BG = new Color(0x13112B);
        LOG_TEXT = new Color(0xDCD5F5);
        BTN_SECONDARY = new Color(0x3A3270);
        BTN_SECONDARY_HOVER = new Color(0x4B418B);
        BTN_SECONDARY_BORDER = new Color(0x7D70C4);
        BTN_DANGER_BG = new Color(0x4A2142);
        BTN_DANGER_HOVER = new Color(0x5F2A54);
        BTN_DANGER_BORDER = new Color(0xA55A8A);
        BTN_DANGER_TEXT = new Color(0xFFE4F5);
        OVERLAY_HOVER = new Color(255, 255, 255, 22);
        GLASS_HIGHLIGHT = new Color(255, 255, 255, 52);
        BADGE_BG = new Color(255, 255, 255, 28);
    }

    private static void applyCustom(UiPreferences prefs) {
        Color base = parse(prefs.background, new Color(0x050B18));
        Color accent = parse(prefs.accent, new Color(0x00E5FF));
        boolean dark = luminance(base) < 0.5;
        LIGHT = !dark;
        BG = base;
        BG_DEEP = dark ? mix(base, Color.BLACK, 0.35) : mix(base, Color.WHITE, 0.4);
        SIDEBAR_TOP = dark ? mix(base, Color.WHITE, 0.06) : mix(base, Color.WHITE, 0.55);
        SIDEBAR_BOTTOM = dark ? mix(base, Color.BLACK, 0.22) : mix(base, Color.WHITE, 0.30);
        CARD = alpha(dark ? mix(base, Color.WHITE, 0.10) : mix(base, Color.WHITE, 0.75), 205);
        CARD_ALT = alpha(dark ? mix(base, Color.WHITE, 0.06) : mix(base, Color.WHITE, 0.62), 190);
        CARD_HOVER = alpha(dark ? mix(base, Color.WHITE, 0.16) : mix(base, Color.WHITE, 0.88), 234);
        INPUT = alpha(dark ? mix(base, Color.WHITE, 0.05) : mix(base, Color.WHITE, 0.82), 240);
        BORDER = dark ? mix(base, Color.WHITE, 0.24) : mix(base, Color.BLACK, 0.18);
        BORDER_SOFT = dark ? mix(base, Color.WHITE, 0.14) : mix(base, Color.BLACK, 0.10);
        TEXT = dark ? new Color(0xF4F8FF) : new Color(0x0A1D33);
        TEXT_SOFT = dark ? new Color(0xC7D7E8) : new Color(0x294761);
        MUTED = dark ? new Color(0x8FA6BF) : new Color(0x5D7691);
        DIM = dark ? new Color(0x607890) : new Color(0x7E93AA);
        ACCENT = accent;
        ACCENT_BRIGHT = dark ? mix(accent, Color.WHITE, 0.35) : mix(accent, Color.WHITE, 0.18);
        SKY = dark ? mix(accent, new Color(0x3B82F6), 0.5) : mix(accent, new Color(0x0EA5E9), 0.5);
        VIOLET = dark ? new Color(0x8B5CF6) : new Color(0x7C5CFC);
        SUCCESS = dark ? new Color(0x34D399) : new Color(0x0E9F6E);
        WARNING = dark ? new Color(0xFBBF24) : new Color(0xC77700);
        DANGER = dark ? new Color(0xFD6B85) : new Color(0xE11D48);
        ON_ACCENT = luminance(accent) > 0.58 ? new Color(0x06141A) : Color.WHITE;
        HERO_FROM = dark ? mix(base, accent, 0.20) : mix(base, accent, 0.08);
        HERO_TO = dark ? mix(base, new Color(0x2A1B5E), 0.42) : mix(base, Color.WHITE, 0.5);
        HERO_BORDER = mix(ACCENT, BG, dark ? 0.68 : 0.55);
        LOG_BG = dark ? mix(base, Color.BLACK, 0.3) : mix(base, Color.WHITE, 0.6);
        LOG_TEXT = dark ? new Color(0xC2D6EB) : new Color(0x1C3550);
        BTN_SECONDARY = dark ? mix(base, Color.WHITE, 0.10) : mix(base, Color.WHITE, 0.55);
        BTN_SECONDARY_HOVER = dark ? mix(base, Color.WHITE, 0.16) : mix(base, Color.WHITE, 0.9);
        BTN_SECONDARY_BORDER = dark ? mix(base, Color.WHITE, 0.24) : mix(base, Color.BLACK, 0.18);
        BTN_DANGER_BG = dark ? mix(base, DANGER, 0.22) : mix(base, DANGER, 0.12);
        BTN_DANGER_HOVER = dark ? mix(base, DANGER, 0.32) : mix(base, DANGER, 0.20);
        BTN_DANGER_BORDER = mix(DANGER, BG, 0.5);
        BTN_DANGER_TEXT = dark ? new Color(0xFFE4E9) : new Color(0x9F1239);
        OVERLAY_HOVER = dark ? new Color(255, 255, 255, 14) : new Color(0, 0, 0, 12);
        GLASS_HIGHLIGHT = dark ? new Color(255, 255, 255, 38) : new Color(255, 255, 255, 170);
        BADGE_BG = dark ? new Color(255, 255, 255, 18) : new Color(0, 0, 0, 12);
    }

    static Color parse(String hex, Color fallback) {
        try {
            return Color.decode(UiPreferences.validHex(hex, "#000000"));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    static double luminance(Color c) {
        return (0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue()) / 255.0;
    }

    static Font font(float size, int style) {
        if (family == null) {
            family = Font.DIALOG;
        }
        return new Font(family, style, Math.round(size));
    }

    static Font mono(float size) {
        for (String name : new String[]{"JetBrains Mono", "Cascadia Mono", "Consolas", Font.MONOSPACED}) {
            Font candidate = new Font(name, Font.PLAIN, Math.round(size));
            if (candidate.canDisplay('S')) {
                return candidate;
            }
        }
        return new Font(Font.MONOSPACED, Font.PLAIN, Math.round(size));
    }

    static synchronized Font script(float size) {
        if (scriptFamily == null) {
            Set<String> available = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String candidate : new String[]{"Segoe Script", "Lucida Handwriting", "Brush Script MT",
                    "Monotype Corsiva", "Ink Free", "Gabriola"}) {
                if (available.contains(candidate)) {
                    scriptFamily = candidate;
                    break;
                }
            }
            if (scriptFamily == null) {
                scriptFamily = Font.SERIF;
            }
        }
        return new Font(scriptFamily, Font.BOLD, Math.round(size));
    }

    private static String scriptFamily;

    static JTextField field(String text) {
        JTextField field = new JTextField(text == null ? "" : text);
        styleField(field);
        field.putClientProperty("JComponent.roundRect", Boolean.TRUE);
        field.putClientProperty("JComponent.arc", 12);
        return field;
    }

    static void styleField(JTextComponent field) {
        field.setFont(font(13, Font.PLAIN));
        field.setForeground(TEXT);
        field.setCaretColor(ACCENT);
        field.setBackground(INPUT);
        field.setBorder(BorderFactory.createCompoundBorder(
                new javax.swing.border.LineBorder(BORDER, 1, true),
                BorderFactory.createEmptyBorder(9, 11, 9, 11)));
        field.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, 38));
        field.setPreferredSize(new java.awt.Dimension(120, 38));
        field.setAlignmentX(JComponent.LEFT_ALIGNMENT);
    }

    static Color alpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }

    static Color mix(Color a, Color b, double t) {
        double s = Math.max(0, Math.min(1, t));
        return new Color(
                (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * s),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * s),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * s));
    }
}
