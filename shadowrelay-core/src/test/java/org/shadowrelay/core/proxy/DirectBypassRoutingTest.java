package org.shadowrelay.core.proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.shadowrelay.core.config.ClientConfig;

/**
 * 验证直连白名单只在智能模式覆盖服务器规则；全局模式保持全部公网 TCP 走服务器。
 */
class DirectBypassRoutingTest {
    @Test
    void whitelistOnlyOverridesSmartMode() throws Exception {
        ClientConfig config = new ClientConfig();
        config.server.host = "127.0.0.1";
        config.server.port = 8443;
        config.server.tlsCertSha256 = "a3".repeat(32);
        config.proxy.listenPort = 17891;
        config.proxy.autoConfigureSystemProxy = false;
        // 故意把白名单域名写进服务器规则：智能模式下仍应直连；其它规则域名仍走隧道。
        config.rules.domains = new ArrayList<>(List.of("api.deepseek.com", "other.example"));
        config.rules.ports = new ArrayList<>(List.of(443));
        config.validate();

        LocalProxyServer server = new LocalProxyServer(config, "test-token-0123456789");
        try {
            Class<?> authorityClass = Class.forName(
                    "org.shadowrelay.core.proxy.LocalProxyServer$Authority");
            Constructor<?> authority = authorityClass.getDeclaredConstructor(
                    String.class, int.class, boolean.class);
            authority.setAccessible(true);
            Method shouldTunnel = LocalProxyServer.class.getDeclaredMethod("shouldTunnel", authorityClass);
            shouldTunnel.setAccessible(true);
            Object dsh = authority.newInstance("api.deepseek.com", 443, false);
            Object other = authority.newInstance("other.example", 443, false);
            Object unmatched = authority.newInstance("unmatched.example", 443, false);
            Object privateIpv4 = authority.newInstance("10.0.0.8", 443, true);

            // 智能模式：白名单优先于服务器规则；其它规则照常隧道。
            assertFalse((boolean) shouldTunnel.invoke(server, dsh));
            assertTrue((boolean) shouldTunnel.invoke(server, other));
            assertFalse((boolean) shouldTunnel.invoke(server, unmatched));
            assertFalse((boolean) shouldTunnel.invoke(server, privateIpv4));

            // 全局模式：白名单不生效（公网域名仍走 OPEN_GLOBAL），私网直连保持不变。
            server.updateMode(LocalProxyServer.Mode.GLOBAL);
            assertTrue((boolean) shouldTunnel.invoke(server, dsh));
            assertTrue((boolean) shouldTunnel.invoke(server, unmatched));
            assertFalse((boolean) shouldTunnel.invoke(server, privateIpv4));
        } finally {
            server.close();
        }
    }
}
