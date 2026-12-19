package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** 用户提供的龙娘与大小姐看板娘透明素材，以及龙娘头像应用图标。 */
final class MascotAssets {
    private static BufferedImage dragon;
    private static BufferedImage claude;
    private static boolean dragonTried;
    private static boolean claudeTried;

    private MascotAssets() {
    }

    static synchronized BufferedImage dragon() {
        if (!dragonTried) {
            dragonTried = true;
            dragon = load("mascot-dragon.png");
        }
        return dragon;
    }

    static synchronized BufferedImage claude() {
        if (!claudeTried) {
            claudeTried = true;
            claude = load("mascot-claude.png");
        }
        return claude;
    }

    private static BufferedImage load(String name) {
        try (InputStream in = MascotAssets.class.getResourceAsStream(
                "/org/shadowrelay/client/assets/" + name)) {
            return in == null ? null : ImageIO.read(in);
        } catch (Exception e) {
            return null;
        }
    }

    /** 在 (cx,cy) 为中心绘制指定高度的完整立绘。 */
    static void drawFull(Graphics2D g2, BufferedImage source, double cx, double cy, double height) {
        if (source == null || height <= 0) {
            return;
        }
        double width = height * source.getWidth() / source.getHeight();
        g2.drawImage(source, (int) Math.round(cx - width / 2), (int) Math.round(cy - height / 2),
                (int) Math.round(width), (int) Math.round(height), null);
    }

    /** 圆形头像：裁切上半身（头与角/发饰），保持原图比例。 */
    static void drawAvatar(Graphics2D g2, boolean dragonGirl, int cx, int cy, int diameter) {
        BufferedImage source = dragonGirl ? dragon() : claude();
        if (source == null) {
            g2.setColor(dragonGirl ? new Color(0x38BDF8) : new Color(0xFB923C));
            g2.fill(new Ellipse2D.Float(cx - diameter / 2f, cy - diameter / 2f, diameter, diameter));
            return;
        }
        int w = source.getWidth();
        int h = source.getHeight();
        int side = (int) Math.round(w * 0.68);
        int sx = Math.max(0, (w - side) / 2);
        int sy = Math.max(0, (int) Math.round(h * 0.015));
        if (sy + side > h) {
            side = h - sy;
        }
        java.awt.Shape oldClip = g2.getClip();
        Object oldAA = g2.getRenderingHint(RenderingHints.KEY_ANTIALIASING);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Ellipse2D.Float circle = new Ellipse2D.Float(cx - diameter / 2f, cy - diameter / 2f, diameter, diameter);
        g2.setClip(circle);
        g2.drawImage(source, cx - diameter / 2, cy - diameter / 2, cx + diameter / 2, cy + diameter / 2,
                sx, sy, sx + side, sy + side, null);
        g2.setClip(oldClip);
        if (oldAA != null) {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, oldAA);
        }
    }

    /** 应用图标：圆形渐变底 + 龙娘头像，所有尺寸都在内存按比例绘制。 */
    static BufferedImage appIcon(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        float d = size;
        g2.setPaint(new GradientPaint(0, 0, new Color(0x22D3EE), d, d, new Color(0x7C3AED)));
        g2.fill(new Ellipse2D.Float(0, 0, d, d));
        g2.setPaint(new java.awt.RadialGradientPaint(new java.awt.geom.Point2D.Float(d * 0.32f, d * 0.22f), d * 0.75f,
                new float[]{0f, 1f}, new Color[]{new Color(255, 255, 255, 90), new Color(255, 255, 255, 0)}));
        g2.fill(new Ellipse2D.Float(0, 0, d, d));
        if (dragon() != null) {
            float inset = d * 0.065f;
            drawAvatar(g2, true, Math.round(d / 2f), Math.round(d / 2f + d * 0.015f),
                    Math.round(d - inset * 2));
        }
        g2.setStroke(new BasicStroke(Math.max(1.2f, d * 0.035f)));
        g2.setColor(new Color(255, 255, 255, 205));
        g2.draw(new Ellipse2D.Float(d * 0.018f, d * 0.018f, d * 0.964f, d * 0.964f));
        g2.setColor(new Color(125, 249, 255, 120));
        g2.draw(new Ellipse2D.Float(d * 0.055f, d * 0.055f, d * 0.89f, d * 0.89f));
        g2.dispose();
        return image;
    }
}
