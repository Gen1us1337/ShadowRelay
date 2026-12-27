# RelayWebServer.java（Relay Air 本机 Web UI 服务：静态资源 + /api/*）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayWebServer.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- 本次新增（核心）：用 JDK 自带 `com.sun.net.httpserver.HttpServer` 在 **127.0.0.1 随机端口** 托管 Relay Air 前端静态资源（来自客户端 jar 内 `/org/shadowrelay/client/web/`），并提供 `/api/*` 本机接口，桥接 `RelayController` 与 `RelayEdgeLauncher` 打开的 Edge app 窗口。

## 一、职责与安全模型

1. **仅回环**：`HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32)`，端口由系统分配（ephemeral）；没有公网/局域网暴露面。
2. **每次运行随机访问令牌**：构造时生成 16 字节 `SecureRandom` → `HexFormat` 32 位十六进制字符串；`appUrl()` 把 `?token=<token>` 放入 Edge 打开的 URL；`app.js` 从 URL 取 token 放进所有 `/api` 请求的 `X-SR-Token` 头。
3. **`/api/*` 必须带正确的 `X-SR-Token`**：`authorized()` 用 `MessageDigest.isEqual` 常量时间比较；缺失/不匹配 → `401 {"ok":false,"message":"未授权的本机请求"}`。静态资源请求不需要令牌（页面本身可打开，但没有令牌时页面显示"缺少访问令牌"，见 `structure/client-web/app.js.md`）。
4. **不信任请求方法**：静态资源只接受 `GET`/`HEAD`（其它 → 405 纯文本）；API 中只有 `/api/connect` 与 `/api/rules/add|remove` 显式要求 `POST`（其它端点不检查方法，详见第五节，修改时注意）。
5. **不读外部资源**：静态文件只从 classpath 的固定前缀 `/org/shadowrelay/client/web/` 读取；拒绝 `..`、以 `/` 开头或以 `\\` 拼接的路径（防穿越）。

## 二、字段与构造

```java
public final class RelayWebServer implements AutoCloseable {
    private static final String WEB_ROOT = "/org/shadowrelay/client/web/";
    private static final int MAX_BODY = 1024 * 1024;
    private static final ObjectMapper JSON = ApiMessages.mapper();

    public RelayWebServer(RelayController controller, Runnable onQuit) throws IOException;
    public int port();
    public String appUrl();     // "http://127.0.0.1:" + port + "/?token=" + token
    public void close();        // server.stop(0)
}
```

| 字段 | 说明 |
| --- | --- |
| `controller` | `RelayController` 引用（状态与动作来源） |
| `token` | 每次运行的随机本机访问令牌（32 hex）；不落盘、不写日志 |
| `onQuit` | 退出回调（`RelayApplication` 传入 `exit::countDown`）；为 null 时替换为空操作 |
| `server` | `HttpServer`；`setExecutor(Executors.newVirtualThreadPerTaskExecutor())` 每请求虚拟线程 |
| `port` | 实际监听端口（`server.getAddress().getPort()`） |

构造后立即 `createContext("/", this::handle)` 并 `start()`；日志：`"Relay Air 本机 UI 已启动：http://127.0.0.1:<port>/（仅回环）"`。

## 三、请求分发 `handle(HttpExchange)`

1. `path = exchange.getRequestURI().getPath()`，`method = getRequestMethod()`。
2. 若 `path.startsWith("/api/")`：
   - `!authorized(exchange)` → `sendJson(401, {ok:false, message:"未授权的本机请求"})`；
   - 否则 `handleApi(exchange, path, method)`。
3. 否则静态：非 `GET`/`HEAD` → `sendText(405, "Method Not Allowed")`；否则 `serveStatic(exchange, path)`。
4. `catch (Throwable t)`：`Log.warn("Relay Air HTTP 请求处理失败：…")`，尝试 `sendJson(500, {ok:false, message:"本机界面请求失败：…"})`（若响应已发出则吞掉 IOException）。
5. `finally exchange.close()`。

`handleApi` 内层 `try/catch (Exception e)`：**业务/参数/网络异常一律 `sendJson(200, {ok:false, message: e.getMessage() 或 simpleName})`**——HTTP 状态码只在令牌失败（401）、未知路径（404）、方法不允许（405）时报错；界面 `app.js` 按 `body.ok === false` 当成业务失败处理。

## 四、API 端点契约（与 `app.js` 调用一致）

| 路径 | 方法检查 | 请求体字段 | 后端动作 | 响应（成功） |
| --- | --- | --- | --- | --- |
| `GET /api/status` | 无 | — | 读 `RelayController` 各访问器 | 见下方状态字段表 |
| `GET /api/rules` | 无 | — | 若 `controller.domains().isEmpty() && controller.serverConfigured()` 先尝试 `refreshRules()`（异常忽略）；返回内存快照 | `{version, domains, ports, count, source:"server"}` |
| `GET /api/config` | 无 | — | 每次尝试 `refreshConfig()`（异常忽略）；组装 | `{server:{host,port,tlsPinMasked,online}, config:{...}, local:{...}}` |
| `GET /api/channels` | 无 | — | `controller.channels()`（异常 → 空列表） | `{apiVersion:"v2", channels:[{id,name,kind,mode,status,detail}]}` |
| `GET /api/activity` | 无 | — | `controller.activity()` | `{events:[{time,type,text}]}` |
| `POST /api/rules/add` | **是**（否则 405 `{ok:false,message:"只支持 POST"}`） | `{domain}` | `controller.addRule(domain)` | `{ok:true, message:"已保存到服务器并热更新", data:{version,domains,ports,count}}` |
| `POST /api/rules/remove` | **是** | `{domain}` | `controller.removeRule(domain)` | `{ok:true, message:"已从服务器移除并热更新", data:{version,domains,ports,count}}` |
| `POST /api/connect` | **是** | `{mode?}` | `mode` 非空白且 `controller.state() != CONNECTED` → `setMode(mode)`；`controller.connect()` | `{ok:true, message:"已连接 · <smart 或 global>"}` |
| `POST /api/disconnect`（方法未限制） | 否 | `{}`（忽略） | `controller.disconnect()` | `{ok:true, message:"已断开 VPN"}` |
| `POST /api/mode`（方法未限制） | 否 | `{mode}`（缺省 `"smart"`） | `controller.setMode(...)` | `{ok:true, message:"已切换模式", mode:<归一化>}` |
| `POST /api/preferences`（方法未限制） | 否 | `{theme}`（缺省 `"light"`） | `controller.setTheme(...)` | `{ok:true, message:"主题已保存", theme:<light 或 dark>}` |
| `POST /api/bootstrap`（方法未限制） | 否 | `{content}`（文件原文） | `controller.importBootstrap(content)` | `{ok:true, message:"连接配置已导入，令牌已写入独立文件", server:{host,port}}` |
| `POST /api/connection`（方法未限制） | 否 | `{host, port, tlsCertSha256, token}`（port 缺省 `8443`） | `controller.updateConnection(...)` | `{ok:true, message:"连接配置已保存"}` |
| `POST /api/elevate`（方法未限制） | 否 | — | `controller.elevateMessage()` | `{ok:false, message:"请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd（或 ShadowRelay.exe）；…"}` |
| `POST /api/quit`（方法未限制） | 否 | — | 先返回响应；虚拟线程 `shadowrelay-quit` 睡 150 ms 后调用 `onQuit.run()` | `{ok:true, message:"正在退出"}` |
| 其它 `/api/...` | — | — | — | HTTP 404 `{ok:false, message:"未知本机接口：<path>"}` |

> 说明：`/api/mode`、`/api/preferences`、`/api/bootstrap`、`/api/connection`、`/api/elevate`、`/api/quit`、`/api/disconnect` 虽然前端以 POST 调用，但后端当前**未校验 HTTP 方法**（不区分 GET/POST）。若后续要加方法限制，需同步 `app.js` 与本文档；目前任何带有效 token 的方法都会执行动作。

### `GET /api/status` 字段（`status()`，`LinkedHashMap` 顺序）

```jsonc
{
  "state": "DISCONNECTED|CONNECTING|CONNECTED|ERROR",
  "error": "",                       // controller.lastError()
  "admin": false,                    // WindowsTunEngine.isAdministrator()
  "engineAvailable": false,          // sing-box.exe + wintun.dll 是否存在
  "serverConfigured": false,         // host + 64hex 指纹 + 非空令牌
  "mode": "smart",                   // selectedMode 或 defaultMode
  "defaultMode": "smart",            // 服务器 defaultMode（最近一次 hello/config）
  "latencyMs": -1,                   // 最近一次 ControlClient.ping()；-1 = 无样本
  "speedUpBps": 0,                   // 上行字节/秒（RelayStats 差分）
  "speedDownBps": 0,
  "activeConnections": 0,
  "tunneledConnections": 0,
  "directConnections": 0,
  "connectedSeconds": 0,
  "rulesVersion": 0,
  "rulesCount": 0,                   // domains().size()
  "configVersion": "",               // serverConfig 非空且 >0 → "cfg-N"，否则 ""
  "theme": "light",                  // "light" | "dark"
  "server": { "host": "", "port": 8443, "online": false },  // online = state == CONNECTED
  "activity": [ { "time": "HH:mm:ss", "type": "system", "text": "…" } ]
}
```

- `state` 是 Java 枚举名（大写），`app.js normalizeConnState` 会转小写并兼容旧值。
- `server.online` 只表示 VPN 已连接（`CONNECTED`），不是“服务器可达”。
- `configVersion` 在状态里是标签字符串（`"cfg-3"`），不是数字；`rulesVersion` 是数字。

### `GET /api/config` 字段（`config()`）

```jsonc
{
  "server": { "host": "…", "port": 8443, "tlsPinMasked": "ABCD1234…EF12", "online": false },
  "config": {
    "defaultMode": "smart",           // cfg.defaultMode，缺省回退 controller.defaultMode()
    "ports": [80, 443],               // 服务器快照 cfg.ports()，否则 controller.ports()
    "maxConnections": 256,            // cfg.limits.maxConnections，否则本地 config.limits
    "idleMs": 300000,                 // cfg.timeouts.idleMs，否则本地
    "connectMs": 10000,               // cfg.timeouts.connectMs，否则本地
    "frameBytes": 32768,              // cfg.limits.frameBytes，否则本地
    "rulesVersion": 0,                // cfg.rulesVersion，否则 controller.rulesVersion()
    "configVersion": "",              // cfg != null ? "cfg-" + cfg.configVersion() : ""
    "publicHost": "…",                // cfg.publicHost，否则 controller.serverHost()
    "publicPort": 8443                // cfg.publicPort（生效端口），否则 controller.serverPort()
  },
  "local": {
    "configPath": "C:\\Users\\…\\ShadowRelay\\client.json",
    "storesRules": false,             // 常量：客户端不保存规则文件
    "engineDir": "…\\app\\engine",
    "engineAvailable": true
  }
}
```

- `tlsPinMasked` = `controller.serverPinMasked()`：前 8 位 + `…` + 后 4 位大写；指纹无效/过短时为 `"—"`。
- 若控制连接尚未建立或读取失败，`refreshConfig()` 被忽略，`config` 用本地 `ClientConfig` 兜底（`defaultMode` 可能是 `"smart"`、`configVersion` 为 `""`）。
- `local.storesRules` 固定为 `false`，前端据此展示“本机不保存规则/配置副本”的说明。

### `GET /api/rules`

- 返回 `version` = `controller.rulesVersion()`；`domains`/`ports` 为控制器内存快照；`count` = 域名数；`source` 固定 `"server"`。
- 若内存为空且已配置服务器，会同步尝试刷新一次（失败静默）；首次打开规则页可能稍慢，前端有超时与重试。
- 规则增删的响应 `data` 形状是 `{version, domains, ports, count}`（**不含 `ipCidrs`**；`source` 只在 GET 列表里有）。

### `/api/channels`

- 后端把 `controller.channels()` 的结果直接序列化为对象数组（`ChannelView` record 字段顺序 `id,name,kind,mode,status,detail`）；`RelayController.channels()` 只返回 `connected=true` 的通道。
- `apiVersion` 固定 `"v2"`，表示“接口提案/基础”的通道视图（前端据此标注）。

### `/api/activity`

- 返回 `events` 数组（新→旧），每个元素 `{time,type,text}`；最多 120 条（控制器限制）。

## 五、请求体读取与 JSON

- `MAX_BODY = 1 MiB`；`readBody(InputStream)` 逐块（8192 字节）读取，超过上限抛 `IOException("请求体过大")`。
- `readJson(exchange)`：空体返回空 `ObjectNode`；`JSON.readTree(bytes)` 失败抛 `IOException("请求 JSON 格式错误")`；非对象 JSON（如数组）会在后续 `body.path(...)` 上以缺失字段方式处理（`asText("")` 等）而不是报错。
- 写入响应用 `ApiMessages.mapper()`（紧凑输出）；`sendJson` 设置 `Content-Type: application/json; charset=utf-8`、`Cache-Control: no-store`、`X-Content-Type-Options: nosniff`。
- 所有成功/失败的最小结构：`{ok:boolean, message:String}`（`simple(ok,message)` / `error(message)`）；`message` 为 null 时写 `""`。

## 六、静态资源 `serveStatic`

1. 路径为空或 `/` → `"index.html"`；否则 `name = path.substring(1)`。
2. 若 `name` 含 `".."`、以 `"/"` 开头或含 `"\\"` → 404 纯文本 `"Not Found"`。
3. `RelayWebServer.class.getResourceAsStream(WEB_ROOT + name)`；不存在 → 404 纯文本。
4. 读取全部字节；设置：
   - `Content-Type`：`.html` → `text/html; charset=utf-8`；`.css` → `text/css; charset=utf-8`；`.js` → `application/javascript; charset=utf-8`；`.png` → `image/png`；`.svg` → `image/svg+xml`；`.json` → `application/json; charset=utf-8`；其它 → `application/octet-stream`；
   - `Cache-Control: no-store`、`X-Content-Type-Options: nosniff`；
   - `200`，`Content-Length = body.length`；`HEAD` 不写 body。
5. 现有资源（`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/`）：`index.html`、`app.css`、`app.js`、`assets/icon-256.png`。**没有单独的 favicon 路由**（页面图标由 HTML 的 `<link rel="icon">` 指向 `assets/icon-256.png`，以实际 `index.html` 为准）。

## 七、鉴权与错误处理

| 场景 | 结果 |
| --- | --- |
| `/api/*` 无 `X-SR-Token` 或值不匹配 | HTTP 401，`{ok:false,message:"未授权的本机请求"}`；不发生任何控制器动作 |
| 路径末尾未知 `/api/xxx` | HTTP 404，`{ok:false,message:"未知本机接口：/api/xxx"}` |
| `/api/connect` 或 `/api/rules/*` 用非 POST | HTTP 405，`{ok:false,message:"只支持 POST"}` |
| 控制器动作抛 `IllegalArgumentException`（如空域名、非法连接字段、空/过长令牌） | HTTP 200，`{ok:false,message:<中文异常消息>}` |
| 控制器动作抛 `ControlApiException`/`IOException`（如服务器拒绝、断线） | HTTP 200，`{ok:false,message:<服务端或网络消息>}` |
| 请求体不是 JSON | HTTP 200，`{ok:false,message:"请求 JSON 格式错误"}` |
| 请求体超过 1 MiB | HTTP 200，`{ok:false,message:"请求体过大"}`（`readJson` 的 IOException 被 handleApi 捕获） |
| 静态资源不存在/非法路径 | HTTP 404 纯文本 `Not Found` |
| 静态路径使用了非 GET/HEAD | HTTP 405 纯文本 `Method Not Allowed` |
| 处理器未捕获的 Throwable | HTTP 500 `{ok:false,message:"本机界面请求失败：…"}`（若响应尚未发出） |
| `/api/quit` | 先正常回 `{ok:true,message:"正在退出"}`，150 ms 后调用 `onQuit`；`RelayApplication` 随后销毁 Edge 窗口、关闭 web/controller |

## 八、调用关系

- **`RelayApplication.run(configPath)`**：`new RelayWebServer(controller, exit::countDown)`；取 `web.appUrl()` 作为 Edge/浏览器 URL；退出 `dispose` 中 `web.close()`。
- **`RelayEdgeLauncher.launch(url, profileDir)`**：把 `appUrl()` 作为 `--app=` 参数；`profileDir = configDir/edge-ui-profile`（`RelayApplication` 决定）。
- **前端 `app.js`**：`API_BASE = ""`，同源请求 `/api/status` 等；token 从 URL query 读取后放进 `X-SR-Token` 头；接口契约见 `structure/client-web/app.js.md`（前端实现可能对字段做归一化与兼容）。
- **`RelayController`**：`state()/lastError()/isAdministrator()/engineAvailable()/serverConfigured()/mode()/defaultMode()/latencyMs()/speedUpBps()/speedDownBps()/activeConnections()/tunneledConnections()/directConnections()/connectedSeconds()/rulesVersion()/domains()/ports()/serverConfig()/theme()/serverHost()/serverPort()/serverPinMasked()/configPath()/configDir()/engineDir()/activity()/connect()/disconnect()/setMode()/setTheme()/addRule()/removeRule()/refreshRules()/refreshConfig()/channels()/importBootstrap()/updateConnection()/elevateMessage()`。
- **`ApiMessages.mapper()`**（Jackson）：JSON 读写。
- **`Log`**：启动/停止/处理失败告警。

## 九、注意点与常见坑

1. **随机端口 vs 固定端口**：UI 端口由 `new InetSocketAddress("127.0.0.1", 0)` 分配；不要把端口写死。`appUrl()` 是唯一入口（含 token），`RelayApplication` 会打印/记录 `ShadowRelay Relay Air UI: <url>`。本机其他进程若拿到这个 URL 就能在同一次运行内访问本机 UI（因此 URL 与 token 不应写进可分享的日志/截图）。
2. **令牌只出现在 URL query 和请求头**：`RelayWebServer` 不打印 token；`app.js` 不把 token 写入日志。若手动打开 `http://127.0.0.1:<port>/` 而不带 `?token=`，页面会显示缺少令牌错误态而不轮询。
3. **每次运行 token 都变**：刷新页面需要保留原 URL 的 `?token=`；重启应用后旧 URL 失效。
4. **`/api/quit` 是异步退出**：先返回响应，再由虚拟线程 150 ms 后调用 `onQuit`；调用方不要期待响应返回时进程已结束。
5. **只检查了部分 POST**：见第四节说明；如果未来要统一校验方法，前端所有调用都是 POST/GET 标准方式，改后端即可，但需同步文档与测试。
6. **`/api/elevate` 返回 `ok:false`**：它不是“提权失败”，而是“无法自动提权，请按提示手动以管理员运行”；前端把 `message` 展示给用户。
7. **`/api/config` 的 `configVersion` 与 `/api/status` 的 `configVersion` 都是标签字符串**（`"cfg-N"` 或 `""`）；只有 `rulesVersion` 是数字。前端 `fmtVersion(v,"cfg")` 可同时接受数字与已带前缀的字符串。
8. **状态里 `rulesCount` 来自 `controller.domains().size()`**：在尚未刷新规则（未连接/未打开规则页）时可能是 0，打开规则页后 `/api/rules` 会触发刷新。
9. **`channels` 接口吞异常返回空列表**：控制连接失败时通道页为空而不是报错；需要排错看 `/api/status.error` 或日志。
10. **`local` 视图**：`storesRules:false` 是常量，不是从磁盘探测得出；`engineDir` 可能是不存在文件的回退路径（`locateEngineDir` 的 fallback），配合 `engineAvailable` 判断。
11. **静态资源没有 CSP/缓存**：`Cache-Control: no-store`，每次刷新取最新 jar 内资源；没有 Service Worker。
12. **`HttpServer` 线程**：每请求一个虚拟线程；`/api/config`、`/api/rules` 可能同步触发控制连接 `ensureControl`（最长 `connectMs + 2s`），此时请求会等待——前端轮询有 4 秒超时与 15 秒请求超时（见 `app.js`）。
13. **404 的 `.api` 路径**：`path.startsWith("/api/")` 才按 API 处理；`/api`（无尾斜杠）会按静态资源 404 纯文本处理。
