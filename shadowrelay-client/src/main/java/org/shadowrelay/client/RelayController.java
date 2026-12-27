package org.shadowrelay.client;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.shadowrelay.core.api.ApiMessages;
import org.shadowrelay.core.api.ControlApiException;
import org.shadowrelay.core.api.ControlClient;
import org.shadowrelay.core.config.Bootstrap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.JsonSupport;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.proxy.LocalProxyServer;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.platform.windows.WindowsSystemProxy;
import org.shadowrelay.platform.windows.WindowsTunEngine;

/**
 * Relay Air 客户端控制器：连接生命周期、服务器权威规则/配置、Wintun 引擎、本地代理、
 * 延迟与速率采样、活动时间线、本机界面主题。
 *
 * <p>它只服务新的 Windows Wintun 模式；旧的浏览器 PAC / Linux 客户端路径仍保留在
 * 旧 {@link ClientApp} 中供历史测试使用，不会被新入口调用。</p>
 */
public final class RelayController implements AutoCloseable, RelayUiSource {
    public enum State { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

    public record ActivityEvent(String time, String type, String text) {
    }

    public record ChannelView(String id, String name, String kind, String mode, String status, String detail) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Path configPath;
    private final Path configDir;
    private final Path runtimeDir;
    private final Path engineDir;
    private final ConfigStore<ClientConfig> store;
    private final FileChannel lockChannel;
    private final FileLock instanceLock;
    private final Object lifecycle = new Object();
    private final Object controlLock = new Object();
    private final Object ruleLock = new Object();
    private final Deque<ActivityEvent> activity = new ArrayDeque<>();
    private final AtomicBoolean pingBusy = new AtomicBoolean();
    private final RelayUiPreferences uiPreferences;

    private volatile ClientConfig config;
    private volatile State state = State.DISCONNECTED;
    private volatile String lastError = "";
    private volatile String selectedMode;
    private volatile String defaultMode = "smart";
    private volatile List<String> domains = List.of();
    private volatile List<Integer> ports = List.of();
    private volatile List<String> ipCidrs = List.of();
    private volatile long rulesVersion = 0;
    private volatile ApiMessages.ConfigData serverConfig;
    private volatile ControlClient control;
    private volatile LocalProxyServer localProxy;
    private volatile WindowsTunEngine engine;
    private volatile long latencyMs = -1;
    private volatile long speedUpBps = 0;
    private volatile long speedDownBps = 0;
    private volatile long connectedAtMs = 0;
    private volatile String theme;
    private volatile int activeConnections = 0;
    private volatile int tunneledConnections = 0;
    private volatile int directConnections = 0;
    private volatile boolean closed;
    private RelayStats.Snapshot lastStats = new RelayStats.Snapshot(0, 0, 0, 0, 0, 0);
    private long lastStatsAtMs;
    private ScheduledExecutorService timer;
    private int pingCounter;

    public static RelayController open(Path configPath) throws IOException {
        Path absolute = configPath.toAbsolutePath().normalize();
        Path dir = absolute.getParent();
        if (dir == null) {
            throw new IOException("配置文件路径非法");
        }
        Files.createDirectories(dir);
        ConfigStore<ClientConfig> store = new ConfigStore<>(ClientConfig.class, absolute);
        ClientConfig loaded;
        java.util.Optional<ClientConfig> existing = store.load();
        if (existing.isPresent()) {
            loaded = existing.get().validate();
        } else {
            loaded = new ClientConfig();
            loaded.mode = "wintun";
            loaded.rules.domains = new ArrayList<>();
            loaded.rules.ports = new ArrayList<>();
        }
        FileChannel channel = FileChannel.open(dir.resolve("client.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            lock = null;
        }
        if (lock == null) {
            channel.close();
            throw new IOException("ShadowRelay 已经有另一个实例在运行，请先关闭它");
        }
        Log.configure(loaded.logging.level, dir.resolve(loaded.logging.file).normalize());
        RelayController controller = new RelayController(absolute, dir, loaded, store, channel, lock);
        controller.cleanupLegacySystemProxy();
        controller.activity.addFirst(new ActivityEvent(nowTime(), "system", "ShadowRelay 已启动 · 等待连接"));
        return controller;
    }

    private RelayController(Path configPath, Path configDir, ClientConfig config,
                            ConfigStore<ClientConfig> store, FileChannel lockChannel, FileLock instanceLock) {
        this.configPath = configPath;
        this.configDir = configDir;
        this.runtimeDir = configDir.resolve("runtime");
        this.engineDir = WindowsTunEngine.locateEngineDir();
        this.config = config;
        this.store = store;
        this.lockChannel = lockChannel;
        this.instanceLock = instanceLock;
        this.uiPreferences = RelayUiPreferences.load(configDir);
        this.theme = this.uiPreferences.theme;
    }

    private void cleanupLegacySystemProxy() {
        if (!isWindows()) {
            return;
        }
        try {
            new WindowsSystemProxy(configDir.resolve("proxy-state.properties")).restoreIfOwned();
        } catch (IOException | RuntimeException e) {
            Log.warn("清理旧版系统代理残留失败：" + message(e));
        }
    }

    // ------------------------------------------------------------------
    // 基础信息与本机配置
    // ------------------------------------------------------------------

    public Path configPath() {
        return configPath;
    }

    public Path configDir() {
        return configDir;
    }

    public Path engineDir() {
        return engineDir;
    }

    public State state() {
        return state;
    }

    public String lastError() {
        return lastError;
    }

    public String theme() {
        return theme;
    }

    public boolean isAdministrator() {
        return WindowsTunEngine.isAdministrator();
    }

    public boolean engineAvailable() {
        return new WindowsTunEngine(engineDir, runtimeDir, 0).isAvailable();
    }

    public boolean serverConfigured() {
        ClientConfig c = config;
        if (c == null || c.server.host == null || c.server.host.isBlank()) {
            return false;
        }
        if (c.server.tlsCertSha256 == null || !c.server.tlsCertSha256.matches("[0-9a-fA-F]{64}")) {
            return false;
        }
        return !loadToken().isBlank();
    }

    public String serverHost() {
        return config.server.host;
    }

    public int serverPort() {
        return config.server.port;
    }

    public String serverPinMasked() {
        String pin = config.server.tlsCertSha256;
        if (pin == null || pin.length() < 16) {
            return "—";
        }
        return pin.substring(0, 8).toUpperCase() + "…" + pin.substring(pin.length() - 4).toUpperCase();
    }

    @Override
    public String serverPin() {
        return config.server.tlsCertSha256 == null ? "" : config.server.tlsCertSha256;
    }

    public String mode() {
        String selected = selectedMode;
        return selected == null || selected.isBlank() ? defaultMode : selected;
    }

    public String defaultMode() {
        return defaultMode;
    }

    public long latencyMs() {
        return latencyMs;
    }

    public long speedUpBps() {
        return speedUpBps;
    }

    public long speedDownBps() {
        return speedDownBps;
    }

    public int activeConnections() {
        return activeConnections;
    }

    public int tunneledConnections() {
        return tunneledConnections;
    }

    public int directConnections() {
        return directConnections;
    }

    public long connectedSeconds() {
        return state == State.CONNECTED && connectedAtMs > 0
                ? Math.max(0, (System.currentTimeMillis() - connectedAtMs) / 1000) : 0;
    }

    public long rulesVersion() {
        return rulesVersion;
    }

    public List<String> domains() {
        return domains;
    }

    public List<Integer> ports() {
        return ports;
    }

    public List<String> ipCidrs() {
        return ipCidrs;
    }

    public ApiMessages.ConfigData serverConfig() {
        return serverConfig;
    }

    public List<ActivityEvent> activity() {
        synchronized (activity) {
            return new ArrayList<>(activity);
        }
    }

    public Path tokenFile() {
        String relative = config.auth == null || config.auth.tokenFile == null || config.auth.tokenFile.isBlank()
                ? "secrets/client.token" : config.auth.tokenFile;
        return configDir.resolve(relative).normalize();
    }

    public String loadToken() {
        try {
            return TokenStore.load(tokenFile());
        } catch (IOException e) {
            return "";
        }
    }

    public ClientConfig copyConfig() {
        try {
            return JsonSupport.mapper().readValue(JsonSupport.mapper().writeValueAsBytes(config), ClientConfig.class);
        } catch (IOException e) {
            throw new IllegalStateException("无法复制配置", e);
        }
    }

    private void saveConfig(ClientConfig candidate) throws IOException {
        candidate.validate();
        store.save(candidate);
        this.config = candidate;
    }

    /** 首次使用：导入服务端生成的 bootstrap（含令牌）；bootstrap 中的规则列表不落本机。 */
    public void importBootstrap(String json) throws IOException {
        synchronized (lifecycle) {
            if (state == State.CONNECTED || state == State.CONNECTING) {
                throw new IllegalStateException("请先断开连接再导入连接配置");
            }
            Bootstrap bootstrap;
            try {
                bootstrap = JsonSupport.mapper().readValue(json, Bootstrap.class).validate();
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IOException("导入文件不是有效的连接配置：" + e.getOriginalMessage(), e);
            }
            applyConnection(bootstrap.serverHost, bootstrap.serverPort, bootstrap.tlsCertSha256, bootstrap.token);
        }
    }

    /** 手动填写服务器连接信息；规则与网络配置仍在服务器，不写入 client.json。 */
    public void updateConnection(String host, int port, String pin, String token) throws IOException {
        synchronized (lifecycle) {
            if (state == State.CONNECTED || state == State.CONNECTING) {
                throw new IllegalStateException("请先断开连接再修改连接配置");
            }
            String normalizedHost = ClientConfig.normalizeConnectHost(host);
            ClientConfig.checkPort(port, "服务器端口");
            String normalizedPin = org.shadowrelay.core.config.Hashes.normalizeFingerprint(pin);
            if (token == null || token.trim().length() < 16 || token.trim().length() > 512) {
                throw new IllegalArgumentException("客户端令牌长度应为 16–512 个字符");
            }
            applyConnection(normalizedHost, port, normalizedPin, token.trim());
        }
    }

    private void applyConnection(String host, int port, String pin, String token) throws IOException {
        ClientConfig candidate = copyConfig();
        candidate.mode = "wintun";
        candidate.server.host = host;
        candidate.server.port = port;
        candidate.server.tlsCertSha256 = pin;
        // 规则/配置在服务器，不在 client.json 保留本地副本。
        candidate.rules.domains = new ArrayList<>();
        candidate.rules.ports = new ArrayList<>();
        candidate.transparent.ipCidrs = new ArrayList<>();
        if (candidate.auth == null) {
            candidate.auth = new ClientConfig.Auth();
        }
        candidate.validate();
        TokenStore.save(tokenFile(), token);
        saveConfig(candidate);
        selectedMode = null;
        this.defaultMode = "smart";
        this.serverConfig = null;
        this.domains = List.of();
        this.ports = List.of();
        this.ipCidrs = List.of();
        this.rulesVersion = 0;
        addActivity("system", "连接配置已保存，令牌已写入独立文件");
        Log.info("连接配置已保存：" + host + ":" + port + "（规则与配置由服务器提供）");
    }

    // ------------------------------------------------------------------
    // 连接生命周期
    // ------------------------------------------------------------------

    public void connect() throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                throw new IOException("应用已关闭");
            }
            if (state == State.CONNECTED) {
                return;
            }
            state = State.CONNECTING;
            lastError = "";
            addActivity("handshake", "正在连接服务器 " + config.server.host + ":" + config.server.port + " …");
            ControlClient newControl = null;
            boolean controlCreatedHere = false;
            LocalProxyServer newProxy = null;
            WindowsTunEngine newEngine = null;
            try {
                if (!serverConfigured()) {
                    throw new IOException("尚未配置服务器连接信息：请先导入 client-bootstrap.json 或手动填写服务器地址、证书指纹与令牌");
                }
                if (!isAdministrator()) {
                    throw new IOException("启用 Windows VPN 需要管理员权限；请使用“以管理员身份运行”的 ShadowRelay 启动器");
                }
                if (!engineAvailable()) {
                    throw new IOException("未找到 Wintun 引擎组件（sing-box.exe / wintun.dll）：" + engineDir
                            + "。请重新安装或运行引擎下载脚本");
                }
                String token = loadToken();
                if (token.isBlank()) {
                    throw new IOException("客户端令牌缺失，请重新导入连接配置");
                }
                newControl = control;
                if (newControl == null || !newControl.isConnected()) {
                    if (newControl != null) {
                        newControl.close();
                    }
                    newControl = new ControlClient(config, token);
                    newControl.addEventListener(this::onControlEvent);
                    newControl.connect();
                    controlCreatedHere = true;
                }
                long firstLatency = newControl.ping();
                ApiMessages.HelloData hello = newControl.hello();
                ApiMessages.ConfigData cfg = newControl.configGet();
                ApiMessages.RulesSnapshot snapshot = newControl.rulesList();
                this.control = newControl;
                applyServerState(hello.defaultMode(), hello.rulesVersion(), hello.configVersion(), cfg, snapshot, false);
                if (selectedMode == null || selectedMode.isBlank()) {
                    selectedMode = hello.defaultMode();
                }
                int proxyPort = -1;
                IOException bindError = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    ClientConfig attemptConfig = copyConfig();
                    attemptConfig.mode = "wintun";
                    attemptConfig.rules.domains = new ArrayList<>(snapshot.domains());
                    attemptConfig.rules.ports = new ArrayList<>(snapshot.ports().isEmpty()
                            ? cfg.ports() : snapshot.ports());
                    attemptConfig.transparent.ipCidrs = new ArrayList<>();
                    if (attempt == 1) {
                        attemptConfig.proxy.listenPort = freeLoopbackPort();
                    }
                    attemptConfig.validate();
                    LocalProxyServer candidate = new LocalProxyServer(attemptConfig, token,
                            LocalProxyServer.Mode.parse(mode()));
                    try {
                        proxyPort = candidate.start();
                        newProxy = candidate;
                        break;
                    } catch (IOException e) {
                        bindError = e;
                        candidate.close();
                    }
                }
                if (newProxy == null) {
                    throw bindError == null ? new IOException("无法启动本地代理") : bindError;
                }
                newEngine = new WindowsTunEngine(engineDir, runtimeDir, proxyPort);
                newEngine.start(WindowsTunEngine.Mode.parse(mode()));
                this.localProxy = newProxy;
                this.engine = newEngine;
                this.latencyMs = firstLatency;
                this.state = State.CONNECTED;
                this.connectedAtMs = System.currentTimeMillis();
                this.lastStats = newProxy.stats().snapshot();
                this.lastStatsAtMs = System.currentTimeMillis();
                this.lastError = "";
                startTimer();
                addActivity("handshake", "已连接 · " + ("global".equalsIgnoreCase(mode()) ? "全局模式" : "智能模式")
                        + " · 服务器 " + config.server.host + ":" + config.server.port);
                Log.info("已连接：模式=" + mode() + "，规则版本=" + rulesVersion + "，本地代理端口=" + proxyPort);
            } catch (Exception e) {
                if (newEngine != null) {
                    newEngine.stop();
                }
                if (newProxy != null) {
                    newProxy.close();
                }
                if (controlCreatedHere && newControl != null) {
                    newControl.close();
                }
                if (controlCreatedHere) {
                    this.control = null;
                }
                this.localProxy = null;
                this.engine = null;
                this.state = State.ERROR;
                this.lastError = message(e);
                this.latencyMs = -1;
                addActivity("system", "连接失败：" + this.lastError);
                Log.error("连接失败：" + this.lastError);
                throw e instanceof IOException io ? io : new IOException(this.lastError, e);
            }
        }
    }

    public void disconnect() {
        synchronized (lifecycle) {
            stopTimer();
            WindowsTunEngine currentEngine = engine;
            engine = null;
            LocalProxyServer currentProxy = localProxy;
            localProxy = null;
            ControlClient currentControl = control;
            control = null;
            if (currentEngine != null) {
                currentEngine.stop();
            }
            if (currentProxy != null) {
                currentProxy.close();
            }
            if (currentControl != null) {
                currentControl.close();
            }
            if (state == State.CONNECTED || state == State.CONNECTING || state == State.ERROR) {
                state = State.DISCONNECTED;
            }
            latencyMs = -1;
            speedUpBps = 0;
            speedDownBps = 0;
            activeConnections = 0;
            tunneledConnections = 0;
            directConnections = 0;
            connectedAtMs = 0;
            addActivity("system", "已断开 VPN，系统网络已恢复");
            Log.info("已断开连接");
        }
    }

    /** 智能 / 全局切换：全局模式改变 UDP 策略，需要重启 Wintun 数据面（约 1 秒）。 */
    public String setMode(String requested) throws IOException {
        String next = "global".equalsIgnoreCase(requested) ? "global" : "smart";
        synchronized (lifecycle) {
            if (next.equalsIgnoreCase(mode())) {
                return next;
            }
            WindowsTunEngine currentEngine = engine;
            LocalProxyServer currentProxy = localProxy;
            if (state == State.CONNECTED && currentEngine != null && currentProxy != null) {
                String previous = mode();
                try {
                    currentEngine.restart(WindowsTunEngine.Mode.parse(next));
                    currentProxy.updateMode(LocalProxyServer.Mode.parse(next));
                } catch (IOException e) {
                    try {
                        currentEngine.restart(WindowsTunEngine.Mode.parse(previous));
                        currentProxy.updateMode(LocalProxyServer.Mode.parse(previous));
                    } catch (Exception ignored) {
                    }
                    throw e;
                }
            }
            selectedMode = next;
            addActivity("system", "已切换到" + ("global".equals(next) ? "全局模式" : "智能模式")
                    + ("global".equals(next) ? " · 所有 TCP 流量经服务器，UDP 已阻断" : " · 资源规则命中走服务器，其余直连"));
            Log.info("模式已切换：" + next);
            return next;
        }
    }

    // ------------------------------------------------------------------
    // 服务器权威规则与配置
    // ------------------------------------------------------------------

    private void applyServerState(String serverDefaultMode, long helloRulesVersion, long helloConfigVersion,
                                  ApiMessages.ConfigData cfg, ApiMessages.RulesSnapshot snapshot,
                                  boolean notifyActivity) {
        if (serverDefaultMode != null && !serverDefaultMode.isBlank()) {
            this.defaultMode = "global".equalsIgnoreCase(serverDefaultMode) ? "global" : "smart";
        }
        this.serverConfig = cfg;
        long version = snapshot != null ? snapshot.rulesVersion()
                : cfg != null ? cfg.rulesVersion() : helloRulesVersion;
        List<String> nextDomains = snapshot != null ? snapshot.domains()
                : cfg != null ? cfg.domains() : this.domains;
        List<Integer> nextPorts = snapshot != null ? snapshot.ports()
                : cfg != null ? cfg.ports() : this.ports;
        List<String> nextCidrs = snapshot != null ? snapshot.ipCidrs()
                : cfg != null ? cfg.ipCidrs() : this.ipCidrs;
        applyRules(version, nextDomains, nextPorts, nextCidrs, notifyActivity);
    }

    private void applyRules(long version, List<String> nextDomains, List<Integer> nextPorts,
                            List<String> nextCidrs, boolean activityOnChange) {
        boolean changed = version != rulesVersion
                || !List.copyOf(nextDomains == null ? List.of() : nextDomains).equals(domains)
                || !(nextPorts == null ? List.of() : nextPorts).equals(ports);
        this.rulesVersion = version;
        this.domains = List.copyOf(nextDomains == null ? List.of() : nextDomains);
        this.ports = List.copyOf(nextPorts == null ? List.of() : nextPorts);
        this.ipCidrs = List.copyOf(nextCidrs == null ? List.of() : nextCidrs);
        LocalProxyServer current = localProxy;
        if (current != null) {
            try {
                current.updateRules(this.domains, this.ports);
            } catch (RuntimeException e) {
                Log.warn("本地代理应用服务器规则失败：" + message(e));
            }
        }
        if (changed && activityOnChange) {
            addActivity("rules", "服务器规则已热更新 · v" + version + " · " + domains.size() + " 个域名");
        }
    }

    private void onControlEvent(ApiMessages.ApiEvent event) {
        if (event == null || event.event() == null) {
            return;
        }
        if (ApiMessages.EVENT_RULES_CHANGED.equals(event.event())) {
            try {
                ApiMessages.RulesSnapshot snapshot = ApiMessages.mapper()
                        .treeToValue(event.data(), ApiMessages.RulesSnapshot.class);
                applyRules(snapshot.rulesVersion(), snapshot.domains(), snapshot.ports(), snapshot.ipCidrs(), true);
                Log.info("收到服务器规则热更新：v" + snapshot.rulesVersion() + "，域名 "
                        + snapshot.domains().size() + " 个");
            } catch (Exception e) {
                Log.warn("解析服务器规则事件失败：" + message(e));
            }
        }
    }

    public ApiMessages.RulesSnapshot addRule(String domain) throws IOException {
        synchronized (ruleLock) {
            if (domain == null || domain.isBlank()) {
                throw new IllegalArgumentException("请输入要添加的域名");
            }
            ControlClient c = ensureControl();
            ApiMessages.RulesAddResult result = c.rulesAdd(domain.trim());
            applyRules(result.rulesVersion(), result.domains(), result.ports(), result.ipCidrs(), false);
            addActivity("rules", (result.added() ? "添加 " : "已存在 ") + domain.trim()
                    + " · 已保存到服务器 · 热更新到 " + connectedChannelCount() + " 个通道");
            return new ApiMessages.RulesSnapshot(result.rulesVersion(), result.domains(), result.ports(),
                    result.ipCidrs());
        }
    }

    public ApiMessages.RulesSnapshot removeRule(String domain) throws IOException {
        synchronized (ruleLock) {
            if (domain == null || domain.isBlank()) {
                throw new IllegalArgumentException("缺少要移除的域名");
            }
            ControlClient c = ensureControl();
            ApiMessages.RulesRemoveResult result = c.rulesRemove(domain.trim());
            applyRules(result.rulesVersion(), result.domains(), result.ports(), result.ipCidrs(), false);
            addActivity("rules", (result.removed() ? "移除 " : "已不存在 ") + domain.trim()
                    + " · 已保存到服务器 · 热更新到 " + connectedChannelCount() + " 个通道");
            return new ApiMessages.RulesSnapshot(result.rulesVersion(), result.domains(), result.ports(),
                    result.ipCidrs());
        }
    }

    /** 读取最新服务器规则；未连接时也建立控制连接（不启动 VPN）。 */
    public ApiMessages.RulesSnapshot refreshRules() throws IOException {
        synchronized (ruleLock) {
            ControlClient c = ensureControl();
            ApiMessages.RulesSnapshot snapshot = c.rulesList();
            applyRules(snapshot.rulesVersion(), snapshot.domains(), snapshot.ports(), snapshot.ipCidrs(), false);
            return snapshot;
        }
    }

    public ApiMessages.ConfigData refreshConfig() throws IOException {
        ControlClient c = ensureControl();
        ApiMessages.ConfigData cfg = c.configGet();
        this.serverConfig = cfg;
        this.defaultMode = cfg.defaultMode() == null ? "smart" : cfg.defaultMode();
        return cfg;
    }

    public List<ChannelView> channels() throws IOException {
        ControlClient c = ensureControl();
        ApiMessages.ChannelsData data = c.channelsList();
        List<ChannelView> result = new ArrayList<>();
        for (ApiMessages.ChannelInfo info : data.channels()) {
            if (!info.connected()) {
                continue;
            }
            boolean windows = info.clientId() == null || info.clientId().isBlank()
                    || "windows".equalsIgnoreCase(info.clientId());
            String label = windows ? "Windows VPN · 主通道" : "应用通道 · " + info.clientId();
            result.add(new ChannelView(info.channelId(), label,
                    windows ? "本机接管" : "应用握手",
                    state == State.CONNECTED ? mode() : "—",
                    info.connected() ? "在线" : "已断开",
                    (info.connected() ? "已认证 · " : "离线 · ") + info.remote() + " · 凭据 " + info.credentialId()));
        }
        return result;
    }

    private int connectedChannelCount() {
        try {
            ControlClient c = control;
            if (c != null && c.isConnected()) {
                int count = 0;
                for (ApiMessages.ChannelInfo info : c.channelsList().channels()) {
                    if (info.connected()) {
                        count++;
                    }
                }
                return Math.max(1, count);
            }
        } catch (Exception ignored) {
        }
        return 1;
    }

    /** 若控制连接断开则重连，并读取一次服务器状态；供规则/配置操作使用。 */
    private ControlClient ensureControl() throws IOException {
        synchronized (controlLock) {
            if (closed) {
                throw new IOException("应用已关闭");
            }
            ControlClient current = control;
            if (current != null && current.isConnected()) {
                return current;
            }
            if (current != null) {
                current.close();
            }
            if (!serverConfigured()) {
                throw new IOException("尚未配置服务器连接信息，请先导入连接配置");
            }
            String token = loadToken();
            if (token.isBlank()) {
                throw new IOException("客户端令牌缺失，请重新导入连接配置");
            }
            ControlClient created = new ControlClient(config, token);
            created.addEventListener(this::onControlEvent);
            try {
                created.connect();
                ApiMessages.HelloData hello = created.hello();
                ApiMessages.ConfigData cfg = created.configGet();
                ApiMessages.RulesSnapshot snapshot = created.rulesList();
                applyServerState(hello.defaultMode(), hello.rulesVersion(), hello.configVersion(), cfg, snapshot, false);
                control = created;
                if (selectedMode == null || selectedMode.isBlank()) {
                    selectedMode = hello.defaultMode();
                }
                return created;
            } catch (IOException e) {
                created.close();
                throw e;
            }
        }
    }

    /** 连接中周期 PING：更新延迟；控制连接掉线时后台重连并刷新规则。 */
    private void pingOnce() {
        if (!pingBusy.compareAndSet(false, true)) {
            return;
        }
        try {
            if (state != State.CONNECTED) {
                return;
            }
            ControlClient c = ensureControl();
            long ms = c.ping();
            this.latencyMs = ms;
        } catch (Exception e) {
            this.latencyMs = -1;
            Log.debug("控制通道探活失败：" + message(e));
        } finally {
            pingBusy.set(false);
        }
    }

    private void startTimer() {
        stopTimer();
        lastStatsAtMs = System.currentTimeMillis();
        timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "shadowrelay-metrics");
            t.setDaemon(true);
            return t;
        });
        timer.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
    }

    private void stopTimer() {
        ScheduledExecutorService current = timer;
        timer = null;
        if (current != null) {
            current.shutdownNow();
        }
    }

    private void tick() {
        try {
            LocalProxyServer current = localProxy;
            if (state == State.CONNECTED && current != null) {
                RelayStats.Snapshot snapshot = current.stats().snapshot();
                long now = System.currentTimeMillis();
                double seconds = Math.max(0.2, (now - lastStatsAtMs) / 1000.0);
                long up = snapshot.bytesUp() - lastStats.bytesUp();
                long down = snapshot.bytesDown() - lastStats.bytesDown();
                if (up < 0) {
                    up = 0;
                }
                if (down < 0) {
                    down = 0;
                }
                speedUpBps = Math.round(up / seconds);
                speedDownBps = Math.round(down / seconds);
                activeConnections = (int) snapshot.active();
                tunneledConnections = current.tunneledActive();
                directConnections = current.directActive();
                lastStats = snapshot;
                lastStatsAtMs = now;
                if (++pingCounter >= 2) {
                    pingCounter = 0;
                    Thread.ofVirtual().name("shadowrelay-ping").start(this::pingOnce);
                }
            } else {
                speedUpBps = 0;
                speedDownBps = 0;
                activeConnections = 0;
                tunneledConnections = 0;
                directConnections = 0;
            }
        } catch (Throwable t) {
            Log.debug("采样指标失败：" + message(t));
        }
    }

    public void setTheme(String requested) {
        String next = "dark".equalsIgnoreCase(requested) ? "dark" : "light";
        this.theme = next;
        this.uiPreferences.theme = next;
        this.uiPreferences.save(configDir);
    }

    public String elevateMessage() {
        return "请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd（或 ShadowRelay.exe）；"
                + "Wintun 虚拟网卡与系统路由接管必须由管理员权限完成。";
    }

    public void addActivity(String type, String text) {
        synchronized (activity) {
            activity.addFirst(new ActivityEvent(nowTime(), type, text));
            while (activity.size() > 120) {
                activity.removeLast();
            }
        }
    }

    private static String nowTime() {
        return LocalTime.now().format(TIME);
    }

    private static int freeLoopbackPort() throws IOException {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1,
                java.net.InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private static String message(Throwable error) {
        Throwable current = error;
        String message = null;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
            if (current.getCause() == null || current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stopTimer();
        try {
            disconnect();
        } catch (RuntimeException e) {
            Log.warn("关闭时断开连接失败：" + message(e));
        }
        try {
            instanceLock.release();
        } catch (IOException ignored) {
        }
        try {
            lockChannel.close();
        } catch (IOException ignored) {
        }
    }
}
