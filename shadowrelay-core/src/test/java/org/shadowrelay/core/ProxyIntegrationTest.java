package org.shadowrelay.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.proxy.LocalProxyServer;
import org.shadowrelay.core.server.RelayServer;
import org.shadowrelay.core.tls.CertTools;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.core.tunnel.TunnelOpenException;
import org.shadowrelay.protocol.RelayStatus;

class ProxyIntegrationTest {
    @TempDir
    Path tempDir;
    private EchoServer echo;
    private MiniHttpTarget httpTarget;
    private RelayServer relayServer;
    private LocalProxyServer proxyServer;
    private ClientConfig clientConfig;
    private String token;
    private String fingerprint;
    private int relayPort;
    private int proxyPort;

    @BeforeEach
    void setUp() throws Exception {
        echo = new EchoServer();
        httpTarget = new MiniHttpTarget();
        CertTools.KeyMaterial cert = CertTools.generateAndSave(
                tempDir.resolve("server.crt"), tempDir.resolve("server.key"));
        fingerprint = cert.fingerprint();
        token = TokenStore.generate();

        ServerConfig server = new ServerConfig();
        server.listen.host = "127.0.0.1";
        server.listen.port = 0;
        server.tls.certFile = "server.crt";
        server.tls.keyFile = "server.key";
        server.auth.clients = new ArrayList<>();
        server.auth.clients.add(new ServerConfig.ClientCredential("it-client", Hashes.sha256Hex(token)));
        server.policy.allowedDomainSuffixes = new ArrayList<>(List.of("echo.example"));
        server.policy.allowedPorts = new ArrayList<>(List.of(80, 443));
        server.timeouts.connectMs = 2_000;
        server.timeouts.idleMs = 15_000;
        server.limits.maxConnections = 64;
        server.limits.frameBytes = 4_096;
        server.validate();

        UpstreamConnector connector = (domain, port, timeout) -> {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(),
                    port == 80 ? httpTarget.port() : echo.port()), timeout);
            return socket;
        };
        relayServer = new RelayServer(tempDir, server, connector);
        relayPort = relayServer.start();

        clientConfig = new ClientConfig();
        clientConfig.server.host = "127.0.0.1";
        clientConfig.server.port = relayPort;
        clientConfig.server.tlsCertSha256 = fingerprint;
        clientConfig.proxy.listenPort = freePort();
        clientConfig.proxy.autoConfigureSystemProxy = false;
        clientConfig.rules.domains = new ArrayList<>(List.of("echo.example"));
        clientConfig.rules.ports = new ArrayList<>(List.of(80, 443));
        clientConfig.timeouts.connectMs = 2_000;
        clientConfig.timeouts.idleMs = 15_000;
        clientConfig.limits.maxConnections = 32;
        clientConfig.limits.frameBytes = 4_096;
        clientConfig.validate();
        proxyServer = new LocalProxyServer(clientConfig, token);
        proxyPort = proxyServer.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (proxyServer != null) {
            proxyServer.close();
        }
        if (relayServer != null) {
            relayServer.close();
        }
        if (echo != null) {
            echo.close();
        }
        if (httpTarget != null) {
            httpTarget.close();
        }
    }

    @Test
    void probeSucceedsAndRejectsBadTokenOrPin() throws Exception {
        TunnelClient client = new TunnelClient(clientConfig, token);
        long latency = client.probe();
        assertTrue(latency >= 0);

        TunnelClient badToken = new TunnelClient(clientConfig, "wrong-token-0123456789");
        TunnelOpenException auth = assertThrows(TunnelOpenException.class, badToken::probe);
        assertEquals(RelayStatus.AUTH_FAILED, auth.status());

        ClientConfig badPinConfig = new ClientConfig();
        badPinConfig.server.host = clientConfig.server.host;
        badPinConfig.server.port = clientConfig.server.port;
        badPinConfig.server.tlsCertSha256 = "00".repeat(32);
        badPinConfig.proxy.listenPort = freePort();
        badPinConfig.validate();
        TunnelClient badPin = new TunnelClient(badPinConfig, token);
        IOException failure = assertThrows(IOException.class, badPin::probe);
        assertTrue(failure.getMessage().contains("安全连接") || failure.getMessage().contains("指纹"),
                failure.toString());
    }

    @Test
    void serverAllowlistAndPortChecksCannotBeBypassed() throws Exception {
        TunnelClient client = new TunnelClient(clientConfig, token);
        TunnelOpenException forbiddenDomain = assertThrows(TunnelOpenException.class,
                () -> client.open("not-allowed.example", 443, 1L));
        assertEquals(RelayStatus.FORBIDDEN_TARGET, forbiddenDomain.status());
        TunnelOpenException forbiddenPort = assertThrows(TunnelOpenException.class,
                () -> client.open("echo.example", 8080, 2L));
        assertEquals(RelayStatus.FORBIDDEN_TARGET, forbiddenPort.status());
    }

    @Test
    void pacIsServedAndUnlistedTargetGoesDirect() throws Exception {
        String pac = rawRequest("GET /proxy.pac HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        assertTrue(pac.startsWith("HTTP/1.1 200 OK"), pac);
        assertTrue(pac.contains("application/x-ns-proxy-autoconfig"), pac);
        assertTrue(pac.contains("function FindProxyForURL"), pac);
        assertTrue(pac.contains("\"echo.example\""), pac);
        assertTrue(pac.contains("PROXY 127.0.0.1:" + proxyPort), pac);

        // 智能模式的新语义：不在服务器规则内的域名不在本地拒绝，而是从本机直连。
        Socket socket = new Socket("127.0.0.1", proxyPort);
        socket.setSoTimeout(5_000);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(("CONNECT localhost:" + echo.port() + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            String response = readHeader(in);
            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            byte[] payload = "direct-echo".getBytes(StandardCharsets.UTF_8);
            out.write(payload);
            out.flush();
            assertArrayEquals(payload, in.readNBytes(payload.length));
        } finally {
            socket.close();
        }
    }

    @Test
    void connectTunnelsBytesIncludingLargePayloadAndHalfClose() throws Exception {
        Socket socket = new Socket("127.0.0.1", proxyPort);
        socket.setSoTimeout(10_000);
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();
        out.write("CONNECT echo.example:443 HTTP/1.1\r\nHost: echo.example:443\r\n\r\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String response = readHeader(in);
        assertTrue(response.startsWith("HTTP/1.1 200"), response);

        byte[] small = "hello-through-tls".getBytes(StandardCharsets.UTF_8);
        out.write(small);
        out.flush();
        byte[] echoed = in.readNBytes(small.length);
        assertArrayEquals(small, echoed);

        byte[] large = new byte[80_000];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) (i * 31 + 7);
        }
        out.write(large);
        out.flush();
        DataInputStream data = new DataInputStream(in);
        byte[] back = new byte[large.length];
        data.readFully(back);
        assertArrayEquals(large, back);

        socket.shutdownOutput();
        socket.setSoTimeout(10_000);
        assertEquals(-1, in.read(), "收到半关闭 FIN 后应读到 EOF");
        socket.close();
        assertEquals(0, echo.failures());
    }

    @Test
    void plainHttpRequestIsForwardedWithSanitizedHeaders() throws Exception {
        Socket socket = new Socket("127.0.0.1", proxyPort);
        socket.setSoTimeout(10_000);
        OutputStream out = socket.getOutputStream();
        out.write(("GET http://echo.example/hello?x=1 HTTP/1.1\r\n"
                + "Host: echo.example\r\n"
                + "Proxy-Connection: keep-alive\r\n"
                + "User-Agent: shadowrelay-test\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        socket.close();
        assertTrue(response.startsWith("HTTP/1.1 200 OK"), response);
        assertTrue(response.endsWith("hello-from-target"), response);
        String captured = httpTarget.lastRequest();
        assertTrue(captured.startsWith("GET /hello?x=1 HTTP/1.1"), captured);
        assertFalse(captured.toLowerCase().contains("proxy-connection"), captured);
        assertTrue(captured.contains("User-Agent: shadowrelay-test"), captured);
        assertTrue(captured.toLowerCase().contains("connection: close"), captured);
    }

    @Test
    void concurrentConnectionsDoNotMixData() throws Exception {
        int count = 8;
        ExecutorService pool = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final int index = i;
            futures.add(pool.submit((Callable<Boolean>) () -> {
                Socket socket = new Socket("127.0.0.1", proxyPort);
                socket.setSoTimeout(20_000);
                ready.countDown();
                assertTrue(go.await(5, TimeUnit.SECONDS));
                try (socket) {
                    OutputStream out = socket.getOutputStream();
                    InputStream in = socket.getInputStream();
                    out.write(("CONNECT echo.example:443 HTTP/1.1\r\nHost: echo.example:443\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    String header = readHeader(in);
                    if (!header.startsWith("HTTP/1.1 200")) {
                        return false;
                    }
                    byte[] payload = new byte[12_000 + index * 137];
                    String prefix = "channel-" + index + ":";
                    byte[] prefixBytes = prefix.getBytes(StandardCharsets.UTF_8);
                    for (int p = 0; p < payload.length; p++) {
                        payload[p] = prefixBytes[p % prefixBytes.length];
                    }
                    out.write(payload);
                    out.flush();
                    socket.shutdownOutput();
                    byte[] received = in.readAllBytes();
                    return Arrays.equals(payload, received);
                }
            }));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();
        try {
            for (Future<Boolean> future : futures) {
                assertTrue(future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, echo.failures());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (proxyServer.stats().snapshot().succeeded() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(proxyServer.stats().snapshot().succeeded() >= count,
                "代理应在连接结束后累计成功计数: " + proxyServer.stats().snapshot());
    }

    private String rawRequest(String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", proxyPort)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static String readHeader(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int state = 0;
        int value;
        while ((value = in.read()) != -1) {
            buffer.write(value);
            state = switch (state) {
                case 0 -> value == '\r' ? 1 : 0;
                case 1 -> value == '\n' ? 2 : (value == '\r' ? 1 : 0);
                case 2 -> value == '\r' ? 3 : (value == '\n' ? 4 : 0);
                case 3 -> value == '\n' ? 4 : 0;
                default -> state;
            };
            if (state == 4) {
                return buffer.toString(StandardCharsets.ISO_8859_1);
            }
        }
        throw new IOException("对端在响应头结束前关闭连接");
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    /** 本地回显：边读边写，读到 EOF 后关闭输出；用于验证分帧、并发与半关闭。 */
    private static final class EchoServer implements AutoCloseable {
        private final ServerSocket server;
        private final Thread acceptThread;
        private final java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();

        EchoServer() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            acceptThread = Thread.ofVirtual().start(() -> {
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

        int failures() {
            return failures.get();
        }

        private void handle(Socket socket) {
            try (socket) {
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    out.write(buffer, 0, n);
                    out.flush();
                }
                socket.shutdownOutput();
            } catch (IOException e) {
                failures.incrementAndGet();
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    /** 极简 HTTP 上游：读取一个请求，记录原始请求头并返回固定响应。 */
    private static final class MiniHttpTarget implements AutoCloseable {
        private final ServerSocket server;
        private final Thread acceptThread;
        private final AtomicReference<String> lastRequest = new AtomicReference<>("");

        MiniHttpTarget() throws IOException {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            acceptThread = Thread.ofVirtual().start(() -> {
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
                byte[] body = "hello-from-target".getBytes(StandardCharsets.UTF_8);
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
