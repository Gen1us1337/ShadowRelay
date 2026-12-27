# ControlClient.java（服务器控制 API 的长连接客户端）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/api/ControlClient.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.api`）
- 本次新增（lead 维护）：客户端持久控制通道，一条 TLS 连接复用全部控制请求（`ping`/`hello`/`rules.*`/`config.get`/`channels.list`），并用读线程分发服务端推送的 `rules.changed` 事件。

## 一、职责与定位

| 对比项 | `ControlClient` | `TunnelClient` |
| --- | --- | --- |
| 生命周期 | 整个客户端连接期间**唯一、持久**（未连接 VPN 时也可用于规则/配置操作） | 每条被代理 TCP 连接各自新建一条 TLS |
| 帧类型 | `TYPE_API_REQUEST(10)` / `TYPE_API_RESPONSE(11)` / `TYPE_API_EVENT(12)` | `OPEN(1)` / `OPEN_GLOBAL(13)` / `DATA(3)` / `FIN` / `RST` / `PING(6)` / `RULE_SYNC(8)` |
| 负载 | `ApiMessages` 的 JSON 信封（UTF-8，单帧 ≤ 32 KiB） | 二进制 `ControlPayloads` / 数据帧 |
| 并发 | 多线程可同时 `call`，按请求 `id` 匹配响应；事件异步推给监听器 | 每个 `open*` 调用独占一条连接，调用方阻塞 |

在 `RelayController` 里：`connect()` 创建/复用 `ControlClient`，读取 `hello/config.get/rules.list`；未连接时调用规则/配置/通道 API 会通过 `ensureControl()` 建立同一类控制连接（但**不启动 VPN**）；断线后由 `ensureControl()` 关闭旧对象并重建。

## 二、字段与构造

```java
public ControlClient(ClientConfig config, String token)                 // clientId 默认 "windows"
public ControlClient(ClientConfig config, String token, String clientId)
```

| 字段 | 来源/初值 | 说明 |
| --- | --- | --- |
| `host` / `port` / `pin` | `config.server.*` | TLS 目标与证书指纹 |
| `connectMs` | `Math.max(3_000, config.timeouts.connectMs)` | 连接、握手与**每次请求等待响应**的超时基数（实际等待 `connectMs + 2000 ms`） |
| `frameBytes` | `config.limits.frameBytes` | 传给 `FrameIO.read(in, frameBytes)`；API 帧在 `FrameIO` 内固定按 32 KiB 上限解析，不受 `frameBytes` 限制 |
| `token` | 参数 trim | 非空，否则构造抛 `IllegalArgumentException("尚未配置客户端令牌")` |
| `clientId` | 参数或 `ApiMessages.DEFAULT_CLIENT_ID`（`"windows"`） | 空白/空则默认；作为顶层 `clientId` 随每个 `ApiRequest` 发送 |
| `nextId` | `AtomicLong(1)` | 请求 id 递增，永不复用（同一对象生命周期内） |
| `pending` | `ConcurrentHashMap<Long, CompletableFuture<ApiResponse>>` | 等待响应的请求表 |
| `listeners` | `CopyOnWriteArrayList<Consumer<ApiEvent>>` | 事件监听器；**读线程同步回调** |
| `closed`（`AtomicBoolean`） | `close()` 后不可再连接 | |
| `socket` / `in` / `out`（volatile） | `connect()` 建立 | 写帧（请求）在多线程调用间由 `FrameIO.write` 同步 `out`；读只在读线程 |
| `reader`（volatile） | 虚拟线程 `shadowrelay-control-reader` | 读循环 |
| `lastError`（volatile） | 最近一次连接/读错误 | `lastError()` 暴露 |
| `connectLock` | 串行化 `connect()` | |

## 三、连接与认证语义（重要）

1. `connect()` 只做：TLS 握手（`TlsSupport.dial(host, port, pin, connectMs)`）→ `setSoTimeout(0)`、`setTcpNoDelay(true)` → 启动 `readLoop` 虚拟线程。**不发送任何帧**。
2. 真正的控制会话认证发生在**第一个 `TYPE_API_REQUEST`**：`request()` 构造的 `ApiRequest` 始终携带 `id, op, token, args, clientId`，服务端 `RelayServer.handleApi` 在首帧校验 token 并建立通道（`api-N`），后续请求可继续带 token。
3. 因此 `connect()` 成功后如果一直不 `call()`，服务端只是在等待首帧；若 token 错误，第一次 `call()` 会收到 `UNAUTHORIZED` 响应并抛出 `ControlApiException`。

`connect()` 细节：

- `closed` 为 true → `IOException("控制连接已关闭")`；已连接（`isConnected()`）则幂等返回。
- `synchronized (connectLock)` 内再次检查，`closeSocketQuietly()` 清理旧 socket；
- `TlsSupport.dial` 失败：记录 `lastError`，抛 `IOException("无法建立服务器控制连接（host:port）：" + safeMessage(e))`；
- 成功后创建 `DataInputStream`/`DataOutputStream`，启动读线程，`lastError = null`。

`isConnected()` = `socket != null && !socket.isClosed() && reader != null && reader.isAlive()`。

## 四、请求-响应路径

```java
public JsonNode call(String op, ObjectNode args) throws IOException
```

1. `request(op, args, false)`：
   - 若 `!isConnected()` 先 `connect()`（同对象掉线后可自动重连；`closed` 则抛）。
   - `id = nextId.getAndIncrement()`；`pending.put(id, future)`。
   - `ApiRequest(id, op, token, args == null ? emptyArgs() : args, clientId)` → `FrameIO.write(out, TYPE_API_REQUEST, ApiMessages.encodeRequest(request))`；写失败：移除 `pending`、关闭 socket、抛 `IOException("发送 API 请求失败：…")`。
   - `future.get(connectMs + 2_000L, MILLISECONDS)`：
     - 响应 `ok=false` → 取 `error.code`（null 用 `INTERNAL_ERROR`）与 `error.message`（null 用 `"服务器拒绝了请求"`）抛 `ControlApiException`；
     - `TimeoutException` → 移除 `pending`，抛 `IOException("服务器控制请求超时：" + op)`（该请求随后若迟到响应会被 `pending.remove` 忽略）；
     - `InterruptedException` → 恢复中断标志，移除 `pending`，抛 `IOException("等待服务器控制响应被中断")`；
     - `ExecutionException` → cause 为 `IOException` 则原样抛，否则包装 `IOException("服务器控制请求失败：…")`。
2. `call` 返回 `response.data()`（`JsonNode`）；业务失败以 `ControlApiException` 抛出。
3. 私有 `request(op, args, allowWithoutConnect)` 的 `allowWithoutConnect` 参数在当前实现中**未使用**（所有调用传 `false`；连接前始终要求 `connect()`）——修改时不要误以为它可跳过连接。

## 五、读循环与事件分发

```java
while (!closed.get() && isSocketOpen()) {
    Frame frame = FrameIO.read(in, frameBytes);
    if (frame.type() == TYPE_API_RESPONSE) { ... pending.remove(id).complete(response) ... }
    else if (frame.type() == TYPE_API_EVENT) { ... 通知 listeners ... }
    else throw new ProtocolException("控制连接收到非法帧类型: ...");
}
```

- 响应：`ApiMessages.decodeResponse(frame.payload())`；`pending.remove(response.id())` 非空则 `complete(response)`；未匹配的响应被忽略（例如请求超时后迟到的响应）。
- 事件：`ApiMessages.decodeEvent(frame.payload())`；对 `listeners` 中每个监听器依次 `accept(event)`，监听器抛 `RuntimeException` 时记 warn 并继续其它监听器。**回调在读线程同步执行**。
- 读循环捕获 `Throwable`：若未 `closed`，记录 `lastError` 并 warn "服务器控制连接已断开：…"；`finally` 用 `lastError`（或 `"服务器控制连接已断开"`）让所有 `pending` 失败（`failPending`），再 `closeSocketQuietly()`。
- 结果：连接一旦断开，所有在途 `call` 以 `IOException` 失败，**不会悬挂**；后续 `call` 因为 `isConnected()` 为 false 会尝试 `connect()` 重连（同对象；但 `RelayController.ensureControl()` 的策略是关闭旧对象并新建，以便重新 `hello`/`configGet`/`rulesList` 同步状态）。

### 监听器使用约定（必须遵守）

- 事件回调运行在 `shadowrelay-control-reader` 线程；监听器必须快速返回，**不得在回调中调用本对象的阻塞 `call()`/业务方法**（否则读线程在等自己的响应，形成死锁/超时）。
- 当前唯一的生产监听器是 `RelayController.onControlEvent`：只处理 `rules.changed`，解码 `RulesSnapshot` 后 `applyRules(...)`（更新内存 + `LocalProxyServer.updateRules`，轻量、不访问网络）。
- `addEventListener` 只是追加到 `CopyOnWriteArrayList`，重复添加会重复通知，没有去重/异常隔离除 catch 外。

## 六、业务辅助方法

```java
public long ping() throws IOException;                     // call("ping", {}) 并测量本机 RTT（毫秒，非负）
public HelloData hello() throws IOException;               // call("hello", {})
public RulesSnapshot rulesList() throws IOException;       // call("rules.list", {})
public RulesAddResult rulesAdd(String domain);             // args {"domain": domain}
public RulesRemoveResult rulesRemove(String domain);       // args {"domain": domain}
public ConfigData configGet() throws IOException;          // call("config.get", {})
public ChannelsData channelsList() throws IOException;     // call("channels.list", {})
public static <T> T decode(JsonNode node, Class<T> type) throws IOException
```

- 所有数据 DTO 来自 `ApiMessages`（`HelloData`、`RulesSnapshot`、`RulesAddResult`、`RulesRemoveResult`、`ConfigData`、`ChannelsData`）；`decode` 用 `ApiMessages.mapper().treeToValue`，失败包装 `IOException("解析服务器控制响应失败：…")`。
- `ping()` 的返回值是**本进程发起 `call("ping")` 到收到响应的往返时间**（不是服务端时间戳），对应 `RelayController.latencyMs` / UI 延迟；`PingData.serverTime` 仅用于字段契约。
- 参数类型错误/缺失由服务端回 `BAD_REQUEST`，此处表现为 `ControlApiException(code="BAD_REQUEST")`。

## 七、关闭

```java
public void close() {
    if (!closed.compareAndSet(false, true)) return;
    failPending(new IOException("控制连接已关闭"));
    closeSocketQuietly();
    Thread t = reader; if (t != null && t != Thread.currentThread()) t.join(1_000);
}
```

- `close()` 幂等；关闭 socket 让读线程的 `FrameIO.read` 抛异常退出，`finally` 再 `failPending`（已被 `close` 完成的 future 会忽略）。
- 关闭后调用 `call()` → `connect()` 抛 `IOException("控制连接已关闭")`；`isConnected()` 为 false。
- `ControlClient` 实现了 `AutoCloseable`；`TunnelClient` 不复用本类。

## 八、与 `RelayServer` 的契约（对应 `structure/core/ApiMessages.md`、`structure/core/RelayServer.md`）

- 首帧必须为 `TYPE_API_REQUEST` 且带有效 `token`；之后 `token` 可省略，但本客户端**每次都带**。
- 信封形状：请求 `{"id","op","token","args","clientId"}`；响应 `{"id","ok","data","error"}`；事件 `{"event":"rules.changed","data":RulesSnapshot}`。
- 服务端保证"请求方先收到自己的 `API_RESPONSE`，之后才收到 `rules.changed` 事件"；由于本类把响应与事件在同一读线程按到达顺序处理，`call()` 返回后可能紧接着触发监听器——调用方需要能接受"响应已处理 + 事件已应用"的次序。
- 帧上限：请求/响应/事件都受 `Protocol.MAX_API_PAYLOAD(32_768)` 约束；服务端对超限响应降级为 `INTERNAL_ERROR`。
- 错误码：`UNAUTHORIZED` / `BAD_REQUEST` / `INTERNAL_ERROR`（`ControlApiException.code()`）。
- 服务端 `channels.list` 可能返回已断开会话（`connected=false`）；`RelayController.channels()` 会过滤为仅在线。

## 九、调用关系

| 调用方 | 调用 | 说明 |
| --- | --- | --- |
| `RelayController.connect()` | 新建 `ControlClient`、`addEventListener(this::onControlEvent)`、`connect()`、`ping()`、`hello()`、`configGet()`、`rulesList()` | 连接 VPN 的握手与状态读取；新建失败或后续失败按 `controlCreatedHere` 回滚 |
| `RelayController.ensureControl()` | 新建并 `connect()/hello()/configGet()/rulesList()` | 未连接 VPN 时读取/修改服务器规则、配置、通道；控制连接断线后重建 |
| `RelayController.addRule/removeRule` | `rulesAdd` / `rulesRemove` | `ruleLock` 串行；成功后 `applyRules` 与活动日志 |
| `RelayController.pingOnce()` | `ping()` | 每 2 秒刷新 `latencyMs` |
| `RelayController.channels()` | `channelsList()` | 通道页展示 |
| `RelayController.onControlEvent` | 事件监听 | 处理 `rules.changed` |
| `ControlApiIntegrationTest` | 直接用原始 TLS 帧/`ControlClient` 同款协议验证服务端 | 服务端端到端测试 |

## 十、常见坑

1. **事件回调阻塞读线程**：`rules.changed` 回调里做网络 I/O 会拖慢所有响应并可能触发 `服务器控制请求超时`。
2. **超时后的迟到响应**：请求超时后从 `pending` 移除，响应到达时被丢弃；服务端可能已经执行了写操作（例如 `rules.add`）。调用方重试需考虑幂等（服务端 `rules.add`/`remove` 对已存在/不存在是幂等成功，`added`/`removed=false`）。
3. **`connectMs` 下限 3000**：即使配置里 `timeouts.connectMs` 更小，控制客户端的连接/响应等待也至少按 3000 ms 计算。
4. **一条控制连接一个 `clientId`**：构造时固定；`RelayServer` 允许请求 args/顶层更新 `clientId`，但本客户端没有修改接口，始终发送构造时的值（默认 `"windows"`，`channels()` 据此识别 Windows 主通道）。
5. **`close()` 与并发 `call()`**：关闭时 `failPending` 以 `IOException("控制连接已关闭")` 结束等待；若 `call()` 已 `connect()` 完成但尚未写帧，写失败会关闭 socket 并抛出。
6. **`lastError` 只是诊断**：`isConnected()` 不读取它；重连判断以 socket/reader 状态为准。
7. **帧上限**：`frameBytes` 很小的配置不会截断 API 帧（由 `FrameIO` 按 `isApiType` 用 32 KiB 上限）；但**单次响应 JSON > 32 KiB** 时服务端会回 `INTERNAL_ERROR`（规则数上限 256 与写盘前长度校验使合法快照不会超限）。
8. **线程安全**：`call()` 可多线程并发（`FrameIO.write` 同步 `out`，`pending` 并发）；事件回调线程与调用线程不同，共享状态在 `RelayController` 里用 `volatile`/锁保护。
