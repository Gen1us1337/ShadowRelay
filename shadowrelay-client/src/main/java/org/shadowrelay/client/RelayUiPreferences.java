package org.shadowrelay.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.JsonSupport;

/** Relay Air 网页界面的本机偏好（仅主题）；网络、规则与节点配置不属于本机偏好。 */
final class RelayUiPreferences {
    public int schemaVersion = 1;
    /** light | dark */
    public String theme = "light";

    static RelayUiPreferences load(Path configDir) {
        Path file = configDir.resolve("relay-ui.json");
        if (Files.isRegularFile(file)) {
            try {
                RelayUiPreferences loaded = JsonSupport.mapper().readValue(file.toFile(), RelayUiPreferences.class);
                if (loaded != null) {
                    return loaded.sanitized();
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        return new RelayUiPreferences();
    }

    RelayUiPreferences sanitized() {
        if (!"dark".equalsIgnoreCase(theme)) {
            theme = "light";
        } else {
            theme = "dark";
        }
        return this;
    }

    void save(Path configDir) {
        try {
            sanitized();
            Files.createDirectories(configDir);
            ConfigStore.writeTextAtomic(configDir.resolve("relay-ui.json"),
                    JsonSupport.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(this)
                            + System.lineSeparator());
        } catch (IOException | RuntimeException ignored) {
        }
    }
}
