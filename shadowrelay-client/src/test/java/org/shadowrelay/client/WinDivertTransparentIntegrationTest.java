package org.shadowrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.server.RelayServer;
import org.shadowrelay.core.tls.CertTools;

/**
 * 真实 WinDivert 集成测试，只在显式设置环境变量后运行（会捕获公网测试 IP 的 TCP SYN）：
 * SHADOWRELAY_TRANSPARENT_TEST=true
 * SHADOWRELAY_WINDIVERT_DIR=...\packaging\windows\windivert
 * 需要管理员权限的进程运行 Maven。
 */
class WinDivertTransparentIntegrationTest {
    private static final String TARGET_IP = "93.184.216.34";
    @TempDir
    Path dir;

    @AfterEach
    void resetLogging() {
        Log.configure("INFO", null);
    }

    @Test
    void hotAddedIpRuleIsInterceptedByRealWinDivertAndDeliveredToRawSocket() throws Exception {
        Assumptions.assumeTrue("true".equalsIgnoreCase(System.getenv("SHADOWRELAY_TRANSPARENT_TEST")),
                "Set SHADOWRELAY_TRANSPARENT_TEST=true to run real WinDivert test");
        Assumptions.assumeTrue(System.getenv("SHADOWRELAY_WINDIVERT_DIR") != null,
                "Set SHADOWRELAY_WINDIVERT_DIR to packaging/windows/windivert");
        Path windivertDir = Path.of(System.getenv("SHADOWRELAY_WINDIVERT_DIR"));
        Assumptions.assumeTrue(Files.isRegularFile(windivertDir.resolve("WinDivert.dll")));

        MiniHttpTarget target = new MiniHttpTarget();
        RelayServer server = null;
        ClientApp app = null;
        try {
            CertTools.KeyMaterial cert = CertTools.generateAndSave(
                    dir.resolve("server.crt"), dir.resolve("server.key"));
            String token = TokenStore.generate();
            String tokenHash = Hashes.sha256Hex(token);
            ServerConfig serverConfig = new ServerConfig();
            serverConfig.listen.host = "127.0.0.1";
            serverConfig.listen.port = 0;
            serverConfig.tls.certFile = "server.crt";
            serverConfig.tls.keyFile = "server.key";
            serverConfig.auth.clients = new ArrayList<>();
            serverConfig.auth.clients.add(new ServerConfig.ClientCredential("win-test", tokenHash));
            serverConfig.policy.allowedDomainSuffixes = new ArrayList<>(List.of("initial.example"));
            serverConfig.policy.allowedIpCidrs = new ArrayList<>();
            serverConfig.policy.allowedPorts = new ArrayList<>(List.of(80, 443));
            serverConfig.timeouts.connectMs = 3_000;
            serverConfig.timeouts.idleMs = 20_000;
            serverConfig.limits.frameBytes = 4_096;
            serverConfig.validate();
            UpstreamConnector connector = (domain, port, timeout) -> {
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), target.port()), timeout);
                return socket;
            };
            server = new RelayServer(dir, serverConfig, connector);
            int serverPort = server.start();

            ClientConfig clientConfig = new ClientConfig();
            clientConfig.server.host = "127.0.0.1";
            clientConfig.server.port = serverPort;
            clientConfig.server.tlsCertSha256 = cert.fingerprint();
            clientConfig.proxy.listenPort = freePort();
            clientConfig.proxy.autoConfigureSystemProxy = false;
            clientConfig.rules.domains = new ArrayList<>(List.of("initial.example"));
            clientConfig.rules.ports = new ArrayList<>(List.of(80, 443));
            clientConfig.transparent.enabled = true;
            clientConfig.transparent.ipCidrs = new ArrayList<>();
            clientConfig.timeouts.connectMs = 3_000;
            clientConfig.timeouts.idleMs = 20_000;
            clientConfig.limits.frameBytes = 4_096;
            clientConfig.limits.maxConnections = 32;
            clientConfig.logging.level = "DEBUG";
            clientConfig.validate();
            Path clientFile = dir.resolve("client.json");
            new ConfigStore<>(ClientConfig.class, clientFile).save(clientConfig);
            TokenStore.save(dir.resolve(clientConfig.auth.tokenFile), token);

            app = ClientApp.open(clientFile);
            app.start();
            assertTrue(app.transparentRunning(), "透明 IP 引擎应已启动");
            assertTrue(app.transparentRelayPort() > 0);
            System.out.println("WIN-TEST relayPort=" + app.transparentRelayPort());

            // 用户场景：连接已经建立后，在客户端热加一条 IP 规则；不重连、不重启服务端。
            ClientConfig live = app.copyConfig();
            live.transparent.ipCidrs.add(TARGET_IP + "/32");
            app.applyRuleChanges(live);
            assertTrue(Files.readString(dir.resolve("server.json"), StandardCharsets.UTF_8).contains(TARGET_IP + "/32"));
            Thread.sleep(350); // 给新打开的 WinDivert 抓包线程一点启动时间

            // 普通 Java Socket 直接访问公网测试 IP；WinDivert 应把 SYN 改道，由 NAT 表/本地 relay 接住。
            try (Socket socket = new Socket()) {
                socket.setTcpNoDelay(true);
                socket.connect(new InetSocketAddress(TARGET_IP, 80), 4_000);
                socket.setSoTimeout(10_000);
                OutputStream out = socket.getOutputStream();
                out.write(("GET /win HTTP/1.1\r\nHost: " + TARGET_IP + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                System.out.println("WIN-TEST response=" + response.replace("\r", "").replace("\n", " | "));
                assertTrue(response.startsWith("HTTP/1.1 200 OK"), response);
                assertTrue(response.endsWith("win-from-target"), response);
            }
            assertTrue(target.lastRequest().startsWith("GET /win HTTP/1.1"), target.lastRequest());
            assertTrue(app.stats().total() >= 1, "透明统计应记录连接");
            app.stop();
            assertEquals(ClientApp.State.DISCONNECTED, app.state());
            assertTrue(!app.transparentRunning());
            app.close();
            app = null;
        } finally {
            if (app != null) {
                app.close();
            }
            if (server != null) {
                server.close();
            }
            target.close();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static final class MiniHttpTarget implements AutoCloseable {
        private final ServerSocket server;
        private final AtomicReference<String> lastRequest = new AtomicReference<>("");

        MiniHttpTarget() throws IOException {
            server = new ServerSocket(0, 32, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        Thread.ofVirtual().start(() -> handle(socket));
                    } catch (IOException e) {
                        break;
                    }
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        String lastRequest() {
            return lastRequest.get();
        }

        private void handle(Socket socket) {
            try (socket) {
                socket.setSoTimeout(8_000);
                ByteArrayOutputStream header = new ByteArrayOutputStream();
                int state = 0;
                int value;
                while ((value = socket.getInputStream().read()) != -1) {
                    header.write(value);
                    if (value == '\n') {
                        state++;
                        if (state == 2) {
                            break;
                        }
                    } else if (value != '\r') {
                        state = 0;
                    }
                }
                lastRequest.set(header.toString(StandardCharsets.ISO_8859_1));
                byte[] body = "win-from-target".getBytes(StandardCharsets.UTF_8);
                String response = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                        + body.length + "\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(response.getBytes(StandardCharsets.ISO_8859_1));
                socket.getOutputStream().write(body);
                socket.getOutputStream().flush();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
