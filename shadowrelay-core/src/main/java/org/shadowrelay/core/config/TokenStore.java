package org.shadowrelay.core.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Base64;

/** 客户端/服务端共享的令牌工具。客户端保存原始令牌，服务端只保存 SHA-256。 */
public final class TokenStore {
    private static final SecureRandom RANDOM = new SecureRandom();

    private TokenStore() {
    }

    public static String generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String load(Path file) throws IOException {
        if (!Files.exists(file)) {
            return "";
        }
        return Files.readString(file, StandardCharsets.UTF_8).trim();
    }

    public static void save(Path file, String token) throws IOException {
        String value = token == null ? "" : token.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("令牌不能为空");
        }
        if (value.length() < 16) {
            throw new IllegalArgumentException("令牌至少需要 16 个字符");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > 512) {
            throw new IllegalArgumentException("令牌过长");
        }
        if (value.contains("\n") || value.contains("\r")) {
            throw new IllegalArgumentException("令牌不能包含换行");
        }
        Path absolute = file.toAbsolutePath().normalize();
        if (absolute.getParent() != null) {
            Files.createDirectories(absolute.getParent());
        }
        Path tmp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
        Files.writeString(tmp, value + "\n", StandardCharsets.UTF_8);
        FilePermissions.ownerReadWrite(tmp);
        try {
            Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
        }
        FilePermissions.ownerReadWrite(absolute);
    }
}
