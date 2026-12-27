package org.shadowrelay.client;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.UIManager;

/**
 * Relay Air 原生界面的调色板、字体与格式化工具。
 *
 * <p>浅色/暗色两套颜色取自批准的设计稿；所有页面都通过本类获取颜色与字体，
 * 不在组件里硬编码色值。切换主题时调用 {@link #install(String)} 重新安装
 * FlatLaf（用于原生滚动条/文件选择器）并重建界面。</p>
 */
final class RelayAirTheme {
    static final String LIGHT = "light";
    static final String DARK = "dark";
    private static final long MB = 1_048_576L;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Set<String> FAMILIES = new HashSet<>(Arrays.asList(
            GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
    private static String family;

    private RelayAirTheme() {
    }

    /** 一套完整的颜色令牌；字段名与前端 CSS 变量语义保持一致。 */
    static final class Palette {
        final String name;
        final Color bg;
        final Color topbar;
        final Color card;
        final Color cardSoft;
        final Color cardBlue;
        final Color line;
        final Color lineStrong;
        final Color ink;
        final Color ink2;
        final Color text;
        final Color muted;
        final Color faint;
        final Color blue;
        final Color blueDark;
        final Color blueSoft;
        final Color blueLine;
        final Color green;
        final Color greenSoft;
        final Color greenInk;
        final Color red;
        final Color redSoft;
        final Color redInk;
        final Color warm;
        final Color warmSoft;
        final Color violet;
        final Color violetSoft;
        final Color cyan;
        final Color cyanSoft;
        final Color shadow;
        final Color navHover;
        final Color inputBg;

        private Palette(String name, Color bg, Color topbar, Color card, Color cardSoft, Color cardBlue,
                        Color line, Color lineStrong, Color ink, Color ink2, Color text, Color muted, Color faint,
                        Color blue, Color blueDark, Color blueSoft, Color blueLine,
                        Color green, Color greenSoft, Color greenInk,
                        Color red, Color redSoft, Color redInk,
                        Color warm, Color warmSoft, Color violet, Color violetSoft,
                        Color cyan, Color cyanSoft, Color shadow, Color navHover, Color inputBg) {
            this.name = name;
            this.bg = bg;
            this.topbar = topbar;
            this.card = card;
            this.cardSoft = cardSoft;
            this.cardBlue = cardBlue;
            this.line = line;
            this.lineStrong = lineStrong;
            this.ink = ink;
            this.ink2 = ink2;
            this.text = text;
            this.muted = muted;
            this.faint = faint;
            this.blue = blue;
            this.blueDark = blueDark;
            this.blueSoft = blueSoft;
            this.blueLine = blueLine;
            this.green = green;
            this.greenSoft = greenSoft;
            this.greenInk = greenInk;
            this.red = red;
            this.redSoft = redSoft;
            this.redInk = redInk;
            this.warm = warm;
            this.warmSoft = warmSoft;
            this.violet = violet;
            this.violetSoft = violetSoft;
            this.cyan = cyan;
            this.cyanSoft = cyanSoft;
            this.shadow = shadow;
            this.navHover = navHover;
            this.inputBg = inputBg;
        }
    }

    private static final Palette LIGHT_PALETTE = new Palette(
            LIGHT,
            c("#F4F6F9"), c("#FAFBFC"), c("#FFFFFF"), c("#F8FAFC"), c("#EDF4FF"),
            c("#E5EAF1"), c("#D4DCE8"), c("#0F172A"), c("#1E293B"), c("#475569"), c("#7B8798"), c("#A3ADBC"),
            c("#1F5FFF"), c("#1748D6"), c("#EAF2FF"), c("#BFD4FF"),
            c("#16A36A"), c("#E6F7EF"), c("#0E7A4F"),
            c("#D94A4A"), c("#FDECEC"), c("#B83232"),
            c("#A0661F"), c("#FFF4E4"),
            c("#6D61E8"), c("#F0EEFF"),
            c("#0E9FB3"), c("#E6F7F9"),
            new Color(15, 23, 42, 18), c("#F0F3F8"), c("#FFFFFF"));

    private static final Palette DARK_PALETTE = new Palette(
            DARK,
            c("#0A0E16"), c("#0C111A"), c("#111823"), c("#0D141F"), c("#13213A"),
            c("#1C2635"), c("#2A384D"), c("#F3F6FB"), c("#E4EBF5"), c("#B5C0D0"), c("#7E8DA2"), c("#58667A"),
            c("#5C91FF"), c("#3C72E8"), c("#15243D"), c("#2A4B7F"),
            c("#3DD68C"), c("#102B22"), c("#5FDFA2"),
            c("#FF7373"), c("#2C171B"), c("#FF9A9A"),
            c("#E4A760"), c("#2B1F12"),
            c("#A294FF"), c("#1C1A36"),
            c("#41CADB"), c("#102A31"),
            new Color(0, 0, 0, 80), c("#151E2C"), c("#0E1520"));

    static Palette palette(String theme) {
        return DARK.equalsIgnoreCase(theme) ? DARK_PALETTE : LIGHT_PALETTE;
    }

    private static Color c(String hex) {
        return Color.decode(hex);
    }

    /** 安装与主题匹配的 FlatLaf；只影响原生文件选择器、滚动条等标准控件。 */
    static void install(String theme) {
        try {
            if (DARK.equalsIgnoreCase(theme)) {
                FlatDarkLaf.setup();
            } else {
                FlatLightLaf.setup();
            }
            UIManager.put("Component.arc", 12);
            UIManager.put("Button.arc", 12);
            UIManager.put("TextComponent.arc", 12);
            UIManager.put("ScrollBar.thumbArc", 12);
            UIManager.put("ScrollBar.width", 10);
            UIManager.put("FileChooser.readOnly", Boolean.TRUE);
        } catch (RuntimeException ignored) {
            // 没有 FlatLaf 时仍能使用默认 Swing LAF；自绘组件不依赖它。
        }
    }

    static void antialias(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    static String fontFamily() {
        if (family == null) {
            for (String candidate : new String[]{"Microsoft YaHei UI", "Segoe UI", "Microsoft YaHei",
                    "Segoe UI Variable Display", "PingFang SC", "Noto Sans CJK SC"}) {
                if (FAMILIES.contains(candidate)) {
                    family = candidate;
                    break;
                }
            }
            if (family == null) {
                family = Font.DIALOG;
            }
        }
        return family;
    }

    private static String monoFamily() {
        for (String candidate : new String[]{"Cascadia Mono", "JetBrains Mono", "Consolas", Font.MONOSPACED}) {
            if (FAMILIES.contains(candidate)) {
                return candidate;
            }
        }
        return Font.MONOSPACED;
    }

    /**
     * 使用 CSS 像素尺寸（96dpi），内部换算成 Java 点大小。
     *
     * <p>Relay Air 旧版直接沿用设计稿里 8–10px 的极小字号，在桌面窗口里肉眼很难读。
     * 这里统一做“可读性补偿”：小字抬到至少 11 CSS px，中等字号放大约 5%，
     * 同时窗口收紧到 1220×800，让正文/标签在 1080p 屏幕上清晰可辨。</p>
     */
    static Font font(float px, int style) {
        float effective = Math.max(11f, px < 12f ? px + 2f : px * 1.05f);
        return new Font(fontFamily(), style, Math.max(9, Math.round(effective * 0.75f)));
    }

    static Font mono(float px) {
        float effective = Math.max(10.5f, px < 10f ? px + 2f : px * 1.04f);
        return new Font(monoFamily(), Font.PLAIN, Math.max(8, Math.round(effective * 0.75f)));
    }

    static JLabel label(String text, float px, int style, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(font(px, style));
        label.setForeground(color);
        label.setOpaque(false);
        return label;
    }

    static JLabel monoLabel(String text, float px, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(mono(px));
        label.setForeground(color);
        label.setOpaque(false);
        return label;
    }

    static JLabel right(JLabel label) {
        label.setHorizontalAlignment(SwingConstants.RIGHT);
        return label;
    }

    static Color alpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), Math.max(0, Math.min(255, alpha)));
    }

    static Color mix(Color a, Color b, float f) {
        float t = Math.max(0f, Math.min(1f, f));
        return new Color(
                Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t),
                Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * t));
    }

    /** 速率：低于 1 MB/s 用 KB/s，达到 1 MB/s 用 MB/s（保留 1 位小数）。 */
    static String fmtRate(long bytesPerSecond) {
        long value = Math.max(0L, bytesPerSecond);
        if (value < MB) {
            long kb = Math.min(1023L, Math.round(value / 1024.0));
            return kb + " KB/s";
        }
        return String.format(Locale.ROOT, "%.1f MB/s", value / (double) MB);
    }

    static String fmtLatency(long ms) {
        return ms < 0 ? "—" : ms + " ms";
    }

    static String fmtDuration(long seconds) {
        long s = Math.max(0L, seconds);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    static String fmtVersion(long version) {
        return "v" + Math.max(0L, version);
    }

    static String fmtConfigVersion(long version) {
        return "cfg-" + Math.max(0L, version);
    }

    static String fmtClock(String time) {
        return time == null || time.isBlank() ? LocalTime.now().format(CLOCK) : time;
    }

    static String fmtPorts(java.util.List<Integer> ports) {
        if (ports == null || ports.isEmpty()) {
            return "未配置";
        }
        StringBuilder text = new StringBuilder();
        for (Integer port : ports) {
            if (text.length() > 0) {
                text.append(" / ");
            }
            text.append(port);
        }
        return text.toString();
    }

    static String modeLabel(String mode, boolean shortForm) {
        boolean global = "global".equalsIgnoreCase(mode);
        if (shortForm) {
            return global ? "全局" : "智能";
        }
        return global ? "全局模式" : "智能模式";
    }
}
