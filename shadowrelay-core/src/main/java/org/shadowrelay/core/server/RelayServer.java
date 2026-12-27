package org.shadowrelay.core.server;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.shadowrelay.core.api.ApiMessages;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.FrameRelay;
import org.shadowrelay.core.net.PublicUpstreamConnector;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.net.UpstreamException;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.core.tls.TlsSupport;
import org.shadowrelay.protocol.ControlPayloads;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.ProtocolException;
import org.shadowrelay.protocol.RelayStatus;

/**
 * 香港服务器端：TLS 1.3 监听、令牌认证、目标白名单、DNS/公网校验、上游连接与帧中继。
 *
 * <p>同一 TLS 端口按首帧类型分流：</p>
 * <ul>
 *   <li>PING / OPEN / RULE_SYNC：旧版一次性控制连接，保持兼容；</li>
 *   <li>OPEN_GLOBAL：全局模式 OPEN，跳过白名单但保留认证与公网/SSRF 校验（受 policy.allowGlobal 控制）；</li>
 *   <li>API_REQUEST：控制 API 持久连接，服务端权威保存规则与配置，并向所有已认证控制会话广播规则变更。</li>
 * </ul>
 *
 * <p>规则集（域名 / IP-CIDR / 端口）保存在服务端 server.json 中：控制 API 的 rules.add/remove、
 * 兼容的 RULE_SYNC 与离线控制台编辑都走同一份 {@link ServerConfig#policy}，写入时原子替换文件，
 * 失败回滚内存并保持版本号不变。</p>
 */
public final class RelayServer implements AutoCloseable {
    /** channels.list 保留的通道总数上限（含已断开会话）；超出时按建立顺序淘汰最早的已断开会话。 */
    private static final int MAX_CHANNELS_RETAINED = 128;
    /** 控制 API 域名规则上限，与 ServerConfig 校验、RULE_SYNC 的上限保持一致。 */
    private static final int MAX_RULES_DOMAINS = 256;

    private final Path baseDir;
    private final Path configFile;
    private final ServerConfig config;
    private final UpstreamConnector connector;
    private final boolean ownsConnector;
    private final RelayStats stats = new RelayStats();
    /** 保护 config.policy、rulesVersion、configVersion 的读写一致性（规则判定、快照、变更与回滚）。 */
    private final Object policyLock = new Object();
    /** 已认证控制会话登记表：channelId → 会话。断开的会话保留（connected=false）供 channels.list 展示。 */
    private final Map<String, ControlSession> controlSessions = new ConcurrentHashMap<>();
    /** 通道编号发生器：每个新建的 API 控制会话分配一个单调递增、永不复用的编号。 */
    private final AtomicLong channelSequence = new AtomicLong();
    private final Semaphore permits;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean running;
    private volatile boolean started;
    /** 实际绑定端口（配置 listen.port=0 时由系统分配），供 config.get 计算生效的 publicPort。 */
    private volatile int boundPort;
    private SSLServerSocket listener;
    private Thread acceptThread;

    public RelayServer(Path baseDir, ServerConfig config) {
        this(baseDir, config, baseDir.resolve("server.json"), new PublicUpstreamConnector(), true);
    }

    /** 生产用：规则热同步后写回指定的 server.json。 */
    public RelayServer(Path baseDir, ServerConfig config, Path configFile) {
        this(baseDir, config, configFile, new PublicUpstreamConnector(), true);
    }

    /** 测试用：允许注入连接器（例如指向本地回显端口）。 */
    public RelayServer(Path baseDir, ServerConfig config, UpstreamConnector connector) {
        this(baseDir, config, baseDir.resolve("server.json"), connector, false);
    }

    private RelayServer(Path baseDir, ServerConfig config, Path configFile, UpstreamConnector connector,
                        boolean ownsConnector) {
        this.baseDir = baseDir.toAbsolutePath().normalize();
        this.configFile = configFile.toAbsolutePath().normalize();
        this.config = config.validate();
        this.connector = connector;
        this.ownsConnector = ownsConnector;
        this.permits = new Semaphore(this.config.limits.maxConnections);
    }

    public RelayStats stats() {
        return stats;
    }

    /** 启动监听并返回实际绑定的端口（配置端口为 0 时由系统分配）。 */
    public int start() throws IOException {
        if (started) {
            throw new IllegalStateException("服务端已经启动");
        }
        SSLContext context;
        try {
            context = TlsSupport.createServerContext(
                    baseDir.resolve(config.tls.certFile), baseDir.resolve(config.tls.keyFile));
        } catch (GeneralSecurityException e) {
            throw new IOException("无法加载 TLS 证书或私钥：" + e.getMessage(), e);
        }
        try {
            listener = TlsSupport.createServerSocket(context, config.listen.host, config.listen.port);
        } catch (IOException e) {
            throw new IOException("无法监听 " + config.listen.host + ":" + config.listen.port
                    + "：" + e.getMessage(), e);
        }
        running = true;
        started = true;
        boundPort = listener.getLocalPort();
        Log.info("服务端已启动：TLS 1.3 监听 " + config.listen.host + ":" + listener.getLocalPort()
                + "，允许域名 " + config.policy.allowedDomainSuffixes
                + "，允许 IP/CIDR " + config.policy.allowedIpCidrs
                + "，允许端口 " + config.policy.allowedPorts
                + "，默认模式 " + config.defaultMode
                + "，允许全局模式 " + config.policy.allowGlobal
                + "，规则版本 " + config.rulesVersion
                + "，配置版本 " + config.configVersion
                + "，最大并发 " + config.limits.maxConnections);
        acceptThread = Thread.ofPlatform().daemon(true).name("shadowrelay-accept").start(this::acceptLoop);
        return listener.getLocalPort();
    }

    public void await() throws InterruptedException {
        stopped.await();
    }

    private void acceptLoop() {
        try {
            while (running) {
                SSLSocket tls;
                try {
                    tls = (SSLSocket) listener.accept();
                } catch (SocketException e) {
                    if (running) {
                        Log.warn("接受连接失败：" + safeMessage(e));
                    }
                    if (listener.isClosed() || !running) {
                        break;
                    }
                    continue;
                } catch (IOException e) {
                    if (running) {
                        Log.warn("接受连接失败：" + safeMessage(e));
                    }
                    continue;
                }
                if (!permits.tryAcquire()) {
                    Log.warn("并发连接已达上限 " + config.limits.maxConnections + "，暂时拒绝新连接");
                    closeQuietly(tls);
                    continue;
                }
                stats.connectionOpened();
                activeSockets.add(tls);
                try {
                    workers.submit(() -> serve(tls));
                } catch (RejectedExecutionException e) {
                    activeSockets.remove(tls);
                    closeQuietly(tls);
                    permits.release();
                    stats.connectionClosed(false);
                }
            }
        } catch (Throwable t) {
            if (running) {
                Log.error("服务端监听循环异常退出：" + safeMessage(t));
            }
        } finally {
            running = false;
            stopped.countDown();
        }
    }

    private void serve(SSLSocket tls) {
        boolean success = false;
        try {
            tls.setUseClientMode(false);
            tls.setEnabledProtocols(new String[]{TlsSupport.TLS13});
            tls.setTcpNoDelay(true);
            tls.setSoTimeout(config.timeouts.handshakeMs);
            tls.startHandshake();
            success = handleConnection(tls);
        } catch (Throwable t) {
            if (running) {
                Log.warn("处理来自 " + peer(tls) + " 的连接失败：" + safeMessage(t));
            }
        } finally {
            activeSockets.remove(tls);
            closeQuietly(tls);
            permits.release();
            stats.connectionClosed(success);
        }
    }

    private boolean handleConnection(SSLSocket tls) throws IOException {
        DataInputStream in = new DataInputStream(tls.getInputStream());
        DataOutputStream out = new DataOutputStream(tls.getOutputStream());
        Frame first = FrameIO.read(in, config.limits.frameBytes);
        if (first.type() == Protocol.TYPE_PING) {
            return handlePing(first, out, peer(tls));
        }
        if (first.type() == Protocol.TYPE_OPEN) {
            return handleOpen(first, in, out, tls, peer(tls), false);
        }
        if (first.type() == Protocol.TYPE_OPEN_GLOBAL) {
            return handleOpen(first, in, out, tls, peer(tls), true);
        }
        if (first.type() == Protocol.TYPE_RULE_SYNC) {
            return handleRuleSync(first, out, peer(tls));
        }
        if (first.type() == Protocol.TYPE_API_REQUEST) {
            return handleApi(first, in, out, tls, peer(tls));
        }
        Log.warn("协议错误：来自 " + peer(tls)
                + " 的首帧不是 OPEN、OPEN_GLOBAL、PING、RULE_SYNC 或 API_REQUEST（type=" + first.type() + "）");
        return false;
    }

    private boolean handlePing(Frame first, DataOutputStream out, String remote) throws IOException {
        ControlPayloads.PingRequest ping;
        try {
            ping = ControlPayloads.PingRequest.decode(first.payload());
        } catch (ProtocolException e) {
            Log.warn("PING 格式错误，remote=" + remote + "：" + e.getMessage());
            return false;
        }
        String credential = authenticate(ping.token());
        RelayStatus status = credential == null ? RelayStatus.AUTH_FAILED : RelayStatus.OK;
        FrameIO.write(out, Protocol.TYPE_PONG, new ControlPayloads.Pong(ping.nonce(), status).encode());
        if (credential == null) {
            Log.warn("节点探活认证失败，remote=" + remote);
            return false;
        }
        Log.debug("节点探活成功，client=" + credential + "，remote=" + remote);
        return true;
    }

    /**
     * OPEN（type=1）与 OPEN_GLOBAL（type=13）共用的打开逻辑。
     * openGlobal=true 时跳过域名/端口/CIDR 白名单，但仍校验令牌、域名/IP 合法性，并依赖出口连接器
     * （生产为 {@link PublicUpstreamConnector}）在 DNS 解析后拒绝非公网地址，保证 SSRF 防护不被绕过。
     */
    private boolean handleOpen(Frame first, DataInputStream in, DataOutputStream out,
                               SSLSocket tls, String remote, boolean openGlobal) throws IOException {
        String kind = openGlobal ? "OPEN_GLOBAL" : "OPEN";
        ControlPayloads.OpenRequest request;
        try {
            request = ControlPayloads.OpenRequest.decode(first.payload());
        } catch (ProtocolException e) {
            Log.warn(kind + " 格式错误，remote=" + remote + "：" + e.getMessage());
            return false;
        }
        long connId = request.connId();
        String id = Long.toUnsignedString(connId, 16);
        String credential = authenticate(request.token());
        if (credential == null) {
            Log.warn(kind + " 连接 #" + id + " 认证失败，remote=" + remote);
            sendResult(out, connId, RelayStatus.AUTH_FAILED, null);
            return false;
        }
        if (openGlobal && !isGlobalAllowed()) {
            Log.warn("连接 #" + id + " 请求了全局模式，但服务端 policy.allowGlobal=false，client=" + credential);
            sendResult(out, connId, RelayStatus.FORBIDDEN_TARGET, "服务端未开启全局模式（policy.allowGlobal=false）");
            return false;
        }
        String host;
        int port = request.port();
        if (request.addressType() == Protocol.ADDRESS_DOMAIN) {
            try {
                host = HostRules.normalizeDomain(request.address());
            } catch (IllegalArgumentException e) {
                Log.warn("连接 #" + id + " 目标域名非法：" + e.getMessage());
                sendResult(out, connId, RelayStatus.BAD_REQUEST, "目标域名格式非法");
                return false;
            }
            if (!openGlobal && !isDomainAllowed(host, port)) {
                Log.warn("连接 #" + id + " 目标不在白名单，client=" + credential + "，target=" + host + ":" + port);
                sendResult(out, connId, RelayStatus.FORBIDDEN_TARGET, "目标域名或端口不在服务端允许列表中");
                return false;
            }
        } else if (request.addressType() == Protocol.ADDRESS_IPV4) {
            try {
                host = IpRules.normalizeIpv4Target(request.address());
            } catch (IllegalArgumentException e) {
                Log.warn("连接 #" + id + " 目标 IP 非法：" + e.getMessage());
                sendResult(out, connId, RelayStatus.BAD_REQUEST, "目标 IPv4 地址格式非法或不是公网地址");
                return false;
            }
            if (!openGlobal && !isIpv4Allowed(host, port)) {
                Log.warn("连接 #" + id + " 目标不在 IP/CIDR 白名单，client=" + credential + "，target=" + host + ":" + port);
                sendResult(out, connId, RelayStatus.FORBIDDEN_TARGET, "目标 IP/CIDR 或端口不在服务端允许列表中");
                return false;
            }
        } else {
            Log.warn("连接 #" + id + " 使用了不支持的目标地址类型 " + request.addressType());
            sendResult(out, connId, RelayStatus.BAD_REQUEST, "当前版本只支持域名或 IPv4 目标");
            return false;
        }
        long start = System.nanoTime();
        Socket upstream;
        try {
            upstream = connector.connect(host, port, config.timeouts.connectMs);
        } catch (UpstreamException e) {
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            Log.warn("连接 #" + id + " 打开上游失败，target=" + host + ":" + port + "，status="
                    + e.status() + "，耗时=" + elapsed + "ms，原因=" + safeMessage(e));
            sendResult(out, connId, e.status(), e.getMessage());
            return false;
        } catch (IOException | RuntimeException e) {
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            Log.warn("连接 #" + id + " 打开上游异常，target=" + host + ":" + port + "，耗时=" + elapsed
                    + "ms，原因=" + safeMessage(e));
            sendResult(out, connId, RelayStatus.CONNECT_FAILED, "连接目标失败");
            return false;
        }
        try {
            upstream.setTcpNoDelay(true);
            upstream.setSoTimeout(config.timeouts.idleMs);
            tls.setSoTimeout(config.timeouts.idleMs);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            sendResult(out, connId, RelayStatus.OK, null);
            Log.info("连接 #" + id + " 已打开，client=" + credential + (openGlobal ? "，mode=global" : "")
                    + "，target=" + host + ":" + port
                    + "，upstream=" + upstream.getInetAddress().getHostAddress() + ":" + upstream.getPort()
                    + "，建连=" + elapsed + "ms");
            try {
                FrameRelay.Outcome outcome = FrameRelay.relay(upstream, tls, in, out,
                        config.limits.frameBytes, "sr-" + id, stats.downCounter(), stats.upCounter());
                Log.info("连接 #" + id + " 正常结束，target=" + host + ":" + port
                        + "，上行=" + outcome.framesToRawBytes() + "B，下行=" + outcome.rawToFramesBytes() + "B");
            } catch (IOException e) {
                Log.info("连接 #" + id + " 已关闭，target=" + host + ":" + port + "，原因=" + safeMessage(e));
            }
            return true;
        } finally {
            closeQuietly(upstream);
        }
    }

    private String authenticate(String token) {
        String presented = Hashes.sha256Hex(token);
        for (ServerConfig.ClientCredential credential : config.auth.clients) {
            if (Hashes.constantTimeEquals(presented, credential.tokenSha256)) {
                return credential.id;
            }
        }
        return null;
    }

    private boolean isDomainAllowed(String host, int port) {
        synchronized (policyLock) {
            return config.policy.allowedPorts.contains(port)
                    && HostRules.matchesAny(config.policy.allowedDomainSuffixes, host);
        }
    }

    private boolean isIpv4Allowed(String ipv4, int port) {
        synchronized (policyLock) {
            if (!config.policy.allowedPorts.contains(port)) {
                return false;
            }
            int ip = IpRules.parseIpv4(ipv4);
            for (String cidr : config.policy.allowedIpCidrs) {
                if (IpRules.matches(cidr, ip)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 全局模式开关（policy.allowGlobal）：关闭时 OPEN_GLOBAL 一律拒绝。 */
    private boolean isGlobalAllowed() {
        synchronized (policyLock) {
            return config.policy.allowGlobal;
        }
    }

    /** RULE_SYNC：客户端把完整目标白名单发来，服务端鉴权后热替换并持久化；失败自动回滚。 */
    private boolean handleRuleSync(Frame first, DataOutputStream out, String remote) throws IOException {
        ControlPayloads.RuleSyncRequest request;
        try {
            request = ControlPayloads.RuleSyncRequest.decode(first.payload());
        } catch (ProtocolException e) {
            Log.warn("RULE_SYNC 格式错误，remote=" + remote + "：" + e.getMessage());
            return false;
        }
        String credential = authenticate(request.token());
        if (credential == null) {
            Log.warn("规则热同步认证失败，remote=" + remote);
            FrameIO.write(out, Protocol.TYPE_RULE_SYNC_RESULT,
                    new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.AUTH_FAILED, null).encode());
            return false;
        }
        ControlPayloads.RuleSyncResult result;
        try {
            result = applyRuleSync(request, credential);
        } catch (IllegalArgumentException e) {
            result = new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.BAD_REQUEST,
                    e.getMessage() == null ? "规则格式错误" : e.getMessage());
        } catch (IOException e) {
            result = new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.INTERNAL_ERROR,
                    "规则已校验但写入服务端配置失败，已回滚：" + safeMessage(e));
        } catch (RuntimeException e) {
            result = new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.INTERNAL_ERROR,
                    "规则热更新失败：" + safeMessage(e));
        }
        FrameIO.write(out, Protocol.TYPE_RULE_SYNC_RESULT, result.encode());
        if (result.status() == RelayStatus.OK) {
            Log.info("规则热同步成功，client=" + credential + "，remote=" + remote + "：" + result.message());
            return true;
        }
        Log.warn("规则热同步失败，client=" + credential + "，remote=" + remote + "，status="
                + result.status() + "：" + result.message());
        return false;
    }

    /**
     * RULE_SYNC 的服务端实现（旧协议兼容）：完整替换白名单并原子持久化。
     * 与现有规则一致时视为幂等成功（不写盘、不递增版本、不广播）；有变化时递增 rulesVersion 与
     * configVersion，写盘成功后向所有已认证控制会话广播 rules.changed。
     */
    private ControlPayloads.RuleSyncResult applyRuleSync(ControlPayloads.RuleSyncRequest request, String credential)
            throws IOException {
        List<String> domains = new ArrayList<>();
        for (String raw : request.domains()) {
            domains.add(HostRules.normalizeDomain(raw));
        }
        List<String> cidrs = new ArrayList<>();
        for (String raw : request.ipv4Cidrs()) {
            cidrs.add(IpRules.normalizeCidr(raw));
        }
        Set<Integer> ports = new TreeSet<>();
        for (Integer port : request.ports()) {
            if (port == null || port < 1 || port > 65_535) {
                throw new IllegalArgumentException("目标端口必须在 1–65535 之间");
            }
            ports.add(port);
        }
        List<String> normalizedDomains = new ArrayList<>(new LinkedHashSet<>(domains));
        List<String> normalizedCidrs = new ArrayList<>(new LinkedHashSet<>(cidrs));
        if (normalizedDomains.size() > MAX_RULES_DOMAINS || normalizedCidrs.size() > MAX_RULES_DOMAINS
                || ports.size() > 64) {
            throw new IllegalArgumentException("规则数量超过服务端上限");
        }
        if (normalizedDomains.isEmpty() && normalizedCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要保留一个允许的域名或 IP/CIDR 目标");
        }
        if (ports.isEmpty()) {
            throw new IllegalArgumentException("至少需要保留一个允许的目标端口");
        }
        String message;
        ApiMessages.RulesSnapshot snapshot = null;
        synchronized (policyLock) {
            RuleState before = captureRulesLocked();
            List<Integer> sortedPorts = new ArrayList<>(ports);
            boolean unchanged = new LinkedHashSet<>(before.domains()).equals(new LinkedHashSet<>(normalizedDomains))
                    && new LinkedHashSet<>(before.ipCidrs()).equals(new LinkedHashSet<>(normalizedCidrs))
                    && before.ports().equals(sortedPorts);
            if (unchanged) {
                message = "白名单与现有规则一致，无需更新（client=" + credential + "）：rulesVersion="
                        + config.rulesVersion;
            } else {
                config.policy.allowedDomainSuffixes = normalizedDomains;
                config.policy.allowedIpCidrs = normalizedCidrs;
                config.policy.allowedPorts = sortedPorts;
                config.rulesVersion = before.rulesVersion() + 1;
                config.configVersion = before.configVersion() + 1;
                try {
                    config.validate();
                    new ConfigStore<>(ServerConfig.class, configFile).save(config);
                } catch (IOException | RuntimeException e) {
                    restoreRulesLocked(before);
                    throw e;
                }
                snapshot = snapshotLocked();
                message = "已热更新白名单（client=" + credential + "）：域名 "
                        + config.policy.allowedDomainSuffixes.size() + " 个，IP/CIDR "
                        + config.policy.allowedIpCidrs.size() + " 条，端口 " + config.policy.allowedPorts
                        + "，rulesVersion=" + config.rulesVersion;
            }
        }
        if (snapshot != null) {
            broadcastRulesChanged(snapshot, "RULE_SYNC");
        }
        return new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.OK, message);
    }

    // ------------------------------------------------------------------
    // 控制 API：持久控制连接（TYPE_API_REQUEST / API_RESPONSE / API_EVENT）
    // ------------------------------------------------------------------

    /**
     * 已认证的控制会话。一个 TLS 连接对应一个通道；断开后对象仍保留在 controlSessions 中
     * （connected=false），供 channels.list 展示历史通道，直到超出保留上限被淘汰。
     */
    private final class ControlSession {
        private final long seq;
        private final String channelId;
        private final String credentialId;
        private final String remote;
        private final SSLSocket socket;
        private final DataOutputStream out;
        /** 保护该会话的输出流：自身的响应与其它线程广播的事件都经此锁串行写帧，避免帧交错。 */
        private final Object writeLock = new Object();
        private volatile String clientId;
        private volatile long lastSeenMs;
        private volatile boolean connected = true;

        private ControlSession(long seq, String channelId, String credentialId, String remote, SSLSocket socket,
                               DataOutputStream out, String clientId) {
            this.seq = seq;
            this.channelId = channelId;
            this.credentialId = credentialId;
            this.remote = remote;
            this.socket = socket;
            this.out = out;
            this.clientId = clientId;
            this.lastSeenMs = System.currentTimeMillis();
        }

        private void sendFrame(int type, byte[] payload) throws IOException {
            synchronized (writeLock) {
                if (!connected) {
                    throw new IOException("控制会话已关闭");
                }
                FrameIO.write(out, type, payload);
            }
        }

        private ApiMessages.ChannelInfo info() {
            return new ApiMessages.ChannelInfo(channelId, clientId, credentialId, connected, lastSeenMs, remote);
        }
    }

    /** dispatchApi 的返回值：响应 + 需要在响应发出后广播的规则快照（无需广播时为 null）。 */
    private record ApiOutcome(ApiMessages.ApiResponse response, ApiMessages.RulesSnapshot broadcast) {
    }

    /** 规则集的可回滚快照（仅服务端内部使用，不直接序列化给客户端）。 */
    private record RuleState(long rulesVersion, long configVersion, List<String> domains, List<Integer> ports,
                             List<String> ipCidrs) {
    }

    /**
     * 控制 API 持久连接：首帧必须是携带有效令牌的 API_REQUEST。鉴权成功后保持连接并循环处理后续
     * API_REQUEST 帧；同一连接上后续请求可省略 token（沿用已认证会话），若带了无效 token 则回
     * UNAUTHORIZED 并断开。规则变更时先给请求方回响应，再向所有已认证会话（含请求方）广播
     * rules.changed。返回 true 表示正常结束（客户端关闭或服务端 close()）。
     */
    private boolean handleApi(Frame first, DataInputStream in, DataOutputStream out, SSLSocket tls, String remote)
            throws IOException {
        // 持久控制连接不设空闲读超时：直到客户端关闭或服务端 close() 关闭 socket 为止。
        tls.setSoTimeout(0);
        ControlSession session = null;
        Frame frame = first;
        try {
            while (true) {
                if (frame.type() != Protocol.TYPE_API_REQUEST) {
                    Log.warn("协议错误：控制会话 " + (session == null ? remote : session.channelId)
                            + " 发送了非 API_REQUEST 帧（type=" + frame.type() + "）");
                    return false;
                }
                ApiMessages.ApiRequest request;
                try {
                    request = ApiMessages.decodeRequest(frame.payload());
                } catch (ProtocolException e) {
                    Log.warn("控制 API 请求格式错误，remote=" + remote + "：" + e.getMessage());
                    writeBareApiResponse(out, ApiMessages.ApiResponse.failure(0, ApiMessages.CODE_BAD_REQUEST,
                            "请求不是合法的控制 API JSON：" + e.getMessage()));
                    return false;
                }
                if (session == null) {
                    String credential = request.token() == null || request.token().isEmpty()
                            ? null : authenticate(request.token());
                    if (credential == null) {
                        Log.warn("控制 API 认证失败，remote=" + remote);
                        writeBareApiResponse(out, ApiMessages.ApiResponse.failure(request.id(),
                                ApiMessages.CODE_UNAUTHORIZED, "认证失败：令牌无效"));
                        return false;
                    }
                    session = registerControlSession(tls, out, credential, remote, request.clientId());
                } else if (request.token() != null && !request.token().isEmpty()
                        && authenticate(request.token()) == null) {
                    Log.warn("控制 API 后续请求认证失败，channel=" + session.channelId + "，remote=" + remote);
                    session.sendFrame(Protocol.TYPE_API_RESPONSE, boundedResponse(ApiMessages.ApiResponse.failure(
                            request.id(), ApiMessages.CODE_UNAUTHORIZED, "认证失败：令牌无效")));
                    return false;
                }
                session.lastSeenMs = System.currentTimeMillis();
                ApiOutcome outcome = dispatchApi(session, request);
                IOException sendFailure = null;
                try {
                    session.sendFrame(Protocol.TYPE_API_RESPONSE, boundedResponse(outcome.response()));
                } catch (IOException e) {
                    sendFailure = e;
                }
                // 规则已成功持久化：先回响应，再广播；即使响应写失败也要让其它会话看到新规则。
                if (outcome.broadcast() != null) {
                    broadcastRulesChanged(outcome.broadcast(), "api");
                }
                if (sendFailure != null) {
                    throw sendFailure;
                }
                try {
                    frame = FrameIO.read(in, config.limits.frameBytes);
                } catch (EOFException e) {
                    return true; // 客户端正常关闭
                } catch (SocketException e) {
                    return true; // 服务端 close() 或客户端复位：均按正常断连处理
                }
            }
        } finally {
            if (session != null) {
                unregisterControlSession(session);
            }
        }
    }

    /** 处理单条已认证请求：任何参数/校验异常都转换成错误响应，不向调用方抛出。 */
    private ApiOutcome dispatchApi(ControlSession session, ApiMessages.ApiRequest request) {
        String op = request.op() == null ? "" : request.op().trim();
        JsonNode args = request.args() == null ? ApiMessages.emptyArgs() : request.args();
        try {
            if (request.clientId() != null && !request.clientId().isEmpty()) {
                applyClientId(session, request.clientId());
            }
            if (ApiMessages.hasArg(args, "clientId")) {
                JsonNode node = args.get("clientId");
                if (!node.isTextual()) {
                    throw new IllegalArgumentException("参数 clientId 必须是字符串");
                }
                applyClientId(session, node.asText());
            }
            switch (op) {
                case "hello":
                    return okOutcome(request, helloData(session));
                case "ping":
                    return okOutcome(request, pingData(session));
                case "rules.list":
                    return okOutcome(request, snapshot());
                case "rules.add":
                    return rulesAdd(request, args);
                case "rules.remove":
                    return rulesRemove(request, args);
                case "config.get":
                    return okOutcome(request, configData());
                case "channels.list":
                    return okOutcome(request, new ApiMessages.ChannelsData(listChannels()));
                default:
                    return failOutcome(request, ApiMessages.CODE_BAD_REQUEST,
                            "未知操作: " + (op.isEmpty() ? "(空)" : op));
            }
        } catch (IllegalArgumentException e) {
            return failOutcome(request, ApiMessages.CODE_BAD_REQUEST, messageOr(e, "请求参数非法"));
        } catch (RuntimeException e) {
            Log.warn("控制 API 处理异常，op=" + op + "，channel=" + session.channelId + "：" + safeMessage(e));
            return failOutcome(request, ApiMessages.CODE_INTERNAL_ERROR, "服务端内部错误：" + safeMessage(e));
        }
    }

    private static ApiOutcome okOutcome(ApiMessages.ApiRequest request, Object data) {
        return new ApiOutcome(ApiMessages.ApiResponse.success(request.id(), data), null);
    }

    private static ApiOutcome failOutcome(ApiMessages.ApiRequest request, String code, String message) {
        return new ApiOutcome(ApiMessages.ApiResponse.failure(request.id(), code, message), null);
    }

    private ApiMessages.PingData pingData(ControlSession session) {
        synchronized (policyLock) {
            return new ApiMessages.PingData(System.currentTimeMillis(), config.rulesVersion, config.configVersion,
                    config.defaultMode, session.credentialId);
        }
    }

    private ApiMessages.HelloData helloData(ControlSession session) {
        synchronized (policyLock) {
            return new ApiMessages.HelloData(System.currentTimeMillis(), config.rulesVersion, config.configVersion,
                    config.defaultMode, session.credentialId, session.clientId);
        }
    }

    private ApiMessages.ConfigData configData() {
        synchronized (policyLock) {
            // publicPort=0 表示与监听端口相同；监听端口为 0（系统分配）时返回实际绑定端口。
            int listenPort = boundPort > 0 ? boundPort : config.listen.port;
            return new ApiMessages.ConfigData(
                    config.configVersion, config.rulesVersion, config.defaultMode,
                    config.policy.allowedDomainSuffixes, config.policy.allowedPorts, config.policy.allowedIpCidrs,
                    new ApiMessages.LimitsData(config.limits.maxConnections, config.limits.frameBytes),
                    new ApiMessages.TimeoutsData(config.timeouts.connectMs, config.timeouts.idleMs),
                    config.publicHost == null ? "" : config.publicHost,
                    config.publicPort == 0 ? listenPort : config.publicPort);
        }
    }

    private ApiMessages.RulesSnapshot snapshot() {
        synchronized (policyLock) {
            return snapshotLocked();
        }
    }

    /** 调用方必须持有 policyLock。构造时复制列表，之后不再受 config 变更影响。 */
    private ApiMessages.RulesSnapshot snapshotLocked() {
        return new ApiMessages.RulesSnapshot(config.rulesVersion, config.policy.allowedDomainSuffixes,
                config.policy.allowedPorts, config.policy.allowedIpCidrs);
    }

    /** 调用方必须持有 policyLock。 */
    private RuleState captureRulesLocked() {
        return new RuleState(config.rulesVersion, config.configVersion,
                new ArrayList<>(config.policy.allowedDomainSuffixes),
                new ArrayList<>(config.policy.allowedPorts),
                new ArrayList<>(config.policy.allowedIpCidrs));
    }

    /** 调用方必须持有 policyLock：把规则列表与两个版本号恢复到 state，并尽量重新验证内存配置。 */
    private void restoreRulesLocked(RuleState state) {
        config.policy.allowedDomainSuffixes = new ArrayList<>(state.domains());
        config.policy.allowedPorts = new ArrayList<>(state.ports());
        config.policy.allowedIpCidrs = new ArrayList<>(state.ipCidrs());
        config.rulesVersion = state.rulesVersion();
        config.configVersion = state.configVersion();
        try {
            config.validate();
        } catch (RuntimeException ignored) {
            // 回滚的是先前已经生效的合法状态；这里只做尽力而为的归一化。
        }
    }

    /**
     * 调用方必须持有 policyLock，且 config.policy 已改成新规则、两个版本号已递增。
     * 依次执行：config.validate() → 规则快照编码后不超过控制帧上限（保证 rules.changed 一定可广播）→
     * ConfigStore.save() 原子写入（临时文件 + fsync + .bak + 原子替换）。任何一步失败都回滚到 before
     * 并抛出原异常；IOException 即"已回滚的写盘失败"。
     */
    private void validateAndSaveRules(RuleState before) throws IOException {
        try {
            config.validate();
            int size = ApiMessages.encodeEvent(ApiMessages.rulesChangedEvent(snapshotLocked())).length;
            if (size > Protocol.MAX_API_PAYLOAD) {
                throw new IllegalArgumentException("规则集过大：规则快照 " + size + " 字节，超过控制帧上限 "
                        + Protocol.MAX_API_PAYLOAD + " 字节");
            }
            new ConfigStore<>(ServerConfig.class, configFile).save(config);
        } catch (IOException | RuntimeException e) {
            restoreRulesLocked(before);
            throw e;
        }
    }

    /**
     * rules.add：规范化域名后追加到服务端权威白名单并持久化。
     * 已存在时幂等成功（added=false、版本不变、不广播）；真正新增时 rulesVersion/configVersion 各 +1，
     * 响应发出后广播 rules.changed。失败回滚，不留半成品。
     */
    private ApiOutcome rulesAdd(ApiMessages.ApiRequest request, JsonNode args) {
        String domain = HostRules.normalizeDomain(ApiMessages.requireText(args, "domain"));
        ApiMessages.RulesSnapshot snapshot;
        boolean added = false;
        synchronized (policyLock) {
            if (config.policy.allowedDomainSuffixes.contains(domain)) {
                snapshot = snapshotLocked();
            } else {
                if (config.policy.allowedDomainSuffixes.size() >= MAX_RULES_DOMAINS) {
                    throw new IllegalArgumentException("允许域名最多 " + MAX_RULES_DOMAINS + " 个");
                }
                RuleState before = captureRulesLocked();
                List<String> next = new ArrayList<>(before.domains());
                next.add(domain);
                config.policy.allowedDomainSuffixes = next;
                config.rulesVersion = before.rulesVersion() + 1;
                config.configVersion = before.configVersion() + 1;
                try {
                    validateAndSaveRules(before);
                } catch (IOException e) {
                    return failOutcome(request, ApiMessages.CODE_INTERNAL_ERROR,
                            "写入服务端配置失败，已回滚：" + safeMessage(e));
                } catch (IllegalArgumentException e) {
                    return failOutcome(request, ApiMessages.CODE_BAD_REQUEST, messageOr(e, "规则校验失败"));
                } catch (RuntimeException e) {
                    return failOutcome(request, ApiMessages.CODE_INTERNAL_ERROR,
                            "规则新增失败，已回滚：" + safeMessage(e));
                }
                added = true;
                snapshot = snapshotLocked();
            }
        }
        ApiMessages.RulesAddResult data = new ApiMessages.RulesAddResult(snapshot.rulesVersion(), snapshot.domains(),
                snapshot.ports(), snapshot.ipCidrs(), added);
        return new ApiOutcome(ApiMessages.ApiResponse.success(request.id(), data), added ? snapshot : null);
    }

    /**
     * rules.remove：规范化域名后从服务端权威白名单移除并持久化。
     * 不存在时幂等成功（removed=false、版本不变、不广播）；移除会使域名与 IP/CIDR 同时为空时由
     * config.validate() 拒绝（BAD_REQUEST）并回滚；真正移除时递增版本、响应后广播。
     */
    private ApiOutcome rulesRemove(ApiMessages.ApiRequest request, JsonNode args) {
        String domain = HostRules.normalizeDomain(ApiMessages.requireText(args, "domain"));
        ApiMessages.RulesSnapshot snapshot;
        boolean removed = false;
        synchronized (policyLock) {
            if (!config.policy.allowedDomainSuffixes.contains(domain)) {
                snapshot = snapshotLocked();
            } else {
                RuleState before = captureRulesLocked();
                List<String> next = new ArrayList<>(before.domains());
                next.remove(domain);
                config.policy.allowedDomainSuffixes = next;
                config.rulesVersion = before.rulesVersion() + 1;
                config.configVersion = before.configVersion() + 1;
                try {
                    validateAndSaveRules(before);
                } catch (IOException e) {
                    return failOutcome(request, ApiMessages.CODE_INTERNAL_ERROR,
                            "写入服务端配置失败，已回滚：" + safeMessage(e));
                } catch (IllegalArgumentException e) {
                    return failOutcome(request, ApiMessages.CODE_BAD_REQUEST, messageOr(e, "规则校验失败"));
                } catch (RuntimeException e) {
                    return failOutcome(request, ApiMessages.CODE_INTERNAL_ERROR,
                            "规则移除失败，已回滚：" + safeMessage(e));
                }
                removed = true;
                snapshot = snapshotLocked();
            }
        }
        ApiMessages.RulesRemoveResult data = new ApiMessages.RulesRemoveResult(snapshot.rulesVersion(),
                snapshot.domains(), snapshot.ports(), snapshot.ipCidrs(), removed);
        return new ApiOutcome(ApiMessages.ApiResponse.success(request.id(), data), removed ? snapshot : null);
    }

    /**
     * 向所有已认证控制会话广播 rules.changed（data 与 rules.list 快照完全相同）。
     * 单个会话写失败只关闭该连接，不影响其它会话与规则生效；快照编码超过控制帧上限时跳过广播。
     */
    private void broadcastRulesChanged(ApiMessages.RulesSnapshot snapshot, String source) {
        byte[] payload;
        try {
            payload = ApiMessages.encodeEvent(ApiMessages.rulesChangedEvent(snapshot));
        } catch (RuntimeException e) {
            Log.warn("规则变更事件编码失败，跳过广播：" + safeMessage(e));
            return;
        }
        if (payload.length > Protocol.MAX_API_PAYLOAD) {
            Log.warn("规则快照 " + payload.length + " 字节超过控制帧上限 " + Protocol.MAX_API_PAYLOAD + "，跳过广播");
            return;
        }
        int delivered = 0;
        for (ControlSession session : controlSessions.values()) {
            if (!session.connected) {
                continue;
            }
            try {
                session.sendFrame(Protocol.TYPE_API_EVENT, payload);
                delivered++;
            } catch (IOException | RuntimeException e) {
                Log.warn("向控制会话 " + session.channelId + " 广播规则变更失败，关闭该连接：" + safeMessage(e));
                closeQuietly(session.socket);
            }
        }
        Log.info("规则变更已广播（来源 " + source + "，rulesVersion=" + snapshot.rulesVersion()
                + "，在线控制会话 " + delivered + " 个）");
    }

    private List<ApiMessages.ChannelInfo> listChannels() {
        return controlSessions.values().stream()
                .sorted(Comparator.comparingLong(s -> s.seq))
                .map(ControlSession::info)
                .toList();
    }

    private ControlSession registerControlSession(SSLSocket tls, DataOutputStream out, String credentialId,
                                                  String remote, String requestedClientId) {
        String clientId = ApiMessages.DEFAULT_CLIENT_ID;
        try {
            String normalized = normalizeClientId(requestedClientId);
            if (normalized != null) {
                clientId = normalized;
            }
        } catch (IllegalArgumentException ignored) {
            // 非法 clientId 不在建连阶段拒绝：dispatchApi 会对该请求返回 BAD_REQUEST，通道先用默认名。
        }
        long seq = channelSequence.incrementAndGet();
        ControlSession session = new ControlSession(seq, "api-" + seq, credentialId, remote, tls, out, clientId);
        controlSessions.put(session.channelId, session);
        Log.info("控制会话已建立：" + session.channelId + "，client=" + session.clientId + "，credential="
                + credentialId + "，remote=" + remote);
        return session;
    }

    private void unregisterControlSession(ControlSession session) {
        session.connected = false;
        evictOldChannels();
        Log.info("控制会话已断开：" + session.channelId + "，client=" + session.clientId);
    }

    /** 通道总数超过保留上限时，按建立顺序淘汰最早的已断开会话；在线会话永不淘汰。 */
    private void evictOldChannels() {
        int excess = controlSessions.size() - MAX_CHANNELS_RETAINED;
        if (excess <= 0) {
            return;
        }
        List<ControlSession> oldestDisconnected = controlSessions.values().stream()
                .filter(s -> !s.connected)
                .sorted(Comparator.comparingLong(s -> s.seq))
                .limit(excess)
                .toList();
        for (ControlSession stale : oldestDisconnected) {
            controlSessions.remove(stale.channelId, stale);
        }
    }

    private void applyClientId(ControlSession session, String raw) {
        String value = normalizeClientId(raw);
        if (value != null) {
            session.clientId = value;
        }
    }

    /** 规范化 clientId：空白返回 null（保持原值）；最长 64 字符，不允许空白或控制字符。 */
    private static String normalizeClientId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > 64) {
            throw new IllegalArgumentException("clientId 长度不能超过 64 个字符");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("clientId 不能包含空白或控制字符");
            }
        }
        return value;
    }

    /**
     * 把响应编码为不超过控制帧上限的字节；极端情况下（例如磁盘上的规则快照本身已超过 32 KiB）
     * 退化为一条 INTERNAL_ERROR 响应，避免写出超限帧把连接弄坏。
     */
    private static byte[] boundedResponse(ApiMessages.ApiResponse response) {
        byte[] payload = ApiMessages.encodeResponse(response);
        if (payload.length > Protocol.MAX_API_PAYLOAD) {
            payload = ApiMessages.encodeResponse(ApiMessages.ApiResponse.failure(response.id(),
                    ApiMessages.CODE_INTERNAL_ERROR, "响应负载 " + payload.length + " 字节，超过控制帧上限 "
                    + Protocol.MAX_API_PAYLOAD + " 字节"));
        }
        return payload;
    }

    /** 会话尚未建立（鉴权失败或首帧非法）时直接写一条错误响应；写失败只记调试日志，连接随后关闭。 */
    private static void writeBareApiResponse(DataOutputStream out, ApiMessages.ApiResponse response) {
        try {
            FrameIO.write(out, Protocol.TYPE_API_RESPONSE, boundedResponse(response));
        } catch (IOException | RuntimeException e) {
            Log.debug("写入控制 API 错误响应失败：" + safeMessage(e));
        }
    }

    private static String messageOr(Throwable error, String fallback) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? fallback : message;
    }

    private static void sendResult(DataOutputStream out, long connId, RelayStatus status, String message)
            throws IOException {
        ControlPayloads.OpenResult result = new ControlPayloads.OpenResult(
                connId, status, message == null || message.isBlank() ? status.message() : message);
        FrameIO.write(out, Protocol.TYPE_OPEN_RESULT, result.encode());
    }

    private static String peer(Socket socket) {
        return socket.getInetAddress() == null ? "unknown" : socket.getInetAddress().getHostAddress();
    }

    private static String safeMessage(Throwable error) {
        if (error instanceof SocketTimeoutException) {
            return "读写超时";
        }
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        if (!started) {
            stopped.countDown();
        }
        running = false;
        if (listener != null) {
            try {
                listener.close();
            } catch (IOException ignored) {
            }
        }
        for (Socket socket : activeSockets) {
            closeQuietly(socket);
        }
        activeSockets.clear();
        workers.shutdownNow();
        if (ownsConnector) {
            try {
                connector.close();
            } catch (Exception ignored) {
            }
        }
        Thread thread = acceptThread;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
