package org.shadowrelay.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.shadowrelay.core.config.Bootstrap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.JsonSupport;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.proxy.LocalProxyServer;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.platform.SystemProxyController;
import org.shadowrelay.platform.linux.LinuxSystemProxy;
import org.shadowrelay.platform.windows.WindowsSystemProxy;
import org.shadowrelay.platform.windows.WindowsTransparentProxy;

/**
 * 客户端应用控制器：被 Swing 界面与 Linux 终端菜单共用，不依赖任何界面类型。
 * 负责配置、令牌、连接生命周期、系统代理恢复与运行统计。
 */
public final class ClientApp implements AutoCloseable {
    public enum State {
        DISCONNECTED, CONNECTING, CONNECTED, ERROR
    }

    public record ProbeResult(boolean ok, long latencyMs, String message) {
    }

    private final Object lifecycle = new Object();
    private final Path configPath;
    private final Path configDir;
    private final ConfigStore<ClientConfig> store;
    private final SystemProxyController systemProxy;
    private final FileChannel lockChannel;
    private final FileLock instanceLock;
    private ClientConfig config;
    private LocalProxyServer proxy;
    private WindowsTransparentProxy transparentProxy;
    private volatile State state = State.DISCONNECTED;
    private volatile String lastError = "";
    private volatile long lastLatencyMs = -1;
    private volatile boolean closed;

    public static ClientApp open(Path configPath) throws IOException {
        Path absolute = configPath.toAbsolutePath().normalize();
        Path dir = absolute.getParent();
        if (dir == null) {
            throw new IOException("配置文件路径非法");
        }
        Files.createDirectories(dir);
        ConfigStore<ClientConfig> store = new ConfigStore<>(ClientConfig.class, absolute);
        ClientConfig config;
        java.util.Optional<ClientConfig> loaded = store.load();
        if (loaded.isPresent()) {
            try {
                config = loaded.get().validate();
            } catch (IllegalArgumentException e) {
                throw new IOException("配置文件无效：" + e.getMessage(), e);
            }
        } else {
            config = new ClientConfig();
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
        Log.configure(config.logging.level, dir.resolve(config.logging.file).normalize());
        ClientApp app = new ClientApp(absolute, config, store, channel, lock);
        app.cleanupStaleProxy();
        return app;
    }

    private ClientApp(Path configPath, ClientConfig config, ConfigStore<ClientConfig> store,
                      FileChannel lockChannel, FileLock instanceLock) {
        this.configPath = configPath;
        this.configDir = configPath.getParent();
        this.config = config;
        this.store = store;
        this.lockChannel = lockChannel;
        this.instanceLock = instanceLock;
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        this.systemProxy = os.contains("win")
                ? new WindowsSystemProxy(configDir.resolve("proxy-state.properties"))
                : new LinuxSystemProxy();
    }

    public Path configPath() {
        return configPath;
    }

    public Path configDir() {
        return configDir;
    }

    public SystemProxyController systemProxy() {
        return systemProxy;
    }

    public String pacHint() {
        LocalProxyServer current = proxy;
        String url = current != null ? current.pacUrl()
                : "http://" + config.proxy.listenHost + ":" + config.proxy.listenPort + "/proxy.pac";
        return systemProxy.pacHint(url);
    }

    public Path tokenFile() {
        String relative = config.auth == null || config.auth.tokenFile == null || config.auth.tokenFile.isBlank()
                ? "secrets/client.token" : config.auth.tokenFile;
        return configDir.resolve(relative).normalize();
    }

    public synchronized ClientConfig config() {
        return config;
    }

    public synchronized ClientConfig copyConfig() {
        ObjectMapper mapper = JsonSupport.mapper();
        try {
            return mapper.readValue(mapper.writeValueAsBytes(config), ClientConfig.class);
        } catch (IOException e) {
            throw new IllegalStateException("无法复制配置", e);
        }
    }

    /** 保存已经通过校验的配置变更。连接期间不允许修改，避免运行中的代理与配置不一致。 */
    public synchronized void updateConfig(ClientConfig candidate) throws IOException {
        synchronized (lifecycle) {
            if (state == State.CONNECTED || state == State.CONNECTING) {
                throw new IllegalStateException("请先断开连接再修改配置");
            }
            candidate.validate();
            store.save(candidate);
            this.config = candidate;
            Log.info("配置已自动保存：" + configPath);
        }
    }

    public synchronized String loadToken() {
        try {
            return TokenStore.load(tokenFile());
        } catch (IOException e) {
            return "";
        }
    }

    public synchronized void saveToken(String token) throws IOException {
        TokenStore.save(tokenFile(), token);
    }

    public State state() {
        return state;
    }

    public String lastError() {
        return lastError;
    }

    public long lastLatencyMs() {
        return lastLatencyMs;
    }

    public RelayStats.Snapshot stats() {
        RelayStats.Snapshot p = proxy == null ? new RelayStats.Snapshot(0, 0, 0, 0, 0, 0)
                : proxy.stats().snapshot();
        RelayStats.Snapshot t = transparentProxy == null ? new RelayStats.Snapshot(0, 0, 0, 0, 0, 0)
                : transparentProxy.stats().snapshot();
        if (proxy == null && transparentProxy == null) {
            return p;
        }
        return new RelayStats.Snapshot(p.active() + t.active(), p.total() + t.total(),
                p.succeeded() + t.succeeded(), p.failed() + t.failed(),
                p.bytesUp() + t.bytesUp(), p.bytesDown() + t.bytesDown());
    }

    public int localProxyPort() {
        LocalProxyServer current = proxy;
        return current == null ? config.proxy.listenPort : current.port();
    }

    public boolean transparentRunning() {
        WindowsTransparentProxy current = transparentProxy;
        return current != null && current.isRunning();
    }

    public int transparentRelayPort() {
        WindowsTransparentProxy current = transparentProxy;
        return current == null ? 0 : current.relayPort();
    }

    public void cleanupStaleProxy() {
        try {
            systemProxy.restoreIfOwned();
            Log.debug("已检查并清理可能残留的系统代理配置");
        } catch (IOException | RuntimeException e) {
            Log.warn("清理残留系统代理失败：" + friendlyMessage(e));
        }
    }

    /** 不保存配置的节点探测；token 只在内存中使用。 */
    public static ProbeResult probe(ClientConfig candidate, String token) {
        try {
            ClientConfig copy = JsonSupport.mapper().convertValue(candidate, ClientConfig.class);
            copy.validate();
            if (token == null || token.trim().isEmpty()) {
                return new ProbeResult(false, -1, "请先填写客户端令牌");
            }
            long latency = new TunnelClient(copy, token.trim()).probe();
            return new ProbeResult(true, latency,
                    "节点可用：TLS 证书指纹与令牌认证均通过，往返约 " + latency + " ms");
        } catch (IOException | RuntimeException e) {
            return new ProbeResult(false, -1, friendlyMessage(e));
        }
    }

    /**
     * 规则在线热更新：连接中时先把新白名单通过 RULE_SYNC 帧发给服务端热替换并持久化，
     * 服务端成功后才写本机配置、热更新本地 HTTP 代理/PAC 与透明 NAT 规则。
     * 服务端不可达或拒绝时，本地保持原规则不变，避免两端规则不一致。
     */
    public synchronized void applyRuleChanges(ClientConfig candidate) throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                throw new IOException("应用已关闭");
            }
            candidate.validate();
            boolean live = state == State.CONNECTED && proxy != null;
            if (live) {
                String token = TokenStore.load(tokenFile());
                if (token.isBlank()) {
                    throw new IOException("客户端令牌缺失，无法同步服务端规则");
                }
                TunnelClient tunnel = new TunnelClient(candidate, token);
                String message = tunnel.syncRules(candidate.rules.domains,
                        candidate.transparent.ipCidrs, candidate.rules.ports);
                Log.info("服务器白名单已热更新：" + message);
                store.save(candidate);
                LocalProxyServer local = proxy;
                if (local != null) {
                    local.updateRules(candidate);
                    if (candidate.proxy.autoConfigureSystemProxy && systemProxy.supportsAutomaticProxy()) {
                        try {
                            systemProxy.applyPac(local.pacUrl());
                        } catch (IOException | RuntimeException e) {
                            Log.warn("规则已生效，但通知浏览器刷新 PAC 失败：" + friendlyMessage(e));
                        }
                    }
                }
                WindowsTransparentProxy transparent = transparentProxy;
                if (transparent != null && transparent.isRunning()) {
                    transparent.updateRules(candidate);
                }
                this.config = candidate;
                Log.info("本机规则已热更新：域名 " + candidate.rules.domains
                        + "，IP/CIDR " + candidate.transparent.ipCidrs
                        + "，端口 " + candidate.rules.ports);
            } else {
                store.save(candidate);
                this.config = candidate;
                Log.info("规则已保存到本机；下次连接时会自动通过 RULE_SYNC 热同步到服务器");
            }
        }
    }

    /** 验证节点并启动本地代理；如启用系统代理则安装 PAC。失败时保证清理半启动状态。 */
    public void start() throws IOException {
        synchronized (lifecycle) {
            if (closed) {
                throw new IOException("应用已关闭");
            }
            if (proxy != null && state == State.CONNECTED) {
                return;
            }
            state = State.CONNECTING;
            lastError = "";
            LocalProxyServer local = null;
            WindowsTransparentProxy transparent = null;
            try {
                config.validate();
                String token = TokenStore.load(tokenFile());
                if (token.isBlank()) {
                    throw new IOException("尚未配置客户端令牌：请在“连接设置”中导入连接配置或填写令牌");
                }
                Log.info("正在验证香港节点 " + config.server.host + ":" + config.server.port + " ...");
                TunnelClient tunnel = new TunnelClient(config, token);
                long latency = tunnel.probe();
                lastLatencyMs = latency;
                Log.info("节点可用：TLS 证书指纹与令牌认证通过，延迟约 " + latency + " ms");
                String syncMessage = tunnel.syncRules(config.rules.domains,
                        config.transparent.ipCidrs, config.rules.ports);
                Log.info("服务器白名单已热同步：" + syncMessage);
                local = new LocalProxyServer(config, token);
                local.start();
                if (config.transparent.enabled) {
                    transparent = new WindowsTransparentProxy(config, token);
                    transparent.start();
                }
                if (config.proxy.autoConfigureSystemProxy) {
                    if (systemProxy.supportsAutomaticProxy()) {
                        systemProxy.applyPac(local.pacUrl());
                        Log.info("已设置系统自动代理（PAC）：" + local.pacUrl());
                    } else {
                        Log.info(systemProxy.pacHint(local.pacUrl()));
                    }
                } else {
                    Log.info("已按配置跳过自动设置系统代理；本地代理监听 " + config.proxy.listenHost
                            + ":" + local.port() + "，PAC=" + local.pacUrl());
                }
                this.proxy = local;
                this.transparentProxy = transparent;
                this.state = State.CONNECTED;
                this.lastError = "";
                Log.info("已连接。浏览器代理已就绪"
                        + (config.transparent.enabled ? "；透明 IP 模式已启用（管理员）" : "")
                        + "。请在 Edge 中打开 https://www.pixiv.net/（无需手工配置浏览器代理）");
            } catch (IOException | RuntimeException e) {
                if (transparent != null) {
                    transparent.close();
                }
                if (local != null) {
                    local.close();
                }
                try {
                    systemProxy.restore();
                } catch (IOException | RuntimeException restoreError) {
                    Log.warn("回滚系统代理失败：" + friendlyMessage(restoreError));
                }
                this.proxy = null;
                this.transparentProxy = null;
                this.state = State.ERROR;
                this.lastError = friendlyMessage(e);
                Log.error("连接失败：" + this.lastError);
                if (e instanceof IOException io) {
                    throw io;
                }
                throw new IOException(this.lastError, e);
            }
        }
    }

    public void stop() {
        synchronized (lifecycle) {
            LocalProxyServer local = proxy;
            proxy = null;
            WindowsTransparentProxy transparent = transparentProxy;
            transparentProxy = null;
            if (transparent != null) {
                transparent.close();
            }
            if (local != null) {
                local.close();
            }
            try {
                systemProxy.restore();
            } catch (IOException | RuntimeException e) {
                Log.warn("恢复系统代理失败：" + friendlyMessage(e));
            }
            if (state == State.CONNECTED || state == State.CONNECTING) {
                state = State.DISCONNECTED;
            }
            Log.info("已断开连接");
        }
    }

    /** 导入服务端生成的 client-bootstrap.json；原始令牌写入独立令牌文件，不进入 client.json。 */
    public synchronized void importBootstrap(Path bootstrapFile) throws IOException {
        synchronized (lifecycle) {
            if (state == State.CONNECTED || state == State.CONNECTING) {
                throw new IllegalStateException("请先断开连接再导入配置");
            }
            Bootstrap bootstrap;
            try {
                bootstrap = Bootstrap.load(bootstrapFile).validate();
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IOException("导入文件不是有效的连接配置：" + e.getOriginalMessage(), e);
            }
            ClientConfig candidate = copyConfig();
            candidate.server.host = bootstrap.serverHost;
            candidate.server.port = bootstrap.serverPort;
            candidate.server.tlsCertSha256 = bootstrap.tlsCertSha256;
            candidate.rules.domains = new java.util.ArrayList<>(bootstrap.domains);
            candidate.rules.ports = new java.util.ArrayList<>(bootstrap.ports);
            if (candidate.transparent == null) {
                candidate.transparent = new ClientConfig.Transparent();
            }
            candidate.transparent.ipCidrs = new java.util.ArrayList<>(bootstrap.ipCidrs);
            if (candidate.auth == null) {
                candidate.auth = new ClientConfig.Auth();
            }
            if (candidate.auth.tokenFile == null || candidate.auth.tokenFile.isBlank()) {
                candidate.auth.tokenFile = "secrets/client.token";
            }
            candidate.validate();
            Path targetToken = candidate.auth.tokenFile == null ? null : configDir.resolve(candidate.auth.tokenFile).normalize();
            TokenStore.save(targetToken, bootstrap.token);
            store.save(candidate);
            this.config = candidate;
            Log.info("已导入连接配置：" + candidate.server.host + ":" + candidate.server.port
                    + "，令牌已保存到受保护的文件");
        }
    }

    private static String friendlyMessage(Throwable error) {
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
        stop();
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
