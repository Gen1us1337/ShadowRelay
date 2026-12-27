package org.shadowrelay.client;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Arc2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/**
 * Relay Air 原生界面的轻量矢量图标。
 *
 * <p>全部用 Java2D 在 24×24 网格内绘制，不依赖图标字体、图片或浏览器。
 * 每个图标只使用前景色描边/填充，因而自动适配浅色与暗色主题。</p>
 */
final class RelayAirIcons {
    private RelayAirIcons() {
    }

    static void paint(Graphics2D graphics, String name, int x, int y, int size, Color color) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.translate(x, y);
            g.scale(size / 24.0, size / 24.0);
            g.setColor(color);
            g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (name == null ? "" : name) {
                case "split" -> split(g);
                case "globe" -> globe(g);
                case "rules" -> rules(g);
                case "config" -> config(g);
                case "channels" -> channels(g);
                case "activity" -> activity(g);
                case "gear" -> gear(g);
                case "power" -> power(g);
                case "check" -> check(g);
                case "plus" -> plus(g);
                case "trash" -> trash(g);
                case "shield" -> shield(g);
                case "lock" -> lock(g);
                case "server" -> server(g);
                case "info" -> info(g);
                case "arrow" -> arrow(g);
                case "search" -> search(g);
                case "file" -> file(g);
                case "close" -> close(g);
                case "minimize" -> line(g, 5, 12, 19, 12);
                case "maximize" -> g.draw(new RoundRectangle2D.Double(5, 5, 14, 14, 2, 2));
                case "sun" -> sun(g);
                case "moon" -> moon(g);
                case "refresh" -> refresh(g);
                case "bolt" -> bolt(g);
                case "up" -> arrowLine(g, 12, 19, 12, 5, true);
                case "down" -> arrowLine(g, 12, 5, 12, 19, false);
                case "chevron" -> chevron(g);
                case "layers" -> channels(g);
                default -> g.draw(new Arc2D.Double(5, 5, 14, 14, 0, 360, Arc2D.OPEN));
            }
        } finally {
            g.dispose();
        }
    }

    private static void split(Graphics2D g) {
        g.draw(new Line2D.Double(4, 12, 10, 12));
        g.draw(new Line2D.Double(10, 12, 14, 6));
        g.draw(new Line2D.Double(10, 12, 14, 18));
        g.fill(new java.awt.geom.Ellipse2D.Double(3, 10.5, 3, 3));
        g.fill(new java.awt.geom.Ellipse2D.Double(13.3, 4.2, 3.4, 3.4));
        g.fill(new java.awt.geom.Ellipse2D.Double(13.3, 16.4, 3.4, 3.4));
        g.draw(new Line2D.Double(18, 6, 21, 6));
        g.draw(new Line2D.Double(18, 18, 21, 18));
    }

    private static void globe(Graphics2D g) {
        g.draw(new java.awt.geom.Ellipse2D.Double(3, 3, 18, 18));
        g.draw(new java.awt.geom.Ellipse2D.Double(8, 3, 8, 18));
        g.draw(new Line2D.Double(3, 12, 21, 12));
        g.draw(new Arc2D.Double(4.5, 6.5, 15, 11, 0, 180, Arc2D.OPEN));
        g.draw(new Arc2D.Double(4.5, 6.5, 15, 11, 180, 180, Arc2D.OPEN));
    }

    private static void rules(Graphics2D g) {
        g.draw(new Line2D.Double(9, 6, 20, 6));
        g.draw(new Line2D.Double(9, 12, 20, 12));
        g.draw(new Line2D.Double(9, 18, 20, 18));
        g.fill(new java.awt.geom.Ellipse2D.Double(3.5, 4.5, 3, 3));
        g.fill(new java.awt.geom.Ellipse2D.Double(3.5, 10.5, 3, 3));
        g.fill(new java.awt.geom.Ellipse2D.Double(3.5, 16.5, 3, 3));
    }

    private static void config(Graphics2D g) {
        g.draw(new Line2D.Double(4, 7, 20, 7));
        g.draw(new Line2D.Double(4, 12, 20, 12));
        g.draw(new Line2D.Double(4, 17, 20, 17));
        g.fill(new java.awt.geom.Ellipse2D.Double(8, 4.7, 4.6, 4.6));
        g.fill(new java.awt.geom.Ellipse2D.Double(13, 9.7, 4.6, 4.6));
        g.fill(new java.awt.geom.Ellipse2D.Double(6, 14.7, 4.6, 4.6));
    }

    private static void channels(Graphics2D g) {
        Path2D top = new Path2D.Double();
        top.moveTo(12, 3);
        top.lineTo(21, 8);
        top.lineTo(12, 13);
        top.lineTo(3, 8);
        top.closePath();
        g.draw(top);
        g.draw(new Line2D.Double(3, 12.5, 12, 17.5));
        g.draw(new Line2D.Double(21, 12.5, 12, 17.5));
        g.draw(new Line2D.Double(3, 16.5, 12, 21.5));
        g.draw(new Line2D.Double(21, 16.5, 12, 21.5));
    }

    private static void activity(Graphics2D g) {
        Path2D path = new Path2D.Double();
        path.moveTo(2.5, 13);
        path.lineTo(7, 13);
        path.lineTo(9.5, 6);
        path.lineTo(13, 19);
        path.lineTo(15.5, 11);
        path.lineTo(18, 13);
        path.lineTo(21.5, 13);
        g.draw(path);
    }

    private static void gear(Graphics2D g) {
        g.draw(new Arc2D.Double(8.2, 8.2, 7.6, 7.6, 0, 360, Arc2D.OPEN));
        g.draw(new Arc2D.Double(5, 5, 14, 14, 0, 360, Arc2D.OPEN));
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4;
            double x1 = 12 + Math.cos(a) * 7.2;
            double y1 = 12 + Math.sin(a) * 7.2;
            double x2 = 12 + Math.cos(a) * 9.6;
            double y2 = 12 + Math.sin(a) * 9.6;
            g.draw(new Line2D.Double(x1, y1, x2, y2));
        }
    }

    private static void power(Graphics2D g) {
        g.draw(new Arc2D.Double(5, 5, 14, 14, 60, 240, Arc2D.OPEN));
        g.draw(new Line2D.Double(12, 3, 12, 11));
    }

    private static void check(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(5, 12.5);
        p.lineTo(10, 17);
        p.lineTo(19.5, 7);
        g.draw(p);
    }

    private static void plus(Graphics2D g) {
        line(g, 12, 5, 12, 19);
        line(g, 5, 12, 19, 12);
    }

    private static void trash(Graphics2D g) {
        g.draw(new Line2D.Double(4, 7, 20, 7));
        g.draw(new Line2D.Double(9, 4, 15, 4));
        g.draw(new Path2D.Double() {{
            moveTo(6, 7);
            lineTo(7.2, 20);
            lineTo(16.8, 20);
            lineTo(18, 7);
        }});
        line(g, 10, 10.5, 10, 16.5);
        line(g, 14, 10.5, 14, 16.5);
    }

    private static void shield(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(12, 3);
        p.lineTo(20, 6);
        p.lineTo(20, 12);
        p.curveTo(20, 16.5, 16.5, 19.5, 12, 21.5);
        p.curveTo(7.5, 19.5, 4, 16.5, 4, 12);
        p.lineTo(4, 6);
        p.closePath();
        g.draw(p);
        Path2D c = new Path2D.Double();
        c.moveTo(8.5, 12);
        c.lineTo(11, 14.5);
        c.lineTo(15.5, 9.5);
        g.draw(c);
    }

    private static void lock(Graphics2D g) {
        g.draw(new RoundRectangle2D.Double(5, 10, 14, 10, 3, 3));
        g.draw(new Arc2D.Double(8, 4, 8, 12, 0, 180, Arc2D.OPEN));
        g.fill(new java.awt.geom.Ellipse2D.Double(11, 14, 2, 2));
    }

    private static void server(Graphics2D g) {
        g.draw(new RoundRectangle2D.Double(4, 4, 16, 7, 2, 2));
        g.draw(new RoundRectangle2D.Double(4, 13, 16, 7, 2, 2));
        g.fill(new java.awt.geom.Ellipse2D.Double(7, 6.8, 1.6, 1.6));
        g.fill(new java.awt.geom.Ellipse2D.Double(7, 15.8, 1.6, 1.6));
        line(g, 11, 7.5, 17, 7.5);
        line(g, 11, 16.5, 17, 16.5);
    }

    private static void info(Graphics2D g) {
        g.draw(new java.awt.geom.Ellipse2D.Double(3, 3, 18, 18));
        line(g, 12, 10.5, 12, 16.5);
        g.fill(new java.awt.geom.Ellipse2D.Double(11, 7, 2, 2));
    }

    private static void arrow(Graphics2D g) {
        line(g, 4, 12, 19, 12);
        Path2D p = new Path2D.Double();
        p.moveTo(13.5, 6.5);
        p.lineTo(19, 12);
        p.lineTo(13.5, 17.5);
        g.draw(p);
    }

    private static void search(Graphics2D g) {
        g.draw(new java.awt.geom.Ellipse2D.Double(4, 4, 12, 12));
        line(g, 14, 14, 20, 20);
    }

    private static void file(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(6, 3.5);
        p.lineTo(14, 3.5);
        p.lineTo(19, 8.5);
        p.lineTo(19, 20.5);
        p.lineTo(6, 20.5);
        p.closePath();
        g.draw(p);
        g.draw(new Line2D.Double(14, 3.5, 14, 8.5));
        g.draw(new Line2D.Double(14, 8.5, 19, 8.5));
        line(g, 9, 13, 16, 13);
        line(g, 9, 16.5, 16, 16.5);
    }

    private static void close(Graphics2D g) {
        line(g, 6, 6, 18, 18);
        line(g, 18, 6, 6, 18);
    }

    private static void sun(Graphics2D g) {
        g.draw(new java.awt.geom.Ellipse2D.Double(8, 8, 8, 8));
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4;
            line(g, 12 + Math.cos(a) * 7, 12 + Math.sin(a) * 7,
                    12 + Math.cos(a) * 10, 12 + Math.sin(a) * 10);
        }
    }

    private static void moon(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(19, 14.5);
        p.curveTo(14, 16.5, 8, 13.5, 7.5, 7.5);
        p.curveTo(7.2, 6.2, 7.5, 5, 8, 4);
        p.curveTo(4, 6, 2.8, 11.5, 5.5, 15.5);
        p.curveTo(8.5, 19.8, 14.5, 20, 18, 16.8);
        p.curveTo(18.5, 16.3, 19, 15.5, 19, 14.5);
        p.closePath();
        g.draw(p);
    }

    private static void refresh(Graphics2D g) {
        g.draw(new Arc2D.Double(5, 5, 14, 14, 35, 290, Arc2D.OPEN));
        Path2D p = new Path2D.Double();
        p.moveTo(16, 3);
        p.lineTo(19.5, 7);
        p.lineTo(15, 9);
        g.draw(p);
    }

    private static void bolt(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(13.2, 2.5);
        p.lineTo(5.5, 13.2);
        p.lineTo(11.2, 13.2);
        p.lineTo(10.5, 21.5);
        p.lineTo(18.5, 10.2);
        p.lineTo(12.8, 10.2);
        p.closePath();
        g.fill(p);
    }

    private static void arrowLine(Graphics2D g, double x1, double y1, double x2, double y2, boolean headUp) {
        line(g, x1, y1, x2, y2);
        double hx = headUp ? 0 : 0;
        if (headUp) {
            line(g, x2 - 3.2, y2 + 3.2, x2, y2);
            line(g, x2 + 3.2, y2 + 3.2, x2, y2);
        } else {
            line(g, x2 - 3.2, y2 - 3.2, x2, y2);
            line(g, x2 + 3.2, y2 - 3.2, x2, y2);
        }
    }

    private static void chevron(Graphics2D g) {
        Path2D p = new Path2D.Double();
        p.moveTo(9, 6);
        p.lineTo(15, 12);
        p.lineTo(9, 18);
        g.draw(p);
    }

    private static void line(Graphics2D g, double x1, double y1, double x2, double y2) {
        g.draw(new Line2D.Double(x1, y1, x2, y2));
    }
}
