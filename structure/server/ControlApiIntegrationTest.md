# ControlApiIntegrationTest.java（控制 API / OPEN_GLOBAL / RULE_SYNC 广播的端到端集成测试）

- 路径：`shadowrelay-server/src/test/java/org/shadowrelay/server/ControlApiIntegrationTest.java`
- 所属模块：`shadowrelay-server`（测试代码，JUnit 5）
- 性质：真实 TLS 1.3 连接 + 临时 `server.json` + 本地回显上游的端到端测试，覆盖 `RelayServer` 的控制 API、`OPEN_GLOBAL`、旧协议兼容与持久化/广播。

## 测试夹具（`@BeforeEach` / `@AfterEach`）

每个测试方法都在全新的 `@TempDir` 中启动一套独立环境：

1. `EchoServer`：监听回环随机端口的回显 TCP 服务（虚拟线程），作为上游连接器注入的目标。
2. `CertTools.generateAndSave(tempDir/server.crt, server.key)`：生成自签证书，保存 SHA-256 指纹 `fingerprint`，测试客户端用 `TlsSupport.dial("127.0.0.1", port, fingerprint, 3000)` 固定指纹拨号。
3. `ServerConfig`：监听 `127.0.0.1:0`（系统分配端口）；凭据 `it-api`（token 的 SHA-256）；白名单 `initial.example`、端口 `[443, 80]`、`allowedIpCidrs=[]`；`defaultMode` 默认 `smart`、`allowGlobal` 默认 `true`、`rulesVersion/configVersion` 默认 1；`timeouts.connectMs=2000`、`idleMs=15000`；**`limits.frameBytes=4096`（故意设小）**——验证控制 API 帧按固定 32 KiB 上限收发，不受数据帧上限影响。配置先经 `ConfigStore.save` 写入 `tempDir/server.json`。
4. `UpstreamConnector`：忽略目标域名/端口，一律连到本地回显服务。这样"该目标是否被允许打开"完全由 `RelayServer` 的认证/白名单/`allowGlobal`/地址校验决定，不依赖外网。
5. `server = new RelayServer(tempDir, serverConfig, connector)`（三参数测试构造器，控制 API 的写盘路径为 `baseDir/server.json`），`port = server.start()`。
6. `@AfterEach`：关闭 `server` 与 `echo`。

## 辅助类型与方法

- **`ApiClient`**（私有内部类）：真实 TLS 控制连接测试客户端。
  - `request(id, op, args, token[, clientId])`：用 `ApiMessages.ApiRequest` + `encodeRequest` 发 `TYPE_API_REQUEST` 帧，然后 `awaitResponse(id)`；
  - `awaitResponse(id)`：循环 `FrameIO.read(in, 32768)`，`API_RESPONSE` 且 id 匹配则返回，`API_EVENT` 则缓存进 `events` 队列，其它帧报错；**因此能正确处理"响应后紧跟自己触发的 rules.changed 事件"**；
  - `awaitEvent(timeoutMs)`：先取 `events` 队列，否则在超时内读帧等待 `API_EVENT`；
  - `expectNoEvent(timeoutMs)`：断言窗口内没有任何事件/帧（`SocketTimeoutException` 为预期）；调用后不再复用该连接（SSLSocket 读超时后状态不可靠）；
  - `expectClosed()`：断言服务端随后关闭连接（`EOFException`/`SocketException`/`SSLException` 之一）。
- `openResult(frameType, addressType, address, port, connId, token)`：发 `OPEN`/`OPEN_GLOBAL` 并读取 `OPEN_RESULT`，无论成功失败都关闭连接，返回 `ControlPayloads.OpenResult` 供断言状态与消息。
- `openSession(...)`：发 `OPEN`/`OPEN_GLOBAL`，仅当 `OPEN_RESULT=OK` 才返回 `OpenSession`（socket + 流），否则抛 `TunnelOpenException`。
- `echoThrough(OpenSession)` / `readEcho(in)`：向隧道写 DATA（`ping-through-tunnel`）+ FIN，读回 DATA 直到 FIN，验证双向帧中继可用。
- `tunnelEcho(TunnelClient.TunnelSession)`：用旧客户端 `TunnelClient.open` 得到的会话做同样的回显断言。
- `legacyPing(token)`：发旧 `TYPE_PING`（`ControlPayloads.PingRequest`），校验 `TYPE_PONG` 与 nonce，返回 `Pong.status`。
- `clientConfig()`：为 `TunnelClient` 构造指向本测试服务端的旧式 `ClientConfig`。
- `loadPersisted()`：用 `ConfigStore<ServerConfig>` 重新读取并 `validate()` 磁盘上的 `server.json`，断言持久化结果。
- `awaitChannel(client, channelId, connected)`：轮询 `channels.list` 直到指定通道的 `connected` 等于期望值（最多 5 秒），用于等待服务端处理完 B 的断连。
- `texts(JsonNode)` / `ints(JsonNode)`：把 JSON 数组转成 `List<String>` / `List<Integer>` 做断言。

## 测试方法

### 1. `controlApiRequiresValidTokenRejectsMalformedRequestsAndKeepsLegacyPing`
覆盖 API 鉴权与错误信封：
- 首帧错误 token → `ok=false, id 匹配, error.code=UNAUTHORIZED, data=null`，随后服务端关闭连接；
- 首帧省略 token → 同样 `UNAUTHORIZED` 并关闭；
- 已认证连接上后续请求省略 token 正常；带了另一个无效 token → `UNAUTHORIZED` 并关闭；
- 首帧负载 `not-json` → 收到 `id=0, ok=false, code=BAD_REQUEST` 的响应后连接关闭；
- 已认证会话：未知 op `rules.explode`、`rules.add` 缺 `domain`、非法域名 `bad domain!`、`domain` 为数字 `123` 全部返回 `BAD_REQUEST`，且会话继续可用；`rules.list` 仍为 `rulesVersion=1`、`domains=[initial.example]`、`ports=[80,443]`；这些失败请求没有产生任何事件（`client.events` 为空）；
- 旧 `PING`：合法 token → `Pong OK`，错误 token → `Pong AUTH_FAILED`（旧协议兼容）。

### 2. `helloPingConfigAndChannelsListReportServerState`
覆盖 `hello` / `ping` / `config.get` / `channels.list` / `clientId`：
- A 发送 `hello`（`args.clientId="pc-alpha"`）→ data 含 `serverTime>0`、`rulesVersion=1`、`configVersion=1`、`defaultMode="smart"`、`credentialId="it-api"`、`clientId="pc-alpha"`；
- A 省略 token 发 `ping` → data 恰好 5 个字段（`serverTime, rulesVersion, configVersion, defaultMode, credentialId`）；
- `config.get`：`configVersion=1, rulesVersion=1, defaultMode=smart, domains=[initial.example], ports=[80,443], ipCidrs=[], limits={maxConnections:1024, frameBytes:4096}, timeouts={connectMs:2000, idleMs:15000}, publicHost="", publicPort=实际监听端口`（`publicPort=0` 表示同监听端口，`listen.port=0` 时返回系统分配的实际端口）；
- B 不发送 hello，默认 `clientId="windows"`；A 的 `channels.list` 按顺序返回 `api-1`（`pc-alpha`, `it-api`, `connected=true`, `remote=127.0.0.1`, `lastSeenMs>0`）与 `api-2`（`windows`, `it-api`, `connected=true`）；
- A 在请求顶层带 `clientId="renamed-pc"` → 后续 `channels.list` 中 `api-1` 的 `clientId` 更新，`channelId` 保持不变；`hello` 的 `args.clientId="has space"` → `BAD_REQUEST`，原 clientId 保留；
- 新连接 C 首帧带非法顶层 `clientId="bad id"` → 该请求 `BAD_REQUEST`，通道 `api-3` 仍建立（默认 `windows`），后续请求正常；
- 关闭 B 后轮询到 `api-2.connected=false`（条目保留、`clientId` 仍为 `windows`），`channels.list` 仍有 3 条。

### 3. `rulesAddRemovePersistBroadcastHotApplyAndReloadAfterRestart`
覆盖规则权威、广播、热更新、持久化、重启重载（核心验收用例）：
- A（`hello clientId=desktop`）与 B 已连接；初始白名单下 `OPEN pixiv.net:443` → `FORBIDDEN_TARGET`；
- A `rules.add {"domain":"  Pixiv.Net. "}` → 规范化新增 `pixiv.net`：`rulesVersion=2, added=true, domains=[initial.example,pixiv.net], ports=[80,443], ipCidrs=[]`；
- B 收到 `rules.changed` 事件，`event="rules.changed"`，其 `data` 与 A 随后 `rules.list` 的 data 相等，`rulesVersion=2`；A 也在响应之后收到自己的 `rules.changed`（`rulesVersion=2`）；
- 磁盘 `server.json`：`rulesVersion=2, configVersion=2, defaultMode=smart, allowedDomainSuffixes=[initial.example,pixiv.net], allowedPorts=[80,443], allowedIpCidrs=[]`；
- 热更新：`OPEN sub.pixiv.net:443` 成功并回显；`OPEN pixiv.net:8443` 仍 `FORBIDDEN_TARGET`（smart 模式端口白名单仍生效）；`config.get` 显示 `rulesVersion=2, configVersion=2` 与新域名；
- A 重复 add `pixiv.net` → `ok=true, added=false, rulesVersion=2`；B 400ms 内无事件（`expectNoEvent`）；磁盘 `rulesVersion` 仍为 2；
- 新会话 C 连接后，A `rules.remove {"domain":"PIXIV.NET"}`（大写规范化）→ `removed=true, rulesVersion=3, domains=[initial.example]`；C 与 A 均收到 `rulesVersion=3` 的 `rules.changed`，C 的 data 中 `domains=[initial.example]`；
- 热更新：`OPEN pixiv.net:443` → `FORBIDDEN_TARGET`，`OPEN initial.example:443` 仍可回显；
- 重复 remove `pixiv.net` → `removed=false, rulesVersion=3`，C 无事件，磁盘仍为 3；
- remove 最后一个域名 `initial.example`（且无 IP/CIDR）→ `BAD_REQUEST`，消息含 `至少需要允许一个目标`；`rules.list` 仍为 `rulesVersion=3, domains=[initial.example]`；磁盘 `rulesVersion=3, configVersion=3, domains=[initial.example]`；
- **重启**：`server.close()` → 用 `loadPersisted()` 重新加载 `server.json` 构造新 `RelayServer` 并 `start()`（端口重新分配）；新客户端 `ping` 得 `rulesVersion=3, configVersion=3`，`rules.list` 为 `[initial.example]`，`pixiv.net` 仍被拒绝，`initial.example` 可回显——证明状态完整持久化、重启后仍生效。

### 4. `failedPersistenceRollsBackRulesAndBroadcastsNothing`
覆盖写盘失败回滚：
- 在 `tempDir` 下创建**同名目录** `server.json.tmp` 占住 `ConfigStore.writeAtomic` 的临时文件路径，使原子写盘必然 `IOException`；
- A `rules.add fail.example` → `ok=false, code=INTERNAL_ERROR`，消息含 `已回滚`，无事件；
- `rules.list`：`rulesVersion=1, domains=[initial.example]`；磁盘 `rulesVersion=1, configVersion=1, domains=[initial.example]`；`OPEN fail.example` 仍 `FORBIDDEN_TARGET`；`config.get.rulesVersion=1`——内存与磁盘都回滚；
- 删除占位目录后重新 `rules.add fail.example` → `added=true, rulesVersion=2`，收到 `rulesVersion=2` 事件，磁盘 `rulesVersion=2, configVersion=2`——服务端恢复正常。

### 5. `legacyRuleSyncStillWorksAndBroadcastsRulesChanged`
覆盖旧 `RULE_SYNC` 兼容 + 新广播/版本：
- 用 `TunnelClient.syncRules([live.example], [1.1.1.1/32], [443])` 整体替换规则：返回消息仍含旧文案 `已热更新白名单`；
- A 收到 `rules.changed`：`rulesVersion=2, domains=[live.example], ports=[443], ipCidrs=[1.1.1.1/32]`，与 A 的 `rules.list` data 相等；
- 磁盘：`rulesVersion=2, configVersion=2, allowedDomainSuffixes=[live.example], allowedIpCidrs=[1.1.1.1/32], allowedPorts=[443]`；
- 旧客户端仍可通过隧道访问 `live.example:443`（回显），`initial.example:443` 抛 `TunnelOpenException`；
- 用同一集合重复同步：消息含 `无需更新`，A 400ms 内无事件，磁盘 `rulesVersion` 仍为 2（幂等、不广播）。

### 6. `openGlobalBypassesWhitelistButStillRejectsPrivateAndInvalidTargets`
覆盖 `OPEN_GLOBAL`（type=13）：
- smart 模式 `OPEN`：白名单外域名 `outside.example:443` → `FORBIDDEN_TARGET`；白名单内域名但端口不在白名单 `initial.example:8443` → `FORBIDDEN_TARGET`；
- `OPEN_GLOBAL`：白名单外域名+非白名单端口 `outside.example:8443` → 打开成功并回显；`never-heard-of-it.example:443`、`initial.example:443`、公网 IPv4 `1.1.1.1:443`（均不在白名单）都能打开并回显——白名单被跳过；
- 私网/回环/链路本地/保留/组播 IPv4 字面量 `127.0.0.1、10.0.0.1、172.16.0.1、192.168.1.1、169.254.1.1、100.64.0.1、0.0.0.0、224.0.0.1` → 全部 `BAD_REQUEST`（在进入连接器之前就被 `IpRules.normalizeIpv4Target` 拒绝）；
- 错误 token → `AUTH_FAILED`；非法域名 `bad host!` → `BAD_REQUEST`；不支持的 IPv6（`ADDRESS_IPV6`）→ `BAD_REQUEST`；
- `serverConfig.policy.allowGlobal = false`（测试持有与 `RelayServer` 相同的配置对象）后：`OPEN_GLOBAL outside.example:443` 与 `OPEN_GLOBAL 1.1.1.1:443` 都 `FORBIDDEN_TARGET`，消息含 `allowGlobal`；smart 模式 `OPEN initial.example:443` 不受影响仍可回显；恢复 `true` 后 `OPEN_GLOBAL` 恢复可用；
- 说明：域名解析到非公网地址的 SSRF 防护由生产上游连接器 `PublicUpstreamConnector`（解析全部地址并 `TargetPolicy.isPublicAddress`）完成；本测试的上游连接器是注入的回显服务（不解析域名），因此对"私网"的断言通过 IPv4 字面量路径验证，生产路径未被本次改动。

## 运行方式与结果

```bash
MAVEN_HOME="C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9" \
  /c/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9/bin/mvn \
  -B -ntp -f pom.xml -pl :shadowrelay-server -am test \
  -Dtest='ControlApiIntegrationTest,ApiMessagesTest,ServerSetupTest' -Dsurefire.failIfNoSpecifiedTests=false
```

结果：`ControlApiIntegrationTest` 6 个测试全部通过（与 `ApiMessagesTest` 6 个、`ServerSetupTest` 4 个共 16 个全部通过）。在 Windows + Maven 3.9.9 + JDK 27 环境实测；既有 `RuleSyncIntegrationTest`、`CoreBasicsTest` 也保持通过。

## 注意点与已知限制

- **不测试真实外网**：上游连接器始终指向本地回显；DNS 解析失败、公网解析拦截等由 `PublicUpstreamConnector` 负责，不在本测试范围。
- **测试专用构造器**：`RelayServer(baseDir, config, connector)` 把 `configFile` 固定为 `baseDir/server.json`；测试因此统一用 `tempDir/server.json` 作为持久化文件。
- **SSLSocket 读超时后不可复用**：`expectNoEvent` 之后立即关闭连接，避免误判超时后的连接状态。
- 测试等待断连/事件使用轮询或阻塞读 + 明确超时（3–5 秒），无固定长 sleep。
- `openResult` 对每个目标都新建一次 TLS 连接与一次 `OPEN`/`OPEN_GLOBAL`，连接器共享同一个回显服务。
- 若未来 `RelayServer` 的 op/data 字段变化，需要同步更新本测试与 `structure/core/ApiMessages.md` 的 JSON 示例。
