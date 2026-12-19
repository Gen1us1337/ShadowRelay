package org.shadowrelay.core.server;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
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
 */
public final class RelayServer implements AutoCloseable {
    private final Path baseDir;
    private final Path configFile;
    private final ServerConfig config;
    private final UpstreamConnector connector;
    private final boolean ownsConnector;
    private final RelayStats stats = new RelayStats();
    private final Object policyLock = new Object();
    private final Semaphore permits;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private volatile boolean running;
    private volatile boolean started;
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
        Log.info("服务端已启动：TLS 1.3 监听 " + config.listen.host + ":" + listener.getLocalPort()
                + "，允许域名 " + config.policy.allowedDomainSuffixes
                + "，允许 IP/CIDR " + config.policy.allowedIpCidrs
                + "，允许端口 " + config.policy.allowedPorts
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
            return handleOpen(first, in, out, tls, peer(tls));
        }
        if (first.type() == Protocol.TYPE_RULE_SYNC) {
            return handleRuleSync(first, out, peer(tls));
        }
        Log.warn("协议错误：来自 " + peer(tls) + " 的首帧不是 OPEN、PING 或 RULE_SYNC（type=" + first.type() + "）");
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

    private boolean handleOpen(Frame first, DataInputStream in, DataOutputStream out,
                               SSLSocket tls, String remote) throws IOException {
        ControlPayloads.OpenRequest request;
        try {
            request = ControlPayloads.OpenRequest.decode(first.payload());
        } catch (ProtocolException e) {
            Log.warn("OPEN 格式错误，remote=" + remote + "：" + e.getMessage());
            return false;
        }
        long connId = request.connId();
        String id = Long.toUnsignedString(connId, 16);
        String credential = authenticate(request.token());
        if (credential == null) {
            Log.warn("连接 #" + id + " 认证失败，remote=" + remote);
            sendResult(out, connId, RelayStatus.AUTH_FAILED, null);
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
            if (!isDomainAllowed(host, port)) {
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
            if (!isIpv4Allowed(host, port)) {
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
            Log.info("连接 #" + id + " 已打开，client=" + credential + "，target=" + host + ":" + port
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
        if (normalizedDomains.size() > 256 || normalizedCidrs.size() > 256 || ports.size() > 64) {
            throw new IllegalArgumentException("规则数量超过服务端上限");
        }
        if (normalizedDomains.isEmpty() && normalizedCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要保留一个允许的域名或 IP/CIDR 目标");
        }
        if (ports.isEmpty()) {
            throw new IllegalArgumentException("至少需要保留一个允许的目标端口");
        }
        String message;
        synchronized (policyLock) {
            List<String> oldDomains = new ArrayList<>(config.policy.allowedDomainSuffixes);
            List<String> oldCidrs = new ArrayList<>(config.policy.allowedIpCidrs);
            List<Integer> oldPorts = new ArrayList<>(config.policy.allowedPorts);
            config.policy.allowedDomainSuffixes = normalizedDomains;
            config.policy.allowedIpCidrs = normalizedCidrs;
            config.policy.allowedPorts = new ArrayList<>(ports);
            try {
                config.validate();
                new ConfigStore<>(ServerConfig.class, configFile).save(config);
            } catch (IOException | RuntimeException e) {
                config.policy.allowedDomainSuffixes = oldDomains;
                config.policy.allowedIpCidrs = oldCidrs;
                config.policy.allowedPorts = oldPorts;
                try {
                    config.validate();
                } catch (RuntimeException ignored) {
                }
                throw e;
            }
            message = "已热更新白名单（client=" + credential + "）：域名 "
                    + config.policy.allowedDomainSuffixes.size() + " 个，IP/CIDR "
                    + config.policy.allowedIpCidrs.size() + " 条，端口 " + config.policy.allowedPorts;
        }
        return new ControlPayloads.RuleSyncResult(request.requestId(), RelayStatus.OK, message);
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
