package org.shadowrelay.core.proxy;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.FrameRelay;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.core.tunnel.TunnelOpenException;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.RelayStatus;

/**
 * 本地 HTTP 代理。监听回环地址，服务 /proxy.pac，处理 CONNECT 与普通 HTTP 转发。
 * 只有客户端规则命中的目标才会向香港服务器发起 OPEN；其余请求本地直接返回 403。
 */
public final class LocalProxyServer implements AutoCloseable {
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private static final int HEADER_READ_TIMEOUT_MS = 15_000;

    private volatile ClientConfig config;
    private final TunnelClient tunnel;
    private final RelayStats stats;
    private final Set<Socket> clientSockets = ConcurrentHashMap.newKeySet();
    private volatile String pacBody;
    private volatile boolean running;
    private volatile boolean started;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private int boundPort;

    public LocalProxyServer(ClientConfig validatedConfig, String token) {
        this.config = validatedConfig.validate();
        this.tunnel = new TunnelClient(this.config, token);
        this.stats = new RelayStats();
        this.pacBody = PacScript.build(this.config.rules.domains,
                this.config.proxy.listenHost, this.config.proxy.listenPort);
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
        if (!isAllowed(parsed.host(), parsed.port())) {
            Log.info("已拒绝不在规则内的连接：" + parsed.host() + ":" + parsed.port());
            sendHttpError(clientOut, 403, "Forbidden", "目标不在客户端分流规则中");
            return false;
        }
        long connId = tunnel.newConnectionId();
        String id = Long.toUnsignedString(connId, 16);
        TunnelClient.TunnelSession session;
        try {
            session = tunnel.open(parsed.host(), parsed.port(), connId);
        } catch (IOException e) {
            int code = httpCode(e);
            Log.warn("连接 #" + id + " 打开失败：" + parsed.host() + ":" + parsed.port()
                    + "，" + safeMessage(e));
            sendHttpError(clientOut, code, reason(code), safeMessage(e));
            return false;
        }
        try {
            clientOut.write(("HTTP/1.1 200 Connection Established\r\n"
                    + "Proxy-Agent: ShadowRelay\r\n"
                    + "Cache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            clientOut.flush();
            Log.info("连接 #" + id + " 已放行：" + parsed.host() + ":" + parsed.port());
            try {
                FrameRelay.Outcome outcome = FrameRelay.relay(client, session.socket(),
                        session.framesIn(), session.framesOut(), config.limits.frameBytes,
                        "proxy-" + id, stats.upCounter(), stats.downCounter());
                Log.debug("连接 #" + id + " 正常结束，上行=" + outcome.rawToFramesBytes()
                        + "B，下行=" + outcome.framesToRawBytes() + "B");
            } catch (IOException e) {
                Log.debug("连接 #" + id + " 已关闭：" + safeMessage(e));
            }
            return true;
        } finally {
            session.close();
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
        if (!isAllowed(plain.host(), plain.port())) {
            Log.info("已拒绝不在规则内的 HTTP 请求：" + plain.host() + ":" + plain.port());
            sendHttpError(clientOut, 403, "Forbidden", "目标不在客户端分流规则中");
            return false;
        }
        long connId = tunnel.newConnectionId();
        String id = Long.toUnsignedString(connId, 16);
        TunnelClient.TunnelSession session;
        try {
            session = tunnel.open(plain.host(), plain.port(), connId);
        } catch (IOException e) {
            int code = httpCode(e);
            Log.warn("连接 #" + id + " 打开失败：" + plain.host() + ":" + plain.port()
                    + "，" + safeMessage(e));
            sendHttpError(clientOut, code, reason(code), safeMessage(e));
            return false;
        }
        try {
            byte[] forward = plain.forwardBytes();
            FrameIO.writeData(session.framesOut(), forward, 0, forward.length);
            Log.info("连接 #" + id + " 已放行 HTTP：" + plain.host() + ":" + plain.port());
            try {
                FrameRelay.Outcome outcome = FrameRelay.relay(client, session.socket(),
                        session.framesIn(), session.framesOut(), config.limits.frameBytes,
                        "proxy-" + id, stats.upCounter(), stats.downCounter());
                Log.debug("连接 #" + id + " 正常结束，上行=" + outcome.rawToFramesBytes()
                        + "B，下行=" + outcome.framesToRawBytes() + "B");
            } catch (IOException e) {
                Log.debug("连接 #" + id + " 已关闭：" + safeMessage(e));
            }
            return true;
        } finally {
            session.close();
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
        String host;
        try {
            host = HostRules.normalizeDomain(uri.getHost());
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
        return new PlainRequest(host, port, forwarded.toString().getBytes(StandardCharsets.ISO_8859_1));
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
        String host;
        try {
            host = HostRules.normalizeDomain(hostPart);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        return new Authority(host, port);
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

    private record Authority(String host, int port) {
    }

    private record PlainRequest(String host, int port, byte[] forwardBytes) {
    }
}
