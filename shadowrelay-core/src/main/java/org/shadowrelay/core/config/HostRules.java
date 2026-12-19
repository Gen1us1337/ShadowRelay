package org.shadowrelay.core.config;

import java.net.IDN;
import java.util.Collection;
import java.util.Locale;

/** 域名规范化与后缀匹配。规则 "pixiv.net" 同时匹配 pixiv.net 和 *.pixiv.net。 */
public final class HostRules {
    private HostRules() {
    }

    public static String normalizeDomain(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("域名不能为空");
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("*.")) {
            value = value.substring(2);
        }
        while (value.startsWith(".")) {
            value = value.substring(1);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new IllegalArgumentException("域名不能为空");
        }
        if (value.contains("/") || value.contains(":") || value.contains("@") || value.contains(" ")
                || value.contains("\\")) {
            throw new IllegalArgumentException("域名格式非法: " + raw);
        }
        String ascii;
        try {
            ascii = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("域名格式非法: " + raw);
        }
        if (ascii.isEmpty() || ascii.length() > 253) {
            throw new IllegalArgumentException("域名长度非法: " + raw);
        }
        for (String label : ascii.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")
                    || !label.matches("[a-z0-9-]+")) {
                throw new IllegalArgumentException("域名标签非法: " + raw);
            }
        }
        if (looksLikeIpv4(ascii)) {
            throw new IllegalArgumentException("请填写域名而不是 IP 地址: " + raw);
        }
        return ascii;
    }

    private static boolean looksLikeIpv4(String value) {
        return value.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    public static boolean matches(String rule, String host) {
        return host.equals(rule) || host.endsWith("." + rule);
    }

    public static boolean matchesAny(Collection<String> rules, String host) {
        for (String rule : rules) {
            if (matches(rule, host)) {
                return true;
            }
        }
        return false;
    }
}
