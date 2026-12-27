package org.shadowrelay.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.shadowrelay.core.config.ServerConfig;

/** ShadowRelay 服务端入口：默认进入终端菜单；--run 为后台/systemd 友好的运行模式。 */
public final class Main {
    public static final String VERSION = "0.3.0";

    private Main() {
    }

    public static void main(String[] args) {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    static int run(String[] args) {
        Path configPath = Path.of("data", "server.json");
        boolean menu = false;
        boolean init = false;
        boolean run = false;
        boolean force = false;
        boolean printBootstrap = false;
        String host = null;
        Integer port = null;
        String domains = null;
        String ipCidrs = null;
        String ports = null;
        String defaultMode = null;
        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--config" -> configPath = Path.of(requireValue(args, ++i, arg));
                    case "--menu" -> menu = true;
                    case "--init" -> init = true;
                    case "--run" -> run = true;
                    case "--force" -> force = true;
                    case "--print-bootstrap" -> printBootstrap = true;
                    case "--host" -> host = requireValue(args, ++i, arg);
                    case "--port" -> port = Integer.parseInt(requireValue(args, ++i, arg));
                    case "--domains" -> domains = requireValue(args, ++i, arg);
                    case "--ip-cidrs" -> ipCidrs = requireValue(args, ++i, arg);
                    case "--ports" -> ports = requireValue(args, ++i, arg);
                    case "--default-mode" -> defaultMode = requireValue(args, ++i, arg);
                    case "--version", "-V" -> {
                        System.out.println("ShadowRelay Server " + VERSION);
                        return 0;
                    }
                    case "--help", "-h" -> {
                        printHelp();
                        return 0;
                    }
                    default -> {
                        System.err.println("未知参数：" + arg);
                        printHelp();
                        return 2;
                    }
                }
            }
            configPath = configPath.toAbsolutePath().normalize();
            if (init) {
                if (Files.exists(configPath) && !force) {
                    System.err.println("配置已存在：" + configPath);
                    System.err.println("重新初始化会轮换证书与令牌。请加 --force 明确确认。");
                    return 2;
                }
                if (host == null || host.isBlank()) {
                    System.err.println("非交互初始化需要 --host <公网 IP 或域名>。交互初始化请运行 --menu 后选择 [1]。");
                    return 2;
                }
                ServerConfig existing = null;
                if (Files.exists(configPath)) {
                    try {
                        existing = ServerSetup.load(configPath);
                    } catch (Exception ignored) {
                    }
                }
                int listenPort = port != null ? port : (existing == null ? 8443 : existing.listen.port);
                List<String> allowedDomains;
                if (domains != null) {
                    allowedDomains = domains.isBlank() ? List.of() : ServerSetup.parseDomains(domains);
                } else {
                    allowedDomains = existing == null
                            ? org.shadowrelay.core.config.ClientConfig.DEFAULT_DOMAINS
                            : existing.policy.allowedDomainSuffixes;
                }
                List<String> allowedCidrs = ipCidrs != null ? ServerSetup.parseCidrs(ipCidrs)
                        : (existing == null ? List.of() : existing.policy.allowedIpCidrs);
                List<Integer> allowedPorts = ports != null ? ServerSetup.parsePorts(ports)
                        : (existing == null ? List.of(443, 80) : existing.policy.allowedPorts);
                ServerConfig config = ServerSetup.initialize(configPath, host, listenPort,
                        allowedDomains, allowedCidrs, allowedPorts, defaultMode);
                System.out.println("初始化完成。");
                System.out.println("监听：" + config.listen.host + ":" + config.listen.port);
                System.out.println("公网地址：" + config.publicHost
                        + ":" + (config.publicPort == 0 ? config.listen.port : config.publicPort));
                System.out.println("默认工作模式：" + config.defaultMode + "（允许全局模式："
                        + config.policy.allowGlobal + "）");
                System.out.println("证书指纹：" + ServerSetup.fingerprint(config, configPath));
                System.out.println("客户端导入文件：" + ServerSetup.baseDir(configPath)
                        .resolve(ServerSetup.BOOTSTRAP_FILE));
                System.out.println("提示：请放行云防火墙/安全组 TCP " + config.listen.port + " 入站。");
                return 0;
            }
            if (printBootstrap) {
                ServerConfig config = ServerSetup.load(configPath);
                System.out.println(ServerSetup.writeBootstrap(config, configPath));
                return 0;
            }
            if (defaultMode != null) {
                ServerConfig config = ServerSetup.updateDefaultMode(configPath, defaultMode);
                System.out.println("默认工作模式已更新：" + config.defaultMode
                        + "（configVersion=" + config.configVersion + "）");
                return 0;
            }
            if (run) {
                ServerConsole.runForeground(configPath);
                return 0;
            }
            // 默认与 --menu 都进入终端菜单。
            new ServerConsole(configPath).runMenu();
            return 0;
        } catch (Exception e) {
            System.err.println("启动失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            return 2;
        }
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("参数 " + flag + " 缺少值");
        }
        return args[index];
    }

    private static void printHelp() {
        System.out.println("ShadowRelay Server " + VERSION);
        System.out.println("用法：shadowrelay-server [--config <路径>] [选项]");
        System.out.println("  --menu                 终端菜单（默认）");
        System.out.println("  --run                  前台运行服务（适合 systemd）");
        System.out.println("  --init --host <地址>   非交互初始化或轮换凭据");
        System.out.println("      [--port 8443] [--domains pixiv.net,pximg.net,pixiv.org] [--ports 443,80] [--force]");
        System.out.println("      [--ip-cidrs 1.1.1.1,8.8.8.0/24]  （透明 IP 模式额外允许的 IPv4/CIDR）");
        System.out.println("      [--default-mode smart|global]    （客户端默认工作模式，默认 smart）");
        System.out.println("  --default-mode <模式>  仅修改已有 server.json 的默认工作模式（smart / global）");
        System.out.println("  --print-bootstrap      重新生成 client-bootstrap.json 并打印路径");
        System.out.println("  --config <路径>        服务端 JSON 配置，默认 data/server.json");
        System.out.println("  --version | --help");
    }
}
