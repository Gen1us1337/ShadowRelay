package org.shadowrelay.platform.windows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.shadowrelay.core.log.Log;

/**
 * Windows Wintun 数据面控制器。
 *
 * <p>本类不自带 TCP/IP 协议栈，而是管理 Wintun 虚拟网卡的用户态数据面进程
 * （内置的 sing-box 内核产物）：创建/删除 Wintun 适配器、接管默认路由、把全部 TCP
 * 流量交给本机 HTTP 代理（{@code 127.0.0.1:<proxyPort>}），并让 Java 进程自身的
 * 流量绕过 TUN，避免“代理连接自己”的环路。</p>
 *
 * <p>分流策略不在本类里：智能/全局模式与服务器规则由 core 的 LocalProxyServer
 * 执行。因此规则热更新不需要重启本引擎；只有切换智能/全局模式（UDP 策略不同）
 * 才需要 {@link #restart(Mode)}。</p>
 */
public final class WindowsTunEngine implements AutoCloseable {
    /** 与界面“智能 / 全局”一致的模式。 */
    public enum Mode {
        SMART("smart"), GLOBAL("global");

        private final String wire;

        Mode(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static Mode parse(String value) {
            return "global".equalsIgnoreCase(value) ? GLOBAL : SMART;
        }
    }

    /**
     * Wintun 网卡名前缀。若进程被强杀，Windows 可能残留同名 Wintun 设备，下一次用同名
     * 打开会卡在 "open interface take too much time"；因此每次启动使用带短后缀的唯一名称。
     * 这是显示在“网络连接”里的虚拟网卡名，不会与物理网卡冲突。
     */
    private static final String INTERFACE_PREFIX = "ShadowRelayVpn";
    private static final String SING_BOX = "sing-box.exe";
    private static final String WINTUN = "wintun.dll";

    private final Path engineDir;
    private final Path runtimeDir;
    private final int localProxyPort;
    private final Object lock = new Object();
    private Process process;
    private Mode mode = Mode.SMART;
    private Path configFile;
    private Path logFile;
    private Path outFile;
    private String interfaceName = INTERFACE_PREFIX;

    public WindowsTunEngine(Path engineDir, Path runtimeDir, int localProxyPort) {
        this.engineDir = engineDir.toAbsolutePath().normalize();
        this.runtimeDir = runtimeDir.toAbsolutePath().normalize();
        this.localProxyPort = localProxyPort;
    }

    public Path engineDir() {
        return engineDir;
    }

    public Path configFile() {
        return configFile;
    }

    public Path logFile() {
        return logFile;
    }

    public String interfaceName() {
        return interfaceName;
    }

    public Mode mode() {
        synchronized (lock) {
            return mode;
        }
    }

    public boolean isRunning() {
        synchronized (lock) {
            return process != null && process.isAlive();
        }
    }

    public boolean isAvailable() {
        return Files.isRegularFile(engineDir.resolve(SING_BOX))
                && Files.isRegularFile(engineDir.resolve(WINTUN));
    }

    /** 查找随应用分发的引擎目录；可用系统属性或环境变量覆盖。 */
    public static Path locateEngineDir() {
        String configured = System.getProperty("shadowrelay.engine.dir");
        if (configured == null || configured.isBlank()) {
            configured = System.getenv("SHADOWRELAY_ENGINE_DIR");
        }
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        List<Path> candidates = new ArrayList<>();
        try {
            Path code = Path.of(WindowsTunEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toAbsolutePath().normalize();
            Path base = Files.isDirectory(code) ? code : code.getParent();
            if (base != null) {
                candidates.add(base.resolve("engine"));
                candidates.add(base.resolve("app").resolve("engine"));
                if (base.getParent() != null) {
                    candidates.add(base.getParent().resolve("engine"));
                }
            }
        } catch (Exception ignored) {
        }
        Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize();
        candidates.add(cwd.resolve("engine"));
        candidates.add(cwd.resolve("app").resolve("engine"));
        candidates.add(cwd.resolve("packaging").resolve("windows").resolve("engine"));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate.resolve(SING_BOX))) {
                return candidate;
            }
        }
        return engineDirFallback(candidates);
    }

    private static Path engineDirFallback(List<Path> candidates) {
        return candidates.isEmpty() ? Path.of("engine").toAbsolutePath().normalize() : candidates.get(0);
    }

    /** 首次启动 / 修复接管组件时调用；已运行则返回。 */
    public void start(Mode requestedMode) throws IOException {
        synchronized (lock) {
            if (isRunning()) {
                return;
            }
            if (!isAdministrator()) {
                throw new IOException("启用 Windows VPN 接管需要管理员权限；请以管理员身份重新运行 ShadowRelay");
            }
            if (!isAvailable()) {
                throw new IOException("Wintun 引擎组件缺失：需要 " + engineDir.resolve(SING_BOX)
                        + " 与 " + engineDir.resolve(WINTUN) + "。请重新安装或执行引擎下载脚本");
            }
            Files.createDirectories(runtimeDir);
            this.mode = requestedMode == null ? Mode.SMART : requestedMode;
            this.configFile = runtimeDir.resolve("wintun-engine.json");
            this.logFile = runtimeDir.resolve("wintun-engine.log");
            this.outFile = runtimeDir.resolve("wintun-engine.out");
            this.interfaceName = INTERFACE_PREFIX + Math.floorMod(
                    System.nanoTime() ^ (ProcessHandle.current().pid() * 0x9E3779B97F4A7C15L), 100000);
            Files.writeString(configFile, buildConfigJson(this.mode, localProxyPort, this.interfaceName,
                            logFile.toString()),
                    StandardCharsets.UTF_8);
            Files.writeString(logFile, "", StandardCharsets.UTF_8);
            Files.writeString(outFile, "", StandardCharsets.UTF_8);

            ProcessBuilder builder = new ProcessBuilder(
                    engineDir.resolve(SING_BOX).toString(), "run", "-c", configFile.toString());
            builder.directory(engineDir.toFile());
            builder.redirectErrorStream(true);
            // 注意：不能让 stdout/stderr 与配置里的 log.output 指向同一个文件，
            // 否则 Windows 上 sing-box 无法以追加方式打开日志文件，会静默退出。
            builder.redirectOutput(outFile.toFile());
            builder.environment().put("ENABLE_DEPRECATED_MISSING_DOMAIN_RESOLVER", "false");
            Process started = builder.start();
            this.process = started;
            boolean tunStarted = awaitTunStarted(started, Duration.ofSeconds(18));
            if (!tunStarted) {
                String tail = tail(logFile, 12);
                if (tail.isBlank()) {
                    tail = tail(outFile, 12);
                }
                stopLocked();
                throw new IOException("Wintun 引擎启动失败（不会接管系统网络）。日志末尾："
                        + (tail.isBlank() ? "无输出" : tail));
            }
            Log.info("Wintun 引擎已启动：interface=" + this.interfaceName + "，mode=" + this.mode.wire()
                    + "，本地代理端口=" + localProxyPort + "，日志=" + logFile);
        }
    }

    public void stop() {
        synchronized (lock) {
            stopLocked();
        }
    }

    public void restart(Mode requestedMode) throws IOException {
        synchronized (lock) {
            stopLocked();
            start(requestedMode);
        }
    }

    private void stopLocked() {
        Process current = process;
        process = null;
        if (current == null) {
            return;
        }
        try {
            current.destroy();
            if (!current.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                current.destroyForcibly();
                current.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            }
            Log.info("Wintun 引擎已停止；系统路由与虚拟网卡应由 Wintun/引擎自动清理");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            current.destroyForcibly();
        } catch (RuntimeException e) {
            Log.warn("停止 Wintun 引擎时出错：" + e.getMessage());
        }
    }

    private boolean awaitTunStarted(Process proc, Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (!proc.isAlive()) {
                return false;
            }
            try {
                if (Files.isRegularFile(logFile) && Files.readString(logFile, StandardCharsets.UTF_8)
                        .contains("inbound/tun[tun-in]: started")) {
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return proc.isAlive();
                }
            } catch (IOException ignored) {
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static String tail(Path file, int lines) {
        try {
            List<String> all = Files.readAllLines(file, StandardCharsets.UTF_8);
            int from = Math.max(0, all.size() - lines);
            return String.join("\n", all.subList(from, all.size()));
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * 生成 sing-box 1.14 TUN 配置。
     *
     * <p>关键点（已通过真实 Wintun 冒烟验证）：</p>
     * <ul>
     *   <li>FakeIP DNS：应用拿到 198.18.0.0/15，sing-box 把连接还原成域名，HTTP 出站向本地
     *       代理发送 {@code CONNECT 域名:端口}，这样分流规则才能按域名判断。</li>
     *   <li>全部 TCP 经本地 HTTP 代理；本地代理按服务器规则决定走服务器还是本机直连。</li>
     *   <li>本 Java 进程（以及 java.exe / ShadowRelay.exe）通过 process_name 直连，
     *       防止本地代理的“直连目标”和到服务器的连接再次进入 TUN 形成环路。</li>
     *   <li>智能模式：QUIC 443 被拒绝（强制回落到 TCP），其他 UDP 直连；全局模式：除 DNS
     *       外的 UDP 全部拒绝，避免 UDP 从物理网卡泄漏。</li>
     * </ul>
     */
    public static String buildConfigJson(Mode mode, int proxyPort, String interfaceName) throws IOException {
        return buildConfigJson(mode, proxyPort, interfaceName, null);
    }

    public static String buildConfigJson(Mode mode, int proxyPort, String interfaceName, String logOutput)
            throws IOException {
        boolean global = mode == Mode.GLOBAL;
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("level", "info");
        log.put("timestamp", true);
        if (logOutput != null && !logOutput.isBlank()) {
            log.put("output", logOutput);
        }
        root.put("log", log);

        Map<String, Object> dns = new LinkedHashMap<>();
        List<Map<String, Object>> servers = new ArrayList<>();
        Map<String, Object> fakeip = new LinkedHashMap<>();
        fakeip.put("type", "fakeip");
        fakeip.put("tag", "fakeip");
        fakeip.put("inet4_range", "198.18.0.0/15");
        servers.add(fakeip);
        Map<String, Object> local = new LinkedHashMap<>();
        local.put("type", "local");
        local.put("tag", "local");
        servers.add(local);
        dns.put("servers", servers);
        List<Map<String, Object>> dnsRules = new ArrayList<>();
        Map<String, Object> aRule = new LinkedHashMap<>();
        aRule.put("query_type", List.of("A"));
        aRule.put("server", "fakeip");
        dnsRules.add(aRule);
        Map<String, Object> aaaaRule = new LinkedHashMap<>();
        aaaaRule.put("query_type", List.of("AAAA"));
        aaaaRule.put("action", "reject");
        dnsRules.add(aaaaRule);
        dns.put("rules", dnsRules);
        dns.put("final", "local");
        dns.put("strategy", "ipv4_only");
        root.put("dns", dns);

        Map<String, Object> tun = new LinkedHashMap<>();
        tun.put("type", "tun");
        tun.put("tag", "tun-in");
        tun.put("interface_name", interfaceName);
        tun.put("address", List.of("172.19.0.1/30"));
        tun.put("mtu", 9000);
        // 测试安全模式：只创建 Wintun 网卡，不改系统默认路由/DNS（用于无扰动的启动冒烟）。
        boolean noRoute = Boolean.parseBoolean(System.getProperty("shadowrelay.engine.noRoute", "false"));
        tun.put("auto_route", !noRoute);
        tun.put("strict_route", !noRoute);
        tun.put("stack", "mixed");
        tun.put("dns_mode", noRoute ? "disabled" : "hijack");
        root.put("inbounds", List.of(tun));

        List<Map<String, Object>> outbounds = new ArrayList<>();
        Map<String, Object> http = new LinkedHashMap<>();
        http.put("type", "http");
        http.put("tag", "proxy");
        http.put("server", "127.0.0.1");
        http.put("server_port", proxyPort);
        outbounds.add(http);
        Map<String, Object> direct = new LinkedHashMap<>();
        direct.put("type", "direct");
        direct.put("tag", "direct");
        outbounds.add(direct);
        root.put("outbounds", outbounds);

        Map<String, Object> route = new LinkedHashMap<>();
        route.put("find_process", true);
        route.put("auto_detect_interface", true);
        route.put("default_domain_resolver", "local");
        List<Map<String, Object>> routeRules = new ArrayList<>();
        routeRules.add(rule(Map.of("action", "sniff")));
        // Java 客户端进程放在 DNS 劫持之前直连：客户端自己用 DirectDnsResolver 查 DNS，
        // 这样 Java 发出的 DNS 查询不会被 FakeIP 劫持；否则 LocalProxyServer 的直连目标
        // 会拿到 198.18.x 假地址。
        Map<String, Object> javaRule = new LinkedHashMap<>();
        List<String> javaProcesses = new ArrayList<>(List.of("java.exe", "javaw.exe", "ShadowRelay.exe"));
        javaRule.put("process_name", javaProcesses);
        javaRule.put("action", "route");
        javaRule.put("outbound", "direct");
        routeRules.add(javaRule);
        routeRules.add(rule(Map.of("protocol", "dns", "action", "hijack-dns")));
        // 额外旁路进程（例如测试时保护 DSH）放在 DNS 劫持之后：保留其域名还原能力，
        // 但 TCP 直连绕过本地 HTTP 代理。
        List<String> bypassProcesses = new ArrayList<>();
        String extraBypass = System.getProperty("shadowrelay.engine.bypassProcesses", "");
        for (String extra : extraBypass.split(",")) {
            String name = extra.trim();
            if (!name.isEmpty() && !bypassProcesses.contains(name)) {
                bypassProcesses.add(name);
            }
        }
        if (!bypassProcesses.isEmpty()) {
            Map<String, Object> extraRule = new LinkedHashMap<>();
            extraRule.put("process_name", bypassProcesses);
            extraRule.put("action", "route");
            extraRule.put("outbound", "direct");
            routeRules.add(extraRule);
        }
        if (global) {
            routeRules.add(rule(Map.of("network", "udp", "action", "reject")));
        } else {
            routeRules.add(rule(Map.of("network", "udp", "port", 443, "action", "reject")));
            routeRules.add(rule(Map.of("network", "udp", "action", "route", "outbound", "direct")));
        }
        routeRules.add(rule(Map.of("action", "route", "outbound", "proxy")));
        route.put("rules", routeRules);
        route.put("final", "proxy");
        root.put("route", route);
        return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private static Map<String, Object> rule(Map<String, Object> values) {
        return new LinkedHashMap<>(values);
    }

    /** 用 Win32 Shell32.IsUserAnAdmin 检测管理员权限，失败时保守返回 false。 */
    public static boolean isAdministrator() {
        try {
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                return false;
            }
            Arena arena = Arena.ofConfined();
            try {
                Linker linker = Linker.nativeLinker();
                SymbolLookup shell32 = SymbolLookup.libraryLookup("shell32", arena);
                MemorySegment symbol = shell32.find("IsUserAnAdmin")
                        .orElseThrow(() -> new IllegalStateException("shell32 缺少 IsUserAnAdmin"));
                MethodHandle call = linker.downcallHandle(symbol,
                        FunctionDescriptor.of(ValueLayout.JAVA_INT));
                return ((int) call.invokeExact()) != 0;
            } finally {
                arena.close();
            }
        } catch (Throwable t) {
            Log.warn("检测管理员权限失败：" + t.getMessage());
            return false;
        }
    }

    @Override
    public void close() {
        stop();
    }
}
