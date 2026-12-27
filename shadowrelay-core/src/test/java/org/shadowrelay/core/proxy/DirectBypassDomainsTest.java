package org.shadowrelay.core.proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DirectBypassDomainsTest {
    @TempDir
    Path home;

    @AfterEach
    void clearProperty() {
        System.clearProperty("shadowrelay.direct.whitelist");
        System.clearProperty("shadowrelay.dsh.home");
    }

    @Test
    void matchesBuiltInDshAndModelApiHosts() {
        DirectBypassDomains domains = DirectBypassDomains.forHome(home.resolve("missing"), true);
        assertTrue(domains.matches("api.deepseek.com"));
        assertTrue(domains.matches("harness.deepseek.com"));
        assertTrue(domains.matches("platform.deepseek.com"));
        assertTrue(domains.matches("4sapi.ai"));
        assertTrue(domains.matches("ai.rainyun.com"));
        assertTrue(domains.matches("api.openai.com"));
        assertTrue(domains.matches("API.OPENAI.COM."));
        assertTrue(domains.matches("sub.api.openai.com"));
        assertFalse(domains.matches("example.com"));
        assertFalse(domains.matches("api.openai.com.evil.example"));
        assertFalse(domains.matches("127.0.0.1"));
        assertFalse(domains.matches(""));
        assertFalse(domains.matches(null));
    }

    @Test
    void discoversDshProviderBaseUrlsWithV1Path() throws Exception {
        Path profile = home.resolve("profiles").resolve("desktop");
        Files.createDirectories(profile);
        Files.writeString(profile.resolve("cordis.patch.yml"), """
                providers:
                  - displayName: custom
                    baseURL: https://foo.example/v1
                  - displayName: openai-compatible
                    baseURL: "https://bar.example/openai/v1/"
                  - displayName: no-v1
                    baseURL: https://not-v1.example/api
                  - displayName: local
                    endpoint: http://localhost:11434
                """, StandardCharsets.UTF_8);
        Files.writeString(profile.resolve("cordis.yml"), "baseURL: https://ignored.example/api\n",
                StandardCharsets.UTF_8);
        Files.writeString(home.resolve(".credentials.yaml"),
                "console: https://cred.example/v1\n", StandardCharsets.UTF_8);

        DirectBypassDomains domains = DirectBypassDomains.forHome(home, true);
        assertTrue(domains.matches("foo.example"));
        assertTrue(domains.matches("foo.example."));
        assertTrue(domains.matches("bar.example"));
        assertTrue(domains.matches("cred.example"));
        assertFalse(domains.matches("not-v1.example"));
        assertFalse(domains.matches("ignored.example"));
        assertTrue(domains.domains().contains("foo.example"));
    }

    @Test
    void appendsExplicitWhitelistFromSystemProperty() {
        System.setProperty("shadowrelay.direct.whitelist",
                "extra.example,https://url.example/v1,ANOTHER.EXAMPLE");
        DirectBypassDomains domains = DirectBypassDomains.forHome(home, false);
        assertTrue(domains.matches("extra.example"));
        assertTrue(domains.matches("sub.extra.example"));
        assertTrue(domains.matches("url.example"));
        assertTrue(domains.matches("another.example"));
        assertFalse(domains.matches("unrelated.example"));
        // 即使显式指定，也不能把 IP 当作域名放行。
        assertFalse(domains.matches("192.0.2.10"));
    }
}
