package org.shadowrelay.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.shadowrelay.core.api.ApiMessages;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.net.UpstreamConnector;
import org.shadowrelay.core.server.RelayServer;
import org.shadowrelay.core.tls.CertTools;
import org.shadowrelay.core.tls.TlsSupport;
import org.shadowrelay.core.tunnel.TunnelClient;
import org.shadowrelay.core.tunnel.TunnelOpenException;
import org.shadowrelay.protocol.ControlPayloads;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.RelayStatus;

/**
 * 服务端控制 API（TYPE_API_REQUEST/RESPONSE/EVENT）、OPEN_GLOBAL 与 RULE_SYNC 广播的端到端集成测试。
 *
 * <p>使用真实 TLS 1.3 连接与临时 server.json；上游连接器注入到本地回显服务，因此可以断言
 * 某个目标是否"被允许打开"而不依赖外网。每个测试方法都从全新的临时目录与服务端实例开始。</p>
 */
class ControlApiIntegrationTest {
    @TempDir
    Path tempDir;
    private EchoServer echo;
    private RelayServer server;
    private ServerConfig serverConfig;
    private Path serverConfigFile;
    private UpstreamConnector connector;
    private String token;
    private String fingerprint;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        echo = new EchoServer();
        CertTools.KeyMaterial cert = CertTools.generateAndSave(
                tempDir.resolve("server.crt"), tempDir.resolve("server.key"));
        fingerprint = cert.fingerprint();
        token = TokenStore.generate();
        serverConfigFile = tempDir.resolve("server.json");
        serverConfig = new ServerConfig();
        serverConfig.listen.host = "127.0.0.1";
        serverConfig.listen.port = 0;
        serverConfig.tls.certFile = "server.crt";
        serverConfig.tls.keyFile = "server.key";
        serverConfig.auth.clients = new ArrayList<>();
        serverConfig.auth.clients.add(new ServerConfig.ClientCredential("it-api", Hashes.sha256Hex(token)));
        serverConfig.policy.allowedDomainSuffixes = new ArrayList<>(List.of("initial.example"));
        serverConfig.policy.allowedIpCidrs = new ArrayList<>();
        serverConfig.policy.allowedPorts = new ArrayList<>(List.of(443, 80));
        serverConfig.timeouts.connectMs = 2_000;
        serverConfig.timeouts.idleMs = 15_000;
        // 故意把数据帧上限设小（4 KiB），验证控制 API 帧固定按 MAX_API_PAYLOAD(32 KiB) 收发。
        serverConfig.limits.frameBytes = 4_096;
        serverConfig.validate();
        new ConfigStore<>(ServerConfig.class, serverConfigFile).save(serverConfig);
        connector = (domain, targetPort, timeout) -> {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), echo.port()), timeout);
            return socket;
        };
        // 三参数测试构造器把控制 API 的写盘目标设为 baseDir/server.json（即 tempDir/server.json）。
        server = new RelayServer(tempDir, serverConfig, connector);
        port = server.start();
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

    // ------------------------------------------------------------------
    // 鉴权、错误响应与旧协议兼容
    // ------------------------------------------------------------------

    @Test
    void controlApiRequiresValidTokenRejectsMalformedRequestsAndKeepsLegacyPing() throws Exception {
        // 1) 首帧错误令牌：回 UNAUTHORIZED(id 匹配) 后服务端关闭连接。
        try (ApiClient bad = new ApiClient()) {
            ApiMessages.ApiResponse response = bad.request(7, "ping", null, "wrong-token-0123456789");
            assertFalse(response.ok());
            assertEquals(7, response.id());
            assertNotNull(response.error());
            assertEquals(ApiMessages.CODE_UNAUTHORIZED, response.error().code());
            assertTrue(response.data() == null || response.data().isNull());
            bad.expectClosed();
        }

        // 2) 首帧缺少令牌：同样 UNAUTHORIZED 并关闭。
        try (ApiClient anonymous = new ApiClient()) {
            ApiMessages.ApiResponse response = anonymous.request(8, "rules.list", null, null);
            assertFalse(response.ok());
            assertEquals(ApiMessages.CODE_UNAUTHORIZED, response.error().code());
            anonymous.expectClosed();
        }

        // 3) 已认证会话里后续请求可省略令牌；若带了无效令牌则 UNAUTHORIZED 并断开。
        try (ApiClient client = new ApiClient()) {
            ApiMessages.ApiResponse ping = client.request(1, "ping", null, token);
            assertTrue(ping.ok(), String.valueOf(ping.error()));
            assertTrue(ping.error() == null);
            ApiMessages.ApiResponse noToken = client.request(2, "rules.list", null, null);
            assertTrue(noToken.ok());
            ApiMessages.ApiResponse badTokenAgain = client.request(3, "ping", null, "another-wrong-token");
            assertFalse(badTokenAgain.ok());
            assertEquals(ApiMessages.CODE_UNAUTHORIZED, badTokenAgain.error().code());
            client.expectClosed();
        }

        // 4) 首帧不是合法 JSON：回 id=0 的 BAD_REQUEST 响应后关闭；不会建立通道。
        try (SSLSocket raw = dial(); DataOutputStream out = new DataOutputStream(raw.getOutputStream());
             DataInputStream in = new DataInputStream(raw.getInputStream())) {
            FrameIO.write(out, Protocol.TYPE_API_REQUEST, "not-json".getBytes(StandardCharsets.UTF_8));
            Frame frame = FrameIO.read(in, 32_768);
            assertEquals(Protocol.TYPE_API_RESPONSE, frame.type());
            ApiMessages.ApiResponse response = ApiMessages.decodeResponse(frame.payload());
            assertEquals(0, response.id());
            assertFalse(response.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, response.error().code());
            try {
                FrameIO.read(in, 32_768);
                fail("格式错误的请求之后服务端应关闭连接");
            } catch (IOException expected) {
                // 连接已关闭
            }
        }

        // 5) 未知 op、缺少参数、非法域名都是 BAD_REQUEST，且不影响已认证会话的后续请求。
        try (ApiClient client = new ApiClient()) {
            assertTrue(client.request(1, "ping", null, token).ok());

            ApiMessages.ApiResponse unknown = client.request(2, "rules.explode", null, token);
            assertFalse(unknown.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, unknown.error().code());

            ApiMessages.ApiResponse missing = client.request(3, "rules.add", objectArgs(), token);
            assertFalse(missing.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, missing.error().code());
            assertTrue(missing.error().message().contains("domain"), missing.error().message());

            ApiMessages.ApiResponse invalidDomain = client.request(4, "rules.add",
                    objectArgs().put("domain", "bad domain!"), token);
            assertFalse(invalidDomain.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, invalidDomain.error().code());

            ApiMessages.ApiResponse nonString = client.request(5, "rules.add",
                    objectArgs().put("domain", 123), token);
            assertFalse(nonString.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, nonString.error().code());

            ApiMessages.ApiResponse list = client.request(6, "rules.list", null, token);
            assertTrue(list.ok());
            assertEquals(1, list.data().get("rulesVersion").asLong());
            assertEquals(List.of("initial.example"), texts(list.data().get("domains")));
            assertEquals(List.of(80, 443), ints(list.data().get("ports")));
            // 失败的请求没有产生任何规则广播事件。
            assertTrue(client.events.isEmpty(), "失败请求不应广播事件");
        }

        // 6) 旧 PING（type=6）仍然可用。
        assertEquals(RelayStatus.OK, legacyPing(token));
        assertEquals(RelayStatus.AUTH_FAILED, legacyPing("wrong-token-0123456789"));
    }

    // ------------------------------------------------------------------
    // hello / ping / config.get / channels.list
    // ------------------------------------------------------------------

    @Test
    void helloPingConfigAndChannelsListReportServerState() throws Exception {
        try (ApiClient a = new ApiClient(); ApiClient b = new ApiClient()) {
            // hello 设置会话 clientId（args.clientId）。
            ApiMessages.ApiResponse hello = a.request(1, "hello", objectArgs().put("clientId", "pc-alpha"), token);
            assertTrue(hello.ok(), String.valueOf(hello.error()));
            JsonNode helloData = hello.data();
            assertTrue(helloData.get("serverTime").asLong() > 0);
            assertEquals(1, helloData.get("rulesVersion").asLong());
            assertEquals(1, helloData.get("configVersion").asLong());
            assertEquals("smart", helloData.get("defaultMode").asText());
            assertEquals("it-api", helloData.get("credentialId").asText());
            assertEquals("pc-alpha", helloData.get("clientId").asText());

            // ping 省略 token 与会话保持；data 是约定的 5 个字段。
            ApiMessages.ApiResponse ping = a.request(2, "ping", null, null);
            assertTrue(ping.ok());
            assertEquals(1, ping.data().get("rulesVersion").asLong());
            assertEquals(1, ping.data().get("configVersion").asLong());
            assertEquals("smart", ping.data().get("defaultMode").asText());
            assertEquals("it-api", ping.data().get("credentialId").asText());
            assertTrue(ping.data().get("serverTime").asLong() > 0);
            assertEquals(5, ping.data().size(), "ping data 应只包含约定的 5 个字段: " + ping.data());

            // config.get 返回完整服务器配置快照。
            ApiMessages.ApiResponse config = a.request(3, "config.get", null, token);
            assertTrue(config.ok());
            JsonNode cfg = config.data();
            assertEquals(1, cfg.get("configVersion").asLong());
            assertEquals(1, cfg.get("rulesVersion").asLong());
            assertEquals("smart", cfg.get("defaultMode").asText());
            assertEquals(List.of("initial.example"), texts(cfg.get("domains")));
            assertEquals(List.of(80, 443), ints(cfg.get("ports")));
            assertEquals(List.of(), texts(cfg.get("ipCidrs")));
            assertEquals(1_024, cfg.get("limits").get("maxConnections").asInt());
            assertEquals(4_096, cfg.get("limits").get("frameBytes").asInt());
            assertEquals(2_000, cfg.get("timeouts").get("connectMs").asInt());
            assertEquals(15_000, cfg.get("timeouts").get("idleMs").asInt());
            assertEquals("", cfg.get("publicHost").asText());
            // publicPort=0 表示与 listen.port 相同；这里返回实际监听端口（测试里由系统分配）。
            assertEquals(port, cfg.get("publicPort").asInt());

            // B 不发送 hello：默认 clientId = "windows"。
            assertTrue(b.request(1, "ping", null, token).ok());

            // channels.list：按建立顺序返回在线通道，channelId 稳定。
            JsonNode channels = a.request(4, "channels.list", null, token).data().get("channels");
            assertEquals(2, channels.size());
            JsonNode first = channels.get(0);
            assertEquals("api-1", first.get("channelId").asText());
            assertEquals("pc-alpha", first.get("clientId").asText());
            assertEquals("it-api", first.get("credentialId").asText());
            assertTrue(first.get("connected").asBoolean());
            assertEquals("127.0.0.1", first.get("remote").asText());
            assertTrue(first.get("lastSeenMs").asLong() > 0);
            JsonNode second = channels.get(1);
            assertEquals("api-2", second.get("channelId").asText());
            assertEquals("windows", second.get("clientId").asText());
            assertEquals("it-api", second.get("credentialId").asText());
            assertTrue(second.get("connected").asBoolean());

            // 任意请求顶层的 clientId 也能更新会话的 clientId。
            assertTrue(a.request(5, "ping", null, token, "renamed-pc").ok());
            JsonNode renamed = a.request(6, "channels.list", null, token).data().get("channels").get(0);
            assertEquals("api-1", renamed.get("channelId").asText());
            assertEquals("renamed-pc", renamed.get("clientId").asText());

            // 非法 clientId（含空白）返回 BAD_REQUEST，但会话继续可用。
            ApiMessages.ApiResponse badClientId = a.request(7, "hello",
                    objectArgs().put("clientId", "has space"), token);
            assertFalse(badClientId.ok());
            assertEquals(ApiMessages.CODE_BAD_REQUEST, badClientId.error().code());
            assertEquals("renamed-pc",
                    a.request(8, "channels.list", null, token).data().get("channels").get(0).get("clientId").asText());

            // 新连接的非法顶层 clientId：请求报 BAD_REQUEST，通道仍建立（默认名），后续请求正常。
            try (ApiClient c = new ApiClient()) {
                ApiMessages.ApiResponse badFirst = c.request(1, "ping", null, token, "bad id");
                assertFalse(badFirst.ok());
                assertEquals(ApiMessages.CODE_BAD_REQUEST, badFirst.error().code());
                assertTrue(c.request(2, "ping", null, token).ok());
                JsonNode list = a.request(9, "channels.list", null, token).data().get("channels");
                assertEquals(3, list.size());
                assertEquals("api-3", list.get(2).get("channelId").asText());
                assertEquals("windows", list.get(2).get("clientId").asText());
                assertTrue(list.get(2).get("connected").asBoolean());
            }

            // B 断开后通道条目保留，connected 变为 false。
            b.close();
            JsonNode offline = awaitChannel(a, "api-2", false);
            assertNotNull(offline, "断开后的通道应保留在 channels.list 中");
            assertFalse(offline.get("connected").asBoolean());
            assertEquals("windows", offline.get("clientId").asText());
            // 在线通道保持不变。
            assertEquals(3, a.request(10, "channels.list", null, token).data().get("channels").size());
        }
    }

    // ------------------------------------------------------------------
    // rules.add / rules.remove：持久化、热更新、广播、失败回滚、重启后仍在
    // ------------------------------------------------------------------

    @Test
    void rulesAddRemovePersistBroadcastHotApplyAndReloadAfterRestart() throws Exception {
        ApiClient a = new ApiClient();
        ApiClient b = new ApiClient();
        try {
            assertTrue(a.request(1, "hello", objectArgs().put("clientId", "desktop"), token).ok());
            assertTrue(b.request(1, "ping", null, token).ok());

            // 初始白名单只允许 initial.example:443/80。
            assertEquals(RelayStatus.FORBIDDEN_TARGET,
                    openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "pixiv.net", 443, 1L, token).status());

            // --- rules.add：大小写/首尾点规范化后新增 ---
            ApiMessages.ApiResponse add = a.request(2, "rules.add",
                    objectArgs().put("domain", "  Pixiv.Net. "), token);
            assertTrue(add.ok(), String.valueOf(add.error()));
            JsonNode added = add.data();
            assertEquals(2, added.get("rulesVersion").asLong());
            assertTrue(added.get("added").asBoolean());
            assertEquals(List.of("initial.example", "pixiv.net"), texts(added.get("domains")));
            assertEquals(List.of(80, 443), ints(added.get("ports")));
            assertEquals(List.of(), texts(added.get("ipCidrs")));

            // B 异步收到 rules.changed，data 与 rules.list 快照完全一致。
            ApiMessages.ApiEvent eventForB = b.awaitEvent(5_000);
            assertEquals(ApiMessages.EVENT_RULES_CHANGED, eventForB.event());
            JsonNode listAfterAdd = a.request(3, "rules.list", null, token).data();
            assertEquals(listAfterAdd, eventForB.data(), "rules.changed 的 data 应与 rules.list 相同");
            assertEquals(2, listAfterAdd.get("rulesVersion").asLong());
            // 请求方 A 也会在响应之后收到自己的 rules.changed。
            ApiMessages.ApiEvent ownEvent = a.awaitEvent(5_000);
            assertEquals(ApiMessages.EVENT_RULES_CHANGED, ownEvent.event());
            assertEquals(2, ownEvent.data().get("rulesVersion").asLong());

            // 已原子持久化到 server.json（rulesVersion 与 configVersion 各 +1）。
            ServerConfig persisted = loadPersisted();
            assertEquals(2L, persisted.rulesVersion);
            assertEquals(2L, persisted.configVersion);
            assertEquals("smart", persisted.defaultMode);
            assertEquals(List.of("initial.example", "pixiv.net"), persisted.policy.allowedDomainSuffixes);
            assertEquals(List.of(80, 443), persisted.policy.allowedPorts);
            assertEquals(List.of(), persisted.policy.allowedIpCidrs);

            // 热更新立即生效：新域名（含子域名）无需重启即可 OPEN；端口白名单在 smart 模式下仍生效。
            try (OpenSession session = openSession(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN,
                    "sub.pixiv.net", 443, 2L, token)) {
                assertEquals("ping-through-tunnel", echoThrough(session));
            }
            assertEquals(RelayStatus.FORBIDDEN_TARGET,
                    openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "pixiv.net", 8443, 3L, token).status());

            // config.get 同步反映新版本与规则。
            JsonNode cfg = a.request(4, "config.get", null, token).data();
            assertEquals(2, cfg.get("rulesVersion").asLong());
            assertEquals(2, cfg.get("configVersion").asLong());
            assertEquals(List.of("initial.example", "pixiv.net"), texts(cfg.get("domains")));

            // --- 重复新增：幂等成功 added=false，版本不变，不广播 ---
            ApiMessages.ApiResponse duplicate = a.request(5, "rules.add",
                    objectArgs().put("domain", "pixiv.net"), token);
            assertTrue(duplicate.ok());
            assertFalse(duplicate.data().get("added").asBoolean());
            assertEquals(2, duplicate.data().get("rulesVersion").asLong());
            // B 在等待窗口内不应收到任何事件；之后 B 不再使用（SSLSocket 读超时后不可靠）。
            b.expectNoEvent(400);
            b.close();
            assertEquals(2L, loadPersisted().rulesVersion);

            // --- 新会话 C 连接后，A 的 rules.remove 会广播给 C ---
            try (ApiClient c = new ApiClient()) {
                assertTrue(c.request(1, "ping", null, token).ok());
                ApiMessages.ApiResponse remove = a.request(6, "rules.remove",
                        objectArgs().put("domain", "PIXIV.NET"), token);
                assertTrue(remove.ok(), String.valueOf(remove.error()));
                JsonNode removed = remove.data();
                assertEquals(3, removed.get("rulesVersion").asLong());
                assertTrue(removed.get("removed").asBoolean());
                assertEquals(List.of("initial.example"), texts(removed.get("domains")));

                ApiMessages.ApiEvent eventForC = c.awaitEvent(5_000);
                assertEquals(ApiMessages.EVENT_RULES_CHANGED, eventForC.event());
                assertEquals(3, eventForC.data().get("rulesVersion").asLong());
                assertEquals(List.of("initial.example"), texts(eventForC.data().get("domains")));
                ApiMessages.ApiEvent ownAfterRemove = a.awaitEvent(5_000);
                assertEquals(3, ownAfterRemove.data().get("rulesVersion").asLong());

                // 热更新：pixiv.net 立即被拒绝，initial.example 仍可用。
                assertEquals(RelayStatus.FORBIDDEN_TARGET,
                        openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "pixiv.net", 443, 4L, token).status());
                try (OpenSession session = openSession(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN,
                        "initial.example", 443, 5L, token)) {
                    assertEquals("ping-through-tunnel", echoThrough(session));
                }

                // 重复移除：removed=false、版本不变、不广播。
                ApiMessages.ApiResponse removeAgain = a.request(7, "rules.remove",
                        objectArgs().put("domain", "pixiv.net"), token);
                assertTrue(removeAgain.ok());
                assertFalse(removeAgain.data().get("removed").asBoolean());
                assertEquals(3, removeAgain.data().get("rulesVersion").asLong());
                c.expectNoEvent(400);
                assertEquals(3L, loadPersisted().rulesVersion);

                // 移除最后一个域名（且没有 IP/CIDR）被拒绝：BAD_REQUEST，内存与磁盘都保持原样。
                ApiMessages.ApiResponse removeLast = a.request(8, "rules.remove",
                        objectArgs().put("domain", "initial.example"), token);
                assertFalse(removeLast.ok());
                assertEquals(ApiMessages.CODE_BAD_REQUEST, removeLast.error().code());
                assertTrue(removeLast.error().message().contains("至少需要允许一个目标"),
                        removeLast.error().message());
                JsonNode listAfterFailedRemove = a.request(9, "rules.list", null, token).data();
                assertEquals(3, listAfterFailedRemove.get("rulesVersion").asLong());
                assertEquals(List.of("initial.example"), texts(listAfterFailedRemove.get("domains")));
                ServerConfig afterFailedRemove = loadPersisted();
                assertEquals(3L, afterFailedRemove.rulesVersion);
                assertEquals(3L, afterFailedRemove.configVersion);
                assertEquals(List.of("initial.example"), afterFailedRemove.policy.allowedDomainSuffixes);
            }
        } finally {
            a.close();
            b.close();
        }

        // --- 重启服务端：从 server.json 重新加载，规则与版本号完整保留 ---
        server.close();
        ServerConfig reloaded = loadPersisted();
        server = new RelayServer(tempDir, reloaded, connector);
        port = server.start();
        try (ApiClient afterRestart = new ApiClient()) {
            ApiMessages.ApiResponse ping = afterRestart.request(1, "ping", null, token);
            assertTrue(ping.ok());
            assertEquals(3, ping.data().get("rulesVersion").asLong());
            assertEquals(3, ping.data().get("configVersion").asLong());
            JsonNode list = afterRestart.request(2, "rules.list", null, token).data();
            assertEquals(List.of("initial.example"), texts(list.get("domains")));
            assertEquals(RelayStatus.FORBIDDEN_TARGET,
                    openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "pixiv.net", 443, 6L, token).status());
            try (OpenSession session = openSession(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN,
                    "initial.example", 443, 7L, token)) {
                assertEquals("ping-through-tunnel", echoThrough(session));
            }
        }
    }

    @Test
    void failedPersistenceRollsBackRulesAndBroadcastsNothing() throws Exception {
        try (ApiClient a = new ApiClient()) {
            assertTrue(a.request(1, "ping", null, token).ok());
            // 用同名目录占住写入临时文件 server.json.tmp，使 ConfigStore 的原子写盘必然失败。
            Path blocker = tempDir.resolve("server.json.tmp");
            Files.createDirectory(blocker);

            ApiMessages.ApiResponse failed = a.request(2, "rules.add",
                    objectArgs().put("domain", "fail.example"), token);
            assertFalse(failed.ok());
            assertEquals(ApiMessages.CODE_INTERNAL_ERROR, failed.error().code());
            assertTrue(failed.error().message().contains("已回滚"), failed.error().message());
            assertTrue(a.events.isEmpty(), "写盘失败不应广播事件");

            // 内存与磁盘都回滚：版本号、规则列表不变，目标仍被拒绝。
            JsonNode list = a.request(3, "rules.list", null, token).data();
            assertEquals(1, list.get("rulesVersion").asLong());
            assertEquals(List.of("initial.example"), texts(list.get("domains")));
            ServerConfig persisted = loadPersisted();
            assertEquals(1L, persisted.rulesVersion);
            assertEquals(1L, persisted.configVersion);
            assertEquals(List.of("initial.example"), persisted.policy.allowedDomainSuffixes);
            assertEquals(RelayStatus.FORBIDDEN_TARGET,
                    openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "fail.example", 443, 1L, token).status());
            assertEquals(1, a.request(4, "config.get", null, token).data().get("rulesVersion").asLong());

            // 移除目录后恢复正常：新增成功、版本递增并广播。
            Files.delete(blocker);
            ApiMessages.ApiResponse ok = a.request(5, "rules.add",
                    objectArgs().put("domain", "fail.example"), token);
            assertTrue(ok.ok(), String.valueOf(ok.error()));
            assertTrue(ok.data().get("added").asBoolean());
            assertEquals(2, ok.data().get("rulesVersion").asLong());
            ApiMessages.ApiEvent event = a.awaitEvent(5_000);
            assertEquals(2, event.data().get("rulesVersion").asLong());
            assertEquals(2L, loadPersisted().rulesVersion);
            assertEquals(2L, loadPersisted().configVersion);
        }
    }

    // ------------------------------------------------------------------
    // RULE_SYNC 兼容：成功也递增版本并广播 rules.changed
    // ------------------------------------------------------------------

    @Test
    void legacyRuleSyncStillWorksAndBroadcastsRulesChanged() throws Exception {
        ClientConfig clientConfig = clientConfig();
        TunnelClient tunnel = new TunnelClient(clientConfig, token);
        try (ApiClient a = new ApiClient()) {
            assertTrue(a.request(1, "ping", null, token).ok());

            // RULE_SYNC 替换域名/端口并新增 IP/CIDR：成功消息保持旧文案。
            String message = tunnel.syncRules(List.of("live.example"), List.of("1.1.1.1/32"), List.of(443));
            assertTrue(message.contains("已热更新白名单"), message);

            ApiMessages.ApiEvent event = a.awaitEvent(5_000);
            assertEquals(ApiMessages.EVENT_RULES_CHANGED, event.event());
            JsonNode data = event.data();
            assertEquals(2, data.get("rulesVersion").asLong());
            assertEquals(List.of("live.example"), texts(data.get("domains")));
            assertEquals(List.of(443), ints(data.get("ports")));
            assertEquals(List.of("1.1.1.1/32"), texts(data.get("ipCidrs")));
            // 与 rules.list 一致。
            assertEquals(a.request(2, "rules.list", null, token).data(), data);

            ServerConfig persisted = loadPersisted();
            assertEquals(2L, persisted.rulesVersion);
            assertEquals(2L, persisted.configVersion);
            assertEquals(List.of("live.example"), persisted.policy.allowedDomainSuffixes);
            assertEquals(List.of("1.1.1.1/32"), persisted.policy.allowedIpCidrs);
            assertEquals(List.of(443), persisted.policy.allowedPorts);

            // 旧客户端仍能通过隧道路由到新规则里的目标。
            assertEquals("ping-through-tunnel", tunnelEcho(tunnel.open("live.example", 443, 21L)));
            assertThrows(TunnelOpenException.class, () -> tunnel.open("initial.example", 443, 22L));

            // 重复同步同一集合：幂等成功，不递增版本、不写盘、不广播。
            String again = tunnel.syncRules(List.of("live.example"), List.of("1.1.1.1/32"), List.of(443));
            assertTrue(again.contains("无需更新"), again);
            a.expectNoEvent(400);
            assertEquals(2L, loadPersisted().rulesVersion);
        }
    }

    // ------------------------------------------------------------------
    // OPEN_GLOBAL：跳过白名单，但保留认证与公网/SSRF 校验，并受 allowGlobal 控制
    // ------------------------------------------------------------------

    @Test
    void openGlobalBypassesWhitelistButStillRejectsPrivateAndInvalidTargets() throws Exception {
        // smart 模式 OPEN：不在白名单的域名、或不在白名单的端口仍被拒绝。
        assertEquals(RelayStatus.FORBIDDEN_TARGET,
                openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "outside.example", 443, 1L, token).status());
        assertEquals(RelayStatus.FORBIDDEN_TARGET,
                openResult(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN, "initial.example", 8443, 2L, token).status());

        // OPEN_GLOBAL：不在白名单的域名 + 不在白名单的端口也能打开并中继数据。
        try (OpenSession session = openSession(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "outside.example", 8443, 3L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }
        try (OpenSession session = openSession(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "never-heard-of-it.example", 443, 4L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }
        // 白名单内的目标当然也能用 OPEN_GLOBAL。
        try (OpenSession session = openSession(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "initial.example", 443, 5L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }
        // 公网 IPv4 字面量：不在 CIDR 白名单也可通过 OPEN_GLOBAL。
        try (OpenSession session = openSession(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_IPV4,
                "1.1.1.1", 443, 6L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }

        // 私网 / 回环 / 链路本地 / 未指定地址：OPEN_GLOBAL 仍以 BAD_REQUEST 拒绝（不进入连接器）。
        for (String privateIp : List.of("127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1",
                "169.254.1.1", "100.64.0.1", "0.0.0.0", "224.0.0.1")) {
            ControlPayloads.OpenResult result = openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_IPV4,
                    privateIp, 443, 7L, token);
            assertEquals(RelayStatus.BAD_REQUEST, result.status(), "私网地址应被拒绝: " + privateIp);
        }

        // 令牌无效、域名非法、不支持的地址类型（IPv6）仍被拒绝。
        assertEquals(RelayStatus.AUTH_FAILED, openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "outside.example", 443, 8L, "wrong-token-0123456789").status());
        assertEquals(RelayStatus.BAD_REQUEST, openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "bad host!", 443, 9L, token).status());
        assertEquals(RelayStatus.BAD_REQUEST, openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_IPV6,
                "2001:4860:4860::8888", 443, 10L, token).status());

        // policy.allowGlobal=false：OPEN_GLOBAL 一律 FORBIDDEN_TARGET；smart 模式 OPEN 不受影响。
        serverConfig.policy.allowGlobal = false;
        ControlPayloads.OpenResult disabled = openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "outside.example", 443, 11L, token);
        assertEquals(RelayStatus.FORBIDDEN_TARGET, disabled.status());
        assertTrue(disabled.message().contains("allowGlobal"), disabled.message());
        assertEquals(RelayStatus.FORBIDDEN_TARGET, openResult(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_IPV4,
                "1.1.1.1", 443, 12L, token).status());
        try (OpenSession session = openSession(Protocol.TYPE_OPEN, Protocol.ADDRESS_DOMAIN,
                "initial.example", 443, 13L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }
        // 重新打开后恢复。
        serverConfig.policy.allowGlobal = true;
        try (OpenSession session = openSession(Protocol.TYPE_OPEN_GLOBAL, Protocol.ADDRESS_DOMAIN,
                "outside.example", 443, 14L, token)) {
            assertEquals("ping-through-tunnel", echoThrough(session));
        }
    }

    // ------------------------------------------------------------------
    // 辅助类型与方法
    // ------------------------------------------------------------------

    /** 控制 API 测试客户端：按 id 匹配响应，期间收到的事件缓存到 events 队列。 */
    private final class ApiClient implements AutoCloseable {
        final SSLSocket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final Deque<ApiMessages.ApiEvent> events = new ArrayDeque<>();

        ApiClient() throws IOException {
            socket = dial();
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());
        }

        ApiMessages.ApiResponse request(long id, String op, JsonNode args, String token) throws IOException {
            return request(id, op, args, token, null);
        }

        ApiMessages.ApiResponse request(long id, String op, JsonNode args, String token, String clientId)
                throws IOException {
            ApiMessages.ApiRequest request = new ApiMessages.ApiRequest(id, op, token,
                    args == null ? ApiMessages.emptyArgs() : args, clientId);
            FrameIO.write(out, Protocol.TYPE_API_REQUEST, ApiMessages.encodeRequest(request));
            return awaitResponse(id);
        }

        private ApiMessages.ApiResponse awaitResponse(long id) throws IOException {
            while (true) {
                Frame frame = FrameIO.read(in, 32_768);
                if (frame.type() == Protocol.TYPE_API_RESPONSE) {
                    ApiMessages.ApiResponse response = ApiMessages.decodeResponse(frame.payload());
                    if (response.id() == id) {
                        return response;
                    }
                    throw new IOException("收到非预期响应 id=" + response.id() + "，期望 " + id);
                }
                if (frame.type() == Protocol.TYPE_API_EVENT) {
                    events.add(ApiMessages.decodeEvent(frame.payload()));
                    continue;
                }
                throw new IOException("收到非预期帧类型 " + frame.type());
            }
        }

        ApiMessages.ApiEvent awaitEvent(long timeoutMs) throws IOException {
            if (!events.isEmpty()) {
                return events.poll();
            }
            int previous = socket.getSoTimeout();
            socket.setSoTimeout((int) timeoutMs);
            try {
                while (true) {
                    Frame frame = FrameIO.read(in, 32_768);
                    if (frame.type() == Protocol.TYPE_API_EVENT) {
                        return ApiMessages.decodeEvent(frame.payload());
                    }
                    throw new IOException("等待事件时收到非预期帧类型 " + frame.type());
                }
            } finally {
                socket.setSoTimeout(previous);
            }
        }

        /** 断言在给定窗口内没有任何事件到达；超时后调用方不应再复用该连接。 */
        void expectNoEvent(long timeoutMs) throws IOException {
            if (!events.isEmpty()) {
                fail("不应收到事件，但缓存里已有: " + events);
            }
            socket.setSoTimeout((int) timeoutMs);
            try {
                Frame frame = FrameIO.read(in, 32_768);
                fail("不应收到任何帧，却收到 type=" + frame.type());
            } catch (SocketTimeoutException expected) {
                // 预期：窗口内没有事件
            }
        }

        void expectClosed() throws IOException {
            socket.setSoTimeout(3_000);
            try {
                Frame frame = FrameIO.read(in, 32_768);
                fail("连接应已被服务端关闭，却收到帧 type=" + frame.type());
            } catch (EOFException | SocketException | SSLException expected) {
                // 预期：服务端关闭了连接
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private SSLSocket dial() throws IOException {
        SSLSocket socket = TlsSupport.dial("127.0.0.1", port, fingerprint, 3_000);
        socket.setSoTimeout(5_000);
        return socket;
    }

    private static ObjectNode objectArgs() {
        return ApiMessages.mapper().createObjectNode();
    }

    private ServerConfig loadPersisted() throws IOException {
        return new ConfigStore<>(ServerConfig.class, serverConfigFile).load().orElseThrow().validate();
    }

    private JsonNode awaitChannel(ApiClient client, String channelId, boolean connected) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        long id = 1_000;
        JsonNode match = null;
        while (System.currentTimeMillis() < deadline) {
            JsonNode channels = client.request(id++, "channels.list", null, token).data().get("channels");
            match = null;
            for (JsonNode channel : channels) {
                if (channelId.equals(channel.get("channelId").asText())) {
                    match = channel;
                }
            }
            if (match != null && match.get("connected").asBoolean() == connected) {
                return match;
            }
            Thread.sleep(30);
        }
        return match;
    }

    /** 发送 OPEN / OPEN_GLOBAL 并读取 OPEN_RESULT；无论成功失败都关闭该连接。 */
    private ControlPayloads.OpenResult openResult(int frameType, int addressType, String address, int targetPort,
                                                  long connId, String tok) throws IOException {
        try (SSLSocket socket = dial()) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            ControlPayloads.OpenRequest request = new ControlPayloads.OpenRequest(
                    connId, targetPort, addressType, address, tok);
            FrameIO.write(out, frameType, request.encode());
            Frame frame = FrameIO.read(in, 32_768);
            if (frame.type() != Protocol.TYPE_OPEN_RESULT) {
                throw new IOException("非预期帧类型 " + frame.type());
            }
            ControlPayloads.OpenResult result = ControlPayloads.OpenResult.decode(frame.payload());
            assertEquals(connId, result.connId());
            return result;
        }
    }

    /** 打开一个 OPEN / OPEN_GLOBAL 会话；只有 OPEN_RESULT=OK 才返回可中继的会话。 */
    private OpenSession openSession(int frameType, int addressType, String address, int targetPort,
                                    long connId, String tok) throws IOException {
        SSLSocket socket = dial();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        try {
            ControlPayloads.OpenRequest request = new ControlPayloads.OpenRequest(
                    connId, targetPort, addressType, address, tok);
            FrameIO.write(out, frameType, request.encode());
            Frame frame = FrameIO.read(in, 32_768);
            if (frame.type() != Protocol.TYPE_OPEN_RESULT) {
                throw new IOException("非预期帧类型 " + frame.type());
            }
            ControlPayloads.OpenResult result = ControlPayloads.OpenResult.decode(frame.payload());
            if (result.status() != RelayStatus.OK) {
                throw new TunnelOpenException(result.status(), result.message());
            }
            return new OpenSession(socket, in, out);
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    private static final class OpenSession implements AutoCloseable {
        final SSLSocket socket;
        final DataInputStream in;
        final DataOutputStream out;

        OpenSession(SSLSocket socket, DataInputStream in, DataOutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static String echoThrough(OpenSession session) throws IOException {
        byte[] data = "ping-through-tunnel".getBytes(StandardCharsets.UTF_8);
        FrameIO.writeData(session.out, data, 0, data.length);
        FrameIO.writeFin(session.out);
        return readEcho(session.in);
    }

    private static String readEcho(DataInputStream in) throws IOException {
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        while (true) {
            Frame frame = FrameIO.read(in, 32_768);
            if (frame.type() == Protocol.TYPE_DATA) {
                received.write(frame.payload());
            } else if (frame.type() == Protocol.TYPE_FIN) {
                return received.toString(StandardCharsets.UTF_8);
            } else if (frame.type() == Protocol.TYPE_RST) {
                throw new IOException(FrameIO.decodeMessage(frame.payload()));
            } else {
                throw new IOException("非预期帧类型 " + frame.type());
            }
        }
    }

    private static String tunnelEcho(TunnelClient.TunnelSession session) throws IOException {
        try (session) {
            byte[] data = "ping-through-tunnel".getBytes(StandardCharsets.UTF_8);
            FrameIO.writeData(session.framesOut(), data, 0, data.length);
            FrameIO.writeFin(session.framesOut());
            return readEcho(session.framesIn());
        }
    }

    private RelayStatus legacyPing(String tok) throws IOException {
        try (SSLSocket socket = dial()) {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            long nonce = 0x1234_5678L;
            FrameIO.write(out, Protocol.TYPE_PING, new ControlPayloads.PingRequest(nonce, tok).encode());
            Frame frame = FrameIO.read(in, 32_768);
            assertEquals(Protocol.TYPE_PONG, frame.type());
            ControlPayloads.Pong pong = ControlPayloads.Pong.decode(frame.payload());
            assertEquals(nonce, pong.nonce());
            return pong.status();
        }
    }

    private ClientConfig clientConfig() throws IOException {
        ClientConfig clientConfig = new ClientConfig();
        clientConfig.server.host = "127.0.0.1";
        clientConfig.server.port = port;
        clientConfig.server.tlsCertSha256 = fingerprint;
        clientConfig.proxy.listenPort = freePort();
        clientConfig.rules.domains = new ArrayList<>(List.of("initial.example"));
        clientConfig.rules.ports = new ArrayList<>(List.of(443, 80));
        clientConfig.validate();
        return clientConfig;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> result = new ArrayList<>();
        for (JsonNode item : array) {
            result.add(item.asText());
        }
        return result;
    }

    private static List<Integer> ints(JsonNode array) {
        List<Integer> result = new ArrayList<>();
        for (JsonNode item : array) {
            result.add(item.asInt());
        }
        return result;
    }

    /** 本地回显服务：注入为 UpstreamConnector 的上游，任何被允许的目标都会连到这里。 */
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
