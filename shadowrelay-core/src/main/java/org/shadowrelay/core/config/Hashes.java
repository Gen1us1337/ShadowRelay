package org.shadowrelay.core.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** 证书指纹、令牌摘要与恒定时间比较。 */
public final class Hashes {
    private Hashes() {
    }

    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 规范化证书指纹：去掉空格、冒号和短横线，转小写，必须为 64 位十六进制。 */
    public static String normalizeFingerprint(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("证书指纹不能为空");
        }
        String hex = raw.replace(":", "").replace(" ", "").replace("-", "").trim().toLowerCase(Locale.ROOT);
        if (!hex.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("证书指纹应为 SHA-256 的 64 位十六进制字符");
        }
        return hex;
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
