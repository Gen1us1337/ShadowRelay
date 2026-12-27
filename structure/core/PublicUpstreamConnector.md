# PublicUpstreamConnector.java（服务端公网出口连接器）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/net/PublicUpstreamConnector.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.net`）
- 本次改动：新增 `-Dshadowrelay.dns.mode=public` 时改用 `DirectDnsResolver` 解析域名（用于服务端与 Wintun 客户端同机调试、避免 FakeIP 影响服务端）；保留/强化"所有解析结果必须是公网单播"与"DNS + 多地址连接共享总超时"语义，使 `OPEN_GLOBAL` 跳过白名单后仍不能被 SSRF 利用。

## 一、职责

`public final class PublicUpstreamConnector implements UpstreamConnector`

服务端 `RelayServer.handleOpen` 在 `OPEN` / `OPEN_GLOBAL` 认证与（非全局时的）白名单校验之后，调用：

```java
UpstreamConnector.connect(String domain, int port, int connectTimeoutMs) -> Socket
```

本类是生产实现：

1. 在虚拟线程执行器上解析域名（默认 `InetAddress.getAllByName(domain)`；当系统属性 `shadowrelay.dns.mode` 为 `public`（忽略大小写）时改用 `DirectDnsResolver.resolve(domain, connectTimeoutMs)` 并包装成单元素数组）；
2. DNS 解析整体受 `connectTimeoutMs` 总超时约束，并异步取消 future；
3. **对全部解析结果**做 `TargetPolicy.isPublicAddress(address)` 校验，任何一个不是公网单播地址即拒绝（`FORBIDDEN_TARGET`）——这是"域名解析到内网/回环/保留地址"的 SSRF 防护关键；
4. 依次尝试连接每个地址，所有地址共享同一个 `connectTimeoutMs` 截止时间；
5. 失败时把底层网络错误翻译为 `UpstreamException` + `RelayStatus`。

## 二、字段与构造

| 成员 | 说明 |
| --- | --- |
| `private final ExecutorService resolver = Executors.newVirtualThreadPerTaskExecutor()` | 每次解析一个虚拟线程；`close()` 时 `shutdownNow()`。实例由 `RelayServer` 持有并在关闭时释放 |
| 构造器 | 默认无参构造（`RelayServer` 的默认构造器里创建；测试可注入自定义 `UpstreamConnector` 绕过真实网络，见 `ControlApiIntegrationTest` 与 `ProxyIntegrationTest`） |

## 三、`connect(domain, port, connectTimeoutMs)` 流程

```java
Future<InetAddress[]> future = resolver.submit(() -> {
    if ("public".equalsIgnoreCase(System.getProperty("shadowrelay.dns.mode", ""))) {
        return new InetAddress[]{DirectDnsResolver.resolve(domain, connectTimeoutMs)};
    }
    return InetAddress.getAllByName(domain);
});
```

1. **解析等待**：`future.get(connectTimeoutMs, MILLISECONDS)`：
   - `TimeoutException` → 取消 future → `UpstreamException(RelayStatus.DNS_FAILED, "域名解析超时")`；
   - `ExecutionException` → `UpstreamException(RelayStatus.DNS_FAILED, "域名解析失败", cause)`；
   - `InterruptedException` → 恢复中断标志 → `UpstreamException(RelayStatus.INTERNAL_ERROR, "域名解析被中断")`。
2. **空结果**：`addresses == null || addresses.length == 0` → `UpstreamException(DNS_FAILED, "域名没有解析结果")`。
3. **公网校验**：对全部地址逐个 `TargetPolicy.isPublicAddress(address)`；任一失败 → `UpstreamException(FORBIDDEN_TARGET, "目标解析到非公网地址，已拒绝连接")`（**在尝试任何 TCP 连接之前**，避免对私网地址产生连接探测）。
4. **连接**：`deadlineNanos = now + connectTimeoutMs`；按解析顺序遍历地址：
   - 每次用剩余时间 `remainingMs = deadlineNanos - now`，`remainingMs <= 0` 则 `break`；
   - `new Socket()` → `setTcpNoDelay(true)` → `connect(new InetSocketAddress(address, port), min(remainingMs, Integer.MAX_VALUE))`；
   - 成功立即返回该 socket；
   - 失败关闭本次 socket 并记录 `last`：
     - `SocketTimeoutException` → `UpstreamException(CONNECT_TIMEOUT, "连接目标超时")`；
     - `ConnectException` → `UpstreamException(CONNECT_REFUSED, "目标拒绝连接")`；
     - 其它 `IOException` → `UpstreamException(CONNECT_FAILED, "连接目标失败")`。
5. 循环结束：有 `last` 抛 `last`；否则抛 `UpstreamException(CONNECT_TIMEOUT, "连接目标超时")`（预算耗尽但仍无结果）。

> 超时语义：DNS 解析与逐个地址 TCP 连接**各自**使用 `connectTimeoutMs`（DNS 最多 `connectTimeoutMs`；TCP 阶段从 DNS 返回后重新起算 `deadlineNanos = now + connectTimeoutMs`，多个地址共享这个 TCP 预算），不是 DNS 与 TCP 全程共用一个截止时间。修改此行为需同步 `RelayServer` 的错误映射与文档。

## 四、`close()`

```java
public void close() { resolver.shutdownNow(); }
```

`RelayServer.close()` 会调用（默认实现）；关闭后不再接受新的解析任务。

## 五、错误码与 `RelayServer` 的映射

`RelayServer.handleOpen` 捕获 `UpstreamException` 后按其 `status()` 回 `OPEN_RESULT`；`RelayStatus` 目前包括：

| 状态 | 在本类出现 | 说明 |
| --- | --- | --- |
| `DNS_FAILED` | 解析超时/失败/无结果 | 客户端可重试或确认域名 |
| `FORBIDDEN_TARGET` | 任一解析地址非公网 | 与白名单拒绝同一状态 |
| `CONNECT_TIMEOUT` | 所有地址连接超时 | |
| `CONNECT_REFUSED` | `ConnectException` | |
| `CONNECT_FAILED` | 其它 `IOException` | |
| `INTERNAL_ERROR` | 解析被中断 | |

`LocalProxyServer.httpCode` 在客户端侧把 `FORBIDDEN_TARGET` 映射为 403、`CONNECT_TIMEOUT`/`DNS_FAILED` 映射 504、`SERVER_BUSY` 映射 503，其余（含 `CONNECT_REFUSED`/`CONNECT_FAILED`）映射 502。

## 六、本次修改与设计意图

- **`shadowrelay.dns.mode=public`**：给服务端（或同机测试）提供一条"不经过系统解析器"的路径，避免与同机 Wintun 客户端的 FakeIP DNS 冲突；默认关闭，使用 JDK 的 `InetAddress.getAllByName`。
- **安全语义**：`OPEN_GLOBAL` 跳过的是服务器白名单，不是公网/SSRF 校验。因此本类必须保证域名解析结果全部为公网单播地址；`OPEN_GLOBAL` 的 IPv4 目标由 `RelayServer` 先做 `IpRules.normalizeIpv4Target` 公网校验，再到本类连接。
- **防 DNS 重绑定**：先对所有解析结果做校验，再按这些**已校验的地址**连接，不在连接时再次解析。
- **总超时**：DNS 查询和每个地址的 TCP 连接都有超时，避免慢 DNS/慢目标无限挂住服务端工作线程；`RelayServer` 的 `limits.maxConnections` 并发许可与 `timeouts.connectMs` 是外层约束。

## 七、调用关系

- **`RelayServer`**：构造器 `RelayServer(baseDir, config, configFile)` 创建 `new PublicUpstreamConnector()`；另一个构造器可注入 `UpstreamConnector`（测试用）。`handleOpen` 在地址规范化/白名单校验之后调用 `connector.connect(host, port, config.timeouts.connectMs)`；成功后将 socket 交给 `FrameRelay` 中继。
- **测试**：`ProxyIntegrationTest` 注入自定义 `UpstreamConnector` 指向本地 `EchoServer`/`MiniHttpTarget`；`ControlApiIntegrationTest.openGlobalBypassesWhitelistButStillRejectsPrivateAndInvalidTargets` 验证 `OPEN_GLOBAL` 跳过白名单、拒绝私网 IPv4，并通过伪连接器验证公网域名目标的允许路径。
- **`DirectDnsResolver`**：仅 `shadowrelay.dns.mode=public` 分支使用。

## 八、注意点

- **`InetAddress.getAllByName` 的阻塞解析无法被 `Future.cancel(true)` 真正打断**：超时后服务端已返回 `DNS_FAILED`，但后台解析线程可能仍短暂存活（虚拟线程，泄漏有界）。这是 JDK 解析器的限制。
- **`TargetPolicy.isPublicAddress` 判定的是单播公网**：回环、私网、CGNAT、链路本地、文档/保留/组播等都会拒绝；`OPEN_GLOBAL` 不能绕过它。
- **一个地址失败继续下一个**：如果所有地址都失败，返回最后一次失败的 `UpstreamException`；若预算在某个地址超时前耗尽，可能抛出 `CONNECT_TIMEOUT`（预算耗尽）而非最后一个错误，调用方只需按状态映射。
- **复用注意**：本类线程安全（无共享可变状态，`resolver` 线程池）；但 `close()` 后 `resolver` 会拒绝执行新任务，`RelayServer.close()` 之后不应再用。
- **不要把它当作客户端直连 DNS 用**：客户端直连域名解析用 `DirectDnsResolver`（见其文档）；本类只用于服务端出口连接。
