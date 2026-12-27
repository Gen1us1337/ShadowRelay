package org.shadowrelay.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.shadowrelay.core.api.ApiMessages;

/**
 * 原生 Relay Air 界面的离屏视觉回归：向 {@link RelayAirFrame} 注入内存 Mock，
 * 不启动 Wintun、不建立网络连接，把浅色/暗色与主要页面渲染成 PNG。
 */
class RelayAirPreviewTest {
    @Test
    void rendersNativePagesForVisualReview() throws Exception {
        Path out = Path.of("target", "relay-air-preview").toAbsolutePath();
        Files.createDirectories(out);
        MockSource connected = new MockSource();
        Object[][] shots = {
                {connected, "light", "connect", "connect-light"},
                {connected, "dark", "connect", "connect-dark"},
                {connected, "light", "rules", "rules-light"},
                {connected, "dark", "config", "config-dark"},
                {connected, "light", "channels", "channels-light"},
                {connected, "dark", "activity", "activity-dark"},
                {connected, "dark", "preferences", "preferences-dark"},
                {MockSource.disconnected(), "light", "connect", "connect-disconnected"},
                {MockSource.unconfigured(), "light", "connect", "connect-setup"},
                {MockSource.global(), "dark", "connect", "connect-global-dark"},
        };
        for (Object[] shot : shots) {
            RelayUiSource source = (RelayUiSource) shot[0];
            String theme = (String) shot[1];
            String page = (String) shot[2];
            Path file = out.resolve(shot[3] + ".png");
            capture(source, theme, page, file);
            assertTrue(Files.size(file) > 20_000, "截图不应为空: " + file);
        }
        System.out.println("Native UI screenshots: " + out);
    }

    private void capture(RelayUiSource source, String theme, String page, Path file) throws Exception {
        source.setTheme(theme);
        SwingUtilities.invokeAndWait(() -> {
            try {
                RelayAirTheme.install(theme);
                RelayAirFrame frame = new RelayAirFrame(source, () -> {
                });
                frame.showPage(page);
                frame.validate();
                Container content = frame.getContentPane();
                BufferedImage image = new BufferedImage(content.getWidth(), content.getHeight(),
                        BufferedImage.TYPE_INT_RGB);
                Graphics2D g = image.createGraphics();
                content.paint(g);
                g.dispose();
                ImageIO.write(image, "png", file.toFile());
                frame.disposeForPreview();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static final class MockSource implements RelayUiSource {
        private RelayController.State state = RelayController.State.CONNECTED;
        private String lastError = "";
        private String theme = "light";
        private boolean admin = true;
        private boolean engine = true;
        private boolean configured = true;
        private String mode = "smart";
        private String host = "hk-edge-01.shadowrelay.example";
        private int port = 8443;
        private long latency = 137;
        private long up = 534_528L;
        private long down = 20_027_802L;
        private int active = 36;
        private int tunneled = 28;
        private int direct = 8;
        private long connectedSeconds = 123;
        private long rulesVersion = 12;
        private List<String> domains = new ArrayList<>(List.of(
                "pixiv.net", "pximg.net", "pixiv.org", "nicovideo.jp", "youtube.com", "googlevideo.com",
                "ytimg.com", "google.com", "x.com", "twitter.com", "fanbox.cc", "patreon.com"));
        private final List<Integer> ports = new ArrayList<>(List.of(443, 80));
        private final List<String> ipCidrs = new ArrayList<>();
        private ApiMessages.ConfigData config;
        private final List<RelayController.ActivityEvent> events = new ArrayList<>();

        MockSource() {
            events.add(new RelayController.ActivityEvent("23:11:22", "rules",
                    "添加 pixiv.net · 已保存到服务器 · 热更新到 1 个通道"));
            events.add(new RelayController.ActivityEvent("22:51:38", "rules",
                    "移除 old.example · 已保存到服务器 · 热更新到 1 个通道"));
            events.add(new RelayController.ActivityEvent("22:51:15", "handshake",
                    "已连接 · 智能模式 · 规则 v12"));
            events.add(new RelayController.ActivityEvent("22:50:02", "system",
                    "服务器配置 cfg-47 已下发：12 个域名规则，端口 443 / 80"));
            events.add(new RelayController.ActivityEvent("22:49:51", "system",
                    "正在连接服务器 " + host + ":" + port + " …"));
        }

        static MockSource unconfigured() {
            MockSource source = new MockSource();
            source.configured = false;
            source.state = RelayController.State.DISCONNECTED;
            source.domains.clear();
            source.latency = -1;
            source.up = 0;
            source.down = 0;
            source.active = 0;
            source.tunneled = 0;
            source.direct = 0;
            source.connectedSeconds = 0;
            source.config = null;
            source.events.clear();
            source.events.add(new RelayController.ActivityEvent("22:49:40", "system",
                    "应用启动 · 尚未配置服务器连接，等待导入 bootstrap 或手动填写"));
            return source;
        }

        static MockSource disconnected() {
            MockSource source = new MockSource();
            source.state = RelayController.State.DISCONNECTED;
            source.latency = -1;
            source.up = 0;
            source.down = 0;
            source.active = 0;
            source.tunneled = 0;
            source.direct = 0;
            source.connectedSeconds = 0;
            source.events.add(0, new RelayController.ActivityEvent("22:49:58", "system",
                    "已断开 VPN，系统网络已恢复"));
            return source;
        }

        static MockSource global() {
            MockSource source = new MockSource();
            source.mode = "global";
            source.latency = 166;
            source.up = 415_744L;
            source.down = 23_488_102L;
            source.active = 47;
            source.tunneled = 47;
            source.direct = 0;
            source.events.set(2, new RelayController.ActivityEvent("22:51:15", "handshake",
                    "已连接 · 全局模式 · 规则 v12"));
            return source;
        }

        @Override
        public RelayController.State state() {
            return state;
        }

        @Override
        public String lastError() {
            return lastError;
        }

        @Override
        public String theme() {
            return theme;
        }

        @Override
        public boolean isAdministrator() {
            return admin;
        }

        @Override
        public boolean engineAvailable() {
            return engine;
        }

        @Override
        public boolean serverConfigured() {
            return configured;
        }

        @Override
        public String serverHost() {
            return host;
        }

        @Override
        public int serverPort() {
            return port;
        }

        @Override
        public String serverPinMasked() {
            return "A3A3A3A3…A3A3";
        }

        @Override
        public String serverPin() {
            return "a3".repeat(32);
        }

        @Override
        public String mode() {
            return mode;
        }

        @Override
        public String defaultMode() {
            return "smart";
        }

        @Override
        public long latencyMs() {
            return latency;
        }

        @Override
        public long speedUpBps() {
            return up;
        }

        @Override
        public long speedDownBps() {
            return down;
        }

        @Override
        public int activeConnections() {
            return active;
        }

        @Override
        public int tunneledConnections() {
            return tunneled;
        }

        @Override
        public int directConnections() {
            return direct;
        }

        @Override
        public long connectedSeconds() {
            return connectedSeconds;
        }

        @Override
        public long rulesVersion() {
            return rulesVersion;
        }

        @Override
        public List<String> domains() {
            return List.copyOf(domains);
        }

        @Override
        public List<Integer> ports() {
            return List.copyOf(ports);
        }

        @Override
        public List<String> ipCidrs() {
            return List.copyOf(ipCidrs);
        }

        @Override
        public List<RelayController.ActivityEvent> activity() {
            return List.copyOf(events);
        }

        @Override
        public ApiMessages.ConfigData serverConfig() {
            if (!configured) {
                return null;
            }
            if (config == null) {
                config = new ApiMessages.ConfigData(47, rulesVersion, mode, List.copyOf(domains),
                        List.copyOf(ports), List.copyOf(ipCidrs),
                        new ApiMessages.LimitsData(128, 32_768),
                        new ApiMessages.TimeoutsData(5_000, 30_000), host, port);
            }
            return config;
        }

        @Override
        public Path configPath() {
            return Path.of("C:/Users/Administrator/AppData/Roaming/ShadowRelay/client.json");
        }

        @Override
        public Path configDir() {
            return Path.of("C:/Users/Administrator/AppData/Roaming/ShadowRelay");
        }

        @Override
        public Path engineDir() {
            return Path.of("C:/ShadowRelay/app/engine");
        }

        @Override
        public String loadToken() {
            return "mock-token-0123456789abcdef";
        }

        @Override
        public void connect() {
            state = RelayController.State.CONNECTED;
            latency = 137;
        }

        @Override
        public void disconnect() {
            state = RelayController.State.DISCONNECTED;
            latency = -1;
            connectedSeconds = 0;
        }

        @Override
        public String setMode(String requested) {
            mode = "global".equalsIgnoreCase(requested) ? "global" : "smart";
            return mode;
        }

        @Override
        public ApiMessages.RulesSnapshot addRule(String domain) {
            if (!domains.contains(domain)) {
                domains.add(0, domain);
                rulesVersion++;
            }
            return new ApiMessages.RulesSnapshot(rulesVersion, List.copyOf(domains), List.copyOf(ports),
                    List.copyOf(ipCidrs));
        }

        @Override
        public ApiMessages.RulesSnapshot removeRule(String domain) {
            if (domains.remove(domain)) {
                rulesVersion++;
            }
            return new ApiMessages.RulesSnapshot(rulesVersion, List.copyOf(domains), List.copyOf(ports),
                    List.copyOf(ipCidrs));
        }

        @Override
        public ApiMessages.RulesSnapshot refreshRules() {
            return new ApiMessages.RulesSnapshot(rulesVersion, List.copyOf(domains), List.copyOf(ports),
                    List.copyOf(ipCidrs));
        }

        @Override
        public ApiMessages.ConfigData refreshConfig() {
            return serverConfig();
        }

        @Override
        public List<RelayController.ChannelView> channels() {
            return List.of(new RelayController.ChannelView("api-1", "Windows · 主通道", "control",
                    mode, "已连接", "client=windows · remote=127.0.0.1"));
        }

        @Override
        public void setTheme(String requested) {
            theme = "dark".equalsIgnoreCase(requested) ? "dark" : "light";
        }

        @Override
        public String elevateMessage() {
            return "请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd。";
        }

        @Override
        public void importBootstrap(String json) {
            configured = true;
        }

        @Override
        public void updateConnection(String host, int port, String pin, String token) {
            this.host = host;
            this.port = port;
            configured = true;
        }

        @Override
        public void close() {
        }
    }
}
