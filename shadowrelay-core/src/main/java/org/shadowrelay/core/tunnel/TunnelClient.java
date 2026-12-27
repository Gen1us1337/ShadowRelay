package org.shadowrelay.core.tunnel;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.List;
import javax.net.ssl.SSLSocket;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.tls.TlsSupport;
import org.shadowrelay.protocol.ControlPayloads;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.ProtocolException;
import org.shadowrelay.protocol.RelayStatus;

/** 客户端到香港服务器的 TLS 隧道。每个浏览器连接各自建立一条 TLS 连接。 */
public final class TunnelClient {
    private final String host;
    private final int port;
    private final String pin;
    private final int connectMs;
    private final int idleMs;
    private final int frameBytes;
    private final String token;
    private final SecureRandom random = new SecureRandom();

    public TunnelClient(ClientConfig config, String token) {
        this.host = config.server.host;
        this.port = config.server.port;
        this.pin = config.server.tlsCertSha256;
        this.connectMs = config.timeouts.connectMs;
        this.idleMs = config.timeouts.idleMs;
        this.frameBytes = config.limits.frameBytes;
        this.token = token == null ? "" : token.trim();
        if (this.token.isEmpty()) {
            throw new IllegalArgumentException("尚未配置客户端令牌");
        }
    }

    public long newConnectionId() {
        long id;
        do {
            id = random.nextLong();
        } while (id == 0);
        return id;
    }

    /**
     * 把客户端完整的目标白名单（域名后缀、IPv4/CIDR、端口）通过 TLS 控制帧发送给服务端，
     * 服务端验证后原子热替换并持久化；客户端不需要重启服务端或手工编辑 server.json。
     */
    public String syncRules(List<String> domains, List<String> ipv4Cidrs, List<Integer> ports) throws IOException {
        SSLSocket socket = dial();
        try {
            socket.setSoTimeout(connectMs);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            long requestId;
            do {
                requestId = random.nextLong();
            } while (requestId == 0);
            ControlPayloads.RuleSyncRequest request = new ControlPayloads.RuleSyncRequest(
                    requestId, token, domains, ipv4Cidrs, ports);
            FrameIO.write(out, Protocol.TYPE_RULE_SYNC, request.encode());
            Frame frame = FrameIO.read(in, frameBytes);
            if (frame.type() != Protocol.TYPE_RULE_SYNC_RESULT) {
                throw new ProtocolException("服务器返回了意外的帧类型: " + frame.type());
            }
            ControlPayloads.RuleSyncResult result = ControlPayloads.RuleSyncResult.decode(frame.payload());
            if (result.requestId() != requestId) {
                throw new ProtocolException("规则同步响应编号不匹配");
            }
            if (result.status() != RelayStatus.OK) {
                throw new TunnelOpenException(result.status(), result.message());
            }
            return result.message();
        } catch (IOException e) {
            throw protocolFailure(e);
        } catch (RuntimeException e) {
            throw new IOException("同步服务器规则失败: " + e.getMessage(), e);
        } finally {
            closeQuietly(socket);
        }
    }

    /** TLS 握手 + PING/PONG；返回往返耗时（毫秒）。失败时抛出带用户可读消息的 IOException。 */
    public long probe() throws IOException {
        long start = System.nanoTime();
        SSLSocket socket = dial();
        try {
            socket.setSoTimeout(connectMs);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            long nonce = random.nextLong();
            FrameIO.write(out, Protocol.TYPE_PING, new ControlPayloads.PingRequest(nonce, token).encode());
            Frame frame = FrameIO.read(in, frameBytes);
            if (frame.type() != Protocol.TYPE_PONG) {
                throw new ProtocolException("服务器返回了意外的帧类型: " + frame.type());
            }
            ControlPayloads.Pong pong = ControlPayloads.Pong.decode(frame.payload());
            if (pong.nonce() != nonce) {
                throw new ProtocolException("服务器 PONG 校验值不匹配");
            }
            if (pong.status() != RelayStatus.OK) {
                throw new TunnelOpenException(pong.status(), pong.status().message());
            }
            long micros = (System.nanoTime() - start) / 1_000;
            return Math.max(0, Math.round(micros / 1000.0));
        } catch (IOException e) {
            throw protocolFailure(e);
        } finally {
            closeQuietly(socket);
        }
    }

    /** 建立到服务器的新 TLS 连接，发送 OPEN 并读取结果。成功后返回可中继的会话。 */
    public TunnelSession open(String targetHost, int targetPort, long connId) throws IOException {
        return openAddress(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN,
                HostRules.normalizeDomain(targetHost), targetPort, connId);
    }

    /** 透明 IP 模式：按原始 IPv4 字面量打开隧道，服务器使用 CIDR 白名单匹配。 */
    public TunnelSession openIpv4(String ipv4, int targetPort, long connId) throws IOException {
        return openAddress(Protocol.TYPE_OPEN, Protocol.ADDRESS_IPV4,
                IpRules.normalizeIpv4Target(ipv4), targetPort, connId);
    }

    /** 全局模式：发送 OPEN_GLOBAL，服务器跳过规则白名单但保留公网/SSRF 校验。 */
    public TunnelSession openGlobal(String targetHost, int targetPort, long connId) throws IOException {
        return openAddress(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                HostRules.normalizeDomain(targetHost), targetPort, connId);
    }

    /** 全局模式下的 IPv4 目标。 */
    public TunnelSession openGlobalIpv4(String ipv4, int targetPort, long connId) throws IOException {
        return openAddress(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_IPV4,
                IpRules.normalizeIpv4Target(ipv4), targetPort, connId);
    }

    private TunnelSession openAddress(int requestType, int addressType, String normalizedTarget,
                                      int targetPort, long connId) throws IOException {
        SSLSocket socket = dial();
        try {
            socket.setSoTimeout(connectMs);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            ControlPayloads.OpenRequest request = new ControlPayloads.OpenRequest(
                    connId, targetPort, addressType, normalizedTarget, token);
            FrameIO.write(out, requestType, request.encode());
            Frame frame = FrameIO.read(in, frameBytes);
            if (frame.type() != Protocol.TYPE_OPEN_RESULT) {
                throw new ProtocolException("服务器返回了意外的帧类型: " + frame.type());
            }
            ControlPayloads.OpenResult result = ControlPayloads.OpenResult.decode(frame.payload());
            if (result.connId() != connId) {
                throw new ProtocolException("服务器返回的连接编号不匹配");
            }
            if (result.status() != RelayStatus.OK) {
                throw new TunnelOpenException(result.status(),
                        result.message() == null || result.message().isBlank()
                                ? result.status().message() : result.message());
            }
            socket.setSoTimeout(idleMs);
            return new TunnelSession(socket, in, out, connId, normalizedTarget, targetPort);
        } catch (IOException e) {
            closeQuietly(socket);
            throw protocolFailure(e);
        } catch (RuntimeException e) {
            closeQuietly(socket);
            throw new IOException("打开隧道失败: " + e.getMessage(), e);
        }
    }

    private SSLSocket dial() throws IOException {
        try {
            SSLSocket socket = TlsSupport.dial(host, port, pin, connectMs);
            socket.setSoTimeout(connectMs);
            return socket;
        } catch (IOException e) {
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            if (e instanceof SocketTimeoutException) {
                throw new IOException("连接香港服务器超时（" + host + ":" + port + "）", e);
            }
            String message = root.getMessage();
            if (message == null || message.isBlank()) {
                message = e.getMessage() == null ? "未知网络错误" : e.getMessage();
            }
            throw new IOException("无法与香港服务器建立安全连接：" + message, e);
        }
    }

    private static IOException protocolFailure(IOException e) {
        if (e instanceof TunnelOpenException || e instanceof ProtocolException) {
            return e;
        }
        if (e instanceof SocketTimeoutException) {
            return new IOException("等待香港服务器响应超时", e);
        }
        String message = e.getMessage();
        return new IOException(message == null || message.isBlank() ? "隧道通信失败" : message, e);
    }

    private static void closeQuietly(SSLSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    /** 一条已经 OPEN 成功的 TLS 会话。数据阶段通过 FrameRelay 与本地 Socket 双向转发。 */
    public static final class TunnelSession implements AutoCloseable {
        private final SSLSocket socket;
        private final DataInputStream framesIn;
        private final DataOutputStream framesOut;
        private final long connId;
        private final String targetHost;
        private final int targetPort;

        TunnelSession(SSLSocket socket, DataInputStream framesIn, DataOutputStream framesOut,
                      long connId, String targetHost, int targetPort) {
            this.socket = socket;
            this.framesIn = framesIn;
            this.framesOut = framesOut;
            this.connId = connId;
            this.targetHost = targetHost;
            this.targetPort = targetPort;
        }

        public SSLSocket socket() {
            return socket;
        }

        public DataInputStream framesIn() {
            return framesIn;
        }

        public DataOutputStream framesOut() {
            return framesOut;
        }

        public long connId() {
            return connId;
        }

        public String targetHost() {
            return targetHost;
        }

        public int targetPort() {
            return targetPort;
        }

        @Override
        public void close() {
            closeQuietly(socket);
        }
    }
}
