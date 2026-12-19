package org.shadowrelay.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.server.RelayServer;
import org.shadowrelay.core.tls.CertTools;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.core.tunnel.TunnelOpenException;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.RelayStatus;

class RuleSyncIntegrationTest {
    @TempDir
    Path tempDir;
    private EchoServer echo;
    private RelayServer server;
    private TunnelClient tunnel;
    private String token;
    private Path serverConfigFile;
    private ClientConfig clientConfig;

    @BeforeEach
    void setUp() throws Exception {
        echo = new EchoServer();
        CertTools.KeyMaterial cert = CertTools.generateAndSave(
                tempDir.resolve("server.crt"), tempDir.resolve("server.key"));
        token = TokenStore.generate();
        serverConfigFile = tempDir.resolve("server.json");
        ServerConfig serverConfig = new ServerConfig();
        serverConfig.listen.host = "127.0.0.1";
        serverConfig.listen.port = 0;
        serverConfig.tls.certFile = "server.crt";
        serverConfig.tls.keyFile = "server.key";
        serverConfig.auth.clients = new ArrayList<>();
        serverConfig.auth.clients.add(new ServerConfig.ClientCredential("it-sync", Hashes.sha256Hex(token)));
        serverConfig.policy.allowedDomainSuffixes = new ArrayList<>(List.of("initial.example"));
        serverConfig.policy.allowedIpCidrs = new ArrayList<>();
        serverConfig.policy.allowedPorts = new ArrayList<>(List.of(443, 80));
        serverConfig.timeouts.connectMs = 2_000;
        serverConfig.timeouts.idleMs = 15_000;
        serverConfig.limits.frameBytes = 4_096;
        serverConfig.validate();
        new ConfigStore<>(ServerConfig.class, serverConfigFile).save(serverConfig);
        UpstreamConnector connector = (domain, port, timeout) -> {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), echo.port()), timeout);
            return socket;
        };
        // 三参数测试构造器默认把热更新写回 baseDir/server.json，这里 baseDir 即 tempDir。
        server = new RelayServer(tempDir, serverConfig, connector);
        int port = server.start();
        clientConfig = new ClientConfig();
        clientConfig.server.host = "127.0.0.1";
        clientConfig.server.port = port;
        clientConfig.server.tlsCertSha256 = cert.fingerprint();
        clientConfig.proxy.listenPort = freePort();
        clientConfig.rules.domains = new ArrayList<>(List.of("initial.example"));
        clientConfig.rules.ports = new ArrayList<>(List.of(443, 80));
        clientConfig.validate();
        tunnel = new TunnelClient(clientConfig, token);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (server != null) {
            server.close();
        }
        if (echo != null) {
            echo.close();
        }
    }

    @Test
    void ruleSyncHotReplacesAllowlistPersistsAndSupportsIpv4Targets() throws Exception {
        assertTrue(tunnel.probe() >= 0);

        // 初始只允许 initial.example。
        assertEquals("ping-through-tunnel", echo(tunnel.open("initial.example", 443, 11L)));
        TunnelOpenException ipBefore = assertThrows(TunnelOpenException.class,
                () -> tunnel.openIpv4("1.1.1.1", 80, 12L));
        assertEquals(RelayStatus.FORBIDDEN_TARGET, ipBefore.status());

        // 错误令牌不能改规则。
        TunnelClient badToken = new TunnelClient(clientConfig, "wrong-token-0123456789");
        TunnelOpenException auth = assertThrows(TunnelOpenException.class,
                () -> badToken.syncRules(List.of("evil.example"), List.of(), List.of(443)));
        assertEquals(RelayStatus.AUTH_FAILED, auth.status());

        // 通过 RULE_SYNC 热添加域名和 IPv4，同时移除旧域名。
        String message = tunnel.syncRules(List.of("live.example"),
                List.of("1.1.1.1/32"), List.of(443, 80));
        assertTrue(message.contains("已热更新白名单"), message);
        assertEquals("ping-through-tunnel", echo(tunnel.open("live.example", 443, 22L)));
        assertEquals("ping-through-tunnel", echo(tunnel.openIpv4("1.1.1.1", 80, 23L)));
        TunnelOpenException removed = assertThrows(TunnelOpenException.class,
                () -> tunnel.open("initial.example", 443, 24L));
        assertEquals(RelayStatus.FORBIDDEN_TARGET, removed.status());
        TunnelOpenException notInCidr = assertThrows(TunnelOpenException.class,
                () -> tunnel.openIpv4("8.8.8.8", 80, 25L));
        assertEquals(RelayStatus.FORBIDDEN_TARGET, notInCidr.status());

        ServerConfig persisted = new ConfigStore<>(ServerConfig.class, serverConfigFile).load().orElseThrow().validate();
        assertEquals(List.of("live.example"), persisted.policy.allowedDomainSuffixes);
        assertEquals(List.of("1.1.1.1/32"), persisted.policy.allowedIpCidrs);
        assertEquals(List.of(80, 443), persisted.policy.allowedPorts);

        // 非法 CIDR 被拒绝，内存与磁盘白名单保持不变。
        TunnelOpenException invalid = assertThrows(TunnelOpenException.class,
                () -> tunnel.syncRules(List.of("live.example"), List.of("10.0.0.0/8"), List.of(443, 80)));
        assertEquals(RelayStatus.BAD_REQUEST, invalid.status());
        ServerConfig unchanged = new ConfigStore<>(ServerConfig.class, serverConfigFile).load().orElseThrow().validate();
        assertEquals(List.of("1.1.1.1/32"), unchanged.policy.allowedIpCidrs);
        assertEquals("ping-through-tunnel", echo(tunnel.open("live.example", 443, 26L)));
        assertEquals("ping-through-tunnel", echo(tunnel.openIpv4("1.1.1.1", 443, 27L)));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static String echo(TunnelClient.TunnelSession session) throws IOException {
        try (session) {
            byte[] data = "ping-through-tunnel".getBytes(StandardCharsets.UTF_8);
            FrameIO.writeData(session.framesOut(), data, 0, data.length);
            FrameIO.writeFin(session.framesOut());
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            while (true) {
                Frame frame = FrameIO.read(session.framesIn(), 4_096);
                if (frame.type() == Protocol.TYPE_DATA) {
                    received.write(frame.payload());
                } else if (frame.type() == Protocol.TYPE_FIN) {
                    break;
                } else if (frame.type() == Protocol.TYPE_RST) {
                    throw new IOException(FrameIO.decodeMessage(frame.payload()));
                } else {
                    throw new IOException("unexpected frame " + frame.type());
                }
            }
            return received.toString(StandardCharsets.UTF_8);
        }
    }

    private static final class EchoServer implements AutoCloseable {
        private final ServerSocket server;

        EchoServer() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket socket = server.accept();
                        Thread.ofVirtual().start(() -> serve(socket));
                    } catch (IOException e) {
                        break;
                    }
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        private void serve(Socket socket) {
            try (socket) {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                byte[] buffer = new byte[4096];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    out.flush();
                }
                socket.shutdownOutput();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
