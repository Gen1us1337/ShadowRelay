package org.shadowrelay.core.net;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/** 代理出口的 SSRF 防护：只允许连接全球可路由的单播地址。 */
public final class TargetPolicy {
    private TargetPolicy() {
    }

    public static boolean isPublicAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            return isPublicIpv4(bytes);
        }
        if (address instanceof Inet6Address) {
            return isPublicIpv6(bytes);
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] bytes) {
        int v = ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF);
        int first = (v >>> 24) & 0xFF;
        if (first == 0 || first == 10 || first == 127 || first >= 224) {
            return false;
        }
        if (first == 100 && (v & 0xFFC00000) == 0x64400000) {       // 100.64.0.0/10 CGNAT
            return false;
        }
        if (first == 169 && (v & 0xFFFF0000) == 0xA9FE0000) {       // 169.254.0.0/16
            return false;
        }
        if (first == 172 && (v & 0xFFF00000) == 0xAC100000) {       // 172.16.0.0/12
            return false;
        }
        if (first == 192 && (v & 0xFFFF0000) == 0xC0A80000) {       // 192.168.0.0/16
            return false;
        }
        if ((v & 0xFFFFFF00) == 0xC0000000) {                        // 192.0.0.0/24
            return false;
        }
        if ((v & 0xFFFFFF00) == 0xC0000200) {                        // 192.0.2.0/24 文档
            return false;
        }
        if ((v & 0xFFFFFF00) == 0xC0586300) {                        // 192.88.99.0/24
            return false;
        }
        if ((v & 0xFFFE0000) == 0xC6120000) {                        // 198.18.0.0/15 基准测试
            return false;
        }
        if ((v & 0xFFFFFF00) == 0xC6336400) {                        // 198.51.100.0/24 文档
            return false;
        }
        if ((v & 0xFFFFFF00) == 0xCB007100) {                        // 203.0.113.0/24 文档
            return false;
        }
        return true;
    }

    private static boolean isPublicIpv6(byte[] bytes) {
        if (bytes.length != 16) {
            return false;
        }
        // 仅允许 2000::/3 全球单播，排除其中 2001:db8::/32 文档前缀。
        if ((bytes[0] & 0xE0) != 0x20) {
            return false;
        }
        if ((bytes[0] & 0xFF) == 0x20 && (bytes[1] & 0xFF) == 0x01
                && (bytes[2] & 0xFF) == 0x0D && (bytes[3] & 0xFF) == 0xB8) {
            return false;
        }
        return true;
    }
}
