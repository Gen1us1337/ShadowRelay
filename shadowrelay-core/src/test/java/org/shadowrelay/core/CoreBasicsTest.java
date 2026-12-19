package org.shadowrelay.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.Bootstrap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.net.TargetPolicy;
import org.shadowrelay.core.tls.CertTools;
import org.shadowrelay.core.tls.TlsSupport;
import org.shadowrelay.protocol.ControlPayloads;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.ProtocolException;
import org.shadowrelay.protocol.RelayStatus;

class CoreBasicsTest {
    @Test
    void frameRoundTripAndBounds() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] data = "héllo-shadow".getBytes(StandardCharsets.UTF_8);
        FrameIO.write(bytes, Protocol.TYPE_DATA, data);
        FrameIO.writeFin(bytes);
        ByteArrayInputStream in = new ByteArrayInputStream(bytes.toByteArray());
        Frame first = FrameIO.read(in, 1024);
        assertEquals(Protocol.TYPE_DATA, first.type());
        assertArrayEquals(data, first.payload());
        Frame second = FrameIO.read(in, 1024);
        assertEquals(Protocol.TYPE_FIN, second.type());
        assertEquals(0, second.payload().length);

        assertThrows(ProtocolException.class, () -> FrameIO.read(
                new ByteArrayInputStream(new byte[]{1, Protocol.TYPE_DATA, 0x7f, (byte) 0xff}), 1024));
        assertThrows(ProtocolException.class, () -> FrameIO.read(
                new ByteArrayInputStream(new byte[]{2, Protocol.TYPE_FIN, 0, 0}), 1024));
        assertThrows(ProtocolException.class, () -> FrameIO.read(
                new ByteArrayInputStream(new byte[]{1, 99, 0, 0}), 1024));
    }

    @Test
    void openPingAndResultCodecs() throws Exception {
        ControlPayloads.OpenRequest open = new ControlPayloads.OpenRequest(
                123456789L, 443, Protocol.ADDRESS_DOMAIN, "www.pixiv.net", "token-value");
        assertEquals(open, ControlPayloads.OpenRequest.decode(open.encode()));
        ControlPayloads.OpenResult denied = new ControlPayloads.OpenResult(
                -1L, RelayStatus.FORBIDDEN_TARGET, "不在白名单");
        ControlPayloads.OpenResult decoded = ControlPayloads.OpenResult.decode(denied.encode());
        assertEquals(-1L, decoded.connId());
        assertEquals(RelayStatus.FORBIDDEN_TARGET, decoded.status());
        assertEquals("不在白名单", decoded.message());
        ControlPayloads.PingRequest ping = new ControlPayloads.PingRequest(77L, "abc");
        assertEquals(ping, ControlPayloads.PingRequest.decode(ping.encode()));
        ControlPayloads.Pong pong = new ControlPayloads.Pong(77L, RelayStatus.AUTH_FAILED);
        assertEquals(pong, ControlPayloads.Pong.decode(pong.encode()));
        ControlPayloads.RuleSyncRequest sync = new ControlPayloads.RuleSyncRequest(99L, "token-value",
                List.of("pixiv.net", "pximg.net"), List.of("1.1.1.1/32", "8.8.8.0/24"), List.of(80, 443));
        assertEquals(sync, ControlPayloads.RuleSyncRequest.decode(sync.encode()));
        ControlPayloads.RuleSyncResult syncResult = new ControlPayloads.RuleSyncResult(
                99L, RelayStatus.OK, "已经热更新");
        ControlPayloads.RuleSyncResult decodedSync = ControlPayloads.RuleSyncResult.decode(syncResult.encode());
        assertEquals(99L, decodedSync.requestId());
        assertEquals(RelayStatus.OK, decodedSync.status());
        assertThrows(ProtocolException.class, () -> ControlPayloads.OpenRequest.decode(new byte[]{1, 2, 3}));
    }

    @Test
    void ipv4CidrRulesAreStrictNormalizedAndPublicOnly() {
        assertEquals("1.1.1.1/32", IpRules.normalizeCidr(" 1.1.1.1 "));
        assertEquals("1.1.1.0/24", IpRules.normalizeCidr("1.1.1.99/24"));
        assertTrue(IpRules.matches("1.1.1.0/24", IpRules.parseIpv4("1.1.1.42")));
        assertFalse(IpRules.matches("1.1.1.0/24", IpRules.parseIpv4("1.1.2.42")));
        assertEquals("1.1.1.1", IpRules.normalizeIpv4Target("1.1.1.1"));
        for (String blocked : List.of("10.0.0.0/8", "192.168.1.0/24", "127.0.0.1", "100.64.0.1",
                "169.254.169.254/32", "203.0.113.10/32", "8.8.8.8/7", "2001:4860:4860::8888",
                "1.1.1.01", "1.1.1.256")) {
            assertThrows(IllegalArgumentException.class, () -> IpRules.normalizeCidr(blocked), blocked);
        }
        assertThrows(IllegalArgumentException.class, () -> IpRules.normalizeIpv4Target("192.168.1.1"));
    }

    @Test
    void domainNormalizationAndSuffixMatching() {
        assertEquals("www.pixiv.net", HostRules.normalizeDomain("  WWW.Pixiv.NET. "));
        assertEquals("pixiv.net", HostRules.normalizeDomain("*.pixiv.net"));
        assertTrue(HostRules.matches("pixiv.net", "pixiv.net"));
        assertTrue(HostRules.matches("pixiv.net", "www.pixiv.net"));
        assertTrue(HostRules.matches("pixiv.net", "i.pximg.pixiv.net"));
        assertFalse(HostRules.matches("pixiv.net", "evilpixiv.net"));
        assertFalse(HostRules.matches("pixiv.net", "pixiv.net.evil.example"));
        assertThrows(IllegalArgumentException.class, () -> HostRules.normalizeDomain("http://pixiv.net"));
        assertThrows(IllegalArgumentException.class, () -> HostRules.normalizeDomain("1.2.3.4"));
        assertThrows(IllegalArgumentException.class, () -> HostRules.normalizeDomain("bad domain"));
    }

    @Test
    void targetPolicyOnlyAllowsPublicUnicast() throws Exception {
        for (String allowed : List.of("1.1.1.1", "8.8.8.8", "104.16.0.1", "2606:4700:4700::1111")) {
            assertTrue(TargetPolicy.isPublicAddress(InetAddress.getByName(allowed)), allowed);
        }
        for (String blocked : List.of("127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1",
                "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1", "198.18.0.1",
                "192.0.2.1", "::1", "fe80::1", "fc00::1", "2001:db8::1", "::ffff:127.0.0.1")) {
            assertFalse(TargetPolicy.isPublicAddress(InetAddress.getByName(blocked)), blocked);
        }
    }

    @Test
    void configStoreIsAtomicAndKeepsBackup(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nested/client.json");
        ConfigStore<ClientConfig> store = new ConfigStore<>(ClientConfig.class, file);
        assertTrue(store.load().isEmpty());
        ClientConfig first = new ClientConfig();
        first.server.host = "first.example";
        first.server.tlsCertSha256 = "A1".repeat(32);
        first.validate();
        store.save(first);
        assertTrue(Files.exists(file));
        ClientConfig second = new ClientConfig();
        second.server.host = "second.example";
        second.server.tlsCertSha256 = "b2".repeat(32);
        second.validate();
        store.save(second);
        assertEquals("second.example", store.load().orElseThrow().server.host);
        assertTrue(Files.exists(dir.resolve("nested/client.json.bak")));
        assertTrue(Files.readString(dir.resolve("nested/client.json.bak")).contains("first.example"));
        assertFalse(Files.exists(dir.resolve("nested/client.json.tmp")));

        Files.writeString(file, "{\"schemaVersion\":1,\"unknown\":true}");
        assertThrows(java.io.IOException.class, store::load);
    }

    @Test
    void certificateTokensAndTlsContexts(@TempDir Path dir) throws Exception {
        CertTools.KeyMaterial material = CertTools.generateAndSave(
                dir.resolve("server.crt"), dir.resolve("server.key"));
        assertEquals(64, material.fingerprint().length());
        CertTools.KeyMaterial loaded = CertTools.load(dir.resolve("server.crt"), dir.resolve("server.key"));
        assertEquals(material.fingerprint(), loaded.fingerprint());
        assertTrue(Files.readString(dir.resolve("server.crt")).startsWith("-----BEGIN CERTIFICATE-----"));
        assertTrue(Files.readString(dir.resolve("server.key")).startsWith("-----BEGIN PRIVATE KEY-----"));
        assertFalse(Files.readString(dir.resolve("server.crt")).contains("PRIVATE KEY"));
        assertThrows(IllegalArgumentException.class,
                () -> TlsSupport.createPinnedClientContext("not-a-fingerprint"));

        String token = TokenStore.generate();
        assertEquals(43, token.length());
        assertNotEquals(token, TokenStore.generate());
        String hash = Hashes.sha256Hex(token);
        assertTrue(hash.matches("[0-9a-f]{64}"));
        Path tokenFile = dir.resolve("secrets/client.token");
        TokenStore.save(tokenFile, token);
        assertEquals(token, TokenStore.load(tokenFile));
        assertThrows(IllegalArgumentException.class, () -> TokenStore.save(tokenFile, "short"));

        Bootstrap bootstrap = new Bootstrap();
        bootstrap.serverHost = "127.0.0.1";
        bootstrap.serverPort = 8443;
        bootstrap.tlsCertSha256 = material.fingerprint();
        bootstrap.token = token;
        bootstrap.validate();
        Path bootFile = dir.resolve("client-bootstrap.json");
        bootstrap.save(bootFile);
        assertEquals(material.fingerprint(), Bootstrap.load(bootFile).validate().tlsCertSha256);
    }
}
