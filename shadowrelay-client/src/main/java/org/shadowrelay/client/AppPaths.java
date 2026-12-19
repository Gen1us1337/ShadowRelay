package org.shadowrelay.client;

import java.nio.file.Path;

/** 客户端配置目录。Windows 为 %APPDATA%\ShadowRelay，Linux 为 ~/.config/shadowrelay。 */
public final class AppPaths {
    private AppPaths() {
    }

    public static Path defaultClientConfig() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            Path base = appData != null && !appData.isBlank()
                    ? Path.of(appData) : Path.of(System.getProperty("user.home", "."), "AppData", "Roaming");
            return base.resolve("ShadowRelay").resolve("client.json");
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path base = xdg != null && !xdg.isBlank()
                ? Path.of(xdg) : Path.of(System.getProperty("user.home", "."), ".config");
        return base.resolve("shadowrelay").resolve("client.json");
    }
}
