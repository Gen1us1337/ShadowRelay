package org.shadowrelay.core.net;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 直连路径的独立 DNS 解析器（UDP A 记录）。
 *
 * <p>Wintun 的 FakeIP DNS 会把所有域名解析成 198.18.0.0/15；Java 进程虽然通过
 * process_name 直连，但 {@code InetAddress.getByName} 仍可能拿到 FakeIP，导致
 * “智能模式未命中 → 本机直连”连到一个假地址。本解析器直接向公共 DNS 服务器发
 * UDP 查询，绕过系统解析器，让 Java 直连拿到真实 IPv4。</p>
 *
 * <p>服务器端也可以通过系统属性 {@code -Dshadowrelay.dns.mode=public} 使用它，
 * 避免服务端与客户端同机调试时被客户端 FakeIP 影响。默认不启用。</p>
 */
public final class DirectDnsResolver {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, CacheEntry> CACHE = new LinkedHashMap<>();
    private static final String DEFAULT_SERVERS = "223.5.5.5,119.29.29.29,1.1.1.1,8.8.8.8";

    private DirectDnsResolver() {
    }

    private record CacheEntry(InetAddress address, long expiresAt) {
    }

    /** 解析域名为 IPv4 地址；特殊处理 localhost 与 IPv4 字面量。 */
    public static InetAddress resolve(String host, int timeoutMs) throws IOException {
        String normalized = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IOException("直连目标域名为空");
        }
        if (normalized.equals("localhost")) {
            return InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        }
        if (normalized.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return InetAddress.getByAddress(parseIpv4(normalized));
        }
        synchronized (CACHE) {
            CacheEntry entry = CACHE.get(normalized);
            if (entry != null && entry.expiresAt > System.currentTimeMillis()) {
                return entry.address;
            }
        }
        IOException last = null;
        for (String server : servers()) {
            try {
                InetAddress address = queryA(normalized, server, Math.max(500, Math.min(2_000, timeoutMs)));
                synchronized (CACHE) {
                    if (CACHE.size() > 512) {
                        CACHE.clear();
                    }
                    CACHE.put(normalized, new CacheEntry(address, System.currentTimeMillis() + 60_000));
                }
                return address;
            } catch (IOException e) {
                last = e;
            }
        }
        throw new IOException("直连 DNS 解析失败：" + normalized + (last == null ? "" : "（" + last.getMessage() + "）"));
    }

    private static List<String> servers() {
        String configured = System.getProperty("shadowrelay.direct.dns", "");
        String raw = configured.isBlank() ? DEFAULT_SERVERS : configured;
        List<String> result = new ArrayList<>();
        for (String part : raw.split(",")) {
            String value = part.trim();
            if (value.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                result.add(value);
            }
        }
        return result;
    }

    private static InetAddress queryA(String host, String server, int timeoutMs) throws IOException {
        int id = RANDOM.nextInt(0xFFFF);
        byte[] query = buildQuery(id, host);
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(timeoutMs);
            InetSocketAddress target = new InetSocketAddress(InetAddress.getByName(server), 53);
            socket.send(new DatagramPacket(query, query.length, target));
            byte[] buffer = new byte[1500];
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                socket.receive(response);
                InetAddress result = parseResponse(buffer, response.getLength(), id);
                if (result != null) {
                    return result;
                }
            }
            throw new IOException("DNS " + server + " 无有效响应");
        }
    }

    private static byte[] buildQuery(int id, String host) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write((id >> 8) & 0xFF);
        out.write(id & 0xFF);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        for (String label : host.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.US_ASCII);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
        out.write(0);
        out.write(1);
        out.write(0);
        out.write(1);
        return out.toByteArray();
    }

    private static InetAddress parseResponse(byte[] data, int length, int expectedId) throws IOException {
        if (length < 12) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(data, 0, length);
        int id = buffer.getShort() & 0xFFFF;
        int flags = buffer.getShort() & 0xFFFF;
        int qdCount = buffer.getShort() & 0xFFFF;
        int anCount = buffer.getShort() & 0xFFFF;
        buffer.getShort();
        buffer.getShort();
        if (id != expectedId || (flags & 0x8000) == 0) {
            return null;
        }
        if ((flags & 0x000F) != 0) {
            throw new IOException("DNS 请求失败，rcode=" + (flags & 0x000F));
        }
        for (int i = 0; i < qdCount; i++) {
            skipName(buffer);
            if (buffer.remaining() < 4) {
                return null;
            }
            buffer.getShort();
            buffer.getShort();
        }
        for (int i = 0; i < anCount; i++) {
            skipName(buffer);
            if (buffer.remaining() < 10) {
                return null;
            }
            int type = buffer.getShort() & 0xFFFF;
            buffer.getShort();
            buffer.getInt();
            int rdLength = buffer.getShort() & 0xFFFF;
            if (buffer.remaining() < rdLength) {
                return null;
            }
            if (type == 1 && rdLength == 4) {
                byte[] address = new byte[4];
                buffer.get(address);
                return InetAddress.getByAddress(address);
            }
            buffer.position(buffer.position() + rdLength);
        }
        return null;
    }

    private static void skipName(ByteBuffer buffer) {
        int safety = 0;
        while (buffer.hasRemaining() && safety++ < 128) {
            int length = buffer.get() & 0xFF;
            if (length == 0) {
                return;
            }
            if ((length & 0xC0) == 0xC0) {
                if (buffer.hasRemaining()) {
                    buffer.get();
                }
                return;
            }
            int skip = Math.min(length, buffer.remaining());
            buffer.position(buffer.position() + skip);
        }
    }

    private static byte[] parseIpv4(String host) {
        String[] parts = host.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int value = Integer.parseInt(parts[i]);
            if (value < 0 || value > 255) {
                throw new IllegalArgumentException("IPv4 地址非法：" + host);
            }
            bytes[i] = (byte) value;
        }
        return bytes;
    }
}
