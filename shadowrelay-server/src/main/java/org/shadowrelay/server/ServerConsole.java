package org.shadowrelay.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.server.RelayServer;

/** Linux 服务端的交互式终端界面。 */
public final class ServerConsole {
    private final Path configPath;
    private final BufferedReader in;
    private final PrintStream out;

    public ServerConsole(Path configPath) {
        this(configPath, new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)), System.out);
    }

    public ServerConsole(Path configPath, BufferedReader in, PrintStream out) {
        this.configPath = configPath.toAbsolutePath().normalize();
        this.in = in;
        this.out = out;
    }

    public void runMenu() {
        boolean running = true;
        while (running) {
            printBanner();
            out.println("  [1] 初始化 / 重新配置服务器（生成证书与客户端令牌）");
            out.println("  [2] 启动服务端（前台运行，Ctrl+C 停止）");
            out.println("  [3] 查看 / 重新导出客户端连接配置");
            out.println("  [4] 修改默认白名单与默认模式（域名 / IP-CIDR / 端口；离线管理，在线增删由客户端控制 API 提交）");
            out.println("  [5] 查看服务器配置摘要");
            out.println("  [0] 退出");
            out.println();
            String choice = ask("请输入选项", "0");
            try {
                switch (choice) {
                    case "1" -> initializeInteractive();
                    case "2" -> startInteractive();
                    case "3" -> exportBootstrapInteractive();
                    case "4" -> editWhitelistInteractive();
                    case "5" -> showSummary();
                    case "0" -> running = false;
                    default -> out.println("  无效选项，请输入 0–5。");
                }
            } catch (Exception e) {
                out.println("  操作失败：" + message(e));
            }
            if (running) {
                out.println();
                ask("按回车返回主菜单", "");
            }
        }
    }

    private void printBanner() {
        out.println();
        out.println("╔══════════════════════════════════════════════════════╗");
        out.println("║              ShadowRelay · 服务端控制台               ║");
        out.println("║      TLS 1.3 · 证书指纹固定 · 令牌认证 · 服务端规则      ║");
        out.println("╚══════════════════════════════════════════════════════╝");
        out.println("  配置文件：" + configPath);
        out.println();
    }

    private void initializeInteractive() throws Exception {
        ServerConfig existing = null;
        if (Files.exists(configPath)) {
            try {
                existing = ServerSetup.load(configPath);
            } catch (Exception ignored) {
            }
            String answer = ask("重新配置会轮换服务器证书与客户端令牌，旧客户端将无法连接。输入 YES 继续", "");
            if (!answer.equalsIgnoreCase("YES")) {
                out.println("  已取消，凭据未变化。");
                return;
            }
        }
        String defaultHost = existing == null ? "" : existing.publicHost;
        String host = ask("香港服务器公网 IP 或域名（客户端将连接此地址）", defaultHost);
        if (host.isBlank()) {
            out.println("  未填写公网地址，初始化取消。");
            return;
        }
        String portText = ask("服务端监听端口", String.valueOf(existing == null ? 8443 : existing.listen.port));
        int port;
        try {
            port = Integer.parseInt(portText.trim());
        } catch (NumberFormatException e) {
            out.println("  端口格式错误，初始化取消。");
            return;
        }
        String defaultDomains = existing == null
                ? String.join(",", org.shadowrelay.core.config.ClientConfig.DEFAULT_DOMAINS)
                : String.join(",", existing.policy.allowedDomainSuffixes);
        String domainsText = ask("允许访问的域名后缀（逗号分隔）", defaultDomains);
        String defaultCidrs = existing == null ? "" : String.join(",", existing.policy.allowedIpCidrs);
        String cidrsText = ask("额外允许的 IPv4/CIDR（逗号分隔，可留空；仅公网段，例如 1.1.1.1 或 1.1.1.0/24）",
                defaultCidrs);
        String defaultPorts = existing == null ? "443,80"
                : String.join(",", existing.policy.allowedPorts.stream().map(String::valueOf).toList());
        String portsText = ask("允许访问的目标端口（逗号分隔）", defaultPorts);
        List<String> domains = domainsText.isBlank() ? List.of() : ServerSetup.parseDomains(domainsText);
        List<String> cidrs = ServerSetup.parseCidrs(cidrsText);
        List<Integer> ports = ServerSetup.parsePorts(portsText);
        String defaultMode = ask("客户端默认工作模式（smart=按服务器规则 / global=全局模式）",
                existing == null ? ServerConfig.MODE_SMART : existing.defaultMode);
        ServerConfig config = ServerSetup.initialize(configPath, host, port, domains, cidrs, ports, defaultMode);
        Path bootstrap = ServerSetup.baseDir(configPath).resolve(ServerSetup.BOOTSTRAP_FILE);
        out.println();
        out.println("  初始化完成 ✓");
        out.println("  监听地址：" + config.listen.host + ":" + config.listen.port);
        out.println("  默认工作模式：" + config.defaultMode + "（允许全局模式：" + config.policy.allowGlobal + "）");
        out.println("  客户端连接地址：" + config.publicHost + ":"
                + (config.publicPort == 0 ? config.listen.port : config.publicPort));
        out.println("  证书指纹 (SHA-256)：" + ServerSetup.fingerprint(config, configPath));
        out.println("  客户端导入文件：" + bootstrap);
        out.println("  请将 client-bootstrap.json 安全传输到 Windows 电脑并导入；该文件含令牌，勿公开。");
        out.println("  请确认云防火墙/安全组已放行 TCP " + config.listen.port + " 入站。");
    }

    private void startInteractive() throws Exception {
        if (!Files.exists(configPath)) {
            out.println("  尚未初始化。请先选择 [1] 完成初始化。");
            return;
        }
        ServerConfig config = ServerSetup.load(configPath);
        out.println("  正在启动服务端，按 Ctrl+C 停止。");
        runForeground(configPath);
    }

    private void exportBootstrapInteractive() throws Exception {
        if (!Files.exists(configPath)) {
            out.println("  尚未初始化。请先选择 [1] 完成初始化。");
            return;
        }
        ServerConfig config = ServerSetup.load(configPath);
        if (config.publicHost == null || config.publicHost.isBlank()) {
            String host = ask("server.json 缺少公网地址，请填写香港服务器公网 IP 或域名", "");
            if (host.isBlank()) {
                out.println("  未填写公网地址，已取消。");
                return;
            }
            config = ServerSetup.updatePublicHost(configPath, host);
        }
        Path file = ServerSetup.writeBootstrap(config, configPath);
        out.println("  已生成客户端导入文件：" + file);
        out.println("  连接地址：" + config.publicHost + ":"
                + (config.publicPort == 0 ? config.listen.port : config.publicPort));
        out.println("  允许域名：" + config.policy.allowedDomainSuffixes);
        out.println("  允许 IP/CIDR：" + config.policy.allowedIpCidrs + "，允许端口：" + config.policy.allowedPorts);
        out.println("  默认工作模式：" + config.defaultMode + "；允许全局模式：" + config.policy.allowGlobal
                + "；rulesVersion=" + config.rulesVersion + "，configVersion=" + config.configVersion);
        out.println("  规则保存在服务器：客户端连接后用控制 API 读取并提交增/删，服务端保存后热更新并广播。");
        out.println("  在 Windows 客户端“连接设置”中点击“导入连接配置”并选择此文件。");
        out.println("  文件含原始令牌，请使用 scp/SFTP 等加密方式传输，不要发送到公开聊天或提交到 Git。");
    }

    private void editWhitelistInteractive() throws Exception {
        ServerConfig config = ServerSetup.load(configPath);
        out.println("  当前允许域名：" + String.join(", ", config.policy.allowedDomainSuffixes));
        out.println("  当前允许 IP/CIDR：" + String.join(", ", config.policy.allowedIpCidrs));
        out.println("  当前允许端口：" + config.policy.allowedPorts);
        out.println("  当前默认工作模式：" + config.defaultMode);
        String domainText = ask("新的允许域名（逗号分隔；直接回车保持不变；输入 - 表示清空）",
                String.join(",", config.policy.allowedDomainSuffixes));
        String cidrText = ask("新的允许 IPv4/CIDR（逗号分隔；直接回车保持不变；输入 - 表示清空）",
                String.join(",", config.policy.allowedIpCidrs));
        String portText = ask("新的允许目标端口（逗号分隔）",
                String.join(",", config.policy.allowedPorts.stream().map(String::valueOf).toList()));
        String modeText = ask("客户端默认工作模式（smart / global；直接回车保持不变）", config.defaultMode);
        if (domainText.equals("-")) {
            domainText = "";
        }
        if (cidrText.equals("-")) {
            cidrText = "";
        }
        ServerConfig updated = ServerSetup.updateWhitelist(configPath, domainText, cidrText, portText, modeText);
        out.println("  已保存：域名 " + updated.policy.allowedDomainSuffixes
                + "，IP/CIDR " + updated.policy.allowedIpCidrs
                + "，端口 " + updated.policy.allowedPorts
                + "，默认模式 " + updated.defaultMode);
        out.println("  版本：rulesVersion=" + updated.rulesVersion + "，configVersion=" + updated.configVersion);
        out.println("  规则权威在服务端：客户端通过控制 API 提交增/删，服务端保存到 server.json 后热更新并广播；");
        out.println("  旧客户端 RULE_SYNC 仍兼容。此处离线修改需重启正在运行的服务端后才会载入内存。");
    }

    private void showSummary() throws Exception {
        if (!Files.exists(configPath)) {
            out.println("  尚未初始化。请先选择 [1] 完成初始化。");
            return;
        }
        ServerConfig config = ServerSetup.load(configPath);
        out.println("  公网连接地址：" + (config.publicHost == null || config.publicHost.isBlank()
                ? "未填写" : config.publicHost + ":" + (config.publicPort == 0 ? config.listen.port : config.publicPort)));
        out.println("  监听地址：" + config.listen.host + ":" + config.listen.port);
        out.println("  允许域名：" + config.policy.allowedDomainSuffixes);
        out.println("  允许 IP/CIDR：" + config.policy.allowedIpCidrs);
        out.println("  允许端口：" + config.policy.allowedPorts);
        out.println("  默认工作模式：" + config.defaultMode + "；允许全局模式（OPEN_GLOBAL）：" + config.policy.allowGlobal);
        out.println("  版本：rulesVersion=" + config.rulesVersion + "，configVersion=" + config.configVersion);
        out.println("  已登记客户端凭据数：" + config.auth.clients.size());
        out.println("  最大并发连接：" + config.limits.maxConnections);
        out.println("  连接超时：" + config.timeouts.connectMs + " ms；空闲超时：" + config.timeouts.idleMs + " ms");
        try {
            out.println("  服务器证书指纹：" + ServerSetup.fingerprint(config, configPath));
        } catch (Exception e) {
            out.println("  服务器证书指纹：读取失败 - " + message(e));
        }
        Path bootstrap = ServerSetup.baseDir(configPath).resolve(ServerSetup.BOOTSTRAP_FILE);
        out.println("  客户端导入文件：" + bootstrap + (Files.exists(bootstrap) ? "（存在）" : "（不存在，可用 [3] 重新导出）"));
    }

    /**
     * 在当前进程前台运行服务端直到被关闭。配置和日志文件路径相对配置目录解析。
     * 无头运行入口（--run）也使用此方法。
     */
    public static void runForeground(Path configPath) throws Exception {
        Path absolute = configPath.toAbsolutePath().normalize();
        ServerConfig config = ServerSetup.load(absolute);
        Path dir = ServerSetup.baseDir(absolute);
        Log.configure(config.logging.level, dir.resolve(config.logging.file).normalize());
        RelayServer server = new RelayServer(dir, config, absolute);
        Thread shutdownHook = new Thread(server::close, "shadowrelay-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            server.start();
            Log.info("按 Ctrl+C 可停止服务端。配置文件：" + absolute);
            server.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            server.close();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM 正在关闭，钩子会由 JVM 执行。
            }
        }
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

    private static String message(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
