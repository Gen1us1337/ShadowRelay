# RelayServer.java（服务端核心：鉴权、隧道、权威规则控制 API、OPEN_GLOBAL）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/server/RelayServer.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.server`）
- 大幅修改：在原有 TLS 监听 / OPEN / PING / RULE_SYNC 基础上，新增控制 API 持久连接（TYPE_API_REQUEST=10 / RESPONSE=11 / EVENT=12）与 OPEN_GLOBAL（13），并把规则集与配置的权威保存在服务端 `server.json`。

## 一、职责总览

1. 在同一个 TLS 1.3 监听端口上按"首帧类型"分流五类连接：
   - `PING(6)`：旧版节点探活，一次性连接；
   - `OPEN(1)`：旧版智能模式打开隧道（白名单 + 认证 + 公网/SSRF 校验）+ `FrameRelay` 数据中继；
   - `OPEN_GLOBAL(13)`：全局模式打开隧道，**跳过白名单**，但仍做认证、地址合法性、公网/SSRF 校验，受 `policy.allowGlobal` 开关控制；
   - `RULE_SYNC(8)`：旧版一次性整表同步（保留兼容，成功也会递增版本并广播 `rules.changed`）；
   - `API_REQUEST(10)`：控制 API 持久连接，服务端鉴权后保持连接，循环处理 `rules.list / rules.add / rules.remove / config.get / channels.list / ping / hello`，并把规则变更广播给所有已认证控制会话。
2. 规则集（域名 / IP-CIDR / 端口）以服务端 `server.json` 为准：写操作先改内存、校验、原子持久化，失败回滚；成功后递增 `rulesVersion`（规则集变化）与 `configVersion`（配置变化），热更新立即生效并广播。
3. 维护已认证控制会话的通道登记表（`channels.list`），通道编号稳定、断开后条目保留。

## 二、字段与并发模型

| 字段 | 作用 |
| --- | --- |
| `config`（`ServerConfig`） | 运行期配置与规则权威；`policy.*`、`rulesVersion`、`configVersion`、`defaultMode`、`allowGlobal` 会被控制 API 修改 |
| `configFile` | 持久化目标：默认 `baseDir/server.json`，测试构造器也指向 `baseDir/server.json` |
| `policyLock` | 保护 `config.policy` 三个列表 + `rulesVersion` + `configVersion` 的读-改-写与快照一致性；白名单判定、快照、变更、回滚、config.get 都在此锁内 |
| `controlSessions`（`ConcurrentHashMap<String, ControlSession>`） | 已认证控制会话表：`channelId → 会话`（含已断开会话） |
| `channelSequence`（`AtomicLong`） | 通道编号发生器，单调递增永不复用 |
| `boundPort` | `start()` 后实际绑定端口（`listen.port=0` 时由系统分配），用于 `config.get.publicPort` 计算 |
| `permits` / `workers` / `activeSockets` | 原有并发上限（`limits.maxConnections`）、虚拟线程执行器、活动 socket 集合；控制连接同样占用一个 permit，`close()` 时统一关闭 |
| 常量 | `MAX_CHANNELS_RETAINED = 128`（通道保留总数上限）；`MAX_RULES_DOMAINS = 256`（与 `ServerConfig`/`RULE_SYNC` 一致） |

### 锁与死锁分析

- `policyLock`：所有规则/配置状态的互斥点。锁内不做网络 I/O（不发帧），只做校验、编码长度检查与写盘（`ConfigStore.save` 的原子写），锁外才广播。
- 每个 `ControlSession` 有独立 `writeLock`：该会话自身响应与其它线程广播的事件都通过 `sendFrame` 写帧，保证同一输出流上 `API_RESPONSE` 与 `API_EVENT` 不会交错，同时检查 `connected` 标志避免向已关闭会话写入。
- 任意线程在持有一个会话的 `writeLock` 时不会再获取另一个会话的 `writeLock`（`broadcastRulesChanged` 逐个会话加锁/释放），因此不存在会话间的环路等待；`broadcastRulesChanged` 也不在 `policyLock` 内调用。
- `close()` 先关闭监听 socket、关闭 `activeSockets` 中全部 socket（控制会话的阻塞读随之抛 `SocketException` 正常退出），再 `workers.shutdownNow()`。

## 三、连接生命周期

- `start()`：加载 TLS 上下文、绑定监听、记录 `boundPort`、日志打印默认模式 / allowGlobal / 规则版本 / 配置版本 / 最大并发，启动 accept 线程，返回实际端口。
- `acceptLoop()`：受 `permits` 限制；每连接交给虚拟线程 `serve(tls)`。
- `serve(tls)`：TLS 1.3 握手（超时 `handshakeMs`）→ `handleConnection` → 清理（关闭 socket、释放 permit、统计）。`handleApi` 把正常断开（EOF / 对端复位 / 服务端 close）都当作成功，不打印失败告警。
- `handleConnection(tls)`：读首帧后按类型分流：

```java
if (first.type() == Protocol.TYPE_PING)          return handlePing(first, out, peer(tls));
if (first.type() == Protocol.TYPE_OPEN)          return handleOpen(first, in, out, tls, peer(tls), false);
if (first.type() == Protocol.TYPE_OPEN_GLOBAL)   return handleOpen(first, in, out, tls, peer(tls), true);
if (first.type() == Protocol.TYPE_RULE_SYNC)     return handleRuleSync(first, out, peer(tls));
if (first.type() == Protocol.TYPE_API_REQUEST)   return handleApi(first, in, out, tls, peer(tls));
// 其它：日志告警 + 关闭
```

## 四、控制 API 持久连接（`handleApi`）

### 4.1 连接与鉴权

1. 进入 `handleApi` 后 `tls.setSoTimeout(0)`：控制连接**不设空闲读超时**，一直保持到客户端关闭或服务端 `close()`；客户端侧 `ControlClient` 也设置 `SoTimeout(0)` 并有读线程。
2. 首帧必须是 `TYPE_API_REQUEST`。用 `ApiMessages.decodeRequest` 解析；失败（非 JSON、非对象、字段类型错）→ 向该连接写一条 `id=0, ok=false, code=BAD_REQUEST` 的响应后关闭，**不建立通道**。
3. 首帧必须带有效 `token`（`authenticate(token)` 用 SHA-256 常量时间比较匹配 `config.auth.clients`）；缺失或无效 → 回 `id=请求 id, code=UNAUTHORIZED` 后关闭，**不建立通道**。
4. 鉴权通过后 `registerControlSession` 分配通道：`channelId = "api-" + seq`（`seq` 由 `AtomicLong` 从 1 递增），`credentialId` 为凭据 id，`remote` 为对端 IP，`clientId` 来自首帧顶层 `clientId`（缺省 `"windows"`；首帧里非法的 clientId 不阻止建连，通道先用默认名，随后该请求由 `dispatchApi` 返回 `BAD_REQUEST`）。通道写入 `controlSessions`，打印"控制会话已建立"日志。
5. 后续帧：
   - 必须是 `TYPE_API_REQUEST`，否则日志告警并关闭连接；
   - `token` 可省略（沿用已认证会话）；若带了 token 但无效 → 回 `UNAUTHORIZED` 响应后关闭；
   - 每个已认证请求都会把会话的 `lastSeenMs` 更新为 `System.currentTimeMillis()`；
   - `clientId` 可在任意请求的顶层或 `args.clientId` 中更新（空白忽略；非字符串、>64 字符、含空白/控制字符 → 该请求 `BAD_REQUEST`，会话保持）。
6. `finally` 中 `unregisterControlSession`：`connected=false`，**保留**在 `controlSessions` 中供 `channels.list` 展示历史通道；通道总数超过 128 时按建立顺序淘汰最早的已断开会话（在线会话永不淘汰）。

### 4.2 请求处理循环（响应先于广播）

```java
ApiOutcome outcome = dispatchApi(session, request);
try { session.sendFrame(TYPE_API_RESPONSE, boundedResponse(outcome.response())); }
catch (IOException e) { sendFailure = e; }
if (outcome.broadcast() != null) broadcastRulesChanged(outcome.broadcast(), "api");
if (sendFailure != null) throw sendFailure;
frame = FrameIO.read(in, config.limits.frameBytes);  // 控制 API 帧固定按 32 KiB 上限，见 FrameIO.md
```

- `dispatchApi` 返回 `ApiOutcome(response, broadcast)`：`broadcast` 仅在该请求成功改变了规则集时非空。
- **顺序约定**：请求方先收到自己的 `API_RESPONSE`，之后才收到（含自己的）`rules.changed` 事件；其它会话随时收到事件。即使向请求方写响应失败，只要规则已持久化，仍会广播给其它会话。
- 正常断开：读帧抛 `EOFException` / `SocketException` → 返回 `true` 正常结束；其它 IOException 向上抛给 `serve` 记录告警。

### 4.3 op 一览（`dispatchApi`）

| op | args | data | 说明 |
| --- | --- | --- | --- |
| `hello` | `{clientId?}`（可选） | `HelloData`：`serverTime, rulesVersion, configVersion, defaultMode, credentialId, clientId` | 可选握手；应用 args.clientId 后返回当前会话信息 |
| `ping` | 忽略/可选 `clientId` | `PingData`：`serverTime, rulesVersion, configVersion, defaultMode, credentialId`（固定 5 字段） | 也是长连接心跳 |
| `rules.list` | 无 | `RulesSnapshot`：`rulesVersion, domains, ports, ipCidrs` | 规则快照，端口升序 |
| `rules.add` | `{domain}` 必填 | `RulesAddResult`：快照 + `added` | 见 4.4 |
| `rules.remove` | `{domain}` 必填 | `RulesRemoveResult`：快照 + `removed` | 见 4.4 |
| `config.get` | 无 | `ConfigData`：`configVersion, rulesVersion, defaultMode, domains, ports, ipCidrs, limits{maxConnections,frameBytes}, timeouts{connectMs,idleMs}, publicHost, publicPort` | `publicPort` 为生效端口：`config.publicPort == 0` 时取实际监听端口（`boundPort`，未启动时退回 `config.listen.port`） |
| `channels.list` | 无 | `ChannelsData`：`channels:[{channelId, clientId, credentialId, connected, lastSeenMs, remote}]` | 按通道建立顺序（`seq` 升序）返回；含已断开会话（`connected=false`） |
| 其它 | — | — | `BAD_REQUEST`，消息 `未知操作: xxx` |

参数读取使用 `ApiMessages.optionalText / requireText / hasArg`：缺失必填参数、非字符串、未知 op、域名格式非法、规则数量超限、规则集过大等 `IllegalArgumentException` 统一由 `dispatchApi` 捕获映射为 `BAD_REQUEST`；其它运行时异常记录告警并映射为 `INTERNAL_ERROR`；任何情况下会话保持（不会因业务错误断开）。

### 4.4 rules.add / rules.remove 的完整流程

两个操作结构对称，都在 `synchronized (policyLock)` 内完成"检查 → 修改 → 校验 → 持久化（失败回滚）→ 生成快照"：

**rules.add**
1. `HostRules.normalizeDomain(requireText(args,"domain"))`：去空白、小写、去首尾点与 `*.` 前缀、IDN 转 ASCII、拒绝 IP 字面量与非法标签（如 `"  Pixiv.Net. "` → `"pixiv.net"`；`"bad domain!"` → `BAD_REQUEST`）。
2. 已存在于 `allowedDomainSuffixes`：幂等成功，`added=false`，版本不变、不写盘、不广播（`broadcast=null`）。
3. 域名数已达 256：`IllegalArgumentException("允许域名最多 256 个")` → `BAD_REQUEST`。
4. 否则：`RuleState before = captureRulesLocked()`（复制三个列表 + 两个版本号）→ 新列表追加域名 → `rulesVersion = before.rulesVersion + 1`、`configVersion = before.configVersion + 1` → `validateAndSaveRules(before)`。
5. `validateAndSaveRules`：`config.validate()` → 编码 `rules.changed` 事件检查长度 ≤ 32_768（保证成功提交的规则集一定能装进广播帧）→ `new ConfigStore<>(ServerConfig.class, configFile).save(config)`（写 `.tmp` + fsync → 备份 `.bak` → 原子移动替换）。任一步失败：`restoreRulesLocked(before)` 恢复列表与版本号并重新 `validate()`，抛出原异常。
6. 异常映射：`IOException` → `INTERNAL_ERROR`，消息 `写入服务端配置失败，已回滚：...`；`IllegalArgumentException`（含 validate 拒绝）→ `BAD_REQUEST`；其它 `RuntimeException` → `INTERNAL_ERROR`（`规则新增失败，已回滚：...`）。失败均不广播、不改版本、不改磁盘（`validate` 失败时尚未写盘；写盘失败时 `ConfigStore.save` 的原子写要么完整替换要么保留旧文件）。
7. 成功：`added=true`，生成本次快照，响应 `RulesAddResult`，并在响应发出后广播 `rules.changed`。

**rules.remove**
1. 同样规范化域名。
2. 不在 `allowedDomainSuffixes`：幂等成功，`removed=false`，版本不变、不广播。
3. 否则复制 `before`、从新列表移除该域名、两个版本各 +1、`validateAndSaveRules(before)`。
4. 若移除后域名与 IP/CIDR 同时为空，`config.validate()` 抛"至少需要允许一个目标域名或 IP/CIDR" → 回滚 → `BAD_REQUEST`；内存与磁盘保持原样。
5. 成功：`removed=true`，响应 `RulesRemoveResult`，响应后广播。

**广播 `broadcastRulesChanged(snapshot, source)`**：编码 `{"event":"rules.changed","data":RulesSnapshot}`；长度 > 32_768 时跳过并告警；遍历 `controlSessions` 中所有 `connected` 会话调用 `session.sendFrame(TYPE_API_EVENT, payload)`，单个会话写失败只 `closeQuietly(session.socket)` 并告警，不影响其它会话与规则生效；日志记录来源（`api` 或 `RULE_SYNC`）、`rulesVersion` 与在线会话数。**请求方也包含在广播对象中**（顺序在响应之后）。

### 4.5 RULE_SYNC 兼容路径（`handleRuleSync` / `applyRuleSync`）

- 请求/响应负载格式与旧版完全一致（`ControlPayloads.RuleSyncRequest/RuleSyncResult`，`TYPE_RULE_SYNC(8)` → `TYPE_RULE_SYNC_RESULT(9)`），认证失败、参数非法、写盘失败的状态码与文案保持旧语义（`AUTH_FAILED` / `BAD_REQUEST` / `INTERNAL_ERROR`）。
- 变化点：
  1. 规范化并校验后，先比较"集合相等且端口升序列表相等"：**与现有规则一致时幂等成功**，消息 `白名单与现有规则一致，无需更新（client=...）：rulesVersion=N`，不写盘、不递增版本、不广播（旧测试只依赖"变化时消息含 `已热更新白名单`"，不受影响）。
  2. 有变化时与 `rules.add/remove` 一致地递增 `rulesVersion` 与 `configVersion`，用 `RuleState` 回滚（相比旧版仅回滚三个列表，现在同时恢复版本号）；成功后消息保留旧前缀 `已热更新白名单（client=...）：域名 N 个，IP/CIDR M 条，端口 [...]，rulesVersion=V`。
  3. 写盘成功后（`policyLock` 外）向所有已认证控制会话广播 `rules.changed`（`source="RULE_SYNC"`）；若快照事件编码超过 32_768 则只跳过广播，不影响旧客户端的同步结果。
- 该路径仍然支持旧客户端整体替换域名/CIDR/端口，并与控制 API 的 `rules.add/remove` 操作同一份 `config.policy` 和同一套版本号，互不覆盖对方的内存状态。

### 4.6 响应大小保护

- `boundedResponse(ApiResponse)`：编码后超过 `Protocol.MAX_API_PAYLOAD` 时改写为 `{"id":原 id,"ok":false,"data":null,"error":{"code":"INTERNAL_ERROR","message":"响应负载 N 字节，超过控制帧上限 32768 字节"}}`，避免写出超限帧导致对端 `FrameIO.read` 报错断连（例如磁盘上被外部编辑成超大的规则集时 `rules.list` 仍能优雅报错）。
- 规则写入前已保证快照 ≤ 32_768，因此正常情况下不会触发该降级。

## 五、OPEN / OPEN_GLOBAL（`handleOpen(first, in, out, tls, remote, openGlobal)`）

处理顺序（`openGlobal=true` 即 `TYPE_OPEN_GLOBAL`，`kind` 用于日志与错误文案）：

1. **解码** `ControlPayloads.OpenRequest`（与 OPEN 相同：`connId, port, addressType, address, token`）；格式错误/端口为 0 → 记日志、关闭（回不出结果帧，因为 connId 未知）。
2. **认证** token → 无效回 `OPEN_RESULT(AUTH_FAILED)` 并关闭。
3. **全局开关**：`openGlobal && !isGlobalAllowed()`（`policy.allowGlobal == false`）→ `OPEN_RESULT(FORBIDDEN_TARGET, "服务端未开启全局模式（policy.allowGlobal=false）")` 并关闭。该检查在地址校验之前，未认证请求无法探测策略。
4. **地址规范化与合法性**：
   - `ADDRESS_DOMAIN`：`HostRules.normalizeDomain`，非法 → `BAD_REQUEST("目标域名格式非法")`；
   - `ADDRESS_IPV4`：`IpRules.normalizeIpv4Target`，**非公网 IPv4（回环/私网/CGNAT/链路本地/文档/保留/组播）一律 `BAD_REQUEST("目标 IPv4 地址格式非法或不是公网地址")`**，`OPEN_GLOBAL` 也一样；
   - 其它（含 IPv6）：`BAD_REQUEST("当前版本只支持域名或 IPv4 目标")`。
5. **白名单**：仅 `openGlobal == false` 时检查 `isDomainAllowed`（端口在 `allowedPorts` 且域名匹配任一后缀）或 `isIpv4Allowed`（端口在 `allowedPorts` 且命中任一 CIDR），不通过 → `FORBIDDEN_TARGET`。`openGlobal == true` **完全跳过**这两项（域名/端口/CIDR 白名单均不检查）。`policyLock` 内读取，规则热更新立即生效。
6. **上游连接**：`connector.connect(host, port, config.timeouts.connectMs)`。生产实现 `PublicUpstreamConnector` 负责 DNS 解析并用 `TargetPolicy` 要求**所有解析结果都是全球可路由单播地址**，否则抛 `UpstreamException(FORBIDDEN_TARGET)`；因此 `OPEN_GLOBAL` 的域名目标即使跳过白名单，也无法通过 DNS 指向内网/回环（域名解析到非公网地址被出口连接器拒绝，保留 SSRF 防护）。`UpstreamException` 按其状态回 `OPEN_RESULT`，其它异常回 `CONNECT_FAILED`。测试通过注入的 `UpstreamConnector`（指向本地回显）验证"被允许的目标"是否可以打开。
7. **中继**：成功后设置 `idleMs` 超时、回 `OPEN_RESULT(OK)`，进入 `FrameRelay.relay`；结果帧、数据帧、FIN/RST 与 OPEN 完全一致。日志在 `已打开` 行追加 `mode=global` 便于区分。

`OPEN` 的行为除上述分流外与旧版一致：认证 → 规范化 → 白名单 → 上游 → 中继。

## 六、与其它模块的契约

- **`ApiMessages`**：所有 JSON 信封、DTO、编解码都来自该文件（字段名/顺序见 `structure/core/ApiMessages.md`）。服务端保证：`ping` data 恰好 5 个字段、`rules.changed.data` 与 `rules.list.data` 完全一致、响应信封始终带 `data` 与 `error`（成功 `error:null`，失败 `data:null`）。
- **`FrameIO` / `Protocol`**：控制连接读帧用 `FrameIO.read(in, config.limits.frameBytes)`，API 帧上限由 `FrameIO` 按类型固定为 32 KiB；所有写帧走 `FrameIO.write`。
- **`ServerConfig`**：每次规则变更写盘前调用 `config.validate()`；失败回滚由 `RuleState` 完成；`config.defaultMode/rulesVersion/configVersion/policy.allowGlobal` 语义见 `structure/core/ServerConfig.md`。
- **`ControlClient`**（lead 维护）：按 id 匹配响应、异步分发事件、容忍"响应后紧跟 own `rules.changed`"；首帧带 token、后续也带 token 与顶层 clientId 均可；断线重连后新连接会被分配新的 `channelId`。
- **`TunnelClient`**（lead 维护）：新增 `openGlobal/openGlobalIpv4` 发送 `TYPE_OPEN_GLOBAL` 并期待 `TYPE_OPEN_RESULT`，与本实现一致。
- **`ConfigStore`**：原子写盘（`server.json.tmp` → fsync → `server.json.bak` → 原子移动）；测试通过占住 `.tmp` 路径模拟写盘失败验证回滚。
- **`ServerSetup` / `ServerConsole`**：离线修改直接读写同一 `server.json`；离线修改不会同步到正在运行的 `RelayServer` 内存（需重启生效），在线修改以控制 API 为准。

## 七、错误处理汇总

| 场景 | 结果 |
| --- | --- |
| 首帧非 API_REQUEST（类型未知等） | `FrameIO`/分流拒绝，记日志，关闭 |
| 首帧 JSON 非法 | `id=0` 的 `BAD_REQUEST` 响应，关闭 |
| 首帧 token 缺失/无效 | `UNAUTHORIZED` 响应，关闭，不建通道 |
| 后续请求 token 无效 | `UNAUTHORIZED` 响应，关闭 |
| 后续帧不是 API_REQUEST | 记日志，关闭 |
| 未知 op / 参数缺失 / 类型错误 / 域名非法 / 数量超限 / 删空规则 | `BAD_REQUEST`，连接保持，内存与磁盘不变 |
| 写盘 IOException | `INTERNAL_ERROR`（"…已回滚"），内存回滚，版本不变，不广播 |
| 业务处理中的其它 RuntimeException | `INTERNAL_ERROR`，连接保持 |
| 广播给某会话失败 | 关闭该会话 socket，记录告警，其它会话照常 |
| `openGlobal` 但 allowGlobal=false | `OPEN_RESULT(FORBIDDEN_TARGET)`，关闭 |
| OPEN_GLOBAL 私网 IP / 非法域名 / IPv6 | `OPEN_RESULT(BAD_REQUEST)`，关闭 |
| 域名解析到非公网地址（生产连接器） | `OPEN_RESULT(FORBIDDEN_TARGET)`，关闭 |

## 八、测试覆盖

- `structure/server/ControlApiIntegrationTest.md`：真实 TLS 控制 API 会话（鉴权/错误/旧 PING、hello/ping/config/channels、rules.add/remove 持久化+广播+热更新+重启重载、写盘失败回滚、RULE_SYNC 广播与幂等、OPEN_GLOBAL 白名单绕过+私网拒绝+allowGlobal 开关）。
- 旧测试 `CoreBasicsTest`、`RuleSyncIntegrationTest` 全部保持通过（RULE_SYNC、OPEN、PING 旧语义兼容）。
