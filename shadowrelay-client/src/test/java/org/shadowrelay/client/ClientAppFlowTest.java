package org.shadowrelay.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.Bootstrap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.server.RelayServer;
import org.shadowrelay.core.tls.CertTools;

class ClientAppFlowTest {
    @TempDir
    Path dir;

    @AfterEach
    void stopLogging() {
        Log.configure("INFO", null);
    }

    @Test
    void importStartProxyStopAndReloadConfig() throws Exception {
        MiniHttpTarget target = new MiniHttpTarget();
        RelayServer server = null;
        LocalApp app = null;
        try {
            CertTools.KeyMaterial cert = CertTools.generateAndSave(
                    dir.resolve("server.crt"), dir.resolve("server.key"));
            String token = TokenStore.generate();
            ServerConfig serverConfig = new ServerConfig();
            serverConfig.listen.host = "127.0.0.1";
            serverConfig.listen.port = 0;
            serverConfig.tls.certFile = "server.crt";
            serverConfig.tls.keyFile = "server.key";
            serverConfig.auth.clients = new ArrayList<>();
            serverConfig.auth.clients.add(new ServerConfig.ClientCredential("client-app-test", Hashes.sha256Hex(token)));
            serverConfig.policy.allowedDomainSuffixes = new ArrayList<>(List.of("echo.test"));
            serverConfig.policy.allowedPorts = new ArrayList<>(List.of(80, 443));
            serverConfig.timeouts.connectMs = 2_000;
            serverConfig.timeouts.idleMs = 15_000;
            serverConfig.limits.maxConnections = 32;
            serverConfig.limits.frameBytes = 4_096;
            serverConfig.validate();
            UpstreamConnector connector = (domain, port, timeout) -> {
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), target.port()), timeout);
                return socket;
            };
            server = new RelayServer(dir, serverConfig, connector);
            int serverPort = server.start();
            Bootstrap bootstrap = new Bootstrap();
            bootstrap.serverHost = "127.0.0.1";
            bootstrap.serverPort = serverPort;
            bootstrap.tlsCertSha256 = cert.fingerprint();
            bootstrap.token = token;
            bootstrap.domains = new ArrayList<>(List.of("echo.test"));
            bootstrap.ports = new ArrayList<>(List.of(80, 443));
            bootstrap.validate();
            Path bootstrapFile = dir.resolve("client-bootstrap.json");
            bootstrap.save(bootstrapFile);

            Path clientPath = dir.resolve("client.json");
            ClientApp client = ClientApp.open(clientPath);
            app = new LocalApp(client);
            client.importBootstrap(bootstrapFile);
            ClientConfig imported = client.copyConfig();
            assertEquals("127.0.0.1", imported.server.host);
            assertEquals(serverPort, imported.server.port);
            assertEquals(cert.fingerprint(), imported.server.tlsCertSha256);
            assertEquals(List.of("echo.test"), imported.rules.domains);
            assertEquals(token, client.loadToken());
            String configJson = Files.readString(clientPath, StandardCharsets.UTF_8);
            assertFalse(configJson.contains(token), "client.json 不得包含原始令牌");
            assertFalse(configJson.contains("tokenSha256"), "client.json 不应混入服务端凭据格式");
            assertTrue(Files.exists(client.tokenFile()), "令牌应保存到独立令牌文件");

            // 测试期间不触碰 Windows 系统代理注册表。
            imported.proxy.autoConfigureSystemProxy = false;
            imported.proxy.listenPort = freeLoopbackPort();
            imported.rules.ports = new ArrayList<>(List.of(80, 443));
            imported.validate();
            client.updateConfig(imported);
            assertFalse(client.copyConfig().proxy.autoConfigureSystemProxy);

            client.start();
            assertEquals(ClientApp.State.CONNECTED, client.state(), "客户端应进入已连接状态");
            assertTrue(client.lastLatencyMs() >= 0);
            HttpClient http = HttpClient.newBuilder()
                    .proxy(ProxySelector.of(new InetSocketAddress("127.0.0.1", client.localProxyPort())))
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://echo.test/hello?x=1"))
                    .timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("hello-from-client-flow-target", response.body());
            assertTrue(target.lastRequest().startsWith("GET /hello?x=1 HTTP/1.1"), target.lastRequest());
            assertFalse(target.lastRequest().toLowerCase().contains("proxy-connection"));

            // 连接中热加域名和 IP/CIDR：先 RULE_SYNC 到服务端并持久化，再更新本地 PAC/配置。
            ClientConfig live = client.copyConfig();
            live.rules.domains.add("live.test");
            live.transparent.ipCidrs.add("1.1.1.1/32");
            client.applyRuleChanges(live);
            assertTrue(client.config().rules.domains.contains("live.test"));
            assertEquals(List.of("1.1.1.1/32"), client.config().transparent.ipCidrs);
            assertTrue(Files.exists(dir.resolve("server.json")), "服务端热同步应持久化 server.json");
            String serverJson = Files.readString(dir.resolve("server.json"), StandardCharsets.UTF_8);
            assertTrue(serverJson.contains("live.test"), serverJson);
            assertTrue(serverJson.contains("1.1.1.1/32"), serverJson);
            HttpRequest liveRequest = HttpRequest.newBuilder(URI.create("http://live.test/live"))
                    .timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> liveResponse = http.send(liveRequest, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, liveResponse.statusCode(), "新加入域名应立即通过本地代理可用");
            assertEquals("hello-from-client-flow-target", liveResponse.body());
            try (Socket pacSocket = new Socket("127.0.0.1", client.localProxyPort())) {
                pacSocket.setSoTimeout(5_000);
                pacSocket.getOutputStream().write(
                        "GET /proxy.pac HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
                                .getBytes(StandardCharsets.ISO_8859_1));
                pacSocket.getOutputStream().flush();
                String pac = new String(pacSocket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(pac.contains("\"live.test\""), pac);
                assertTrue(pac.contains("\"echo.test\""), pac);
            }

            client.stop();
            assertEquals(ClientApp.State.DISCONNECTED, client.state());
            client.close();
            app = null;

            // 新实例应自动加载刚才保存的配置和令牌。
            ClientApp reopened = ClientApp.open(clientPath);
            app = new LocalApp(reopened);
            assertEquals("127.0.0.1", reopened.config().server.host);
            assertEquals(List.of("echo.test", "live.test"), reopened.config().rules.domains);
            assertEquals(List.of("1.1.1.1/32"), reopened.config().transparent.ipCidrs);
            assertEquals(token, reopened.loadToken());
            assertTrue(Files.exists(clientPath));
        } finally {
            if (app != null) {
                app.app.close();
            }
            if (server != null) {
                server.close();
            }
            target.close();
        }
    }

    private static final class LocalApp {
        final ClientApp app;

        LocalApp(ClientApp app) {
            this.app = app;
        }
    }

    private static int freeLoopbackPort() throws IOException {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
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
                socket.setSoTimeout(5_000);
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
                byte[] body = "hello-from-client-flow-target".getBytes(StandardCharsets.UTF_8);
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
