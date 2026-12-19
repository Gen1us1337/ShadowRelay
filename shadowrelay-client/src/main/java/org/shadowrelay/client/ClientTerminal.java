package org.shadowrelay.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.HostRules;

/** Linux（以及 Windows --menu）的终端交互客户端。所有操作通过编号菜单输入。 */
public final class ClientTerminal {
    private final ClientApp app;
    private final BufferedReader in;
    private final PrintStream out;

    public ClientTerminal(ClientApp app) {
        this(app, new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)), System.out);
    }

    public ClientTerminal(ClientApp app, BufferedReader in, PrintStream out) {
        this.app = app;
        this.in = in;
        this.out = out;
    }

    public void run() {
        boolean running = true;
        while (running) {
            printMenu();
            String choice = ask("请输入选项", "0");
            try {
                switch (choice) {
                    case "1" -> toggleProxy();
                    case "2" -> testNode();
                    case "3" -> importBootstrap();
                    case "4" -> editConnection();
                    case "5" -> editDomains();
                    case "6" -> showConfig();
                    case "7" -> showProxyHint();
                    case "0" -> running = false;
                    default -> out.println("  无效选项，请输入 0–7。");
                }
            } catch (Exception e) {
                out.println("  操作失败：" + message(e));
            }
            if (running) {
                out.println();
            }
        }
        if (app.state() == ClientApp.State.CONNECTED) {
            app.stop();
        }
    }

    private void printMenu() {
        ClientConfig cfg = app.config();
        out.println();
        out.println("╔══════════════════════════════════════════════════════╗");
        out.println("║               ShadowRelay · 终端客户端               ║");
        out.println("║      本地 HTTP 代理 + TLS 1.3 隧道 + 域名白名单       ║");
        out.println("╚══════════════════════════════════════════════════════╝");
        out.println("  当前状态：" + stateText());
        out.println("  香港节点：" + (cfg.server.host == null || cfg.server.host.isBlank()
                ? "尚未配置" : cfg.server.host + ":" + cfg.server.port));
        out.println("  分流域名：" + cfg.rules.domains);
        out.println();
        out.println("  [1] " + (app.state() == ClientApp.State.CONNECTED ? "停止代理并恢复系统设置" : "启动代理"));
        out.println("  [2] 测试香港节点（TLS 指纹、令牌认证、延迟）");
        out.println("  [3] 导入连接配置（client-bootstrap.json）");
        out.println("  [4] 编辑服务器地址、端口、证书指纹和令牌");
        out.println("  [5] 管理分流域名");
        out.println("  [6] 查看当前配置");
        out.println("  [7] 显示本地代理 / PAC 地址");
        out.println("  [0] 退出（自动停止代理并恢复设置）");
        out.println();
    }

    private String stateText() {
        return switch (app.state()) {
            case CONNECTED -> "已连接（" + (app.lastLatencyMs() >= 0 ? "延迟约 " + app.lastLatencyMs() + " ms" : "运行中") + "）";
            case CONNECTING -> "正在连接…";
            case ERROR -> "连接失败：" + app.lastError();
            case DISCONNECTED -> "未连接";
        };
    }

    private void toggleProxy() {
        if (app.state() == ClientApp.State.CONNECTED) {
            app.stop();
            out.println("  已停止代理并恢复设置。");
            return;
        }
        try {
            app.start();
            out.println("  代理已启动。");
            out.println("  " + app.pacHint().replace(System.lineSeparator(), System.lineSeparator() + "  "));
            out.println("  在支持 PAC 的浏览器中配置上面的 PAC 地址；或使用命令验证：");
            out.println("  curl -x http://" + app.config().proxy.listenHost + ":" + app.localProxyPort()
                    + " -I https://www.pixiv.net/");
        } catch (Exception e) {
            out.println("  启动失败：" + message(e));
        }
    }

    private void testNode() {
        ClientConfig candidate = app.copyConfig();
        try {
            candidate.validate();
        } catch (IllegalArgumentException e) {
            out.println("  配置不完整：" + e.getMessage());
            return;
        }
        String token = app.loadToken();
        ClientApp.ProbeResult result = ClientApp.probe(candidate, token);
        out.println("  " + result.message());
    }

    private void importBootstrap() throws IOException {
        if (app.state() == ClientApp.State.CONNECTED) {
            out.println("  请先选择 [1] 停止代理，再导入配置。");
            return;
        }
        String path = stripQuotes(ask("client-bootstrap.json 的路径", ""));
        if (path.isBlank()) {
            out.println("  已取消。");
            return;
        }
        app.importBootstrap(Path.of(path));
        ClientConfig cfg = app.config();
        out.println("  导入成功：" + cfg.server.host + ":" + cfg.server.port);
        out.println("  分流域名：" + cfg.rules.domains + "，端口：" + cfg.rules.ports);
        out.println("  令牌已保存到：" + app.tokenFile());
    }

    private void editConnection() throws IOException {
        if (app.state() == ClientApp.State.CONNECTED) {
            out.println("  请先选择 [1] 停止代理，再修改连接设置。");
            return;
        }
        ClientConfig candidate = app.copyConfig();
        String host = ask("香港服务器地址（IP 或域名）", candidate.server.host == null ? "" : candidate.server.host);
        String portText = ask("服务器端口", String.valueOf(candidate.server.port));
        int port;
        try {
            port = Integer.parseInt(portText.trim());
        } catch (NumberFormatException e) {
            out.println("  端口格式错误，未保存。");
            return;
        }
        String pin = ask("服务器证书 SHA-256 指纹（回车保持不变）", "");
        out.print("  客户端令牌（粘贴后回车；直接回车保持不变）：");
        out.flush();
        String tokenLine = in.readLine();
        String token = tokenLine == null ? "" : tokenLine.trim();
        candidate.server.host = host;
        candidate.server.port = port;
        if (!pin.isBlank()) {
            candidate.server.tlsCertSha256 = pin;
        }
        try {
            candidate.validate();
        } catch (IllegalArgumentException e) {
            out.println("  配置无效，未保存：" + e.getMessage());
            return;
        }
        if (!token.isBlank()) {
            app.saveToken(token);
        } else if (app.loadToken().isBlank()) {
            out.println("  尚未配置客户端令牌，未保存。");
            return;
        }
        app.updateConfig(candidate);
        out.println("  已自动保存到 " + app.configPath());
    }

    private void editDomains() throws IOException {
        if (app.state() == ClientApp.State.CONNECTED || app.state() == ClientApp.State.CONNECTING) {
            out.println("  请先停止代理，再修改分流规则。");
            return;
        }
        ClientConfig cfg = app.config();
        out.println("  当前分流域名：" + cfg.rules.domains);
        out.println("  输入 +域名 添加，输入 -域名 移除（example: +pixiv.net 或 -old.example），回车返回：");
        String line = ask("操作", "");
        if (line.isBlank()) {
            return;
        }
        ClientConfig candidate = app.copyConfig();
        List<String> domains = new ArrayList<>(candidate.rules.domains);
        try {
            if (line.startsWith("+")) {
                String domain = HostRules.normalizeDomain(line.substring(1));
                if (!domains.contains(domain)) {
                    domains.add(domain);
                }
            } else if (line.startsWith("-")) {
                String domain = HostRules.normalizeDomain(line.substring(1));
                domains.remove(domain);
            } else {
                out.println("  请输入以 + 或 - 开头的域名操作。");
                return;
            }
            candidate.rules.domains = domains;
            app.updateConfig(candidate);
            out.println("  已保存：" + app.config().rules.domains);
            out.println("  注意：服务端白名单也要允许该域名，且需重启服务端后生效。");
        } catch (IllegalArgumentException e) {
            out.println("  未保存：" + e.getMessage());
        }
    }

    private void showConfig() {
        ClientConfig cfg = app.config();
        out.println("  配置文件：" + app.configPath());
        out.println("  香港服务器：" + cfg.server.host + ":" + cfg.server.port);
        out.println("  证书指纹：" + cfg.server.tlsCertSha256);
        out.println("  令牌：" + (app.loadToken().isBlank() ? "未配置" : "已配置（位于 " + app.tokenFile() + "）"));
        out.println("  分流域名：" + cfg.rules.domains);
        out.println("  目标端口：" + cfg.rules.ports);
        out.println("  本地代理：" + cfg.proxy.listenHost + ":" + cfg.proxy.listenPort
                + "（自动设置系统代理：" + (cfg.proxy.autoConfigureSystemProxy ? "是" : "否") + "）");
        out.println("  超时：建连 " + cfg.timeouts.connectMs + " ms，空闲 " + cfg.timeouts.idleMs + " ms");
        out.println("  最大并发：" + cfg.limits.maxConnections + "，单帧：" + cfg.limits.frameBytes + " B");
        out.println("  日志文件：" + app.configDir().resolve(cfg.logging.file).normalize());
    }

    private void showProxyHint() {
        if (app.state() != ClientApp.State.CONNECTED) {
            out.println("  尚未连接。请先选择 [1] 启动代理。");
            return;
        }
        String pac = "http://" + app.config().proxy.listenHost + ":" + app.localProxyPort() + "/proxy.pac";
        out.println("  " + app.pacHint().replace(System.lineSeparator(), System.lineSeparator() + "  "));
        out.println("  手动 HTTP 代理地址：http://" + app.config().proxy.listenHost + ":" + app.localProxyPort());
        out.println("  （仅监听本机回环；PAC 只让规则内域名走代理）");
    }

    private String ask(String prompt, String defaultValue) {
        out.print("  " + prompt + (defaultValue == null || defaultValue.isEmpty() ? "" : " [" + defaultValue + "]")
                + "：");
        out.flush();
        try {
            String line = in.readLine();
            if (line == null || line.isBlank()) {
                return defaultValue == null ? "" : defaultValue;
            }
            return line.trim();
        } catch (IOException e) {
            return defaultValue == null ? "" : defaultValue;
        }
    }

    private static String stripQuotes(String value) {
        String text = value.trim();
        if (text.length() >= 2 && ((text.startsWith("\"") && text.endsWith("\""))
                || (text.startsWith("'") && text.endsWith("'")))) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }

    private static String message(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
