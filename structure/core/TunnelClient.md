# TunnelClient.java（客户端 TLS 隧道：OPEN / OPEN_GLOBAL / PING / RULE_SYNC）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/tunnel/TunnelClient.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.tunnel`）
- 本次改动：新增 `openGlobal` / `openGlobalIpv4`（发送 `TYPE_OPEN_GLOBAL`），构造函数按 `wintun` 新语义保留原字段；TLS 拨号改走 `TlsSupport.dial`（服务器域名的直连 DNS 绕开 FakeIP）；其余旧方法（`probe`、`syncRules`、`open`、`openIpv4`）保持兼容。

## 一、职责

`TunnelClient` 是 **每条被代理 TCP 连接各自建立一条 TLS 连接** 的客户端实现：

1. `open*`：发送 `OPEN`（1）或 `OPEN_GLOBAL`（13）+ `ControlPayloads.OpenRequest`，读 `OPEN_RESULT`（2）；成功后把已握手的 `SSLSocket` 与帧流包装成 `TunnelSession` 交给 `LocalProxyServer` 用 `FrameRelay.relay` 双向中继。
2. `probe()`：旧版节点探活（TLS + `PING(6)`/`PONG(7)` 往返计时），新入口的延迟改由 `ControlClient.ping()` 取得，但方法保留并被 `ProxyIntegrationTest` 使用。
3. `syncRules(...)`：旧版 `RULE_SYNC(8)`/`RULE_SYNC_RESULT(9)` 整表同步，仍可调用；服务端保留兼容（见 `structure/core/RelayServer.md` 4.5）。
4. `newConnectionId()`：生成非零随机 `long` 作为后续所有 `OPEN` 帧的 `connId`。

它不负责分流决策（由 `LocalProxyServer.shouldTunnel` 决定调 `open`/`openGlobal`），也不负责重试或连接池——每个 `open*` 调用只尝试一次。

## 二、字段与构造

| 字段 | 来源 | 用途 |
| --- | --- | --- |
| `host` / `port` | `config.server.host` / `config.server.port` | 服务器地址 |
| `pin` | `config.server.tlsCertSha256` | 证书 SHA-256 固定指纹 |
| `connectMs` | `config.timeouts.connectMs` | 连接、OPEN 握手、RULE_SYNC/PING 的超时 |
| `idleMs` | `config.timeouts.idleMs` | OPEN 成功后数据阶段的 socket 读超时 |
| `frameBytes` | `config.limits.frameBytes` | `FrameIO.read(in, frameBytes)` 的数据帧上限（控制帧按协议上限读取） |
| `token` | 构造参数（trim） | 客户端令牌；为空抛 `IllegalArgumentException("尚未配置客户端令牌")` |
| `random` | `SecureRandom` | 生成 `connId` / `requestId` / PING nonce |

构造函数：`public TunnelClient(ClientConfig config, String token)`。配置在构造前应已 `validate()`（`LocalProxyServer` 构造器会校验）。

## 三、方法详解

### 3.1 `newConnectionId()`

```java
long id;
do { id = random.nextLong(); } while (id == 0);
return id;
```

非零随机 `long`；`LocalProxyServer` 用 `Long.toUnsignedString(connId, 16)` 作为日志里的连接编号。

### 3.2 `open` / `openIpv4` / `openGlobal` / `openGlobalIpv4`

```java
public TunnelSession open(String targetHost, int targetPort, long connId)
public TunnelSession openIpv4(String ipv4, int targetPort, long connId)
public TunnelSession openGlobal(String targetHost, int targetPort, long connId)
public TunnelSession openGlobalIpv4(String ipv4, int targetPort, long connId)
```

| 方法 | 帧类型 | `addressType` | 目标归一化 | 服务端白名单 |
| --- | --- | --- | --- | --- |
| `open` | `TYPE_OPEN`（1） | `ADDRESS_DOMAIN` | `HostRules.normalizeDomain(targetHost)` | 检查域名后缀 + 端口 |
| `openIpv4` | `TYPE_OPEN`（1） | `ADDRESS_IPV4` | `IpRules.normalizeIpv4Target(ipv4)` | 检查 IP/CIDR + 端口 |
| `openGlobal` | `TYPE_OPEN_GLOBAL`（13） | `ADDRESS_DOMAIN` | `HostRules.normalizeDomain` | **跳过**白名单（仍做地址合法性/公网/SSRF 校验） |
| `openGlobalIpv4` | `TYPE_OPEN_GLOBAL`（13） | `ADDRESS_IPV4` | `IpRules.normalizeIpv4Target` | **跳过**白名单，但非公网 IPv4 会被服务端直接拒绝 |

四者共用私有 `openAddress(requestType, addressType, normalizedTarget, targetPort, connId)`：

1. `dial()` 建立 TLS 1.3 并完成握手；
2. `socket.setSoTimeout(connectMs)`；
3. 写 `TYPE_OPEN` / `TYPE_OPEN_GLOBAL` 帧，负载 `ControlPayloads.OpenRequest(connId, targetPort, addressType, normalizedTarget, token)`；
4. `FrameIO.read(in, frameBytes)` 要求下一帧必须是 `TYPE_OPEN_RESULT`，否则 `ProtocolException("服务器返回了意外的帧类型: …")`；
5. 解码 `ControlPayloads.OpenResult`：`connId` 必须匹配（否则 `ProtocolException("服务器返回的连接编号不匹配")`）；
6. `status != RelayStatus.OK` → 抛 `TunnelOpenException(status, message)`（message 为空时用 `status.message()`）；
7. 成功：`socket.setSoTimeout(idleMs)`，返回 `new TunnelSession(socket, in, out, connId, normalizedTarget, targetPort)`；
8. 任何异常都关闭本次 socket；`RuntimeException` 包装成 `IOException("打开隧道失败: …")`；`IOException` 经 `protocolFailure` 保留 `TunnelOpenException`/`ProtocolException`，超时转"等待香港服务器响应超时"。

`openIpv4` 目前只在 `LocalProxyServer` 智能模式 IPv4 分支中保留，而智能模式 IPv4 实际走直连（见 `LocalProxyServer` 文档）；`openGlobalIpv4` 在全局模式公网 IPv4 时使用。

### 3.3 `probe()`

TLS 握手 → 发送 `TYPE_PING(6)`（`PingRequest(nonce, token)`）→ 等待 `TYPE_PONG(7)` → 校验 `nonce` 与 `RelayStatus.OK` → 用 `System.nanoTime()` 计算毫秒 RTT（`Math.round` 四舍五入到毫秒、非负）。失败抛 `TunnelOpenException`/`ProtocolException`/`IOException`。**新架构不用它做延迟显示**（用 `ControlClient.ping()`），仅旧路径或测试使用。

### 3.4 `syncRules(List<String> domains, List<String> ipv4Cidrs, List<Integer> ports)`

发送 `TYPE_RULE_SYNC(8)`（`ControlPayloads.RuleSyncRequest(requestId, token, domains, ipv4Cidrs, ports)`）→ 要求收到 `TYPE_RULE_SYNC_RESULT(9)` → 校验 `requestId` → `status != OK` 抛 `TunnelOpenException` → 成功返回 `result.message()`。整表替换、一次性连接；新客户端通过 `ControlClient` 的 `rules.add`/`rules.remove` 操作，不再走此方法，但服务端保留兼容。

### 3.5 `dial()` 与 `protocolFailure(IOException)`

- `dial()`：调用 `TlsSupport.dial(host, port, pin, connectMs)`，再 `setSoTimeout(connectMs)`；失败时沿 cause 链取根因，`SocketTimeoutException` → `IOException("连接香港服务器超时（host:port）")`，否则 `IOException("无法与香港服务器建立安全连接：…")`。
- `protocolFailure`：`TunnelOpenException`、`ProtocolException` 原样抛出；`SocketTimeoutException` → `IOException("等待香港服务器响应超时")`；其它用消息包装为 `IOException`（空白消息用"隧道通信失败"）。

## 四、`TunnelSession`

```java
public static final class TunnelSession implements AutoCloseable {
    SSLSocket socket(); DataInputStream framesIn(); DataOutputStream framesOut();
    long connId(); String targetHost(); int targetPort();
    public void close(); // 关闭 SSLSocket
}
```

- 构造器包私有，仅 `TunnelClient.openAddress` 创建；返回时 TLS 已握手、`OPEN_RESULT(OK)` 已读取、`SoTimeout` 已设为 `idleMs`。
- `LocalProxyServer` 把它交给 `FrameRelay.relay(clientSocket, session.socket(), session.framesIn(), session.framesOut(), config.limits.frameBytes, "proxy-"+id, stats.upCounter(), stats.downCounter())`，并在 `finally` 里 `session.close()`。
- 帧层数据格式：客户端→服务器 `TYPE_DATA(3)`、`TYPE_FIN(4)`、`TYPE_RST(5)`；服务器→客户端同理；帧长上限为 `limits.frameBytes`（客户端和服务端都必须一致不超过 65535，由 `FrameIO` 校验）。

## 五、错误处理

| 场景 | 异常 / 行为 |
| --- | --- |
| 令牌为空 | 构造时 `IllegalArgumentException("尚未配置客户端令牌")` |
| TLS 指纹不匹配 | `TlsSupport.dial` 抛 `IOException`（消息含"服务器证书指纹不匹配"），`dial()` 包装为"无法与香港服务器建立安全连接：…"；`ProxyIntegrationTest` 断言消息含"安全连接"或"指纹" |
| 目标未授权 / 全局未开启 / 私网 IPv4 | 服务端回 `OPEN_RESULT(status)` → `TunnelOpenException(status, message)`；`LocalProxyServer.httpCode` 把 `FORBIDDEN_TARGET` 映射 403，其余映射 502 |
| 连接超时 / 握手超时 | `connectMs` 超时；`probe`/`open` 等待响应超时 → "等待香港服务器响应超时" |
| 返回帧类型或 connId 不匹配 | `ProtocolException` |
| 中继阶段超时 | `FrameRelay` 抛 `IOException`，`LocalProxyServer` 记 debug 并关闭会话 |
| 写/读中途断开 | `IOException`，socket 被关闭 |

## 六、调用关系

- **`LocalProxyServer`**（新入口）：`openTunnel` 根据 `mode` 与 `target.ipv4()` 调用 `open`/`openIpv4`/`openGlobal`/`openGlobalIpv4`；`newConnectionId()`；`TunnelSession` 与 `FrameRelay`。
- **服务端 `RelayServer`**：`handleConnection` 按首帧类型 1/13 进入 `handleOpen(false/true)`，回复 `TYPE_OPEN_RESULT`，随后 `FrameRelay` 中继；`syncRules` 对应 `handleRuleSync`，`probe` 对应 `handlePing`。
- **旧 `ClientApp`**：使用 `probe`、`syncRules`、`open`/`openIpv4`（旧透明 IP 路径）；新入口 `RelayController` 不直接调用 `TunnelClient`，而是通过 `LocalProxyServer` 间接使用。
- **测试**：`ProxyIntegrationTest` 直接构造 `TunnelClient` 验证 `probe`、白名单拒绝与代理隧道；`ControlApiIntegrationTest` 在服务端侧直接写 OPEN/OPEN_GLOBAL 帧测试服务端行为。

## 七、注意点

- **每次 OPEN 都新建 TLS 连接**，不复用连接；因此 `TunnelClient` 的 `framesIn/framesOut` 只属于一个 `TunnelSession`。控制面持久连接是另一个类 `ControlClient`，不要混淆。
- **`TunnelClient` 不刷新 DNS 缓存**：`TlsSupport.dial` 每次对服务器域名调用 `DirectDnsResolver`（其内部有 60 秒缓存）；服务器地址变更需要重建 `TunnelClient`（`RelayController` 更新连接后下一次 `connect()` 会新建 `LocalProxyServer`）。
- **`syncRules` 与全局模式无关**：它是旧版"客户端推整表白名单"的控制路径；新客户端不应再调用它，否则会把服务器规则整体替换（服务端仍会接受并广播）。
- **OPEN_GLOBAL 的 `target` 与白名单**：`openGlobal` 不做域名白名单检查，但服务端仍会执行 `TargetPolicy` 公网校验与 `PublicUpstreamConnector` 的公网 DNS 校验；`openGlobalIpv4` 对私网 IPv4 会得到 `BAD_REQUEST`。
- **`frameBytes` 读取限制**：`FrameIO.read` 对 `TYPE_DATA` 使用 `clamp(frameBytes, …)`；控制帧（OPEN_RESULT 等）固定 2 KiB 上限；API 帧固定 32 KiB（详见 `structure/protocol/FrameIO.md`）。

## 八、与其他模块的契约

- 与 `ControlPayloads`：`OpenRequest`、`OpenResult`、`PingRequest`、`Pong`、`RuleSyncRequest`、`RuleSyncResult` 的线格式是既有协议，本类不改字段；`TYPE_OPEN_GLOBAL` 复用 `OpenRequest`/`OpenResult`。
- 与 `TlsSupport`：服务器身份只靠证书 SHA-256 指纹，不校验证书链与主机名；`TlsSupport.dial` 负责对服务器域名绕开 FakeIP 解析。
- 与 `FrameRelay`：`TunnelSession` 必须处于已握手且已读取 `OPEN_RESULT` 的状态，`FrameRelay` 只处理后续 `DATA/FIN/RST` 帧。
