# LocalProxyServer.java（本地 HTTP 代理与智能/全局分流）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/proxy/LocalProxyServer.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.proxy`）
- 本次改动：从"只允许白名域名、未命中拒绝"的浏览器 PAC 代理，改为 **Wintun 数据面统一入口**——智能模式"未命中则本机直连"，全局模式"公网目标全部走服务器（`OPEN_GLOBAL`）"，并新增服务器规则热更新入口 `updateRules(List<String>, List<Integer>)`、连接计数（tunneled/direct）、直连 DNS 绕开 FakeIP。
- 本次追加（2026-12-27）：智能模式新增**直连白名单** `DirectBypassDomains`。`shouldTunnel` 在全局分支之后、服务器规则判断之前加入 `!target.ipv4() && directBypass.matches(target.host()) → false`（本机直连）；只影响智能模式，全局模式保持 `OPEN_GLOBAL`。构造器调用 `DirectBypassDomains.loadDefault()` 并记 info 日志；详见 `structure/core/DirectBypassDomains.md`。

## 一、职责

1. 在 `127.0.0.1:<listenPort>`（默认 `17890`，仅回环）接受 Wintun 的 HTTP 出站或旧浏览器代理发来的 TCP 连接。
2. 解析 `CONNECT host:port` 与 `http://` 明文代理请求，归一化目标（域名 / IPv4 字面量）。
3. 按当前模式与规则决定路径：
   - **走隧道**：通过 `TunnelClient` 打开到服务器的 TLS 会话（`OPEN` 或 `OPEN_GLOBAL`），用 `FrameRelay.relay` 双向中继帧；
   - **本机直连**：用真实 IPv4 直接 `Socket.connect`，双向 `pump` 明文转发。
   - **智能模式直连白名单（2026-12-27）**：`DirectBypassDomains` 命中的域名在智能模式下优先于服务器规则直连（全局模式不启用，见第二节与 `DirectBypassDomains.md`）。
4. 维护 `RelayStats`（连接数、成功/失败、上/下行字节）与 `tunneledActive` / `directActive` 计数，供 `RelayController` 每秒差分出速率与连接数。
5. 运行中热更新服务器规则（`updateRules`）与模式（`updateMode`），只影响新连接。
6. 兼容保留 `/proxy.pac`（旧浏览器代理方式仍可用，但新入口不写系统代理、不设置 PAC）。

## 二、模式与分流决策（核心）

```java
public enum Mode { SMART, GLOBAL }
public static Mode parse(String value) // "global"（忽略大小写）→ GLOBAL，其余 → SMART
```

`shouldTunnel(Authority target)` 是唯一分流判定，`mode` 是 `volatile`，所以热切换立即作用于新连接：

| 当前模式 | 目标类型 | 判定 | 走哪条路 |
| --- | --- | --- | --- |
| `SMART` | 域名 | **先查直连白名单**：`!target.ipv4() && directBypass.matches(host)`（不检查端口） | 命中：**本机直连**（`handleDirectConnect` / `handleDirectPlainHttp`），**优先于服务器规则** |
| `SMART` | 域名 | 白名单未命中，且端口在 `config.rules.ports` 且 `HostRules.matchesAny(config.rules.domains, host)` | 命中：`TunnelClient.open(host, port, connId)` → `TYPE_OPEN` |
| `SMART` | 域名 | 白名单与规则均未命中 | 本机直连（`handleDirectConnect` / `handleDirectPlainHttp`） |
| `SMART` | IPv4 字面量 | **一律直连**（不做域名规则/白名单匹配；`shouldTunnel` 中 `!target.ipv4()` 为 false） | 本机直连 |
| `GLOBAL` | 域名 | 全部（含 `localhost` 等）走隧道；**不应用直连白名单** | `TunnelClient.openGlobal(host, port, connId)` → `TYPE_OPEN_GLOBAL` |
| `GLOBAL` | IPv4 字面量 | `IpRules.isPublicIpv4(IpRules.parseIpv4(host))` 为 true | `TunnelClient.openGlobalIpv4(host, port, connId)` → `TYPE_OPEN_GLOBAL` + `ADDRESS_IPV4` |
| `GLOBAL` | IPv4 字面量 | 私网 / 回环 / 保留地址 | 本机直连 |

要点：

- 智能模式**不再拒绝**未命中域名，而是直连；但会先应用**直连白名单** `DirectBypassDomains`（内置 DSH/模型 API 域名 + `~/.dsh` 配置发现 + `-Dshadowrelay.direct.whitelist`/`SHADOWRELAY_DIRECT_WHITELIST` 等追加）：命中域名（含子域）**优先于服务器规则**直连，即使 `config.rules.domains/ports` 包含它；白名单**不检查端口**，命中后该域名任意端口都直连；只对域名目标生效（IPv4 字面量不参与匹配；智能模式 IPv4 本来就直连）。**全局模式不应用白名单**（`GLOBAL` 分支先返回），公网域名仍 `OPEN_GLOBAL`、私网 IPv4 仍直连。
- 全局模式**只有公网 IPv4** 走服务器，本机/私网 IPv4 直连（避免把 `127.0.0.1`、局域网打印机等送进服务器）。
- 直连的域名由 `connectDirect` 用 `DirectDnsResolver.resolve` 解析真实 IPv4，**不能**用 `InetAddress.getByName` 直接连——Wintun 的 FakeIP DNS 会返回 `198.18.0.0/15`。
- **服务器规则**只由服务器提供，`LocalProxyServer` 自身不持久化规则；**直连白名单**由本机 `DirectBypassDomains` 维护（内置 + 只读 DSH 配置 + 属性/环境变量追加，不来自服务器、不写入 `server.json`/`client.json`）；`LocalProxyServer` 只是规则的执行者。白名单是域名粒度（HTTPS 只暴露 `CONNECT host:port`，无法按 `/v1` 路径判断）；详见 `structure/core/DirectBypassDomains.md`。

## 三、字段与并发模型

| 字段 | 作用 |
| --- | --- |
| `config`（`volatile ClientConfig`） | 已 `validate()` 的配置；`updateRules`/`updateMode` 只替换内存对象，不写盘 |
| `mode`（`volatile Mode`） | 当前分流模式，`updateMode` 后新连接生效 |
| `tunnel`（`TunnelClient`） | 构造时用 `validatedConfig` 与 `token` 创建，一条本地连接打开一条 TLS 隧道（`TunnelClient` 内部每条新 TLS） |
| `directBypass`（`DirectBypassDomains`，final） | 构造时 `DirectBypassDomains.loadDefault()`；仅智能模式 `shouldTunnel` 调用 `matches(host)`（优先于服务器规则）；全局模式不调用；内部 30 秒 TTL 惰性刷新（详见 `DirectBypassDomains.md`） |
| `stats`（`RelayStats`） | 连接开始/结束计数与字节计数（`upCounter()` / `downCounter()` 传给 `FrameRelay` 与 `pump`） |
| `clientSockets` | 所有已接受客户端 socket 的并发集合，`close()` 时统一关闭 |
| `tunneledActive` / `directActive` | 当前正在隧道 / 直连中继的连接数（`AtomicInteger`），`RelayController.tick()` 读取 |
| `pacBody`（volatile） | 当前 PAC 内容；`updateRules` 时重建 |
| `running` / `started` | 接受循环开关与"只能 start 一次"保护 |
| `serverSocket` / `acceptThread` / `boundPort` | 监听与接受线程（`shadowrelay-proxy-accept`，平台 daemon 线程） |
| 常量 | `MAX_HEADER_BYTES = 32 * 1024`、`HEADER_READ_TIMEOUT_MS = 15_000` |

并发模型：

- 每个客户端连接一个虚拟线程（`shadowrelay-local`），直连中继还会再开两个虚拟线程（`pump` 上行/下行）。
- 已建立的连接持有自己那份 `config` 引用做超时与帧长读取；`updateRules` 只替换 `this.config`，所以旧连接不会被中途改参数。
- `updateRules` / `updateRules(List,List)` 是 `synchronized`，避免两个规则更新交错。
- `close()` 不等待进行中的中继线程结束，而是直接关闭所有客户端 socket，阻塞的读写随之抛异常退出。

## 四、构造与启动

```java
public LocalProxyServer(ClientConfig validatedConfig, String token)            // 默认 Mode.SMART
public LocalProxyServer(ClientConfig validatedConfig, String token, Mode mode) // 新入口使用
```

- 构造器调用 `validatedConfig.validate()`，再 `new TunnelClient(config, token)`、`new RelayStats()`、`this.mode = mode == null ? Mode.SMART : mode`、`this.directBypass = DirectBypassDomains.loadDefault()`，记 info 日志 `"智能模式直连白名单：<N> 个域名（DSH 与模型 /v1 API；仅智能模式生效，全局模式不受影响）"`（N = `directBypass.domains().size()`），并用 `PacScript.build(rules.domains, listenHost, listenPort)` 生成 PAC。白名单加载不会中断构造：DSH 配置缺失/不可读/非法 URL 一律在 `DirectBypassDomains` 内部忽略（只保留内置 + 追加项）。
- 令牌为空时 `TunnelClient` 构造器抛 `IllegalArgumentException("尚未配置客户端令牌")`。
- `start()`：`new ServerSocket()` → `setReuseAddress(true)` → `bind(listenHost, listenPort, 128)`；失败抛 `IOException("无法监听本地代理 host:port（端口可能被占用）：…")`；成功后记录实际 `boundPort`（支持 `listenPort=0` 由系统分配）、启动接受线程并返回端口。
- `started` 为 true 时再次 `start()` 抛 `IllegalStateException("本地代理已经启动")`；`close()` 不会重置 `started`，重新连接时由 `RelayController` 新建实例。
- `port()` 返回实际绑定端口；`pacUrl()` 用于日志；`stats()` 返回 `RelayStats`。

## 五、连接处理流程

### 5.1 入口 `handleClient`

1. `setTcpNoDelay(true)`，读请求头超时 `HEADER_READ_TIMEOUT_MS`。
2. `readHeader` 读取到 `\r\n\r\n` 或 `\n\n`，上限 `MAX_HEADER_BYTES`；空请求直接返回。
3. 请求行拆成 `method target version`；格式不合法回 `400 Bad Request`。
4. `GET/HEAD /proxy.pac`（可带 query）→ `servePac`，**不计入连接统计**。
5. `stats.connectionOpened()`；随后 `socket.setSoTimeout(config.timeouts.idleMs)`（空闲超时改用配置的 `idleMs`，默认 300 秒）。
6. `CONNECT` → `handleConnect`；其它 → `handlePlainHttp`。
7. `finally`：`stats.connectionClosed(established)`（成功建立并完成中继记 `succeeded`，否则 `failed`）、移除并关闭 socket。

### 5.2 `CONNECT` 流程

1. `parseAuthority(target)`：只接受 `host:port`；`[` 开头报"当前版本只支持域名目标，暂不支持 IPv6 字面量"；`host` 含冒号或端口非法（1–65535）报 400；IPv4 字面量用 `IpRules` 归一化为 `Authority(ip, port, true)`；域名用 `HostRules.normalizeDomain`。
2. `shouldTunnel` → 隧道或直连（见第二节；智能模式先查 `directBypass` 直连白名单，再查服务器规则）。
3. 隧道：`connId = tunnel.newConnectionId()`；`openTunnel` 选 `open`/`openIpv4`/`openGlobal`/`openGlobalIpv4`；成功先回 `HTTP/1.1 200 Connection Established`（带 `Proxy-Agent: ShadowRelay`、`Cache-Control: no-store`），`tunneledActive++`，然后 `FrameRelay.relay(client, session.socket(), session.framesIn(), session.framesOut(), config.limits.frameBytes, "proxy-"+id, stats.upCounter(), stats.downCounter())`；`finally` 里 `tunneledActive--` 并关闭会话。
4. 隧道打开失败：`httpCode(IOException)` 映射 HTTP 状态后 `sendHttpError`：
   - `TunnelOpenException` 的 `RelayStatus` 为 `CONNECT_TIMEOUT` / `DNS_FAILED` → `504 Gateway Timeout`；
   - `SERVER_BUSY` → `503 Service Unavailable`；
   - `FORBIDDEN_TARGET` → `403 Forbidden`；
   - 其它（含 `AUTH_FAILED`、`BAD_REQUEST`、`CONNECT_FAILED`、网络错误）→ `502 Bad Gateway`。
5. 直连：`handleDirectConnect` → `connectDirect` → 成功回 200 → `directActive++` → `relayDirect`（失败 502）。直连失败不会回退成隧道，也不重试其它地址。

### 5.3 明文 HTTP（非 CONNECT）

`parsePlainRequest`：

- 只接受 `http://` 开头（其它 scheme 报错"只支持 http:// 明文代理请求，HTTPS 请使用 CONNECT"）；
- 拒绝带 `userinfo` 的 URI；host 归一化；默认端口 80；端口非法直接拒绝；
- 重新构造 origin-form（`/path?query`）请求行；**剔除** `Proxy-Connection`、`Proxy-Authorization`、`Connection`、`Keep-Alive` 头，统一追加 `Connection: close`；
- 判定与 CONNECT 共用 `shouldTunnel`；走隧道时先 `FrameIO.writeData(session.framesOut(), forwardBytes, 0, len)` 发请求头，再 `FrameRelay.relay`；直连时把 `forwardBytes` 写给上游再 `relayDirect(client, upstream, "direct-http")`。

`relayDirect`：两个虚拟线程把上游→客户端、客户端→上游双向拷贝（32 KiB 缓冲），`pump` 到 EOF 后对目标 `shutdownOutput()`；任一侧失败即 `abort` 同时关闭两侧 socket；用 `CountDownLatch(2)` 等待完成。

### 5.4 直连 DNS（关键实现）

`connectDirect(Authority target)`：

- IPv4：`new InetAddress.getByAddress(IpRules.toBytes(IpRules.parseIpv4(target.host())))`，不触发系统 DNS；
- 域名：先 `DirectDnsResolver.resolve(target.host(), config.timeouts.connectMs)`；
  - 失败时才退回 `InetAddress.getByName(target.host())`，**并且**若返回 `isFakeIpv4`（`198.18.0.0/15`）则抛原先的 DNS 失败错误，绝不连接假地址；
- `socket.setTcpNoDelay(true)`、`connect(address, connectMs)`、`setSoTimeout(idleMs)`；失败关闭 socket 后抛出。

### 5.5 PAC 兼容

- `isPacRequest` 只认 `GET/HEAD /proxy.pac`（忽略 `?query`）；
- `servePac` 返回 `200 OK`、`Content-Type: application/x-ns-proxy-autoconfig`、`Cache-Control: no-store, no-cache, must-revalidate`、`Connection: close`，HEAD 不写 body；
- `updateRules` 会重建 `pacBody`，所以旧浏览器方式也会跟随服务器规则更新。

## 六、热更新与关闭

```java
public synchronized void updateRules(ClientConfig updated)              // 旧路径：整体配置热更新（并重建 PAC）
public synchronized void updateRules(List<String> domains, List<Integer> ports) // 服务器权威快照热更新
public void updateMode(Mode next)
```

- `updateRules(ClientConfig)`：要求已启动；`validate()`；监听地址/端口不可变更（否则 `IllegalArgumentException("运行期间不能修改本地代理监听地址或端口，请断开后修改")`）；重建 PAC；替换 `config`。
- `updateRules(List,List)`（供 `RelayController.applyRules` 调用）：要求已启动；用 `JsonSupport.mapper().convertValue(config, ClientConfig.class)` 复制一份配置 → 替换 `rules.domains` / `rules.ports` → `candidate.validate()` → 重建 PAC → 替换 `config`。不改变端口、模式与已有连接；**不改变直连白名单 `directBypass`**（服务器规则增删不会让白名单域名改走隧道，也不会给白名单增删项）。
- `updateMode(Mode next)`：只替换 `mode`（null → SMART），不重启任何东西；`RelayController.setMode` 的引擎重启与这里的模式切换配合使用。`DirectBypassDomains` 不重建：切到 `GLOBAL` 后 `shouldTunnel` 在全局分支直接返回、白名单不再生效；切回 `SMART` 后白名单立即恢复生效。
- `close()`：`running=false` → 关 `serverSocket` → 关闭 `clientSockets` 中全部 socket 并清空 → join 接受线程最多 1.5 秒。被关闭的客户端连接会从 `pump`/`FrameRelay` 抛出异常并进入 `finally` 清理。

## 七、错误处理

| 场景 | 行为 |
| --- | --- |
| 请求格式错误 / 目标非法 / IPv6 字面量 / 非法端口 | 回 `400 Bad Request` 文本（正文前缀 `ShadowRelay: `），不建立中继 |
| 隧道打开失败 | 按 `httpCode` 回 403/503/504/502，并记 warn 日志；不计入 tunneledActive |
| 直连失败 | 回 `502 Bad Gateway`；关闭上游 socket |
| 读请求头超时 / 空闲超时 | `SocketTimeoutException`，记 debug 日志，finally 关闭连接 |
| 客户端断开 | `SocketException`，debug 日志 |
| 非连接级内部异常 | 读循环外 `RuntimeException` 记 warn，连接关闭 |
| `updateRules` 时未启动 | `IllegalStateException("本地代理尚未启动")` |
| `updateRules` 校验失败 | `IllegalArgumentException`，旧 `config` 与 PAC 不被替换 |
| PAC 请求 | 不调用 `connectionOpened()`，不计入连接统计 |

## 八、计数与统计（RelayController 依赖的语义）

- `stats.connectionOpened()` 在解析完请求行、排除 PAC 之后调用；`stats.connectionClosed(established)` 在连接结束时调用，`established` 为 `handleConnect`/`handlePlainHttp` 的返回值（直连/隧道中继建立并返回 true 才算成功）。
- `stats.upCounter()` / `stats.downCounter()` 由 `FrameRelay.relay`（隧道）或 `pump`（直连）累加字节，是"本地代理视角的原始 TCP 字节"——**直连流量也计入**，所以 `RelayController` 的 `speedUpBps/speedDownBps` 是 Wintun 接管后的总上/下行速率，而不是仅隧道流量。
- `tunneledActive()` / `directActive()` 只统计正在中继的连接数；`RelayController.tick()` 把前者/后者直接写进 `tunneledConnections` / `directConnections`，`activeConnections` 取 `stats.snapshot().active()`（两者之和的近似）。
- `RelayStats.Snapshot`：`active, total, succeeded, failed, bytesUp, bytesDown`；`RelayController` 用相邻两次 `bytesUp/bytesDown` 差分除以实际经过秒数得到速率。

## 九、调用关系

- **`RelayController.connect()`**：用服务器返回的规则快照构造 `attemptConfig`（副本）→ `new LocalProxyServer(attemptConfig, token, Mode.parse(mode()))` → `start()` 得到实际端口 → 把端口交给 `new WindowsTunEngine(engineDir, runtimeDir, proxyPort)`。第一次绑定 `config.proxy.listenPort`（默认 17890）失败时，第二次改用 `RelayController.freeLoopbackPort()` 的随机空闲端口（不写回 `client.json`）。
- **`RelayController.applyRules` / `onControlEvent` / `addRule` / `removeRule`**：调用 `updateRules(List,List)` 把服务器规则热更新到运行中的代理（未连接时 `localProxy == null`，只更新控制器内存）。
- **`RelayController.setMode`**：先 `engine.restart(next)`，再 `localProxy.updateMode(next)`；失败回滚 `engine.restart(previous)` + `updateMode(previous)`。
- **`RelayController.tick`**：每秒读 `stats().snapshot()`、`tunneledActive()`、`directActive()`。
- **`RelayController.disconnect` / `close`**：`currentProxy.close()` 并置空。
- **`TunnelClient`**：`open` / `openGlobal` / `openIpv4` / `openGlobalIpv4` 与 `TunnelSession`（见 `structure/core/TunnelClient.md`）。
- **旧路径 `ClientApp`**：仍可 `new LocalProxyServer(config, token)` 使用 SMART 模式 + PAC；新入口不写系统代理。

## 十、本次修改与旧行为差异（重要）

1. **智能模式未命中不再拒绝**：旧版浏览器代理对不计入白名单的 `CONNECT` 返回 `403`；新版改为本机直连（`ProxyIntegrationTest.pacIsServedAndUnlistedTargetGoesDirect` 验证 `CONNECT localhost:<port>` 直连 200）。
2. **新增全局模式**：`shouldTunnel` 对公网目标一律 true，`openTunnel` 走 `OPEN_GLOBAL`（`TunnelClient.openGlobal/openGlobalIpv4`）。
3. **新增 IPv4 目标处理**：解析 `CONNECT` 的 IPv4 字面量并区分公网/私网；智能模式 IPv4 直连、全局模式公网 IPv4 走服务器。
4. **新增服务器规则热更新重载** `updateRules(List,List)`；旧 `updateRules(ClientConfig)` 保留。
5. **直连 DNS 改为 `DirectDnsResolver`**：规避 FakeIP（见 `structure/core/DirectDnsResolver.md`）。
6. **新增 `updateMode`** 与连接计数访问器。
7. **统计口径变化**：直连字节也计入 `RelayStats`，`RelayController` 的速率是接管总流量。
8. **新增智能模式直连白名单（2026-12-27）**：`DirectBypassDomains` 命中的域名（内置 DSH/模型 API 域名，或 DSH 配置/环境变量/系统属性发现的域名）在智能模式**优先于服务器规则**直连（`shouldTunnel` 在全局分支之后、`isAllowed` 之前返回 false）；全局模式不受影响；IPv4 字面量不参与白名单；HTTPS 只暴露 CONNECT 域名，无法按 URL 路径判断，故白名单是域名粒度（含子域、任意端口）。

## 十一、注意点与常见坑

- **不要让 Java 直连目标走系统解析**：FakeIP 生效时 `InetAddress.getByName` 返回 `198.18.x.x`，直连必然失败；`connectDirect` 已经优先用 `DirectDnsResolver` 并对回退结果做假地址检测，修改这段要保留两个保护。
- **`CONNECT` 端口校验在隧道前**：避免把非法端口送进 TLS 隧道；但 `AUTH_FAILED`/`BAD_REQUEST` 等隧道拒绝在代理侧都会表现为 502，这是 `httpCode` 的现有映射。
- **IPv4 字面量与域名端口解析**：`parseAuthority` 用 `lastIndexOf(':')`，IPv6 直接拒绝（错误文案"当前版本只支持域名目标"）；不要在不改 `[` 判断的情况下引入 IPv6。
- **明文 HTTP 的请求体**：当前明文转发不处理 `Content-Length` 请求体分帧——请求头发出后由 `FrameRelay`/`pump` 继续中继后续字节，所以带 body 的明文 POST 也能按流式透传；但代理侧只解析了首个请求头，**同一连接上的第二个 HTTP 请求会被当作原始字节中继**（`Connection: close` 已强制上游关闭，通常每连接一个请求）。
- **修改已建立连接的监听参数**：`updateRules(ClientConfig)` 明确拒绝改 `listenHost`/`listenPort`，运行期只能通过 `RelayController` 重连换端口。
- **`close()` 可能中断正在进行的连接** 且 `started` 不复位；不要在 `close()` 后复用同一个对象 `start()`。
- **PAC 保持兼容但新入口不再用**：`RelayController` 启动时只清理旧系统代理残留，不调用 `WindowsSystemProxy` 写入 PAC；`/proxy.pac` 端点供旧浏览器路径或测试使用。
- **智能模式直连白名单的优先级与粒度（2026-12-27）**：`directBypass.matches(host)` 在 `shouldTunnel` 中位于全局分支之后、服务器规则之前，且不检查端口；命中域名在智能模式即使被服务器规则/端口白名单包含也直连；全局模式不调用白名单（`GLOBAL` 分支先返回）。不要把它改成“按 `/v1` 路径判断”（HTTPS 只暴露 `CONNECT host:port`，路径不可见）；不要把它加到服务端规则/协议/PAC/`sing-box` 配置或 UI；`updateRules` 与白名单互不影响。属性/环境变量只在构造时读一次，DSH 文件最多 30 秒后（下次 `matches()`/`domains()` 调用）刷新；详见 `structure/core/DirectBypassDomains.md`。

## 十二、测试覆盖

- `structure/core/ProxyIntegrationTest.md`（6 个用例）：PAC 与未命中直连、隧道大数据/半关闭、明文 HTTP 头清洗、并发连接隔离与 `succeeded` 计数、拒绝坏令牌/坏指纹、服务端白名单不可绕过。
- `structure/core/DirectBypassDomainsTest.md`（3 个用例）：内置域名/子域/IP 拒绝与大小写尾点、DSH `/v1` 配置发现、`-Dshadowrelay.direct.whitelist` 显式追加（URL/大小写/IP 拒绝）。
- `structure/core/DirectBypassRoutingTest.md`（1 个用例）：反射调用 `shouldTunnel`，验证智能模式白名单优先于服务器规则、全局模式不生效、私网 IPv4 直连不变。
- 全局模式与 `OPEN_GLOBAL` 的服务端行为见 `structure/server/ControlApiIntegrationTest.md`；本类全局分支的高层受控 Wintun 联调结果见 `structure/README.md`。
- 2026-12-27 11:00–11:01 实测：`shadowrelay-core` 合计 18 个测试（`CoreBasicsTest` 7 + `ProxyIntegrationTest` 6 + `RuleSyncIntegrationTest` 1 + `DirectBypassDomainsTest` 3 + `DirectBypassRoutingTest` 1）全部通过，无 skipped；全局行为已通过 `ControlApiIntegrationTest`/真机联调与上述路由单测覆盖。
