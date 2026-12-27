# LocalProxy.java（Android 本地 HTTP 代理：命中隧道 / 未命中直连）

- 路径：`android/app/src/main/java/org/shadowrelay/android/LocalProxy.java`
- 所属包：`org.shadowrelay.android`
- 角色：方案 A 的本地 HTTP 代理，固定监听 `127.0.0.1:17890`（`PORT = 17890`）。系统 VPN 把遵守代理的应用/浏览器的 HTTP(S) 请求交给它：
  - 规则命中（`isAllowed(cfg, host, port)`：端口在 `cfg.ports` 且 host 等于某规则域名或以 `"." + rule` 结尾）→ `RelayClient.openTunnel(cfg, host, port)`（`OPEN` 隧道）转发；
  - 未命中 → `connectDirect(host, port)` 在手机本机建立 TCP 连接直连；
  - 不支持 PAC、IPv6 字面量、全局模式、IPv4 目标规则或控制 API。

## 一、字段与生命周期

```java
static final int PORT = 17890;
private final RelayApp app;
private ServerSocket server;
private Thread acceptThread;
private volatile boolean running;
private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
```

- 构造：`LocalProxy(RelayApp app)`。
- `start()`（`synchronized`）：已运行则返回；`new ServerSocket()` + `setReuseAddress(true)` + `bind(new InetSocketAddress("127.0.0.1", PORT), 128)`；`server = ss`；`running=true`；启动 `sr-proxy-accept` 线程；`app.log("本地 HTTP 代理已启动：127.0.0.1:" + PORT)`。绑定失败抛 `IOException`（由 `ShadowVpnService.bootstrap` 捕获为启动失败）。
- `stop()`（`synchronized`）：未运行且 server 为 null 则返回；`running=false`；关闭 `server` 置 null；关闭 `sockets` 中全部客户端并清空；`app.log("本地 HTTP 代理已停止")`。accept 线程因 server 关闭退出（不是守护线程，但会结束）。

## 二、请求处理 `handle(Socket client)`

1. `app.statsConnectionOpened()`；`setTcpNoDelay(true)`；`setSoTimeout(30000)`。
2. `readHeader(clientIn)`：读到 `\r\n\r\n`（或 `\n\n` 等由状态机识别的结尾；最大 32768 字节，超限抛 `IOException("请求头过大")`）；空返回 null → 直接结束（finally 统计关闭）。
3. 解析请求行 `split(" +", 3)`：少于 3 段 → `400 Bad Request "请求行格式错误"`。取 method/target/version。
4. 读取 `cfg = app.config()`（当前配置快照）。
5. **CONNECT**：
   - `parseAuthority(target, true)`：拒绝 `[` 开头（“暂不支持 IPv6 字面量目标”）；`lastIndexOf(':')` 分 host/port，缺端口→“目标缺少端口”；host trim+小写、去尾点；空、含 `/`、空格、`@` 拒绝“目标主机非法”；端口必须整数 1–65535（“端口非法”/“端口必须在 1–65535 之间”）。
   - `matched = isAllowed(cfg, host, port)`：
     - 命中：`app.log("已放行（隧道）：host:port")`；`remote = RelayClient.openTunnel(cfg, host, port)`；
     - 未命中：`app.log("直连：host:port")`；`remote = connectDirect(host, port)`。
   - 回写 `HTTP/1.1 200 Connection Established\r\nProxy-Agent: ShadowRelay-Android\r\n\r\n`；`responded=true`；`client.setSoTimeout(0)`；`relay(client, clientIn, clientOut, remote)`。
6. **普通 HTTP（非 CONNECT）**：
   - 只接受 `http://` 开头（否则 `400 "普通 HTTP 代理请求只支持 http:// 绝对地址"`）。
   - 手工解析 `rest = target.substring(7)`：authority 到第一个 `/` 或 `?` 为止；path 保留 `/…?…`（无路径用 `/`，`?` 开头的补 `/`）；`parseAuthority(authorityText, false)`（缺省端口 80）。
   - 同样 `isAllowed` 选择：命中 → `openTunnel`，日志“已放行 HTTP（隧道）”；未命中 → `connectDirect`，日志“直连 HTTP”。
   - 构造 origin-form 请求：`method + " " + path + " " + version`；遍历原始头（跳过空行后停止），**剔除** `Proxy-Connection:`、`Proxy-Authorization:`、`Connection:`、`Keep-Alive:`（小写比较），其余原样保留；末尾追加 `Connection: close`。
   - `remote.write(request, 0, request.length)`（隧道：一个 DATA 帧；直连：TCP 写）；`app.addUp(request.length)`；`responded=true`；`client.setSoTimeout(0)`；`relay(...)`。
7. 异常处理：
   - `RelayException`：`app.log("隧道返回错误：status=" + e.status + " " + e.getMessage())`；未响应时 `502 Bad Gateway`（消息 e.getMessage()）。
   - `IllegalArgumentException`：未响应时 `400 Bad Request`（消息）。
   - `IOException`：未响应时 `502 Bad Gateway`（“连接失败：…”）。
   - `RuntimeException`：`app.log("本地代理内部错误：" + e)`；未响应时 `500 Internal Server Error`。
   - finally：`sockets.remove(client)`、`closeQuietly(client)`、`app.statsConnectionClosed()`。
8. 说明：CONNECT 失败或请求非法都在此返回 HTTP 错误；一旦 `responded=true`（已发 200/已发请求），后续只能断连接。

## 三、中继 `relay(Socket client, InputStream clientIn, OutputStream clientOut, Remote remote)`

```java
Thread up = new Thread(() -> {
    byte[] buffer = new byte[16384];
    try {
        while ((n = clientIn.read(buffer)) != -1) { remote.write(buffer, 0, n); app.addUp(n); }
        try { remote.shutdownOutput(); } catch (IOException ignored) { }
    } catch (IOException e) { closeQuietly(remote); closeQuietly(client); }
}, "sr-relay-up");
up.start();
try {
    byte[] buffer = new byte[16384];
    while ((n = remote.read(buffer, 0, buffer.length)) != -1) {
        clientOut.write(buffer, 0, n); clientOut.flush(); app.addDown(n);
    }
    try { client.shutdownOutput(); } catch (IOException ignored) { }
} catch (IOException ignored) {
} finally {
    closeQuietly(remote);
    try { up.join(2500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
}
```

- 上行：客户端→远端（隧道 DATA 帧 / 直连 TCP），客户端 EOF 时 `remote.shutdownOutput()`（隧道 FIN / TCP half-close）；异常关闭两端。
- 下行（处理线程）：远端→客户端；远端 EOF/FIN 时 `client.shutdownOutput()`；异常静默；最后关闭 `remote` 并最多等上行线程 2.5 秒。
- 缓冲区固定 16 KiB；`RelayClient.Tunnel.write` 一帧最多 32 KiB，不会截断。

## 四、直连 `connectDirect(host, port)` 与 `SocketRemote`

- `new Socket()`；`connect(new InetSocketAddress(host, port), 15000)`（系统 DNS 解析 + 15 秒连接超时）；`setSoTimeout(300000)`；`setTcpNoDelay(true)`；包装为 `SocketRemote`（`Remote` 的 TCP 实现，见 `structure/android/Remote.md`）。
- 不做公网/SSRF 校验（手机直连目标由用户设备发起）；未命中规则的任何 host:port 都直连（含内网地址）；与桌面智能模式“未命中直连”语义一致，但没有桌面 FakeIP 环境与 `DirectDnsResolver`（Android 系统 DNS 正常解析）。
- 直连失败抛 `IOException`，由 `handle` 的 `IOException` 分支回 502（仅在未响应前；CONNECT 直连失败发生在回 200 之前 → 502）。

## 五、工具方法

- `isAllowed(cfg, host, port)`：`cfg.ports.contains(port)` 且存在 rule 满足 `host.equals(rule) || host.endsWith("." + rule)`。
- `parseAuthority(target, requirePort)`（字符串 `[host, port]`）：规则见上。
- `readHeader(InputStream)`：状态机处理 `\r\n\r\n`、`\n\n` 等；最多 32768；返回 null 表示无数据。
- `sendError(out, code, reason, message)`：`HTTP/1.1 code reason`、`Content-Type: text/plain; charset=utf-8`、`Content-Length`、`Connection: close`、正文；`sendErrorQuietly` 吞 IOException/out==null。
- `closeQuietly(Socket)` / `closeQuietly(Remote)`。

## 六、调用关系

- **`RelayApp.startProxy()/stopProxy()`**：懒创建/启动/停止本代理。
- **`ShadowVpnService.bootstrap()`**：在 `syncRules` 成功后启动代理，再 `establishVpn`（`setHttpProxy` 指向 `127.0.0.1:17890`）；`cleanup()` 调 `stopProxy()`。
- **`RelayClient.openTunnel`**：命中隧道时；**`RelayClient.Tunnel`** 实现 `Remote`。
- **`RelayApp`**：`config()`（规则/服务器/令牌快照）；统计 `statsConnectionOpened/Closed`、`addUp/addDown`；`log`。

## 七、注意点与已知限制（如实）

1. **固定端口 17890**：不能像桌面 `LocalProxyServer` 那样配置/回退端口；端口被占用时 `start()` 抛 IOException，VPN 启动失败（需释放端口/重启应用或手机）。
2. **只支持域名规则 + 端口**：`isAllowed` 只做域名后缀/相等匹配；不匹配 IPv4 地址（host 为 IP 时不会命中域名规则）；不支持 IP/CIDR 规则。
3. **不支持 IPv6 字面量**：`parseAuthority` 直接拒绝 `[`；目标主机名经 `InetSocketAddress` 解析（可能走 IPv4/IPv6，取决于系统，但规则匹配基于域名）。
4. **不支持 PAC**：`GET /proxy.pac` 会按普通 HTTP 请求处理/失败；方案 A 不使用 PAC。
5. **不做 HTTP/2、CONNECT 内容解析、请求体分帧**：明文 HTTP 只重写首个请求头并加 `Connection: close`，后续字节按流中继（与桌面 `LocalProxyServer` 类似）；CONNECT 建立后对 TLS 载荷透明转发。
6. **无全局模式/`OPEN_GLOBAL`、无服务器配置（defaultMode 等）**：Android 不读取控制 API；所有连接都按本机 `cfg` 规则走“命中隧道、未命中直连”。
7. **错误状态码统一**：隧道/直连打开失败多为 502；非法请求 400；内部错误 500；与桌面 `LocalProxyServer` 的 403/503/504 细分不同。
8. **统计**：`statsConnectionOpened` 在 `handle` 开头即计入（即使请求非法/失败）；桌面 `LocalProxyServer` 在排除 PAC 后计入；两边统计口径不同。`addUp` 对明文请求头也计入上行字节。
9. **线程模型**：每个客户端连接 `sr-proxy-client` 线程 + 上行 `sr-relay-up` 线程 + 处理线程负责下行；没有线程池上限/并发限制；`stop()` 关闭所有已接受 socket 后处理线程退出。
10. **规则热更新**：新连接读取 `app.config()` 当前快照；已建立的连接保持打开时的路径。`RelayApp.applyRules` 在 VPN 运行时先 `RULE_SYNC` 成功再替换 `config`，所以**本机新规则只在服务器接受后生效**；未连接时的改动在下次 VPN 启动 `syncRules` 后生效。
11. **方案 A 限制**：不遵守 Android 系统 HTTP 代理的 App 不会到达本代理；VPN 开启时它们可能无法联网（见 `structure/android/README.md`）。
