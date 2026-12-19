package org.shadowrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ClientConfig;

class RulesStoreTest {
    @TempDir
    Path dir;

    private Path write(String name, String json) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void readsAndroidStyleRulesWithoutIpCidrs() throws IOException {
        Path file = write("rules.json", "{\"schemaVersion\":1,\"kind\":\"shadowrelay-rules\","
                + "\"domains\":[\"Example.COM\",\"*.Import.Example\",\"example.com\"],\"ports\":[443,80,443]}");
        RulesStore.RuleSet rules = RulesStore.read(file);
        assertEquals(List.of("example.com", "import.example"), rules.domains());
        assertEquals(List.of(80, 443), rules.ports());
        assertNull(rules.ipCidrs(), "Android 规则没有 ipCidrs 时不应清空 Windows 现有透明规则");
    }

    @Test
    void readsWindowsStyleRulesWithIpCidrs() throws IOException {
        Path file = write("win.json", "{\"schemaVersion\":1,\"kind\":\"shadowrelay-rules\","
                + "\"domains\":[\"pixiv.net\"],\"ports\":[443],\"ipCidrs\":[\"1.1.1.1/32\",\"2.2.2.0/24\",\"1.1.1.1/32\"]}");
        RulesStore.RuleSet rules = RulesStore.read(file);
        assertEquals(List.of("pixiv.net"), rules.domains());
        assertEquals(List.of(443), rules.ports());
        assertEquals(List.of("1.1.1.1/32", "2.2.2.0/24"), rules.ipCidrs());
    }

    @Test
    void extractsRulesFromLegacyBootstrap() throws IOException {
        String fp = "ab".repeat(32);
        Path file = write("client-bootstrap.json", "{\"schemaVersion\":1,\"serverHost\":\"node.example\","
                + "\"serverPort\":8443,\"tlsCertSha256\":\"" + fp + "\",\"token\":\"secret-token\","
                + "\"domains\":[\"boot.test\"],\"ipCidrs\":[\"1.1.1.1/32\"],\"ports\":[443,80]}");
        RulesStore.RuleSet rules = RulesStore.read(file);
        assertEquals(List.of("boot.test"), rules.domains());
        assertEquals(List.of(80, 443), rules.ports());
        assertEquals(List.of("1.1.1.1/32"), rules.ipCidrs());
    }

    @Test
    void rejectsUnknownKindFieldsAndBadValues() throws IOException {
        assertThrows(IOException.class, () -> RulesStore.read(write("kind.json",
                "{\"schemaVersion\":1,\"kind\":\"something-else\",\"domains\":[\"a.test\"],\"ports\":[443]}")));
        assertThrows(IOException.class, () -> RulesStore.read(write("extra.json",
                "{\"schemaVersion\":1,\"kind\":\"shadowrelay-rules\",\"domains\":[\"a.test\"],\"ports\":[443],\"evil\":1}")));
        assertThrows(IOException.class, () -> RulesStore.read(write("bad-domain.json",
                "{\"kind\":\"shadowrelay-rules\",\"domains\":[\"http://a.test\"],\"ports\":[443]}")));
        assertThrows(IOException.class, () -> RulesStore.read(write("bad-port.json",
                "{\"kind\":\"shadowrelay-rules\",\"domains\":[\"a.test\"],\"ports\":[0]}")));
        assertThrows(IOException.class, () -> RulesStore.read(write("bad-cidr.json",
                "{\"kind\":\"shadowrelay-rules\",\"domains\":[\"a.test\"],\"ports\":[443],\"ipCidrs\":[\"nope\"]}")));
        assertThrows(IOException.class, () -> RulesStore.read(write("empty.json", " ")));
    }

    @Test
    void saveAndExportContainOnlyRulesNotConnectionOrToken() throws IOException {
        ClientConfig cfg = new ClientConfig();
        cfg.server.host = "old.example";
        cfg.server.tlsCertSha256 = "cd".repeat(32);
        cfg.rules.domains = new ArrayList<>(List.of("a.test", "b.test"));
        cfg.rules.ports = new ArrayList<>(List.of(443, 80));
        cfg.transparent.ipCidrs = new ArrayList<>(List.of("3.3.3.3/32"));
        cfg.validate();
        Path file = dir.resolve("out.json");
        RulesStore.export(file, cfg);
        String json = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(json.contains("\"kind\" : \"shadowrelay-rules\""));
        assertTrue(json.contains("a.test"));
        assertTrue(json.contains("3.3.3.3/32"));
        assertFalse(json.contains("serverHost"));
        assertFalse(json.contains("token"));
        assertFalse(json.contains("old.example"));
        RulesStore.RuleSet parsed = RulesStore.read(file);
        assertEquals(cfg.rules.domains, parsed.domains());
        assertEquals(cfg.rules.ports, parsed.ports());
        assertEquals(cfg.transparent.ipCidrs, parsed.ipCidrs());
    }
}
