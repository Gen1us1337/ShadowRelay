package org.shadowrelay.core.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

/** 私钥和令牌文件在 POSIX 系统上限制为仅属主可读写。 */
public final class FilePermissions {
    private static final Set<PosixFilePermission> OWNER_RW =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private FilePermissions() {
    }

    public static void ownerReadWrite(Path path) {
        try {
            Files.setPosixFilePermissions(path, OWNER_RW);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows 使用用户目录 ACL；非 POSIX 文件系统保持默认权限。
        }
    }
}
