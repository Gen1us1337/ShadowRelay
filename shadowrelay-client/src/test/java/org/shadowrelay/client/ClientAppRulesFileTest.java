package org.shadowrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.log.Log;

class ClientAppRulesFileTest {
    @TempDir
    Path dir;

    @AfterEach
    void stopLogging() {
        Log.configure("INFO", null);
    }

    private static ClientConfig baseConfig() {
        ClientConfig cfg = new ClientConfig();
        cfg.server.host = "old.example";
        cfg.server.port = 8443;
        cfg.server.tlsCertSha256 = "ab".repeat(32);
        cfg.rules.domains = new ArrayList<>(List.of("old.test"));
        cfg.rules.ports = new ArrayList<>(List.of(443));
        cfg.transparent.ipCidrs = new ArrayList<>();
        cfg.validate();
        return cfg;
    }

    private Path rulesFile(String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void rulesFileIsAuthoritativeAndImportExportDoesNotTouchConnectionOrToken() throws Exception {
        Path clientPath = dir.resolve("client.json");
        new ConfigStore<>(ClientConfig.class, clientPath).save(baseConfig());
        ClientApp app = ClientApp.open(clientPath);
        try {
            assertTrue(Files.isRegularFile(app.rulesPath()), "首次运行应生成独立 rules.json");
            assertTrue(Files.readString(app.rulesPath(), StandardCharsets.UTF_8).contains("old.test"));

            // 终端/设置等其他入口通过 updateConfig 保存时，也要同步写入 rules.json。
            ClientConfig manual = app.copyConfig();
            manual.rules.domains = new ArrayList<>(List.of("manual.test"));
            app.updateConfig(manual);
            assertTrue(Files.readString(app.rulesPath(), StandardCharsets.UTF_8).contains("manual.test"));

            // Android 导出格式（无 ipCidrs）：域名统一规范化，保留当前透明规则。
            Path android = rulesFile("android-rules.json", "{\"schemaVersion\":1,\"kind\":\"shadowrelay-rules\","
                    + "\"domains\":[\"Example.COM\",\"*.imported.test\"],\"ports\":[443,8443]}");
            app.importRules(android);
            assertEquals(List.of("example.com", "imported.test"), app.config().rules.domains);
            assertEquals(List.of(443, 8443), app.config().rules.ports);
            assertTrue(app.config().transparent.ipCidrs.isEmpty());

            // Windows 格式：可同时替换透明 IP/CIDR。
            Path windows = rulesFile("windows-rules.json", "{\"schemaVersion\":1,\"kind\":\"shadowrelay-rules\","
                    + "\"domains\":[\"win.test\"],\"ports\":[443],\"ipCidrs\":[\"1.1.1.1/32\"]}");
            app.importRules(windows);
            assertEquals(List.of("win.test"), app.config().rules.domains);
            assertEquals(List.of("1.1.1.1/32"), app.config().transparent.ipCidrs);

            // Android 文件再次导入时应保留已设置的 ipCidrs（因为文件未声明该字段）。
            app.importRules(rulesFile("android2.json",
                    "{\"kind\":\"shadowrelay-rules\",\"domains\":[\"keep-cidr.test\"],\"ports\":[443]}"));
            assertEquals(List.of("keep-cidr.test"), app.config().rules.domains);
            assertEquals(List.of("1.1.1.1/32"), app.config().transparent.ipCidrs);

            // 选择 bootstrap 时只提取规则，绝不修改节点/令牌/透明规则之外的东西，也绝不写令牌进规则文件。
            String fp = "cd".repeat(32);
            Path bootstrapLike = rulesFile("client-bootstrap.json", "{\"schemaVersion\":1,"
                    + "\"serverHost\":\"other.example\",\"serverPort\":9999,\"tlsCertSha256\":\"" + fp + "\","
                    + "\"token\":\"SUPER_SECRET_TOKEN\",\"domains\":[\"boot.test\"],\"ipCidrs\":[],\"ports\":[443]}");
            app.importRules(bootstrapLike);
            assertEquals("old.example", app.config().server.host);
            assertEquals(8443, app.config().server.port);
            assertEquals(List.of("boot.test"), app.config().rules.domains);
            assertTrue(app.config().transparent.ipCidrs.isEmpty());
            assertFalse(Files.exists(app.tokenFile()), "规则页导入 bootstrap 不应保存客户端令牌");
            String rulesJson = Files.readString(app.rulesPath(), StandardCharsets.UTF_8);
            assertFalse(rulesJson.contains("SUPER_SECRET_TOKEN"));
            assertFalse(rulesJson.contains("serverHost"));

            Path exported = dir.resolve("exported-rules.json");
            app.exportRules(exported);
            String exportedJson = Files.readString(exported, StandardCharsets.UTF_8);
            assertTrue(exportedJson.contains("boot.test"));
            assertFalse(exportedJson.contains("SUPER_SECRET_TOKEN"));
            assertFalse(exportedJson.contains("old.example"));
            RulesStore.RuleSet parsed = RulesStore.read(exported);
            assertEquals(List.of("boot.test"), parsed.domains());
            assertEquals(List.of(443), parsed.ports());
            assertEquals(List.of(), parsed.ipCidrs());
        } finally {
            app.close();
        }

        // rules.json 是权威来源：即使 client.json 里的旧副本不同，也以 rules.json 为准。
        ClientConfig stale = baseConfig();
        stale.rules.domains = new ArrayList<>(List.of("stale.test"));
        new ConfigStore<>(ClientConfig.class, clientPath).save(stale);
        ClientApp reopened = ClientApp.open(clientPath);
        try {
            assertEquals(List.of("boot.test"), reopened.config().rules.domains);
        } finally {
            reopened.close();
        }

        // 没有 rules.json 时回退 client.json 并重新生成 rules.json（旧版本升级迁移路径）。
        Files.delete(dir.resolve("rules.json"));
        ClientApp fallback = ClientApp.open(clientPath);
        try {
            assertEquals(List.of("stale.test"), fallback.config().rules.domains);
            assertTrue(Files.readString(fallback.rulesPath(), StandardCharsets.UTF_8).contains("stale.test"));
        } finally {
            fallback.close();
        }
    }
}
