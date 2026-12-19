package org.shadowrelay.client;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.TokenStore;

/**
 * 仅用于界面视觉回归：真实构建 Swing 内容面板并离屏绘制 PNG。
 * 不会执行连接；"已连接"外观通过反射设置状态字段只用于截图。
 */
public final class UiSnapshotTool {
    private UiSnapshotTool() {
    }

    public static void main(String[] args) throws Exception {
        Path outDir = Path.of(args.length > 0 ? args[0] : "ui-preview").toAbsolutePath();
        String theme = args.length > 1 ? args[1] : "neon";
        int width = args.length > 2 ? Integer.parseInt(args[2]) : 1180;
        int height = args.length > 3 ? Integer.parseInt(args[3]) : 810;
        Files.createDirectories(outDir);
        UiPreferences prefs = new UiPreferences();
        prefs.theme = theme;
        prefs.save(outDir);
        UiPreferences loadedPrefs = UiPreferences.load(outDir);
        Path configPath = outDir.resolve("preview-client.json");
        ClientConfig config = new ClientConfig();
        config.server.host = "hk.shadowrelay.example";
        config.server.port = 8443;
        config.server.tlsCertSha256 = "a3".repeat(32);
        config.proxy.listenPort = 17890;
        config.proxy.autoConfigureSystemProxy = false;
        config.validate();
        new ConfigStore<>(ClientConfig.class, configPath).save(config);
        TokenStore.save(outDir.resolve(config.auth.tokenFile), TokenStore.generate());
        ClientApp app = ClientApp.open(configPath);
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    UiTheme.install(loadedPrefs);
                    ShadowRelayFrame ui = new ShadowRelayFrame(app);
                    Field prefsField = ShadowRelayFrame.class.getDeclaredField("uiPreferences");
                    prefsField.setAccessible(true);
                    prefsField.set(ui, loadedPrefs);
                    Method buildFrame = ShadowRelayFrame.class.getDeclaredMethod("buildFrame");
                    buildFrame.setAccessible(true);
                    buildFrame.invoke(ui);
                    Field frameField = ShadowRelayFrame.class.getDeclaredField("frame");
                    frameField.setAccessible(true);
                    JFrame frame = (JFrame) frameField.get(ui);
                    frame.setSize(width, height);
                    Method responsive = ShadowRelayFrame.class.getDeclaredMethod("applyResponsiveLayout");
                    responsive.setAccessible(true);
                    responsive.invoke(ui);
                    frame.validate();
                    Method showPage = ShadowRelayFrame.class.getDeclaredMethod("showPage", String.class);
                    showPage.setAccessible(true);
                    Method refreshLive = ShadowRelayFrame.class.getDeclaredMethod("refreshLive");
                    refreshLive.setAccessible(true);
                    Method updateState = ShadowRelayFrame.class.getDeclaredMethod("updateStateVisual");
                    updateState.setAccessible(true);
                    for (String page : new String[]{"overview", "rules", "settings", "logs"}) {
                        showPage.invoke(ui, page);
                        frame.validate();
                        capture(frame, outDir.resolve(page + ".png"));
                    }
                    Field stateField = ClientApp.class.getDeclaredField("state");
                    stateField.setAccessible(true);
                    stateField.set(app, ClientApp.State.CONNECTED);
                    Field latencyField = ClientApp.class.getDeclaredField("lastLatencyMs");
                    latencyField.setAccessible(true);
                    latencyField.setLong(app, 38L);
                    showPage.invoke(ui, "overview");
                    updateState.invoke(ui);
                    refreshLive.invoke(ui);
                    frame.validate();
                    capture(frame, outDir.resolve("overview-connected.png"));
                    showPage.invoke(ui, "settings");
                    frame.validate();
                    capture(frame, outDir.resolve("settings-connected.png"));
                    stateField.set(app, ClientApp.State.DISCONNECTED);
                    frame.dispose();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } finally {
            app.close();
        }
        System.out.println("UI snapshots written to " + outDir);
        System.exit(0);
    }

    private static void capture(JFrame frame, Path file) throws Exception {
        java.awt.Container content = frame.getContentPane();
        BufferedImage image = new BufferedImage(content.getWidth(), content.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = image.createGraphics();
        content.paint(g2);
        g2.dispose();
        ImageIO.write(image, "png", file.toFile());
    }
}
