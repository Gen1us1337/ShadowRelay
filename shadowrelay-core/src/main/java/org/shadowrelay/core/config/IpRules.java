package org.shadowrelay.core.config;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import org.shadowrelay.core.net.TargetPolicy;

/**
 * 透明 IP 模式的 IPv4/CIDR 规则。只接受公网 IPv4 目标段，避免误拦截局域网/回环流量。
 * CIDR 支持 /8 到 /32（更短的前缀过于宽泛，不适用于"特定 IP 列表"）。
 */
public final class IpRules {
    private IpRules() {
    }

    public record Cidr(int network, int prefix) {
        public int mask() {
            return prefix == 32 ? -1 : (int) (0xFFFFFFFFL << (32 - prefix));
        }

        public boolean matches(int ipv4) {
            return (ipv4 & mask()) == network;
        }
    }

    private static final String[] BLOCKED_CIDRS = {
            "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
            "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24",
            "192.88.99.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24",
            "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4"
    };
    private static final long[][] BLOCKED_RANGES = buildBlockedRanges();

    private static long[][] buildBlockedRanges() {
        long[][] result = new long[BLOCKED_CIDRS.length][2];
        for (int i = 0; i < BLOCKED_CIDRS.length; i++) {
            String[] parts = BLOCKED_CIDRS[i].split("/");
            int ip = parseIpv4Unchecked(parts[0]);
            int prefix = Integer.parseInt(parts[1]);
            long mask = maskLong(prefix);
            long start = ip & 0xFFFFFFFFL & mask;
            result[i] = new long[]{start, start + (1L << (32 - prefix)) - 1};
        }
        return result;
    }

    public static int parseIpv4(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("IPv4 地址不能为空");
        }
        String value = raw.trim();
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("IPv4 地址格式非法: " + raw);
        }
        int result = 0;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3 || !part.matches("\\d+")
                    || (part.length() > 1 && part.startsWith("0"))) {
                throw new IllegalArgumentException("IPv4 地址格式非法: " + raw);
            }
            int valuePart;
            try {
                valuePart = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("IPv4 地址格式非法: " + raw);
            }
            if (valuePart < 0 || valuePart > 255) {
                throw new IllegalArgumentException("IPv4 地址超出范围: " + raw);
            }
            result = (result << 8) | valuePart;
        }
        return result;
    }

    private static int parseIpv4Unchecked(String raw) {
        return parseIpv4(raw);
    }

    public static String formatIpv4(int ipv4) {
        return ((ipv4 >>> 24) & 0xFF) + "." + ((ipv4 >>> 16) & 0xFF) + "."
                + ((ipv4 >>> 8) & 0xFF) + "." + (ipv4 & 0xFF);
    }

    public static byte[] toBytes(int ipv4) {
        return new byte[]{(byte) (ipv4 >>> 24), (byte) (ipv4 >>> 16),
                (byte) (ipv4 >>> 8), (byte) ipv4};
    }

    public static int fromBytes(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    private static long maskLong(int prefix) {
        return prefix == 0 ? 0L : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
    }

    public static boolean isPublicIpv4(int ipv4) {
        try {
            return TargetPolicy.isPublicAddress(InetAddress.getByAddress(toBytes(ipv4)));
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** 精确公网 IPv4 目标（用于隧道 OPEN 与地址校验）。 */
    public static String normalizeIpv4Target(String raw) {
        int ip = parseIpv4(raw);
        if (!isPublicIpv4(ip)) {
            throw new IllegalArgumentException("透明 IP 模式仅支持公网 IPv4 地址: " + raw);
        }
        return formatIpv4(ip);
    }

    /** 规范化规则：接受 "a.b.c.d"（等价 /32）或 "a.b.c.d/prefix"；返回网络地址/前缀。 */
    public static String normalizeCidr(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("IP/CIDR 规则不能为空");
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        int slash = value.indexOf('/');
        String ipPart = slash >= 0 ? value.substring(0, slash) : value;
        int prefix = 32;
        if (slash >= 0) {
            String prefixPart = value.substring(slash + 1);
            if (!prefixPart.matches("\\d{1,2}")) {
                throw new IllegalArgumentException("CIDR 前缀长度非法: " + raw);
            }
            prefix = Integer.parseInt(prefixPart);
            if (prefix < 8 || prefix > 32) {
                throw new IllegalArgumentException("CIDR 前缀必须在 /8 到 /32 之间（更宽泛的段不适用于特定 IP 列表）");
            }
        }
        int ip = parseIpv4(ipPart);
        long mask = maskLong(prefix);
        long networkLong = ip & 0xFFFFFFFFL & mask;
        long endLong = networkLong + (1L << (32 - prefix)) - 1;
        for (long[] blocked : BLOCKED_RANGES) {
            if (networkLong <= blocked[1] && blocked[0] <= endLong) {
                throw new IllegalArgumentException("IP/CIDR 规则不能包含私有、回环、链路本地、文档或保留地址: " + raw);
            }
        }
        int network = (int) networkLong;
        if (!isPublicIpv4(network) || !isPublicIpv4((int) endLong)) {
            throw new IllegalArgumentException("IP/CIDR 规则必须是公网单播范围: " + raw);
        }
        return formatIpv4(network) + "/" + prefix;
    }

    public static Cidr parseCidr(String normalizedOrRaw) {
        String normalized = normalizeCidr(normalizedOrRaw);
        int slash = normalized.indexOf('/');
        int network = parseIpv4(normalized.substring(0, slash));
        int prefix = Integer.parseInt(normalized.substring(slash + 1));
        return new Cidr(network, prefix);
    }

    public static boolean matches(String normalizedOrRaw, int ipv4) {
        return parseCidr(normalizedOrRaw).matches(ipv4);
    }
}
