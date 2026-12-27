# ProxyIntegrationTest.java（本地代理 + 服务端隧道 + 直连的端到端集成测试）

- 路径：`shadowrelay-core/src/test/java/org/shadowrelay/core/ProxyIntegrationTest.java`
- 所属模块：`shadowrelay-core`（测试源码）
- 本次改动：按新语义重写/更新——**智能模式未命中域名改为本机直连**（旧版是拒绝）、新增直连路径验证；同时保留/加强 PAC、隧道大数据与半关闭、明文 HTTP 头清洗、8 路并发隔离、坏令牌/坏指纹拒绝、服务端白名单不可绕过等用例。

## 一、测试目标

在真实回环 TCP 上跑通以下链路，验证 `LocalProxyServer` 与 `TunnelClient`/`RelayServer`/`TlsSupport` 的协作：

1. TLS 1.3 + 证书指纹固定 + 令牌认证；
2. 智能模式：规则命中 → `OPEN` 隧道（`FrameRelay` 分帧中继，支持大负载与半关闭）；未命中 → 本机直连（直连白名单 `DirectBypassDomains` 由 `DirectBypassDomainsTest`/`DirectBypassRoutingTest` 覆盖，本类未用白名单域名）；
3. 服务端白名单/端口校验不可被客户端绕过；
4. 明文 HTTP 代理请求的 header 清洗与转发；
5. 并发连接互不串数据，`RelayStats` 成功计数正确；
6. 旧 PAC 端点仍可用。

## 二、夹具（`@BeforeEach setUp` / `@AfterEach tearDown`）

- 字段：`@TempDir Path tempDir`、`EchoServer echo`、`MiniHttpTarget httpTarget`、`RelayServer relayServer`、`LocalProxyServer proxyServer`、`ClientConfig clientConfig`、`String token`、`String fingerprint`、`int relayPort`、`int proxyPort`。
- 生成证书与令牌：`CertTools.generateAndSave(tempDir.resolve("server.crt"), tempDir.resolve("server.key"))`；`fingerprint = cert.fingerprint()`；`token = TokenStore.generate()`。
- 服务端配置（`ServerConfig`）：
  - `listen.host="127.0.0.1"`、`listen.port=0`（系统随机端口）；
  - `tls.certFile="server.crt"`、`tls.keyFile="server.key"`（相对 `tempDir`）；
  - `auth.clients=[new ClientCredential("it-client", Hashes.sha256Hex(token))]`（服务端只存令牌 SHA-256）；
  - `policy.allowedDomainSuffixes=["echo.example"]`、`policy.allowedPorts=[80,443]`；
  - `timeouts.connectMs=2000`、`idleMs=15000`；`limits.maxConnections=64`、`frameBytes=4096`；`validate()`。
- 注入的 `UpstreamConnector`（lambda）不访问外网：`new Socket()` 连到 `127.0.0.1`，`port == 80 ? httpTarget.port() : echo.port()`——即服务端 `OPEN` 到 `echo.example:443` 时实际连到本地 `EchoServer`，端口 80 时连到 `MiniHttpTarget`。
- `relayServer = new RelayServer(tempDir, server, connector)`；`relayPort = relayServer.start()`。
- 客户端配置（`ClientConfig`）：
  - `server.host="127.0.0.1"`、`port=relayPort`、`tlsCertSha256=fingerprint`；
  - `proxy.listenPort=freePort()`（临时端口）、`autoConfigureSystemProxy=false`；
  - `rules.domains=["echo.example"]`、`rules.ports=[80,443]`；
  - `timeouts.connectMs=2000`、`idleMs=15000`；`limits.maxConnections=32`、`frameBytes=4096`；`validate()`。
- `proxyServer = new LocalProxyServer(clientConfig, token)`（默认 SMART 模式）；`proxyPort = proxyServer.start()`。
- `tearDown` 依次关闭：proxy、relay、echo、httpTarget（全部实现 `AutoCloseable`）。
- 两个测试辅助服务端：
  - `EchoServer`：`ServerSocket(0, 50, loopback)`；每个连接到虚拟线程；边读边写回；读到 EOF 后 `shutdownOutput()`；IOException 记入 `failures`（用例结束断言为 0）。
  - `MiniHttpTarget`：每个连接读一个 HTTP 请求头（到 `\r\n\r\n`），把原始请求头存入 `lastRequest`，返回固定 `200 OK` + `hello-from-target`（`Connection: close`）。

辅助方法：`rawRequest(String)` 用裸 socket 发原始 HTTP 请求读全部响应；`readHeader(InputStream)` 读到响应头结束；`freePort()` 申请临时回环端口。

## 三、6 个测试方法

### 1. `probeSucceedsAndRejectsBadTokenOrPin`

- `TunnelClient.probe()` 成功并返回 `latency >= 0`。
- 错误令牌（`"wrong-token-0123456789"`）调用 `probe()` → `TunnelOpenException`，`status == RelayStatus.AUTH_FAILED`。
- 错误指纹（`"00".repeat(32)`）的新 `ClientConfig` + `TunnelClient.probe()` → `IOException`，消息包含 `"安全连接"` 或 `"指纹"`（TLS 握手被 `PinnedTrustManager` 拒绝）。

### 2. `serverAllowlistAndPortChecksCannotBeBypassed`

- `client.open("not-allowed.example", 443, 1L)` → `TunnelOpenException(FORBIDDEN_TARGET)`；
- `client.open("echo.example", 8080, 2L)` → `TunnelOpenException(FORBIDDEN_TARGET)`（端口不在 `allowedPorts`）。
- 说明服务端白名单判定独立于本地代理的 `shouldTunnel`（即使客户端本地配置被改，服务端仍拒绝）。

### 3. `pacIsServedAndUnlistedTargetGoesDirect`（本次语义变化的核心）

- `rawRequest("GET /proxy.pac HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")`：
  - 状态行 `HTTP/1.1 200 OK`；
  - `Content-Type: application/x-ns-proxy-autoconfig`；
  - 包含 `function FindProxyForURL`、`"echo.example"`、`PROXY 127.0.0.1:<proxyPort>`。
- 新语义直连：裸 socket 连 `proxyPort`，发送 `CONNECT localhost:<echo.port> HTTP/1.1`：
  - `localhost` 不在规则内 → `shouldTunnel` 为 false → 直连（`DirectDnsResolver` 对 `localhost` 直接返回 `127.0.0.1`）；
  - 收到 `HTTP/1.1 200 ...`，随后写入 `"direct-echo"` 并读回相同字节。
- 对比旧版：未命中白名单时返回 403；现在不再拒绝。

### 4. `connectTunnelsBytesIncludingLargePayloadAndHalfClose`

- `CONNECT echo.example:443` → 命中规则 → 隧道 → `200`。
- 小负载 `"hello-through-tls"` 回显一致。
- 大负载 80 000 字节（`i * 31 + 7` 生成）回显一致——超过客户端/服务端 `frameBytes=4096`，验证 `FrameRelay` 多帧分片/重组。
- 客户端 `shutdownOutput()`（半关闭）后，读端在 10 秒内读到 EOF（`-1`）——验证 `FIN` 帧与半关闭传播。
- 断言 `echo.failures() == 0`（Echo 端无异常）。

### 5. `plainHttpRequestIsForwardedWithSanitizedHeaders`

- 发送 `GET http://echo.example/hello?x=1 HTTP/1.1`，带 `Host: echo.example`、`Proxy-Connection: keep-alive`、`User-Agent: shadowrelay-test`。
- 命中规则 → 隧道 → 服务端 `connector` 连到 `MiniHttpTarget`（端口 80）。
- 断言：
  - 客户端收到 `HTTP/1.1 200 OK` 且响应体以 `hello-from-target` 结束；
  - 上游 `lastRequest` 以 `GET /hello?x=1 HTTP/1.1` 开头（origin-form、保留 query）；
  - 上游请求头**不包含** `proxy-connection`（大小写不敏感）；
  - 包含 `User-Agent: shadowrelay-test`；
  - 包含 `connection: close`（大小写不敏感）——由 `parsePlainRequest` 强制追加。

### 6. `concurrentConnectionsDoNotMixData`

- 8 个线程用 `CountDownLatch` 同时起跑，各自 `CONNECT echo.example:443`。
- 每个连接发送 `12_000 + index * 137` 字节的循环前缀负载（`"channel-<index>:"` 循环），`shutdownOutput()` 后读全部回显，逐字节比对。
- 断言所有线程结果 `true`、`echo.failures() == 0`。
- 轮询（最多 5 秒）等待 `proxyServer.stats().snapshot().succeeded() >= 8`——验证连接结束计数；`connectionClosed(established=true)` 在隧道中继返回 true 时累加 `succeeded`。

## 四、运行方式与实测结果

```bash
# 只跑本类（需先编译其依赖模块）
mvn -B -ntp -f pom.xml -pl :shadowrelay-core -am test -Dtest=ProxyIntegrationTest
# 全量
mvn -B -ntp -f pom.xml test
```

本次实测（汇总于 `structure/README.md`）：`ProxyIntegrationTest` 6 个用例全部通过，无 skipped；`shadowrelay-core` 模块合计 18 个测试（`CoreBasicsTest` 7 + `ProxyIntegrationTest` 6 + `RuleSyncIntegrationTest` 1 + `DirectBypassDomainsTest` 3 + `DirectBypassRoutingTest` 1）全部通过（最新报告 2026-12-27 11:00–11:01）。

## 五、注意点与覆盖边界

- **只覆盖智能模式与直连**：本类没有构造 `LocalProxyServer(..., Mode.GLOBAL)` 或直接调用 `openGlobal`/`openGlobalIpv4` 的用例；全局模式 `OPEN_GLOBAL` 的白名单绕过与私网拒绝由 `structure/server/ControlApiIntegrationTest.md` 在服务端侧覆盖；受控 Wintun 真机联调（见总览）验证了全局模式 `tunneled 2/direct 0`。
- **智能模式直连白名单不直接覆盖**：`DirectBypassDomains` 命中域名优先于服务器规则、仅智能模式生效等行为由 `structure/core/DirectBypassRoutingTest.md`（反射调用 `shouldTunnel`）验证；白名单发现/后缀匹配由 `structure/core/DirectBypassDomainsTest.md` 验证。本类没有用白名单域名做端到端连接；`CONNECT localhost` 用例的 `localhost` 不在白名单内，仍走“未命中直连”。
- **`CONNECT localhost` 是直连**：`localhost` 不是 IPv4 字面量也不在规则里，所以 `shouldTunnel=false`；`DirectDnsResolver` 对其短路返回 `127.0.0.1`。若以后把 `localhost` 加入规则，该用例会走隧道（注意调整）。新增直连白名单不改变该用例（`localhost` 不会进入白名单：`addDomain` 拒绝 localhost）。
- **测试用帧长 4096**：确保 80 KB 负载必须跨多个 `DATA` 帧；修改 `FrameIO`/`FrameRelay` 分帧逻辑时本类是最直接的保护。
- **无外网依赖**：注入的 `UpstreamConnector` 与本地 `EchoServer`/`MiniHttpTarget` 让测试离线可跑；不要把它们替换成真实网络调用。
- **端口动态**：`listen.port=0` 与 `freePort()` 避免固定端口冲突；若 CI 并发跑多个模块测试，本类只占临时回环端口。
- **统计断言是轮询而非固定 sleep**：`succeeded` 计数在 `finally` 中更新，可能晚于客户端读到 EOF，所以用 5 秒 deadline 轮询。
- **TLS 指纹拒绝的断言较宽松**（`"安全连接"` 或 `"指纹"`）：保留消息兼容，因为 `TunnelClient.dial()` 会把底层异常包装为“无法与香港服务器建立安全连接：…”。
- **直连计数未在本类断言**：`directActive` 在直连结束时递减，瞬时值不易稳定断言；速率/连接数显示由 `RelayController` 层及真机联调验证。
