# RelayApp.java（Android 进程级状态中心）

- 路径：`android/app/src/main/java/org/shadowrelay/android/RelayApp.java`
- 所属包：`org.shadowrelay.android`
- 角色：Activity（`MainActivity`）、VPN 服务（`ShadowVpnService`）、本地代理（`LocalProxy`）与 WebView JS 桥共享的进程级单例：配置、日志、规则文件、活动状态、统计与串行后台任务。

## 一、单例与字段

```java
static synchronized RelayApp get(Context context) // 首次用 applicationContext 创建
static RelayApp get()                              // 未初始化时抛 IllegalStateException("RelayApp 尚未初始化")
```

| 字段 | 说明 |
| --- | --- |
| `prefs` | `context.getSharedPreferences("shadowrelay", MODE_PRIVATE)` |
| `logFile` | `filesDir/client.log` |
| `rulesFile` | `filesDir/rules.json`（`RulesFile.FILE_NAME`） |
| `lock` | 保护 `config`/`proxy`/`busy` 等状态变更 |
| `logs` | `Collections.synchronizedList(ArrayList)`；最多 300 行（`log()` 超限移除首行） |
| `worker` | `Executors.newSingleThreadExecutor()` 串行执行规则/节点测试任务 |
| `config`（volatile `RelayConfig`） | 当前配置快照 |
| `vpnRunning` / `vpnStarting`（volatile） | VPN 运行/启动中 |
| `busy` / `busyText`（volatile） | 规则/节点操作互斥与提示文案 |
| `lastError` / `lastNotice` / `noticeSeq` | 错误文案、一次性通知（JS 根据 `noticeSeq` 变化弹 toast） |
| `lastLatency`（volatile long，初值 -1） | 最近一次节点延迟（ms） |
| `proxy`（volatile `LocalProxy`） | 延迟创建的本地代理 |
| `statActive/statTotal/statUp/statDown`（`AtomicLong`） | 活动连接、累计连接、上行/下行字节 |

构造：`prefs = ...`；`logFile`/`rulesFile`；`config = RelayConfig.load(prefs)`；`loadRecentLogs()`；`loadStandaloneRules()`。

### 启动加载

- `loadRecentLogs()`：读 `client.log`（最多 1 MiB），从末尾取最近 100 行非空行加入 `logs`；异常忽略。
- `loadStandaloneRules()`：若 `rules.json` 存在 → `RulesFile.parse(read(...))` 成功则 `config.copy()` 写入 `domains/ports`、`save(prefs)`、`config = c` 并返回；失败记日志“独立规则文件读取失败，已回退到本地配置：…”。若文件不存在但 prefs 里有规则（`config.domains` 非空）→ `RulesFile.write(rulesFile, config)` 初始化（失败记“初始化独立规则文件失败：…”）。

## 二、状态与日志

- `config()` 返回当前 `RelayConfig`（volatile 引用）；`isConfigured()` 委托 `config.isConfigured()`。
- `isVpnRunning()` / `isVpnStarting()` / `isBusy()`；`setVpnStarting(boolean)`；`setVpnRunning(boolean)`（true 时同时清 `vpnStarting`）；`setVpnError(message)`（`vpnRunning=false`、`vpnStarting=false`、`lastError=message 或 "VPN 启动失败"`）；`clearError()`；`setLatency(ms)`。
- `log(String)`：`HH:mm:ss <message>` 追加到 `logs`（最多 300）并追加写 `client.log`（IOException 忽略）。
- `notice(message)`：写 `lastNotice` 并 `noticeSeq++`（JS 只在序号变化时弹 toast，避免重复）。
- 统计：`statsConnectionOpened()`（active++、total++）、`statsConnectionClosed()`（active 至少 0）、`addUp(n)`、`addDown(n)`。

### `stateJson()`（JS 桥 `getState()` 的返回值）

用 `org.json.JSONObject` 组装，异常时返回 `{"configured":false,"lastError":"状态序列化失败"}`。字段：

```jsonc
{
  "configured": true, "vpnRunning": false, "vpnStarting": false, "busy": false, "busyText": "",
  "lastError": "", "lastNotice": "", "noticeSeq": 0, "latency": -1, "theme": "neon",
  "host": "…", "port": 8443, "fingerprint": "<64 hex>",
  "domains": ["pixiv.net", "…"], "ports": [443, 80],
  "stats": { "active": 0, "total": 0, "up": 0, "down": 0 },
  "logs": ["HH:mm:ss 最近日志…"]          // 最近 120 行
}
```

- 由 `MainActivity.Bridge.getState()` 在 WebView 的 JS 桥线程同步调用；JS 每 450 ms 轮询解析（见 `structure/android/Assets.md`）。
- 字段名与 `assets/app.js` 的 `render()/mockState()` 一致；新增字段要同步 JS 与 `Assets.md`。

## 三、配置与规则

### `importBootstrap(String text)`

1. 若 `vpnRunning || vpnStarting` → `IllegalStateException("请先断开 VPN 再导入连接配置")`。
2. `synchronized (lock)`：解析 JSON（`schemaVersion` 不是 1 → “不支持的导入配置版本”）；`serverHost = RelayConfig.normalizeHost(...)`；`serverPort` 1–65535；`tlsCertSha256 = RelayConfig.normalizeFingerprint(...)`；`token` trim 非空；`domains = RelayConfig.normalizeDomains(...)`（文件无 domains 数组 → 空→“至少保留一个域名”）；`ports = RelayConfig.parsePorts(RelayConfig.normalizePorts(...))`（文件无 ports → 至少一个端口错误）；`theme` 沿用现有合法主题或 `"neon"`。
3. 先 `RulesFile.write(rulesFile, c)`（失败抛 `IOException("规则文件写入失败：" + msg)`），再 `c.save(prefs)`，`config = c`，清 `lastError`，记日志“已导入连接配置：host:port，规则 N 条”。
4. 失败的异常由 `MainActivity` 捕获并 toast/日志。

### `setTheme(String name)`

仅接受 `RelayConfig.isTheme(name)`（neon/frost/noir/lilac）；不同则 `copy()` → 改 theme → `save(prefs)` → `config=c`；不重启 VPN（仅换样式/系统栏）。

### 规则异步动作（由 JS 桥调用）

- `addDomainAsync(raw)`：`busy` 则忽略；`submit("正在添加域名…", …)`：`normalizeDomain(raw)`；已存在 → `IllegalArgumentException("规则已存在：…")`；加入 domains → `applyRules(c, "已添加域名 <d>")`。
- `removeDomainAsync(raw)`：`busy` 则忽略；不存在 → “规则不存在：…”；移除后为空 → “至少保留一个域名规则”；`applyRules(c, "已移除域名 <d>")`。
- `setPortsAsync(portText)`：`busy` 则忽略；`RelayConfig.parsePorts(portText)`；与当前相同 → `log("端口未变化")` 返回；否则 `applyRules(c, "允许端口已更新为 …")`。
- `importRulesAsync(text)`：`busy` 时设置 `lastError="正在处理其他操作，请稍候再导入规则"` 并返回；否则 `submit("正在导入分流规则…")`：`RulesFile.parse(text)` → 用解析出的 `domains/ports` 构造候选配置 → `applyRules(c, "已导入分流规则文件：N 个域名，端口 …")` → `notice("分流规则导入成功：N 个域名")`。
- `exportRulesJson()`：`RulesFile.toJson(config)`（仅 `schemaVersion/kind/domains/ports`，缩进 2）。

### `applyRules(RelayConfig candidate, String successText)`（核心）

```java
if (vpnRunning) {
    msg = RelayClient.syncRules(candidate);              // 失败 → IllegalStateException("服务器未应用：" + e.getMessage())
    synchronized (lock) { config = candidate; candidate.save(prefs); }
    saveStandaloneRules(candidate);                      // 失败只记日志
    log(successText + "；服务器白名单已热同步：" + (msg 空白 ? "OK" : msg));
} else {
    synchronized (lock) { config = candidate; candidate.save(prefs); }
    saveStandaloneRules(candidate);
    log(successText + "（已保存本机；连接时会自动热同步服务端）");
}
```

- **已连接 VPN**：先 `RULE_SYNC` 整表提交服务器；成功才改本机 `config`/prefs/`rules.json`；失败抛异常（`submit` 记 `lastError` 与日志“操作未应用：…”），本机与服务器都不变。
- **未连接**：只保存本机（prefs + rules.json），下次启动 VPN 时 `ShadowVpnService.bootstrap` 会再 `syncRules(cfg)`。
- `saveStandaloneRules(cfg)` 失败只记日志“独立规则文件写入失败（连接中的规则已在内存/服务端生效）：…”。

### `submit(label, ThrowingRunnable task)`（串行 worker）

```java
synchronized (lock) { if (busy) return; busy = true; busyText = label; lastError = ""; }
worker.execute(() -> {
    try { task.run(); }
    catch (Exception e) { lastError = msg; log("操作未应用：" + msg); }
    finally { busy = false; busyText = ""; }
});
```

- 单线程执行，保证规则/节点测试串行；`busy` 期间 JS 的写操作被忽略（按钮也会禁用，见 `Assets.md`）。
- 注意 `importRulesAsync` 的 busy 分支与 `submit` 不同：它只置 `lastError`，不记日志。

### `testNodeAsync()`

`busy` 则忽略；`!config.isConfigured()` → `lastError="请先导入 client-bootstrap.json"` 返回；否则 `submit("正在测试节点…")`：`RelayClient.ping(config)` → 写 `lastLatency` 并记日志“节点可用：TLS 1.3 证书指纹与令牌验证通过，延迟约 N ms”；`IOException` → `IllegalStateException(e.getMessage())`（由 submit 记 lastError）。

### 本地代理管理

- `startProxy()`：`synchronized (lock)`；`proxy == null` 时 `new LocalProxy(this)`；`proxy.start()`；返回 `proxy`。
- `stopProxy()`：`synchronized (lock)`；`proxy != null` 时 `proxy.stop()`（不置空，下次 `start()` 复用）。

## 四、调用关系

- **`MainActivity`**：`RelayApp.get(this)`；`Bridge` 调 `stateJson()`、`addDomainAsync/removeDomainAsync/setPortsAsync/testNodeAsync/setTheme`；`importBootstrap`（主线程文件读取后调用）；`exportRulesJson`；`importRulesAsync`；`isConfigured/isVpnRunning/isVpnStarting/isBusy`；`setVpnStarting`/`clearError`/`log`。
- **`ShadowVpnService`**：`get(this)`；`setVpnStarting`/`setVpnError`/`clearError`/`setVpnRunning`/`isVpnRunning`/`isVpnStarting`/`setLatency`/`log`；`config()`；`startProxy()`/`stopProxy()`。
- **`LocalProxy`**：`app.config()`（每次请求读当前配置快照）；`statsConnectionOpened/Closed`、`addUp/addDown`、`log`。
- **`RelayClient`**：`RelayApp` 的 `applyRules`/`testNodeAsync` 与 `ShadowVpnService.bootstrap` 调用 `ping`/`syncRules`/`openTunnel`——不调用 `RelayApp`。
- **`RelayConfig` / `RulesFile`**：配置模型与规则文件读写。

## 五、注意点

1. **单线程 worker 与 busy**：所有规则修改/节点测试排队；`busy` 由 `submit` 设置/清除；`importRulesAsync` 的 busy 检查是特殊的非日志路径。`ShadowVpnService.bootstrap` 的 `ping`/`syncRules` **不经过** `busy`/worker，连接启动期间用户仍可点测试节点/改规则（`busy` 不阻止，可能与 bootstrap 的 `syncRules` 并发）——这一点是当前实现的行为，排障时注意 `RULE_SYNC` 可能并发/乱序。
2. **规则双写**：prefs 与 `rules.json` 都保存 domains/ports；启动时 `rules.json` 优先并写回 prefs；`rules.json` 写入失败只记日志，但 `importBootstrap` 的写规则失败会阻断导入。
3. **令牌在 prefs**：`RelayConfig.save` 把 token 明文写进私有 SharedPreferences；不要导出/备份（`allowBackup=false`）。
4. **日志不是按大小轮转**：`client.log` 只追加，`loadRecentLogs` 读取上限 1 MiB、内存仅保留 300 行；长期运行文件会增长（可清 App 数据/日志）。
5. **`stateJson` 的 `logs` 仅最近 120 行**；`noticeSeq` 与 `lastNotice` 用于一次性 toast，JS 必须比较序号避免重复弹。
6. **`applyRules` 覆盖服务器规则**（`RULE_SYNC` 整表）：见 `structure/android/README.md` 的风险说明。
7. **`startProxy` 复用 `LocalProxy` 实例**：`stopProxy` 后实例仍在，`LocalProxy.start()` 会重新绑定 17890（若被占会抛 IOException，由 `bootstrap` 捕获为启动失败）。
8. **`RelayApp.get(Context)` 是 synchronized 静态**：首次调用通常在 `MainActivity.onCreate`/`ShadowVpnService.onCreate`；`get()` 在二者之后才能用。
