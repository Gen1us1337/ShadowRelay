package org.shadowrelay.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** OPEN / OPEN_RESULT / PING / PONG 的负载编解码器。 */
public final class ControlPayloads {
    private ControlPayloads() {
    }

    public record OpenRequest(long connId, int port, int addressType, String address, String token) {
        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(connId);
                out.writeShort(port);
                out.writeByte(addressType);
                byte[] addr = address.getBytes(StandardCharsets.UTF_8);
                out.writeShort(addr.length);
                out.write(addr);
                byte[] tok = token.getBytes(StandardCharsets.UTF_8);
                out.writeShort(tok.length);
                out.write(tok);
                out.flush();
                return bytes.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static OpenRequest decode(byte[] payload) throws ProtocolException {
            try {
                return decodeInSpecOrder(payload);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                throw new ProtocolException("OPEN 负载格式错误: " + e.getMessage());
            }
        }

        private static OpenRequest decodeInSpecOrder(byte[] payload) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
            long connId = in.readLong();
            int port = in.readUnsignedShort();
            if (port < 1) {
                throw new ProtocolException("目标端口非法");
            }
            int addressType = in.readUnsignedByte();
            if (addressType < Protocol.ADDRESS_DOMAIN || addressType > Protocol.ADDRESS_IPV6) {
                throw new ProtocolException("地址类型非法");
            }
            String address = readString(in, Protocol.MAX_ADDRESS_BYTES, "目标地址", true);
            String token = readString(in, Protocol.MAX_TOKEN_BYTES, "令牌", false);
            if (token.isEmpty()) {
                throw new ProtocolException("令牌不能为空");
            }
            if (in.read() != -1) {
                throw new ProtocolException("OPEN 负载包含多余字节");
            }
            return new OpenRequest(connId, port, addressType, address, token);
        }
    }

    public record OpenResult(long connId, RelayStatus status, String message) {
        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(connId);
                out.writeShort(status.code());
                byte[] msg = FrameIO.encodeMessage(message == null ? status.message() : message);
                out.writeShort(msg.length);
                out.write(msg);
                out.flush();
                return bytes.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static OpenResult decode(byte[] payload) throws ProtocolException {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                long connId = in.readLong();
                RelayStatus status = RelayStatus.fromCode(in.readUnsignedShort());
                String message = readString(in, Protocol.MAX_MESSAGE_BYTES, "消息", true);
                if (in.read() != -1) {
                    throw new ProtocolException("OPEN_RESULT 负载包含多余字节");
                }
                return new OpenResult(connId, status, message);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                throw new ProtocolException("OPEN_RESULT 负载格式错误: " + e.getMessage());
            }
        }
    }

    public record PingRequest(long nonce, String token) {
        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(nonce);
                byte[] tok = token.getBytes(StandardCharsets.UTF_8);
                if (tok.length > Protocol.MAX_TOKEN_BYTES) {
                    throw new IllegalArgumentException("令牌过长");
                }
                out.writeShort(tok.length);
                out.write(tok);
                out.flush();
                return bytes.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static PingRequest decode(byte[] payload) throws ProtocolException {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                long nonce = in.readLong();
                String token = readString(in, Protocol.MAX_TOKEN_BYTES, "令牌", false);
                if (in.read() != -1 || token.isEmpty()) {
                    throw new ProtocolException("PING 负载格式错误");
                }
                return new PingRequest(nonce, token);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException e) {
                throw new ProtocolException("PING 负载格式错误: " + e.getMessage());
            }
        }
    }

    public record Pong(long nonce, RelayStatus status) {
        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(16);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(nonce);
                out.writeShort(status.code());
                out.flush();
                return bytes.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static Pong decode(byte[] payload) throws ProtocolException {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                long nonce = in.readLong();
                RelayStatus status = RelayStatus.fromCode(in.readUnsignedShort());
                if (in.read() != -1) {
                    throw new ProtocolException("PONG 负载包含多余字节");
                }
                return new Pong(nonce, status);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException e) {
                throw new ProtocolException("PONG 负载格式错误: " + e.getMessage());
            }
        }
    }

    /**
     * RULE_SYNC（type=8）：客户端把当前希望生效的完整白名单以 TLS 帧发送给服务端。
     * 服务端验证令牌后原子替换内存策略并持久化；重复发送同一集合是幂等的。
     */
    public record RuleSyncRequest(long requestId, String token, List<String> domains,
                                  List<String> ipv4Cidrs, List<Integer> ports) {
        public static final int MAX_DOMAINS = 256;
        public static final int MAX_CIDRS = 256;
        public static final int MAX_PORTS = 64;

        public RuleSyncRequest {
            domains = domains == null ? List.of() : List.copyOf(domains);
            ipv4Cidrs = ipv4Cidrs == null ? List.of() : List.copyOf(ipv4Cidrs);
            ports = ports == null ? List.of() : List.copyOf(ports);
        }

        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(requestId);
                byte[] tokenBytes = token.getBytes(StandardCharsets.UTF_8);
                if (tokenBytes.length < 1 || tokenBytes.length > Protocol.MAX_TOKEN_BYTES) {
                    throw new IllegalArgumentException("令牌长度非法");
                }
                out.writeShort(tokenBytes.length);
                out.write(tokenBytes);
                if (domains.size() > MAX_DOMAINS || ipv4Cidrs.size() > MAX_CIDRS
                        || ports.size() > MAX_PORTS) {
                    throw new IllegalArgumentException("规则数量超过单次同步上限");
                }
                out.writeShort(domains.size());
                for (String domain : domains) {
                    writeSmallString(out, domain, Protocol.MAX_ADDRESS_BYTES, "域名");
                }
                out.writeShort(ipv4Cidrs.size());
                for (String cidr : ipv4Cidrs) {
                    writeSmallString(out, cidr, Protocol.MAX_ADDRESS_BYTES, "IP/CIDR");
                }
                out.writeShort(ports.size());
                for (Integer port : ports) {
                    if (port == null || port < 1 || port > 65_535) {
                        throw new IllegalArgumentException("端口非法");
                    }
                    out.writeShort(port);
                }
                out.flush();
                byte[] payload = bytes.toByteArray();
                if (payload.length > Protocol.MAX_RULE_PAYLOAD) {
                    throw new IllegalArgumentException("规则同步负载超过 " + Protocol.MAX_RULE_PAYLOAD + " 字节");
                }
                return payload;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static RuleSyncRequest decode(byte[] payload) throws ProtocolException {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                long requestId = in.readLong();
                String token = readString(in, Protocol.MAX_TOKEN_BYTES, "令牌", false);
                int domainCount = in.readUnsignedShort();
                if (domainCount > MAX_DOMAINS) {
                    throw new ProtocolException("域名数量超过上限");
                }
                List<String> domains = new ArrayList<>(domainCount);
                for (int i = 0; i < domainCount; i++) {
                    domains.add(readString(in, Protocol.MAX_ADDRESS_BYTES, "域名", false));
                }
                int cidrCount = in.readUnsignedShort();
                if (cidrCount > MAX_CIDRS) {
                    throw new ProtocolException("IP/CIDR 数量超过上限");
                }
                List<String> cidrs = new ArrayList<>(cidrCount);
                for (int i = 0; i < cidrCount; i++) {
                    cidrs.add(readString(in, Protocol.MAX_ADDRESS_BYTES, "IP/CIDR", false));
                }
                int portCount = in.readUnsignedShort();
                if (portCount > MAX_PORTS) {
                    throw new ProtocolException("端口数量超过上限");
                }
                List<Integer> ports = new ArrayList<>(portCount);
                for (int i = 0; i < portCount; i++) {
                    int port = in.readUnsignedShort();
                    if (port == 0) {
                        throw new ProtocolException("端口不能为 0");
                    }
                    ports.add(port);
                }
                if (in.read() != -1) {
                    throw new ProtocolException("RULE_SYNC 负载包含多余字节");
                }
                return new RuleSyncRequest(requestId, token, domains, cidrs, ports);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                throw new ProtocolException("RULE_SYNC 负载格式错误: " + e.getMessage());
            }
        }
    }

    /** RULE_SYNC_RESULT（type=9）：状态 OK 表示规则已在服务端内存与磁盘生效。 */
    public record RuleSyncResult(long requestId, RelayStatus status, String message) {
        public byte[] encode() {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeLong(requestId);
                out.writeShort(status.code());
                byte[] msg = FrameIO.encodeMessage(message == null ? status.message() : message);
                out.writeShort(msg.length);
                out.write(msg);
                out.flush();
                return bytes.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        public static RuleSyncResult decode(byte[] payload) throws ProtocolException {
            try {
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
                long requestId = in.readLong();
                RelayStatus status = RelayStatus.fromCode(in.readUnsignedShort());
                String message = readString(in, Protocol.MAX_MESSAGE_BYTES, "消息", true);
                if (in.read() != -1) {
                    throw new ProtocolException("RULE_SYNC_RESULT 负载包含多余字节");
                }
                return new RuleSyncResult(requestId, status, message);
            } catch (ProtocolException e) {
                throw e;
            } catch (IOException e) {
                throw new ProtocolException("RULE_SYNC_RESULT 负载格式错误: " + e.getMessage());
            }
        }
    }

    private static String readString(DataInputStream in, int maxBytes, String label, boolean allowEmpty)
            throws IOException {
        int length = in.readUnsignedShort();
        if (length > maxBytes || (!allowEmpty && length == 0)) {
            throw new ProtocolException(label + "长度非法: " + length);
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeSmallString(DataOutputStream out, String value, int maxBytes, String label)
            throws IOException {
        if (value == null) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > maxBytes) {
            throw new IllegalArgumentException(label + "长度非法");
        }
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    /** 把异常对象转换成对端可以显示的简短 RST 消息。 */
    public static byte[] encodeRst(String message) {
        return FrameIO.encodeMessage(message);
    }
}
