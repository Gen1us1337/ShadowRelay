# DirectDnsResolver.java（直连路径的独立 UDP A 记录解析器）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/net/DirectDnsResolver.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.net`）
- 本次新增文件：为 Wintun 的 FakeIP DNS 环境提供一条**绕开系统解析器**的真实 IPv4 解析通道，供客户端"直连"与服务端/客户端连接服务器域名时使用。

## 一、要解决的问题（背景）

`WindowsTunEngine` 的 sing-box 配置使用 **FakeIP DNS**（`198.18.0.0/15`）：

- 应用（含 Java 进程）向系统发出的 A 查询会得到 `198.18.x.x` 假地址；
- sing-box 把连接还原成域名，规则匹配和下发给本地 HTTP 代理的 `CONNECT host:port` 才能保持域名；
- Java 的 `LocalProxyServer` 负责本机直连：智能模式未命中规则的域名、智能模式直连白名单（`DirectBypassDomains`，2026-12-27）命中的域名、全局模式的私网/本机目标；它必须得到**真实 IPv4** 才能连上，而 `InetAddress.getByName` 会走系统 DNS 拿到 FakeIP（即使 Java 进程本身已通过 `process_name` 直连出 TUN，解析器仍可能返回假地址）。

`DirectDnsResolver` 直接向公共 DNS 服务器发 UDP A 查询并解析响应，完全绕过系统解析器：

```java
public static InetAddress resolve(String host, int timeoutMs) throws IOException
```

### 调用方

| 调用方 | 位置 | 说明 |
| --- | --- | --- |
| `LocalProxyServer.connectDirect` | `shadowrelay-core/.../proxy/LocalProxyServer.java` | 直连域名目标的解析（含智能模式直连白名单 `DirectBypassDomains` 命中的域名与普通未命中直连/明文 HTTP 直连）；失败时回退 `InetAddress.getByName`，但检测到 FakeIP（`isFakeIpv4`）则抛原 DNS 错误 |
| `TlsSupport.dial` | `shadowrelay-core/.../tls/TlsSupport.java` | 服务器地址为域名时先走本解析器，避免把服务器域名解析成 `198.18.x`；失败回退 `InetAddress.getByName` |
| `PublicUpstreamConnector.connect` | `shadowrelay-core/.../net/PublicUpstreamConnector.java` | 仅在 `-Dshadowrelay.dns.mode=public` 时使用（服务端/同机调试） |
| 测试/排障 | `-Dshadowrelay.direct.dns=...` 可覆盖服务器列表 | |

## 二、解析流程 `resolve(host, timeoutMs)`

1. `normalized = host.trim().toLowerCase()`；空 → `IOException("直连目标域名为空")`。
2. `localhost` → 直接返回 `127.0.0.1`（不查询）。
3. IPv4 字面量（`\\d{1,3}(\\.\\d{1,3}){3}`）→ `InetAddress.getByAddress(parseIpv4(normalized))`，不查询。
4. 缓存（见第三节）：命中且未过期直接返回。
5. 依次尝试 `servers()` 中的 DNS 服务器（见第四节），每台：
   - `queryA(normalized, server, Math.max(500, Math.min(2_000, timeoutMs)))`：单台服务器超时钳制在 500–2 000 ms；
   - 成功：写入缓存（TTL 60 秒），返回地址；
   - `IOException`：记录为 `last`，继续下一台。
6. 全部失败：`IOException("直连 DNS 解析失败：" + normalized + "（" + last.getMessage() + "）")`。

## 三、缓存

```java
private static final Map<String, CacheEntry> CACHE = new LinkedHashMap<>();
private record CacheEntry(InetAddress address, long expiresAt) {}
```

- 全类静态共享（`synchronized (CACHE)` 访问）；键是归一化后的小写域名，值是地址与过期时间戳。
- 命中条件：`expiresAt > System.currentTimeMillis()`；未命中或过期则重新查询。
- 写入时若 `CACHE.size() > 512` 先 `CACHE.clear()`（**不是 LRU 淘汰，而是全量清空**）。
- TTL 固定 60 秒（60 000 ms），不读取 DNS 响应中的 TTL。
- 无负缓存：解析失败不写缓存。

## 四、DNS 服务器列表 `servers()`

- 系统属性 `shadowrelay.direct.dns`（逗号分隔）非空白时使用它，否则默认：

```
223.5.5.5,119.29.29.29,1.1.1.1,8.8.8.8
```

- 逐段 trim，只接受匹配 `\d{1,3}(\.\d{1,3}){3}` 的 IPv4 字面量（**不支持域名服务器、不支持 `IP:port`**）。
- 无效片段会被静默忽略；若配置后列表为空，会循环零次并抛"解析失败"（没有可用的服务器）。

## 五、报文实现

### 5.1 `queryA(host, server, timeoutMs)`

1. 随机 DNS 事务 id：`RANDOM.nextInt(0xFFFF)`（`SecureRandom`）。
2. `buildQuery(id, host)`：标准递归查询（flags `0x0100`，QDCOUNT=1），QNAME 按标签长度前缀写入、以 0 结束，QTYPE=1（A）、QCLASS=1（IN）。
3. `new DatagramSocket()` 绑定随机本地端口；`setSoTimeout(timeoutMs)`；目标 `new InetSocketAddress(InetAddress.getByName(server), 53)`；发送。
4. 在 `deadline = now + timeoutMs` 内循环 `receive`，每次调用 `parseResponse(buffer, length, id)`：
   - 返回非 null 地址即成功返回；
   - 返回 null（id 不匹配/不是响应/无 A 记录）则继续等待下一包；
   - 单次 `receive` 等不到包时 `SocketTimeoutException` 直接向上抛出（`DatagramSocket` 由 try-with-resources 关闭）；`resolve` 把它当作一次服务器失败，记录 `last` 后继续（不会在单台服务器失败时整体中止，也不会立刻重试同一台）。
   - 循环因 deadline 到期结束时抛 `IOException("DNS " + server + " 无有效响应")`。
5. `DatagramSocket` 每次查询新建，try-with-resources 关闭。

### 5.2 `parseResponse(data, length, expectedId)`

响应解析步骤（**修改这里时务必逐字节核对头部字段数**）：

1. `length < 12` → 返回 null（不完整）。
2. `ByteBuffer.wrap(data, 0, length)`，读取 12 字节 DNS 头六个 16 位计数字段：
   - `id`、`flags`、`qdCount`、`anCount`，再读并丢弃 `nsCount`（授权记录数）与 `arCount`（附加记录数）两个 `getShort()`；
   - 若 `id != expectedId` 或 `(flags & 0x8000) == 0`（不是响应）→ 返回 null；
   - 若 `(flags & 0x000F) != 0`（RCODE 非 0）→ 抛 `IOException("DNS 请求失败，rcode=" + rcode)`。
3. 跳过 `qdCount` 个问题：`skipName` 跳过域名，再跳过 4 字节 `QTYPE/QCLASS`（不足则返回 null）。
4. 遍历 `anCount` 个答案：
   - `skipName`；
   - 剩余不足 10 字节 → 返回 null；
   - 读 `type`、跳过 `class`、跳过 `ttl`（4 字节）、读 `rdLength`；
   - 剩余不足 `rdLength` → 返回 null；
   - `type == 1 && rdLength == 4` → 读 4 字节构造 `InetAddress` 返回；
   - 否则按 `rdLength` 跳过数据（CNAME/AAAA/其它记录都被跳过）。
5. 没有 A 记录 → 返回 null。

`skipName(buffer)`：逐标签读取长度字节；`0` 结束；`(length & 0xC0) == 0xC0` 是压缩指针，跳过指针的低 8 位后返回（不追踪指针内容，只用于定位后续字段）；普通标签按长度跳过；`safety` 上限 128，防止恶意输入死循环。

### 5.3 边界与限制

- 只解析 **A（IPv4）记录**；AAAA 被忽略（与 Wintun 只分配 IPv4 的策略一致）。
- 只支持 UDP 53；无 TCP 回退、无 DoH/DoT、无 EDNS0（未设置 OPT 记录）。
- 不检查响应源地址；安全依赖事务 id 随机与请求/响应 id 匹配（本地网络环境为设计假设）。
- 每次查询随机本地端口，传输不受缓存连接复用影响。
- 缓存是进程级静态状态，不随 `RelayController` 连接/断开清理；域名记录 60 秒内不会更新。

## 六、常见坑（必读）

1. **DNS 响应头字段数 / 头部长度**：头部是 12 字节、6 个 16 位字段（id、flags、QDCOUNT、ANCOUNT、NSCOUNT、ARCOUNT）。历史上曾因头部字段读取/跳过数量错误导致 qd/an 循环错位、解析失败；当前 `parseResponse` 先读 `id`、`flags`、`qdCount`、`anCount`，随后显式 `getShort()` 两次跳过 `nsCount` 与 `arCount`。**改动这里必须用真实响应抓包/单测验证**，不要把头部当成 10 字节或漏掉后两个计数字段。
2. **答案是 CNAME/AAAA 时不能当成失败**：必须按 `rdLength` 跳过并继续找 `type==1 && rdLength==4` 的记录；否则 CDN 域名（常见 CNAME 链）会解析失败。
3. **压缩指针**：答案里的域名常带 `0xC0` 指针；`skipName` 只跳过指针本身，不追踪内容，足够定位 `type/rdLength`。
4. **FakeIP 回退检查**：`LocalProxyServer` 和 `TlsSupport` 在失败时会回退系统解析；`LocalProxyServer` 会检测 `198.18.0.0/15` 并拒绝回退结果，`TlsSupport` 的回退没有这层检测——所以服务器域名解析应尽量让本解析器成功（默认 DNS 可达）。
5. **不要用它解析"走隧道"的目标**：隧道目标由服务器解析（`PublicUpstreamConnector`），客户端只发送域名；只有"本机直连"和"连接服务器本身"需要真实 IPv4。
6. **缓存全清**：超过 512 条会 `clear()`，不要依赖其做严格 LRU；60 秒 TTL 内 DNS 变更不会生效。

## 七、测试与验证

本类没有专门的 JUnit 类；其行为通过以下方式间接/实测验证：

- `ProxyIntegrationTest.pacIsServedAndUnlistedTargetGoesDirect`：在 `CONNECT localhost:<port>` 直连路径上触发解析（`localhost` 走短路，不查 DNS）；`connectTunnels...` 等隧道用例由服务端解析。
- 本轮受控 Wintun 联调（2026-12-27，见 `structure/README.md`）：智能模式 `example.org` 实测本机直连返回 200，证明直连域名解析绕开了 FakeIP；全局模式 `example.org` 经服务器 200（tunneled 2/direct 0）。
