package org.shadowrelay.android;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** ShadowRelay 协议 v1 的 Android 客户端实现；服务端与桌面版共用，不需要修改。 */
final class RelayClient {
    static final int VERSION = 1;
    static final int TYPE_OPEN = 1;
    static final int TYPE_OPEN_RESULT = 2;
    static final int TYPE_DATA = 3;
    static final int TYPE_FIN = 4;
    static final int TYPE_RST = 5;
    static final int TYPE_PING = 6;
    static final int TYPE_PONG = 7;
    static final int TYPE_RULE_SYNC = 8;
    static final int TYPE_RULE_SYNC_RESULT = 9;
    static final int ADDRESS_DOMAIN = 1;
    static final int CONNECT_TIMEOUT_MS = 10000;
    static final int TUNNEL_IDLE_MS = 300000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private RelayClient() {
    }

    static final class RelayException extends IOException {
        final int status;

        RelayException(int status, String message) {
            super(message == null || message.trim().isEmpty() ? ("服务器返回错误码 " + status) : message);
            this.status = status;
        }
    }

    static final class Frame {
        final int type;
        final byte[] payload;

        Frame(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }

    static final class Tunnel implements Remote {
        final SSLSocket socket;
        final InputStream in;
        final OutputStream out;
        private ByteArrayOutputStream pending;

        Tunnel(SSLSocket socket, InputStream in, OutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        @Override
        public int read(byte[] buffer, int offset, int max) throws IOException {
            while (pending == null || pending.size() == 0) {
                Frame frame = readFrame(in);
                if (frame == null) {
                    return -1;
                }
                if (frame.type == TYPE_DATA) {
                    if (frame.payload.length == 0) {
                        continue;
                    }
                    pending = new ByteArrayOutputStream(frame.payload.length);
                    pending.write(frame.payload);
                } else if (frame.type == TYPE_FIN) {
                    return -1;
                } else if (frame.type == TYPE_RST) {
                    throw new IOException(frame.payload.length == 0 ? "服务器重置了隧道"
                            : new String(frame.payload, StandardCharsets.UTF_8));
                } else {
                    throw new IOException("数据阶段收到意外帧类型 " + frame.type);
                }
            }
            byte[] data = pending.toByteArray();
            int n = Math.min(max, data.length);
            System.arraycopy(data, 0, buffer, offset, n);
            if (n < data.length) {
                pending = new ByteArrayOutputStream(data.length - n);
                pending.write(data, n, data.length - n);
            } else {
                pending = null;
            }
            return n;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            if (length <= 0) {
                return;
            }
            int chunk = Math.min(length, 32 * 1024);
            byte[] payload = new byte[chunk];
            System.arraycopy(buffer, offset, payload, 0, chunk);
            writeFrame(out, TYPE_DATA, payload);
        }

        @Override
        public void shutdownOutput() throws IOException {
            writeFrame(out, TYPE_FIN, new byte[0]);
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    static int ping(RelayConfig config) throws IOException {
        long started = System.nanoTime();
        long nonce = randomNonzeroLong();
        try (SSLSocket socket = connectTls(config)) {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeLong(nonce);
            writeString(data, config.token);
            data.flush();
            writeFrame(out, TYPE_PING, bytes.toByteArray());
            Frame frame = readFrame(in);
            if (frame == null) {
                throw new IOException("服务器在探活时关闭了连接");
            }
            if (frame.type != TYPE_PONG) {
                throw new IOException("探活响应类型错误：" + frame.type);
            }
            DataInputStream r = new DataInputStream(new java.io.ByteArrayInputStream(frame.payload));
            long echoed = r.readLong();
            int status = r.readUnsignedShort();
            if (echoed != nonce) {
                throw new IOException("探活 nonce 不匹配");
            }
            if (status != 0) {
                throw new RelayException(status, status == 2 ? "认证失败：令牌无效" : "服务器返回状态 " + status);
            }
            return (int) Math.max(0, (System.nanoTime() - started) / 1_000_000L);
        }
    }

    static String syncRules(RelayConfig config) throws IOException {
        long requestId = randomNonzeroLong();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(512);
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeLong(requestId);
        writeString(data, config.token);
        List<String> domains = config.domains;
        data.writeShort(domains.size());
        for (String domain : domains) {
            writeString(data, domain);
        }
        data.writeShort(0); // IPv4/CIDR 白名单（浏览器模式为空）
        data.writeShort(config.ports.size());
        for (Integer port : config.ports) {
            data.writeShort(port);
        }
        data.flush();
        byte[] payload = bytes.toByteArray();
        if (payload.length > 32768) {
            throw new IOException("规则同步负载过大（" + payload.length + " 字节）");
        }
        try (SSLSocket socket = connectTls(config)) {
            writeFrame(socket.getOutputStream(), TYPE_RULE_SYNC, payload);
            Frame frame = readFrame(socket.getInputStream());
            if (frame == null || frame.type != TYPE_RULE_SYNC_RESULT) {
                throw new IOException("服务器未返回 RULE_SYNC_RESULT");
            }
            DataInputStream r = new DataInputStream(new java.io.ByteArrayInputStream(frame.payload));
            long echoed = r.readLong();
            int status = r.readUnsignedShort();
            String message = readString(r);
            if (echoed != requestId) {
                throw new IOException("规则同步响应 ID 不匹配");
            }
            if (status != 0) {
                throw new RelayException(status, message);
            }
            return message;
        }
    }

    static Tunnel openTunnel(RelayConfig config, String host, int port) throws IOException {
        long connId = randomNonzeroLong();
        SSLSocket socket = connectTls(config);
        try {
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeLong(connId);
            data.writeShort(port);
            data.writeByte(ADDRESS_DOMAIN);
            writeString(data, host);
            writeString(data, config.token);
            data.flush();
            writeFrame(out, TYPE_OPEN, bytes.toByteArray());
            Frame frame = readFrame(in);
            if (frame == null || frame.type != TYPE_OPEN_RESULT) {
                throw new IOException("服务器未返回 OPEN_RESULT");
            }
            DataInputStream r = new DataInputStream(new java.io.ByteArrayInputStream(frame.payload));
            long echoed = r.readLong();
            int status = r.readUnsignedShort();
            String message = readString(r);
            if (echoed != connId) {
                throw new IOException("OPEN 响应连接 ID 不匹配");
            }
            if (status != 0) {
                throw new RelayException(status, message);
            }
            socket.setSoTimeout(TUNNEL_IDLE_MS);
            return new Tunnel(socket, in, out);
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    private static SSLSocket connectTls(RelayConfig config) throws IOException {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{new PinnedTrust(config.tlsCertSha256)}, new SecureRandom());
            SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
            socket.setSoTimeout(CONNECT_TIMEOUT_MS);
            socket.setEnabledProtocols(new String[]{"TLSv1.3"});
            socket.connect(new InetSocketAddress(config.serverHost, config.serverPort), CONNECT_TIMEOUT_MS);
            socket.startHandshake();
            return socket;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("TLS 1.3 初始化失败：" + e.getMessage(), e);
        }
    }

    private static final class PinnedTrust implements X509TrustManager {
        private final String fingerprint;

        PinnedTrust(String fingerprint) {
            this.fingerprint = fingerprint;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("客户端不校验服务端信任链以外的证书");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0) {
                throw new CertificateException("服务器没有提供证书");
            }
            try {
                chain[0].checkValidity();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(chain[0].getEncoded());
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) {
                    hex.append(String.format("%02x", b & 0xff));
                }
                String actual = hex.toString();
                if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII),
                        fingerprint.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII))) {
                    throw new CertificateException("服务器证书指纹不匹配");
                }
            } catch (CertificateException e) {
                throw e;
            } catch (Exception e) {
                throw new CertificateException("证书校验失败：" + e.getMessage(), e);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private static long randomNonzeroLong() {
        long value;
        do {
            value = RANDOM.nextLong();
        } while (value == 0);
        return value;
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65535) {
            throw new IOException("字符串过长");
        }
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = in.readUnsignedShort();
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static void writeFrame(OutputStream out, int type, byte[] payload) throws IOException {
        if (payload.length > 65535) {
            throw new IOException("帧过大");
        }
        byte[] header = new byte[]{VERSION, (byte) type, (byte) (payload.length >>> 8), (byte) payload.length};
        out.write(header);
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    static Frame readFrame(InputStream in) throws IOException {
        int first = in.read();
        if (first < 0) {
            return null;
        }
        byte[] rest = new byte[3];
        readFully(in, rest, 0, 3);
        int version = first & 0xff;
        if (version != VERSION) {
            throw new IOException("不支持的协议版本 " + version);
        }
        int type = rest[0] & 0xff;
        int length = ((rest[1] & 0xff) << 8) | (rest[2] & 0xff);
        byte[] payload = new byte[length];
        readFully(in, payload, 0, length);
        return new Frame(type, payload);
    }

    private static void readFully(InputStream in, byte[] buffer, int offset, int length) throws IOException {
        int pos = 0;
        while (pos < length) {
            int n = in.read(buffer, offset + pos, length - pos);
            if (n < 0) {
                throw new EOFException("连接意外关闭");
            }
            pos += n;
        }
    }
}
