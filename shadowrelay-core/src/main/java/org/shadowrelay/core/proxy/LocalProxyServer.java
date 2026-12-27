package org.shadowrelay.core.proxy;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.config.JsonSupport;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.FrameRelay;
import org.shadowrelay.core.net.DirectDnsResolver;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.core.tunnel.TunnelOpenException;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.RelayStatus;

/**
 * 本地 HTTP 代理（Wintun 数据面把所有 TCP 都交给本代理）。
 *
 * <p>智能模式：命中服务器规则（域名后缀 + 端口）的目标经 TLS 隧道去服务器；
 * 未命中目标由本机直接连接。全局模式：公网目标全部经服务器（使用 OPEN_GLOBAL），
 * 私网/本机 IPv4 目标直接连接。规则与模式可在运行中热切换，只影响新连接。</p>
 */
public final class LocalProxyServer implements AutoCloseable {
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static final int HEADER_READ_TIMEOUT_MS = 15_000;

    /** 智能：只有服务器规则命中的目标走隧道；全局：除本机/私网目标外全部走服务器。 */
    public enum Mode {
        SMART, GLOBAL;

        public static Mode parse(String value) {
            return "global".equalsIgnoreCase(value) ? GLOBAL : SMART;
        }
    }

    private volatile ClientConfig config;
    private volatile Mode mode;
    private final TunnelClient tunnel;
    private final RelayStats stats;
    private final DirectBypassDomains directBypass;
    private final Set<Socket> clientSockets = ConcurrentHashMap.newKeySet();
    private final AtomicInteger tunneledActive = new AtomicInteger();
    private final AtomicInteger directActive = new AtomicInteger();
    private volatile String pacBody;
    private volatile boolean running;
    private volatile boolean started;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private int boundPort;

    public LocalProxyServer(ClientConfig validatedConfig, String token) {
        this(validatedConfig, token, Mode.SMART);
    }

    public LocalProxyServer(ClientConfig validatedConfig, String token, Mode mode) {
        this.config = validatedConfig.validate();
        this.tunnel = new TunnelClient(this.config, token);
        this.stats = new RelayStats();
        this.mode = mode == null ? Mode.SMART : mode;
        this.directBypass = DirectBypassDomains.loadDefault();
        Log.info("智能模式直连白名单：" + directBypass.domains().size()
                + " 个域名（DSH 与模型 /v1 API；仅智能模式生效，全局模式不受影响）");
        this.pacBody = PacScript.build(this.config.rules.domains,
                this.config.proxy.listenHost, this.config.proxy.listenPort);
    }

    public Mode mode() {
        return mode;
    }

    /** 切换智能 / 全局模式；只影响新连接，已经建立的连接保持原路径。 */
    public void updateMode(Mode next) {
        this.mode = next == null ? Mode.SMART : next;
        Log.info("本地代理模式已切换：" + this.mode);
    }

    public int tunneledActive() {
        return tunneledActive.get();
    }

    public int directActive() {
        return directActive.get();
    }

    /** 启动并返回实际监听端口。 */
    public int start() throws IOException {
        if (started) {
            throw new IllegalStateException("本地代理已经启动");
        }
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(config.proxy.listenHost, config.proxy.listenPort), 128);
        } catch (IOException e) {
            throw new IOException("无法监听本地代理 " + config.proxy.listenHost + ":"
                    + config.proxy.listenPort + "（端口可能被占用）：" + e.getMessage(), e);
        }
        boundPort = serverSocket.getLocalPort();
        running = true;
        started = true;
        Log.info("本地代理已启动：" + config.proxy.listenHost + ":" + boundPort + "，PAC=" + pacUrl());
        acceptThread = Thread.ofPlatform().daemon(true).name("shadowrelay-proxy-accept").start(this::acceptLoop);
        return boundPort;
    }

    public int port() {
        return boundPort;
    }

    public String pacUrl() {
        String host = config.proxy.listenHost.contains(":") ? "[" + config.proxy.listenHost + "]"
                : config.proxy.listenHost;
        return "http://" + host + ":" + boundPort + "/proxy.pac";
    }

    public RelayStats stats() {
        return stats;
    }

    /**
     * 连接期间热更新域名/端口规则并重建 PAC 内容。监听地址与端口等传输参数保持不变；
     * 已经建立的连接不受影响，新请求立即按新规则执行。
     */
    public synchronized void updateRules(ClientConfig updated) {
        if (!running) {
            throw new IllegalStateException("本地代理尚未启动");
        }
        ClientConfig validated = updated.validate();
        if (!validated.proxy.listenHost.equals(config.proxy.listenHost)
                || validated.proxy.listenPort != config.proxy.listenPort) {
            throw new IllegalArgumentException("运行期间不能修改本地代理监听地址或端口，请断开后修改");
        }
        String newPac = PacScript.build(validated.rules.domains, validated.proxy.listenHost,
                validated.proxy.listenPort);
        this.pacBody = newPac;
        this.config = validated;
        Log.info("本地代理规则已热更新：域名 " + validated.rules.domains + "，端口 " + validated.rules.ports);
    }

    /**
     * 服务器权威规则热更新：只替换域名后缀与端口白名单并重建 PAC；不改变监听地址、
     * 模式或已有连接。服务器控制 API 的 rules.changed 事件与添加/移除响应都走这里。
     */
    public synchronized void updateRules(List<String> domains, List<Integer> ports) {
        if (!running) {
            throw new IllegalStateException("本地代理尚未启动");
        }
        ClientConfig candidate = JsonSupport.mapper().convertValue(config, ClientConfig.class);
        candidate.rules.domains = new ArrayList<>(domains == null ? List.of() : domains);
        candidate.rules.ports = new ArrayList<>(ports == null ? List.of() : ports);
        candidate.validate();
        this.pacBody = PacScript.build(candidate.rules.domains, candidate.proxy.listenHost,
                candidate.proxy.listenPort);
        this.config = candidate;
        Log.info("本地代理规则已按服务器快照热更新：域名 " + candidate.rules.domains
                + "，端口 " + candidate.rules.ports);
    }

    private void acceptLoop() {
        while (running) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (SocketException e) {
                if (!running) {
                    break;
                }
                continue;
            } catch (IOException e) {
                if (!running) {
                    break;
                }
                Log.warn("本地代理接受连接失败：" + safeMessage(e));
                continue;
            }
            clientSockets.add(socket);
            try {
                Thread.ofVirtual().name("shadowrelay-local").start(() -> handleClient(socket));
            } catch (Throwable t) {
                clientSockets.remove(socket);
                closeQuietly(socket);
                Log.warn("无法启动本地连接处理线程：" + safeMessage(t));
            }
        }
    }

    private void handleClient(Socket socket) {
        boolean counted = false;
        boolean established = false;
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(HEADER_READ_TIMEOUT_MS);
            InputStream rawIn = socket.getInputStream();
            OutputStream rawOut = socket.getOutputStream();
            byte[] headerBytes = readHeader(rawIn);
            if (headerBytes.length == 0) {
                return;
            }
            String headerText = new String(headerBytes, StandardCharsets.ISO_8859_1);
            String[] lines = headerText.split("\r?\n", -1);
            String[] requestLine = lines[0].trim().split(" +", 3);
            if (requestLine.length != 3 || requestLine[0].isEmpty() || requestLine[1].isEmpty()
                    || !requestLine[2].startsWith("HTTP/")) {
                sendHttpError(rawOut, 400, "Bad Request", "请求格式错误");
                return;
            }
            String method = requestLine[0];
            String target = requestLine[1];
            String version = requestLine[2];
            if (isPacRequest(method, target)) {
                servePac(rawOut, method.equalsIgnoreCase("HEAD"));
                return;
            }
            stats.connectionOpened();
            counted = true;
            socket.setSoTimeout(config.timeouts.idleMs);
            if (method.equalsIgnoreCase("CONNECT")) {
                established = handleConnect(socket, rawOut, target);
            } else {
                established = handlePlainHttp(socket, rawIn, rawOut, lines, method, target, version);
            }
        } catch (SocketTimeoutException e) {
            Log.debug("本地代理连接空闲超时：" + peer(socket));
        } catch (SocketException e) {
            Log.debug("本地代理连接关闭：" + safeMessage(e));
        } catch (IOException e) {
            if (running) {
                Log.debug("本地代理处理失败，remote=" + peer(socket) + "：" + safeMessage(e));
                if (!counted) {
                    try {
                        sendHttpError(socket.getOutputStream(), 400, "Bad Request", "无法读取请求");
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (RuntimeException e) {
            Log.warn("本地代理内部错误：" + safeMessage(e));
        } finally {
            if (counted) {
                stats.connectionClosed(established);
            }
            clientSockets.remove(socket);
            closeQuietly(socket);
        }
    }

    private boolean handleConnect(Socket client, OutputStream clientOut, String target) throws IOException {
        Authority parsed;
        try {
            parsed = parseAuthority(target);
        } catch (IllegalArgumentException e) {
            sendHttpError(clientOut, 400, "Bad Request", e.getMessage());
            return false;
        }
        if (!shouldTunnel(parsed)) {
            return handleDirectConnect(client, clientOut, parsed);
        }
        long connId = tunnel.newConnectionId();
        String id = Long.toUnsignedString(connId, 16);
        TunnelClient.TunnelSession session;
        try {
            session = openTunnel(parsed, connId);
        } catch (IOException e) {
            int code = httpCode(e);
            Log.warn("连接 #" + id + " 打开隧道失败：" + parsed.label()
                    + "，" + safeMessage(e));
            sendHttpError(clientOut, code, reason(code), safeMessage(e));
            return false;
        }
        try {
            clientOut.write(("HTTP/1.1 200 Connection Established\r\n"
                    + "Proxy-Agent: ShadowRelay\r\n"
                    + "Cache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            clientOut.flush();
            Log.info("连接 #" + id + " 已放行（隧道）：" + parsed.label());
            tunneledActive.incrementAndGet();
            try {
                FrameRelay.Outcome outcome = FrameRelay.relay(client, session.socket(),
                        session.framesIn(), session.framesOut(), config.limits.frameBytes,
                        "proxy-" + id, stats.upCounter(), stats.downCounter());
                Log.debug("连接 #" + id + " 正常结束，上行=" + outcome.rawToFramesBytes()
                        + "B，下行=" + outcome.framesToRawBytes() + "B");
            } catch (IOException e) {
                Log.debug("连接 #" + id + " 已关闭：" + safeMessage(e));
            } finally {
                tunneledActive.decrementAndGet();
            }
            return true;
        } finally {
            session.close();
        }
    }

    /** 智能模式未命中、全局模式的私网/本机目标：直接从本机发起 TCP 连接。 */
    private boolean handleDirectConnect(Socket client, OutputStream clientOut, Authority target) throws IOException {
        Socket upstream = null;
        try {
            upstream = connectDirect(target);
            clientOut.write(("HTTP/1.1 200 Connection Established\r\n"
                    + "Proxy-Agent: ShadowRelay\r\n"
                    + "Cache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            clientOut.flush();
            Log.info("已放行（直连）：" + target.label());
            directActive.incrementAndGet();
            try {
                relayDirect(client, upstream, "direct");
            } finally {
                directActive.decrementAndGet();
            }
            return true;
        } catch (IOException e) {
            Log.warn("直连失败：" + target.label() + "，" + safeMessage(e));
            try {
                sendHttpError(clientOut, 502, "Bad Gateway", safeMessage(e));
            } catch (IOException ignored) {
            }
            return false;
        } finally {
            if (upstream != null) {
                closeQuietly(upstream);
            }
        }
    }

    private boolean handlePlainHttp(Socket client, InputStream clientIn, OutputStream clientOut,
                                    String[] lines, String method, String target, String version)
            throws IOException {
        PlainRequest plain;
        try {
            plain = parsePlainRequest(lines, method, target, version);
        } catch (IllegalArgumentException e) {
            sendHttpError(clientOut, 400, "Bad Request", e.getMessage());
            return false;
        }
        if (!shouldTunnel(new Authority(plain.host(), plain.port(), plain.ipv4()))) {
            return handleDirectPlainHttp(client, clientOut, plain);
        }
        long connId = tunnel.newConnectionId();
        String id = Long.toUnsignedString(connId, 16);
        TunnelClient.TunnelSession session;
        try {
            session = openTunnel(new Authority(plain.host(), plain.port(), plain.ipv4()), connId);
        } catch (IOException e) {
            int code = httpCode(e);
            Log.warn("HTTP 连接 #" + id + " 打开隧道失败：" + plain.host() + ":" + plain.port()
                    + "，" + safeMessage(e));
            sendHttpError(clientOut, code, reason(code), safeMessage(e));
            return false;
        }
        try {
            byte[] forward = plain.forwardBytes();
            FrameIO.writeData(session.framesOut(), forward, 0, forward.length);
            Log.info("已放行 HTTP（隧道）：" + plain.host() + ":" + plain.port());
            tunneledActive.incrementAndGet();
            try {
                FrameRelay.Outcome outcome = FrameRelay.relay(client, session.socket(),
                        session.framesIn(), session.framesOut(), config.limits.frameBytes,
                        "proxy-" + id, stats.upCounter(), stats.downCounter());
                Log.debug("连接 #" + id + " 正常结束，上行=" + outcome.rawToFramesBytes()
                        + "B，下行=" + outcome.framesToRawBytes() + "B");
            } catch (IOException e) {
                Log.debug("连接 #" + id + " 已关闭：" + safeMessage(e));
            } finally {
                tunneledActive.decrementAndGet();
            }
            return true;
        } finally {
            session.close();
        }
    }

    private boolean handleDirectPlainHttp(Socket client, OutputStream clientOut, PlainRequest plain)
            throws IOException {
        Socket upstream = null;
        try {
            upstream = connectDirect(new Authority(plain.host(), plain.port(), plain.ipv4()));
            byte[] forward = plain.forwardBytes();
            upstream.getOutputStream().write(forward);
            upstream.getOutputStream().flush();
            Log.info("已放行 HTTP（直连）：" + plain.host() + ":" + plain.port());
            directActive.incrementAndGet();
            try {
                relayDirect(client, upstream, "direct-http");
            } finally {
                directActive.decrementAndGet();
            }
            return true;
        } catch (IOException e) {
            Log.warn("HTTP 直连失败：" + plain.host() + ":" + plain.port() + "，" + safeMessage(e));
            try {
                sendHttpError(clientOut, 502, "Bad Gateway", safeMessage(e));
            } catch (IOException ignored) {
            }
            return false;
        } finally {
            if (upstream != null) {
                closeQuietly(upstream);
            }
        }
    }

    private boolean shouldTunnel(Authority target) {
        if (mode == Mode.GLOBAL) {
            // 全局模式不受智能直连白名单影响：公网目标一律经服务器（OPEN_GLOBAL）。
            if (target.ipv4()) {
                try {
                    return IpRules.isPublicIpv4(IpRules.parseIpv4(target.host()));
                } catch (IllegalArgumentException e) {
                    return false;
                }
            }
            return true;
        }
        // 智能模式：DSH 及其它带 /v1 的模型 API 域名始终本机直连，优先于服务器规则。
        // 这是为了防止模型请求被误送进隧道后失败重试；全局模式保持原语义。
        if (!target.ipv4() && directBypass.matches(target.host())) {
            return false;
        }
        return !target.ipv4() && isAllowed(target.host(), target.port());
    }

    private TunnelClient.TunnelSession openTunnel(Authority target, long connId) throws IOException {
        if (mode == Mode.GLOBAL) {
            return target.ipv4()
                    ? tunnel.openGlobalIpv4(target.host(), target.port(), connId)
                    : tunnel.openGlobal(target.host(), target.port(), connId);
        }
        return target.ipv4()
                ? tunnel.openIpv4(target.host(), target.port(), connId)
                : tunnel.open(target.host(), target.port(), connId);
    }

    private Socket connectDirect(Authority target) throws IOException {
        Socket socket = new Socket();
        try {
            InetSocketAddress address;
            if (target.ipv4()) {
                address = new InetSocketAddress(InetAddress.getByAddress(
                        IpRules.toBytes(IpRules.parseIpv4(target.host()))), target.port());
            } else {
                // 不能使用 InetAddress.getByName：Wintun 的 FakeIP DNS 会把未命中域名解析成
                // 198.18.0.0/15，而 Java 进程自身又通过 process_name 直连，假地址会连不上。
                InetAddress resolved;
                try {
                    resolved = DirectDnsResolver.resolve(target.host(), config.timeouts.connectMs);
                } catch (IOException dnsError) {
                    InetAddress system = InetAddress.getByName(target.host());
                    if (isFakeIpv4(system)) {
                        throw dnsError;
                    }
                    resolved = system;
                }
                address = new InetSocketAddress(resolved, target.port());
            }
            socket.setTcpNoDelay(true);
            socket.connect(address, config.timeouts.connectMs);
            socket.setSoTimeout(config.timeouts.idleMs);
            return socket;
        } catch (IOException e) {
            closeQuietly(socket);
            throw e;
        }
    }

    private void relayDirect(Socket client, Socket upstream, String label) throws IOException {
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean aborted = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable abort = () -> {
            if (aborted.compareAndSet(false, true)) {
                closeQuietly(client);
                closeQuietly(upstream);
            }
        };
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(2);
        Thread up = Thread.ofVirtual().name(label + "-up").start(() ->
                pump(client, upstream, stats.upCounter(), failure, abort, finished));
        Thread down = Thread.ofVirtual().name(label + "-down").start(() ->
                pump(upstream, client, stats.downCounter(), failure, abort, finished));
        try {
            finished.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            abort.run();
            throw new IOException("直连中继被中断", e);
        }
        Throwable error = failure.get();
        if (error instanceof IOException io) {
            throw io;
        }
        if (error != null) {
            throw new IOException("直连中继失败: " + error.getMessage(), error);
        }
    }

    private static void pump(Socket from, Socket to, java.util.concurrent.atomic.LongAdder counter,
                             java.util.concurrent.atomic.AtomicReference<Throwable> failure,
                             Runnable abort, java.util.concurrent.CountDownLatch finished) {
        try (InputStream in = from.getInputStream()) {
            OutputStream out = to.getOutputStream();
            byte[] buffer = new byte[32 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n == 0) {
                    continue;
                }
                out.write(buffer, 0, n);
                out.flush();
                counter.add(n);
            }
            try {
                to.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
            abort.run();
        } finally {
            finished.countDown();
        }
    }

    private PlainRequest parsePlainRequest(String[] lines, String method, String target, String version) {
        if (!target.regionMatches(true, 0, "http://", 0, 7)) {
            throw new IllegalArgumentException("只支持 http:// 明文代理请求，HTTPS 请使用 CONNECT");
        }
        URI uri;
        try {
            uri = new URI(target);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("请求 URI 格式错误");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("请求 URI 不允许包含用户信息");
        }
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("请求 URI 的协议或主机非法");
        }
        String rawHost = uri.getHost();
        boolean ipv4 = isIpv4Literal(rawHost);
        String host;
        try {
            host = ipv4 ? IpRules.formatIpv4(IpRules.parseIpv4(rawHost))
                    : HostRules.normalizeDomain(rawHost);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        int port = uri.getPort() < 0 ? 80 : uri.getPort();
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("目标端口非法");
        }
        String rawPath = uri.getRawPath();
        String origin = rawPath == null || rawPath.isEmpty() ? "/" : rawPath;
        if (uri.getRawQuery() != null) {
            origin += "?" + uri.getRawQuery();
        }
        StringBuilder forwarded = new StringBuilder();
        forwarded.append(method).append(' ').append(origin).append(' ').append(version).append("\r\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                continue;
            }
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("proxy-connection:") || lower.startsWith("proxy-authorization:")
                    || lower.startsWith("connection:") || lower.startsWith("keep-alive:")) {
                continue;
            }
            forwarded.append(line).append("\r\n");
        }
        forwarded.append("Connection: close\r\n\r\n");
        return new PlainRequest(host, port, forwarded.toString().getBytes(StandardCharsets.ISO_8859_1), ipv4);
    }

    private boolean isAllowed(String host, int port) {
        return config.rules.ports.contains(port) && HostRules.matchesAny(config.rules.domains, host);
    }

    private Authority parseAuthority(String target) {
        if (target.startsWith("[")) {
            throw new IllegalArgumentException("当前版本只支持域名目标，暂不支持 IPv6 字面量");
        }
        int colon = target.lastIndexOf(':');
        if (colon <= 0 || colon == target.length() - 1) {
            throw new IllegalArgumentException("CONNECT 目标必须是 域名:端口");
        }
        String hostPart = target.substring(0, colon);
        if (hostPart.contains(":")) {
            throw new IllegalArgumentException("当前版本只支持域名目标");
        }
        int port;
        try {
            port = Integer.parseInt(target.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("目标端口非法");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("目标端口非法");
        }
        if (isIpv4Literal(hostPart)) {
            try {
                return new Authority(IpRules.formatIpv4(IpRules.parseIpv4(hostPart)), port, true);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("目标 IPv4 地址格式非法");
            }
        }
        String host;
        try {
            host = HostRules.normalizeDomain(hostPart);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        return new Authority(host, port, false);
    }

    private static boolean isIpv4Literal(String host) {
        return host != null && host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    private static boolean isFakeIpv4(InetAddress address) {
        if (address == null) {
            return false;
        }
        byte[] bytes = address.getAddress();
        return bytes.length == 4 && (bytes[0] & 0xFF) == 198 && ((bytes[1] & 0xFF) & 0xFE) == 18;
    }

    private boolean isPacRequest(String method, String target) {
        if (!method.equalsIgnoreCase("GET") && !method.equalsIgnoreCase("HEAD")) {
            return false;
        }
        String path = target;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        return path.equals("/proxy.pac");
    }

    private void servePac(OutputStream out, boolean headOnly) throws IOException {
        byte[] body = pacBody.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/x-ns-proxy-autoconfig\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Pragma: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly) {
            out.write(body);
        }
        out.flush();
    }

    private static byte[] readHeader(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(512);
        int b0 = -1;
        int b1 = -1;
        int b2 = -1;
        int b3 = -1;
        int value;
        while ((value = in.read()) != -1) {
            buffer.write(value);
            if (buffer.size() > MAX_HEADER_BYTES) {
                throw new IOException("请求头超过 " + MAX_HEADER_BYTES + " 字节限制");
            }
            b0 = b1;
            b1 = b2;
            b2 = b3;
            b3 = value;
            if ((b0 == '\r' && b1 == '\n' && b2 == '\r' && b3 == '\n')
                    || (b2 == '\n' && b3 == '\n')) {
                return buffer.toByteArray();
            }
        }
        if (buffer.size() == 0) {
            return new byte[0];
        }
        throw new IOException("请求头不完整");
    }

    private static void sendHttpError(OutputStream out, int code, String reason, String message)
            throws IOException {
        byte[] body = ("ShadowRelay: " + (message == null ? reason : message) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static int httpCode(IOException error) {
        if (error instanceof TunnelOpenException open) {
            RelayStatus status = open.status();
            if (status == RelayStatus.CONNECT_TIMEOUT || status == RelayStatus.DNS_FAILED) {
                return 504;
            }
            if (status == RelayStatus.SERVER_BUSY) {
                return 503;
            }
            if (status == RelayStatus.FORBIDDEN_TARGET) {
                return 403;
            }
        }
        return 502;
    }

    private static String reason(int code) {
        return switch (code) {
            case 403 -> "Forbidden";
            case 503 -> "Service Unavailable";
            case 504 -> "Gateway Timeout";
            default -> "Bad Gateway";
        };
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
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        for (Socket socket : clientSockets) {
            closeQuietly(socket);
        }
        clientSockets.clear();
        Thread thread = acceptThread;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1_500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private record Authority(String host, int port, boolean ipv4) {
        String label() {
            return host + ":" + port + (ipv4 ? " [IPv4]" : "");
        }
    }

    private record PlainRequest(String host, int port, byte[] forwardBytes, boolean ipv4) {
    }
}
