package org.shadowrelay.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;

/** ServerConfig 新字段（defaultMode / rulesVersion / configVersion / allowGlobal）的默认值、校验与离线管理版本递增。 */
class ServerSetupTest {
    @TempDir
    Path tempDir;

    @Test
    void legacyServerJsonWithoutNewFieldsGetsSafeDefaults() throws Exception {
        Path file = tempDir.resolve("legacy-server.json");
        String legacy = """
                {
                  "schemaVersion" : 1,
                  "publicHost" : "",
                  "publicPort" : 0,
                  "listen" : { "host" : "0.0.0.0", "port" : 8443 },
                  "tls" : { "certFile" : "server.crt", "keyFile" : "server.key" },
                  "auth" : { "clients" : [ { "id" : "default", "tokenSha256" : "%s" } ] },
                  "policy" : {
                    "allowedDomainSuffixes" : [ "pixiv.net" ],
                    "allowedIpCidrs" : [ ],
                    "allowedPorts" : [ 443, 80 ]
                  },
                  "timeouts" : { "connectMs" : 10000, "idleMs" : 300000, "handshakeMs" : 10000 },
                  "limits" : { "maxConnections" : 1024, "frameBytes" : 32768 },
                  "logging" : { "level" : "INFO", "file" : "logs/server.log" }
                }
                """.formatted(Hashes.sha256Hex("0123456789abcdef0123456789abcdef"));
        Files.writeString(file, legacy, StandardCharsets.UTF_8);

        ServerConfig config = new ConfigStore<>(ServerConfig.class, file).load().orElseThrow().validate();
        assertEquals("smart", config.defaultMode);
        assertEquals(1L, config.rulesVersion);
        assertEquals(1L, config.configVersion);
        assertTrue(config.policy.allowGlobal);
        assertEquals(List.of("pixiv.net"), config.policy.allowedDomainSuffixes);
        // 保存后新字段写入 JSON，旧字段保持兼容。
        new ConfigStore<>(ServerConfig.class, file).save(config);
        String saved = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(saved.contains("\"defaultMode\" : \"smart\""), saved);
        assertTrue(saved.contains("\"rulesVersion\" : 1"), saved);
        assertTrue(saved.contains("\"configVersion\" : 1"), saved);
        assertTrue(saved.contains("\"allowGlobal\" : true"), saved);
        // 再次加载得到相同的默认值。
        ServerConfig reloaded = new ConfigStore<>(ServerConfig.class, file).load().orElseThrow().validate();
        assertEquals("smart", reloaded.defaultMode);
        assertEquals(1L, reloaded.rulesVersion);
        assertEquals(1L, reloaded.configVersion);
        assertTrue(reloaded.policy.allowGlobal);
    }

    @Test
    void validateRejectsInvalidModeAndVersions() {
        ServerConfig badMode = baseConfig();
        badMode.defaultMode = "turbo";
        IllegalArgumentException modeError = assertThrows(IllegalArgumentException.class, badMode::validate);
        assertTrue(modeError.getMessage().contains("defaultMode"), modeError.getMessage());

        ServerConfig badRulesVersion = baseConfig();
        badRulesVersion.rulesVersion = 0;
        IllegalArgumentException rulesError = assertThrows(IllegalArgumentException.class, badRulesVersion::validate);
        assertTrue(rulesError.getMessage().contains("rulesVersion"), rulesError.getMessage());

        ServerConfig badConfigVersion = baseConfig();
        badConfigVersion.configVersion = 0;
        IllegalArgumentException configError = assertThrows(IllegalArgumentException.class, badConfigVersion::validate);
        assertTrue(configError.getMessage().contains("configVersion"), configError.getMessage());

        // 大写/首尾空白被规范化；空白回退为 smart。
        ServerConfig normalized = baseConfig();
        normalized.defaultMode = "  GLOBAL ";
        assertEquals("global", normalized.validate().defaultMode);

        ServerConfig blank = baseConfig();
        blank.defaultMode = "   ";
        assertEquals("smart", blank.validate().defaultMode);

        ServerConfig allowGlobalOff = baseConfig();
        allowGlobalOff.policy.allowGlobal = false;
        assertFalse(allowGlobalOff.validate().policy.allowGlobal);
        assertTrue(baseConfig().validate().policy.allowGlobal);
    }

    /** 一个除新增字段外其余都合法的基准配置（含一个客户端凭据）。 */
    private static ServerConfig baseConfig() {
        ServerConfig config = new ServerConfig();
        config.auth.clients = new ArrayList<>();
        config.auth.clients.add(new ServerConfig.ClientCredential("default",
                Hashes.sha256Hex("0123456789abcdef0123456789abcdef")));
        return config;
    }

    @Test
    void initializeBumpsVersionsOnReinitializeAndHonorsDefaultMode() throws Exception {
        Path configFile = tempDir.resolve("server.json");
        ServerConfig first = ServerSetup.initialize(configFile, "hk.example", 8443,
                List.of("pixiv.net"), List.of(), List.of(443, 80), "smart");
        assertEquals("smart", first.defaultMode);
        assertEquals(1L, first.rulesVersion);
        assertEquals(1L, first.configVersion);
        assertTrue(first.policy.allowGlobal);

        ServerConfig reloaded = ServerSetup.load(configFile);
        assertEquals("smart", reloaded.defaultMode);
        assertEquals(1L, reloaded.rulesVersion);
        assertEquals(1L, reloaded.configVersion);

        // 重新初始化（轮换凭据 + 替换规则集）：版本各 +1，可切换默认模式。
        ServerConfig second = ServerSetup.initialize(configFile, "hk.example", 8443,
                List.of("pixiv.net", "pximg.net"), List.of("1.1.1.1/32"), List.of(443), "global");
        assertEquals("global", second.defaultMode);
        assertEquals(2L, second.rulesVersion);
        assertEquals(2L, second.configVersion);
        assertEquals(List.of("pixiv.net", "pximg.net"), ServerSetup.load(configFile).policy.allowedDomainSuffixes);

        // 非法 defaultMode 在写盘前被拒绝，文件保持不变。
        assertThrows(IllegalArgumentException.class, () -> ServerSetup.initialize(configFile, "hk.example", 8443,
                List.of("pixiv.net"), List.of(), List.of(443), "bogus"));
        ServerConfig unchanged = ServerSetup.load(configFile);
        assertEquals(2L, unchanged.rulesVersion);
        assertEquals(2L, unchanged.configVersion);
        assertEquals("global", unchanged.defaultMode);
    }

    @Test
    void offlineEditsBumpVersionsConsistently() throws Exception {
        Path configFile = tempDir.resolve("server.json");
        ServerSetup.initialize(configFile, "hk.example", 8443,
                List.of("pixiv.net"), List.of(), List.of(443, 80), "smart");

        // updateWhitelist：规则与配置都变化 → 两个版本各 +1，可同时改默认模式。
        ServerConfig updated = ServerSetup.updateWhitelist(configFile, "pixiv.net,pximg.net", "1.1.1.1/32", "443",
                "global");
        assertEquals(2L, updated.rulesVersion);
        assertEquals(2L, updated.configVersion);
        assertEquals("global", updated.defaultMode);
        assertEquals(List.of("pixiv.net", "pximg.net"), updated.policy.allowedDomainSuffixes);
        assertEquals(List.of("1.1.1.1/32"), updated.policy.allowedIpCidrs);
        assertEquals(List.of(443), updated.policy.allowedPorts);

        // 非法模式：抛异常且不写盘、版本不变。
        assertThrows(IllegalArgumentException.class, () -> ServerSetup.updateWhitelist(configFile, "pixiv.net", "", "443",
                "invalid-mode"));
        ServerConfig afterRejected = ServerSetup.load(configFile);
        assertEquals(2L, afterRejected.rulesVersion);
        assertEquals(2L, afterRejected.configVersion);
        assertEquals("global", afterRejected.defaultMode);

        // updateDomains：只改域名也属于规则变化 → 两个版本各 +1，默认模式保留。
        ServerConfig domains = ServerSetup.updateDomains(configFile, "only.example");
        assertEquals(3L, domains.rulesVersion);
        assertEquals(3L, domains.configVersion);
        assertEquals("global", domains.defaultMode);
        assertEquals(List.of("only.example"), domains.policy.allowedDomainSuffixes);

        // updateDefaultMode：只改配置 → 仅 configVersion +1。
        ServerConfig mode = ServerSetup.updateDefaultMode(configFile, "smart");
        assertEquals("smart", mode.defaultMode);
        assertEquals(3L, mode.rulesVersion);
        assertEquals(4L, mode.configVersion);
        assertThrows(IllegalArgumentException.class, () -> ServerSetup.updateDefaultMode(configFile, "nope"));

        // updatePublicHost：只改公网地址 → 仅 configVersion +1。
        ServerConfig host = ServerSetup.updatePublicHost(configFile, "edge.example");
        assertEquals("edge.example", host.publicHost);
        assertEquals(3L, host.rulesVersion);
        assertEquals(5L, host.configVersion);

        // 最终磁盘状态与返回值一致。
        ServerConfig finalConfig = ServerSetup.load(configFile);
        assertEquals(5L, finalConfig.configVersion);
        assertEquals(3L, finalConfig.rulesVersion);
        assertEquals("smart", finalConfig.defaultMode);
        assertEquals("edge.example", finalConfig.publicHost);
    }
}
