package org.shadowrelay.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.JsonSupport;

/** 仅影响界面的主题偏好，独立于连接/规则配置；切换主题不触碰正在运行的代理。 */
final class UiPreferences {
    public int schemaVersion = 1;
    /** neon | frost | noir | lilac */
    public String theme = "neon";
    /** 自定义模式强调色；暗色/亮色模式下也可作为可选微调。 */
    public String accent = "#00E5FF";
    /** 自定义模式背景基色。 */
    public String background = "#050B18";

    static UiPreferences load(Path configDir) {
        Path file = configDir.resolve("ui-preferences.json");
        if (Files.isRegularFile(file)) {
            try {
                UiPreferences loaded = JsonSupport.mapper().readValue(file.toFile(), UiPreferences.class);
                if (loaded != null) {
                    return loaded.sanitized();
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return new UiPreferences();
    }

    UiPreferences sanitized() {
        if ("dark".equals(theme)) {
            theme = "neon";
        } else if ("light".equals(theme)) {
            theme = "frost";
        } else if ("custom".equals(theme)) {
            theme = "lilac";
        }
        if (!"neon".equals(theme) && !"frost".equals(theme) && !"noir".equals(theme) && !"lilac".equals(theme)) {
            theme = "neon";
        }
        accent = validHex(accent, "#00E5FF");
        background = validHex(background, "#050B18");
        return this;
    }

    void save(Path configDir) {
        try {
            sanitized();
            Path file = configDir.resolve("ui-preferences.json");
            Files.createDirectories(configDir);
            ConfigStore.writeTextAtomic(file, JsonSupport.mapper().writerWithDefaultPrettyPrinter()
                    .writeValueAsString(this) + System.lineSeparator());
        } catch (IOException | RuntimeException ignored) {
        }
    }

    static String validHex(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String v = value.trim();
        if (!v.startsWith("#")) {
            v = "#" + v;
        }
        if (v.matches("#[0-9a-fA-F]{6}")) {
            return v.toUpperCase(Locale.ROOT);
        }
        return fallback;
    }
}
