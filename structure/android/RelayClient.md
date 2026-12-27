# RelayClient.java（Android 协议 v1 客户端：TLS 固定指纹、PING、RULE_SYNC、OPEN、帧隧道）

- 路径：`android/app/src/main/java/org/shadowrelay/android/RelayClient.java`
- 所属包：`org.shadowrelay.android`
- 角色：Android 原生实现的服务端协议 v1 客户端（独立于桌面 `shadowrelay-core`，不使用 `TunnelClient`/`ControlClient`）。**旧协议子集**：只实现 `OPEN(1)`、`OPEN_RESULT(2)`、`DATA(3)`、`FIN(4)`、`RST(5)`、`PING(6)`、`PONG(7)`、`RULE_SYNC(8)`、`RULE_SYNC_RESULT(9)`；**不实现** `TYPE_API_*(10/11/12)`、`TYPE_OPEN_GLOBAL(13)`、控制会话与 `rules.changed` 事件。

## 一、常量

| 常量 | 值 | 说明 |
| --- | --- | --- |
| `VERSION` | `1` | 帧版本 |
| `TYPE_OPEN` / `TYPE_OPEN_RESULT` | 1 / 2 | 打开隧道 / 结果 |
| `TYPE_DATA` / `TYPE_FIN` / `TYPE_RST` | 3 / 4 / 5 | 数据 / 半关闭 / 重置 |
| `TYPE_PING` / `TYPE_PONG` | 6 / 7 | 探活 / 应答 |
| `TYPE_RULE_SYNC` / `TYPE_RULE_SYNC_RESULT` | 8 / 9 | 白名单整表同步 / 结果 |
| `ADDRESS_DOMAIN` | 1 | OPEN 地址类型（只发域名；IPv4 类型 2 未实现） |
| `CONNECT_TIMEOUT_MS` | 10000 | 连接/握手/等待响应超时（`socket.setSoTimeout`） |
| `TUNNEL_IDLE_MS` | 300000 | OPEN 成功后数据阶段读超时 |

异常与内部类：`RelayException extends IOException`（字段 `int status`；消息为空时回退 `"服务器返回错误码 " + status`）；`Frame(type, payload)`；`Tunnel implements Remote`（见 `structure/android/Remote.md`）；`PinnedTrust implements X509TrustManager`。

## 二、TLS：`connectTls(RelayConfig config)` 与 `PinnedTrust`

- `SSLContext.getInstance("TLS")`，`init(null, {new PinnedTrust(config.tlsCertSha256)}, new SecureRandom())`；创建 `SSLSocket`；`setSoTimeout(CONNECT_TIMEOUT_MS)`；`setEnabledProtocols(new String[]{"TLSv1.3"})`；`socket.connect(new InetSocketAddress(config.serverHost, config.serverPort), CONNECT_TIMEOUT_MS)`；`startHandshake()`。
- 失败：`IOException` 原样抛；其它异常包装 `IOException("TLS 1.3 初始化失败：" + message)`。
- `PinnedTrust.checkServerTrusted`：`chain[0].checkValidity()`；`MessageDigest("SHA-256").digest(chain[0].getEncoded())` 转小写 hex；用 `MessageDigest.isEqual` 与 `fingerprint.toLowerCase()` 的 ASCII 字节比较；不等抛 `CertificateException("服务器证书指纹不匹配")`；chain 空抛“服务器没有提供证书”；其它异常包装“证书校验失败：…”。
- `checkClientTrusted` 直接抛 `CertificateException("客户端不校验服务端信任链以外的证书")`；`getAcceptedIssuers()` 返回空数组。
- **不校验证书链/主机名**，只校验有效期 + 指纹；服务端自签证书模型。
- 服务器地址由系统 DNS 解析（`new InetSocketAddress(host, port)`）；Android 没有桌面 Wintun 的 FakeIP 环境，不需要 `DirectDnsResolver`。

## 三、方法与线格式

### 1. `ping(RelayConfig config)` → `int`（毫秒 RTT）

TLS 连接 → 负载 `nonce(long) + writeString(token)` → 发 `TYPE_PING` → 读下一帧要求 `TYPE_PONG`（否则 `"探活响应类型错误：N"`；读不到 `"服务器在探活时关闭了连接"`）→ 解析 `echoed(long) + status(u16)` → `echoed != nonce` 抛“探活 nonce 不匹配”；`status != 0` → `RelayException(status, status==2 ? "认证失败：令牌无效" : "服务器返回状态 " + status)`；返回 `max(0, (nanoTime 差)/1_000_000)`。状态码 2 对应 `AUTH_FAILED`；其它状态只给出数字（如 `FORBIDDEN_TARGET` 等状态码不特别映射）。

### 2. `syncRules(RelayConfig config)` → `String`（服务器返回 message）

负载：`requestId(long) + writeString(token) + u16 domains.size() + 每个 domain writeString + u16 0（ipv4Cidrs 数固定 0） + u16 ports.size() + 每个 port u16`；负载 > 32768 → `IOException("规则同步负载过大（N 字节）")`。TLS 连接 → 发 `TYPE_RULE_SYNC` → 要求 `TYPE_RULE_SYNC_RESULT`（否则“服务器未返回 RULE_SYNC_RESULT”）→ 解析 `echoed(long) + status(u16) + readString(message)`；`echoed != requestId` → “规则同步响应 ID 不匹配”；`status != 0` → `RelayException(status, message)`；成功返回 `message`。

- 服务端 0.3.0 对 `RULE_SYNC` 的兼容语义：与现有规则集合相等则幂等成功不写盘不广播；有变化则递增 `rulesVersion/configVersion`、热替换、原子持久化、向所有控制会话广播 `rules.changed`。**Android 使用整表覆盖，会覆盖服务器当前规则**（见 `structure/android/README.md`）。
- 每次 `syncRules` 都新建 TLS 连接（一次性），不与 `openTunnel` 复用。

### 3. `openTunnel(RelayConfig config, String host, int port)` → `Tunnel`

- 生成非零随机 `connId`；`connectTls`；负载 `connId(long) + port(u16) + ADDRESS_DOMAIN(1 字节) + writeString(host) + writeString(token)`；发 `TYPE_OPEN`；要求 `TYPE_OPEN_RESULT`（否则“服务器未返回 OPEN_RESULT”）；解析 `echoed(long) + status(u16) + readString(message)`；`echoed != connId` → “OPEN 响应连接 ID 不匹配”；`status != 0` → `RelayException(status, message)`；成功 `socket.setSoTimeout(TUNNEL_IDLE_MS)` 并返回 `new Tunnel(socket, in, out)`；异常关闭 socket 后抛出。
- 只发送 `ADDRESS_DOMAIN`（域名）；不实现 IPv4 字的 `ADDRESS_IPV4`（服务端 `OPEN` 的 IPv4/CIDR 分支 Android 不触发）。`host` 来自 `LocalProxy.parseAuthority`（已转小写、去尾点），端口 1–65535。
- 与桌面 `TunnelClient.open` 的负载字段顺序一致（`ControlPayloads.OpenRequest`：`connId long, port u16, addressType byte, address string, token string`）。

### 4. `Tunnel`（`Remote` 实现）

- 字段：`socket`、`in`、`out`、`pending`（`ByteArrayOutputStream`，缓存在一帧 DATA 中未读完的字节）。
- `read(buffer, offset, max)`：
  - `pending` 为空时循环 `readFrame(in)`：返回 null → `-1`；`TYPE_DATA`：空负载跳过、否则 `pending = frame.payload`；`TYPE_FIN` → 返回 `-1`；`TYPE_RST` → 抛 `IOException(负载 UTF-8 或 "服务器重置了隧道")`；其它帧 → `IOException("数据阶段收到意外帧类型 N")`。
  - 从 `pending` 取 `min(max, data.length)` 字节写入调用方 buffer；有剩余则重建 `pending`；否则置 null；返回 `n`。
- `write(buffer, offset, length)`：`length <= 0` 返回；`chunk = min(length, 32*1024)`；拷贝 `chunk` 字节为一个 `TYPE_DATA` 帧写出发送并 flush。**只发一帧/前 32 KiB**（调用方 `LocalProxy.relay` 用 16 KiB 缓冲，因此不会截断；复用/修改时注意）。
- `shutdownOutput()`：写空负载 `TYPE_FIN`。
- `close()`：`socket.close()`（IOException 忽略）。

### 5. 帧编解码与辅助

- `writeFrame(out, type, payload)`：`payload.length > 65535` → `IOException("帧过大")`；头 4 字节 `{VERSION, type, len>>>8, len}`（大端）；写 payload（非空时）并 `flush()`。**不做控制帧/数据帧长度上限区分**（desktop `FrameIO` 的 2048/32768 规则未在 Android 复刻；读取侧不校验最大长度，只按 u16 读）。
- `readFrame(in)`：读首字节（-1 → 返回 null）；读 3 字节；校验 `version == 1`（否则 `IOException("不支持的协议版本 N")`）；`type`、`length = (b1<<8)|b2`；分配并完整读 payload；返回 `Frame`。
- `writeString`：UTF-8 字节，>65535 抛 `IOException("字符串过长")`；写 u16 长度 + 字节。`readString`：读 u16 长度 + UTF-8。
- `randomNonzeroLong()`：`SecureRandom` 生成非零 long（connId / requestId / ping nonce）。

## 四、调用关系

- **`ShadowVpnService.bootstrap()`**：`RelayClient.ping(cfg)` 验证节点（TLS 指纹 + 令牌 + 延迟）→ `RelayClient.syncRules(cfg)` 整表同步（连接启动时也会同步一次）→ `app.startProxy()`。
- **`RelayApp.testNodeAsync()`**：`RelayClient.ping(config)` 写 `lastLatency`。
- **`RelayApp.applyRules()`**：`vpnRunning` 时 `RelayClient.syncRules(candidate)`。
- **`LocalProxy.handle()`**：命中规则时 `RelayClient.openTunnel(cfg, host, port)` 得到 `Tunnel`（`Remote`）交给 `relay`。
- **`Remote`**：`Tunnel` 实现该接口，供 `LocalProxy.relay` 使用。
- 无独立 JUnit 测试；README 记录了与桌面 `ControlPayloads.java`/`Protocol.java` 的逐字段核对；真机端到端未验收。

## 五、注意点与已知限制

1. **不实现控制 API / OPEN_GLOBAL**：`TYPE_API_*`、`TYPE_OPEN_GLOBAL`、`hello/ping/rules.*/config.get/channels.list` 均无；Android 也不处理 `rules.changed` 广播（只在本地操作时主动 `RULE_SYNC`）。
2. **`RULE_SYNC` 整表覆盖**：Android 连接/改规则会重置服务端白名单（IPv4/CIDR 固定为空）；与服务器权威规则/Windows 客户端混用会互相覆盖。
3. **`write` 只发一帧（≤32 KiB）**：不要用超过 32 KiB 的 `length` 调用（会静默截断）；当前调用方为 16 KiB buffer。若要通用化，应循环分帧。
4. **帧读取不设上限**：`readFrame` 按 u16 长度直接分配（最大 65535），不区分 DATA/控制上限；服务端 `FrameIO` 对控制帧有较小上限，Android 只处理旧控制帧，且控制响应很小。不要用 Android 客户端去读 API/大控制帧。
5. **状态码未完整映射**：只有 `status == 2`（AUTH_FAILED）给出“认证失败：令牌无效”，其他状态显示“服务器返回状态 N”；`LocalProxy` 对隧道错误统一回 502。
6. **每次 ping/syncRules/openTunnel 都新建 TLS 连接**（没有连接池/复用），与桌面 `TunnelClient` 相同模型；`syncRules` 不走持久控制连接。
7. **TLS 仅 1.3 + 指纹固定**：不校验证书链、CN/SAN；证书轮换后必须重新导入 bootstrap。
8. **只支持域名目标**（`ADDRESS_DOMAIN`）；`LocalProxy` 拒绝 IPv6 字面量；普通 HTTP 请求的 authority 也只按 host[:port] 解析。
9. **`RelayException.status` 是服务端 u16 状态码**（`RelayStatus` 数值），与桌面 `RelayStatus` 枚举一致；`LocalProxy` 仅读取 `status` 写日志，不按状态细分 HTTP 码。
10. **`Tunnel` 的 `pending` 是单线程（下行）访问**；`write` 在上行线程，`SSLSocket` 两方向并发读写是允许的；`close` 从上行异常线程调用会关闭 socket 中断下行读。
11. **无 API/事件/配置读取**：Android 不读取服务器 `config.get`（默认模式、限额、超时）也不读取 `channels.list`；`defaultMode`/全局模式对 Android 不可见（Android 始终走智能式“命中隧道、未命中直连”）。
