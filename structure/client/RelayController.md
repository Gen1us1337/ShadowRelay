# RelayController.java（Relay Air 客户端控制器：连接生命周期、服务器规则、数据面与指标）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayController.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- 本次新增（核心）：取代旧 `ClientApp` 成为新 Windows Wintun 入口的控制器。只服务新入口；旧浏览器 PAC/Linux 路径仍在 `ClientApp`/`ClientTerminal`（见 `structure/client/LegacyClient.md`）。
- 本次 UI 改造后的变化：`RelayController` 实现 `RelayUiSource` 接口，新增 `serverPin()`（完整证书指纹，供手动连接对话框回填）；原生 `RelayAirFrame` 直接调用 `RelayUiSource` 方法，不再有 `RelayWebServer`/HTTP API/Edge/WebUI。其余连接、规则、数据面、指标逻辑不变。

## 一、职责总览

1. **连接生命周期**：`DISCONNECTED → CONNECTING → CONNECTED / ERROR`，`connect()` / `disconnect()` / `close()` 的完整资源编排。
2. **服务器权威**：通过 `ControlClient` 读取 `hello / config.get / rules.list`，维护本机内存中的规则快照/版本与 `ConfigData`；规则增删直接提交服务器（`rulesAdd` / `rulesRemove`），并接收 `rules.changed` 事件热更新 `LocalProxyServer`。
3. **数据面编排**：按当前模式启动 `LocalProxyServer`（默认 17890，冲突回退随机空闲端口）与 `WindowsTunEngine`（sing-box 子进程）；智能/全局切换时重启引擎并更新代理模式。
4. **指标采样**：每秒从 `RelayStats` 差分计算 `speedUpBps/speedDownBps`，取 `active/tunneled/direct` 连接数；每 2 秒由 `ControlClient.ping()` 刷新 `latencyMs`；统计 `connectedSeconds`。
5. **活动时间线**：最多 120 条 `ActivityEvent(time, type, text)`，新的在前；`RelayAirFrame` 通过 `RelayUiSource.activity()`（连接页“最近热更新”、活动页、规则页“热更新记录”）读取。
6. **本机配置**：读写 `client.json`（连接信息，不含规则）、独立令牌文件（`secrets/client.token`）、界面主题 `relay-ui.json`；单实例文件锁 `client.lock`；启动时清理旧版系统代理残留。
7. **首次启用**：`importBootstrap` / `updateConnection` 保存连接信息与令牌，供 `RelayAirFrame` 的“导入 bootstrap…”/“手动填写连接信息…”对话框调用。

## 二、公开类型与字段

```java
public enum State { DISCONNECTED, CONNECTING, CONNECTED, ERROR }
public record ActivityEvent(String time, String type, String text) {}
public record ChannelView(String id, String name, String kind, String mode, String status, String detail) {}
private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
```

| 字段 | 类型/初值 | 说明 |
| --- | --- | --- |
| `configPath` / `configDir` / `runtimeDir` / `engineDir` | Path | `runtimeDir = configDir/runtime`；`engineDir = WindowsTunEngine.locateEngineDir()` |
| `store` | `ConfigStore<ClientConfig>` | 读写 `client.json`（原子写盘） |
| `lockChannel` / `instanceLock` | `FileChannel` / `FileLock` | `client.lock` 单实例锁 |
| `lifecycle` | `Object` | 保护 `connect/disconnect/setMode/importBootstrap/updateConnection` 的互斥锁 |
| `controlLock` | `Object` | 保护 `ensureControl()` 的重连与握手 |
| `ruleLock` | `Object` | 保护 `addRule/removeRule/refreshRules` 的串行 |
| `activity` | `ArrayDeque<ActivityEvent>` | 加锁访问；`addFirst`，超过 120 条 `removeLast` |
| `pingBusy` | `AtomicBoolean` | 防止 `pingOnce` 重叠执行 |
| `uiPreferences` | `RelayUiPreferences` | 主题偏好（`relay-ui.json`） |
| `config`（volatile） | `ClientConfig` | 当前本地配置（连接信息 + 本地传输参数；**不含服务器规则**） |
| `state` / `lastError` | volatile | 当前状态与最近错误文案 |
| `selectedMode` / `defaultMode` | volatile | 用户选定模式（null → 跟随服务器默认）；服务器 `defaultMode`（默认 `"smart"`） |
| `domains` / `ports` / `ipCidrs` | volatile `List` | 最近一次服务器规则快照（内存） |
| `rulesVersion` | volatile long | 最近一次服务器规则版本（初始 0） |
| `serverConfig` | volatile `ApiMessages.ConfigData` | 最近一次 `config.get` 结果（只读展示） |
| `control` | volatile `ControlClient` | 当前控制连接（可能为 null；未连接 VPN 时也可存在） |
| `localProxy` | volatile `LocalProxyServer` | 运行中的本地代理（仅 CONNECTED 时非 null） |
| `engine` | volatile `WindowsTunEngine` | 运行中的数据面（仅 CONNECTED 时非 null） |
| `latencyMs` | volatile long（初值 -1） | 最近一次控制 `ping` 往返毫秒；断开/失败为 -1 |
| `speedUpBps` / `speedDownBps` | volatile long | 每秒字节数（`RelayStats` 差分） |
| `connectedAtMs` | volatile long | 连接成功时间戳（毫秒） |
| `theme` | volatile String | `"light"` / `"dark"` |
| `activeConnections` / `tunneledConnections` / `directConnections` | volatile int | 最近一次 tick 采样值 |
| `closed` | volatile boolean | `close()` 后不可再连接 |
| `lastStats` / `lastStatsAtMs` | `RelayStats.Snapshot` / long | 上一次字节计数与采样时间（用于差分） |
| `timer` / `pingCounter` | `ScheduledExecutorService` / int | 指标定时器（单线程 daemon `shadowrelay-metrics`）与 ping 分频计数器（每 2 秒 ping 一次） |

## 三、打开与关闭

### `static RelayController open(Path configPath)`

1. `absolute = configPath.toAbsolutePath().normalize()`；父目录为空 → `IOException("配置文件路径非法")`；`Files.createDirectories(dir)`。
2. `new ConfigStore<>(ClientConfig.class, absolute)`；`store.load()`：
   - 有：`loaded = existing.get().validate()`；
   - 无：`new ClientConfig()`，`mode="wintun"`，`rules.domains=[]`、`rules.ports=[]`（新配置不复制默认域名清单；规则来自服务器）。
3. 单实例锁：`FileChannel.open(dir.resolve("client.lock"), CREATE, WRITE)` → `tryLock()`（捕获 `OverlappingFileLockException` 视为失败）→ 失败关闭 channel 并抛 `IOException("ShadowRelay 已经有另一个实例在运行，请先关闭它")`。
4. `Log.configure(loaded.logging.level, dir.resolve(loaded.logging.file).normalize())`。
5. 构造控制器（`runtimeDir = dir/runtime`、`engineDir = WindowsTunEngine.locateEngineDir()`、`uiPreferences = RelayUiPreferences.load(dir)`、`theme = uiPreferences.theme`）。
6. `cleanupLegacySystemProxy()`：仅 Windows，`new WindowsSystemProxy(configDir.resolve("proxy-state.properties")).restoreIfOwned()`，失败只记 warn。**新版不写系统代理/PAC**，这里只清理旧版残留。
7. `activity.addFirst(new ActivityEvent(nowTime(), "system", "ShadowRelay 已启动 · 等待连接"))`。

### `close()`

- `closed` 为 true 直接返回；否则 `closed=true`、`stopTimer()`、`disconnect()`（捕获 `RuntimeException` 只记 warn）、`instanceLock.release()`、`lockChannel.close()`（IOException 忽略）。
- 退出顺序：`RelayAirFrame.requestExit()` 在后台先调用 `disconnect()` 再调用 `close()`（随后窗口 `dispose`、`onExit` 释放主线程）；`RelayApplication` 的 JVM 关闭钩子同样先 `disconnect()` 再 `close()`。`RelayController.close()` 内部先 `stopTimer()`、再 `disconnect()`（按"引擎 → 代理 → 控制连接"的顺序释放），最后释放实例锁。

## 四、基础信息与配置访问器

| 方法 | 说明 |
| --- | --- |
| `configPath()` / `configDir()` / `engineDir()` / `state()` / `lastError()` / `theme()` | 直接返回字段 |
| `isAdministrator()` | `WindowsTunEngine.isAdministrator()` |
| `engineAvailable()` | `new WindowsTunEngine(engineDir, runtimeDir, 0).isAvailable()`（仅文件存在性检查） |
| `serverConfigured()` | `host` 非空白 && `tlsCertSha256` 匹配 `[0-9a-fA-F]{64}` && `loadToken()` 非空白 |
| `serverHost()` / `serverPort()` / `serverPinMasked()` / `serverPin()` | 从 `config.server` 读取；`serverPinMasked` = 前 8 位大写 + `…` + 后 4 位大写，`pin` 长度 <16 返回 `"—"`；`serverPin()`（`RelayUiSource` 要求）返回完整 `config.server.tlsCertSha256`（为 null 时 `""`），仅供原生手动连接对话框回填 |
| `mode()` | `selectedMode` 空白时返回 `defaultMode` |
| `defaultMode()` / `latencyMs()` / `speedUpBps()` / `speedDownBps()` / `activeConnections()` / `tunneledConnections()` / `directConnections()` | 字段访问 |
| `connectedSeconds()` | `state == CONNECTED && connectedAtMs > 0` 时 `(now - connectedAtMs)/1000`，否则 0 |
| `rulesVersion()` / `domains()` / `ports()` / `ipCidrs()` / `serverConfig()` | 服务器权威规则/配置的内存快照 |
| `activity()` | `synchronized (activity)` 返回 `new ArrayList<>(activity)` 副本 |
| `tokenFile()` | 按 `config.auth.tokenFile`（缺省 `secrets/client.token`）解析 `configDir.resolve(relative).normalize()` |
| `loadToken()` | `TokenStore.load(tokenFile())`，IOException → `""` |
| `copyConfig()` | `JsonSupport.mapper()` 序列化/反序列化往返复制当前 `config`（不共享对象） |

`saveConfig(candidate)`：`candidate.validate()` → `store.save(candidate)` → `this.config = candidate`。

## 五、首次启用与连接配置

### `importBootstrap(String json)`

- `synchronized (lifecycle)`；`state` 为 `CONNECTED` 或 `CONNECTING` → `IllegalStateException("请先断开连接再导入连接配置")`。
- `JsonSupport.mapper().readValue(json, Bootstrap.class).validate()`；`JsonProcessingException` → `IOException("导入文件不是有效的连接配置：" + 原始消息)`。
- 只取 `bootstrap.serverHost / serverPort / tlsCertSha256 / token` 调用 `applyConnection`；**bootstrap 里的 `domains/ports/ipCidrs` 不写入本机**（规则由服务器提供；`Bootstrap.validate()` 会处理这些字段的缺省，但 controller 不使用它们）。

### `updateConnection(String host, int port, String pin, String token)`

- `synchronized (lifecycle)`；已连接/连接中 → `IllegalStateException("请先断开连接再修改连接配置")`。
- `ClientConfig.normalizeConnectHost(host)`（拒绝协议/端口/路径/空白/控制字符/@，≤253 字符，去 IPv6 方括号，转小写）；`ClientConfig.checkPort(port, "服务器端口")`；`Hashes.normalizeFingerprint(pin)`（必须 64 hex，可带冒号/空格/短横线）；`token.trim()` 长度必须 16–512，否则 `IllegalArgumentException("客户端令牌长度应为 16–512 个字符")`。
- 调 `applyConnection`。

### `applyConnection(host, port, pin, token)`

1. `candidate = copyConfig()`；`candidate.mode = "wintun"`；写 `server.host/port/tlsCertSha256`；
2. **清空本机规则副本**：`candidate.rules.domains = []`、`rules.ports = []`、`transparent.ipCidrs = []`（注释：规则/配置在服务器，不在 `client.json` 保留本地副本）；
3. `auth == null` 时补 `new ClientConfig.Auth()`；`candidate.validate()`；
4. `TokenStore.save(tokenFile(), token)`（独立令牌文件，`secrets/client.token`）；`saveConfig(candidate)`；
5. 重置内存状态：`selectedMode = null`、`defaultMode = "smart"`、`serverConfig = null`、`domains = []`、`ports = []`、`ipCidrs = []`、`rulesVersion = 0`；`addActivity("system", "连接配置已保存，令牌已写入独立文件")`；`Log.info(...)`。

## 六、连接生命周期（核心）

### `connect()`

`public void connect() throws IOException`（`synchronized (lifecycle)`）：

1. `closed` → `IOException("应用已关闭")`；`state == CONNECTED` → 直接返回。
2. `state = CONNECTING`；`lastError = ""`；记录 handshake 活动"正在连接服务器 host:port …"。
3. 局部变量：`newControl=null`、`controlCreatedHere=false`、`newProxy=null`、`newEngine=null`。
4. **前置检查（顺序固定）**：
   - `!serverConfigured()` → `IOException("尚未配置服务器连接信息：请先导入 client-bootstrap.json 或手动填写服务器地址、证书指纹与令牌")`；
   - `!isAdministrator()` → `IOException("启用 Windows VPN 需要管理员权限；请使用“以管理员身份运行”的 ShadowRelay 启动器")`；
   - `!engineAvailable()` → `IOException("未找到 Wintun 引擎组件（sing-box.exe / wintun.dll）：<engineDir>。请重新安装或运行引擎下载脚本")`；
   - `token = loadToken()`，空白 → `IOException("客户端令牌缺失，请重新导入连接配置")`。
5. **控制通道**：`newControl = control`；若为 null 或 `!isConnected()`：关闭已有 `newControl`（若有）→ `new ControlClient(config, token)` → `addEventListener(this::onControlEvent)` → `connect()` → `controlCreatedHere = true`。
6. **服务器握手/读取**：`long firstLatency = newControl.ping()`；`HelloData hello = newControl.hello()`；`ConfigData cfg = newControl.configGet()`；`RulesSnapshot snapshot = newControl.rulesList()`；`this.control = newControl`；`applyServerState(hello.defaultMode(), hello.rulesVersion(), hello.configVersion(), cfg, snapshot, false)`；`selectedMode` 为空时设为 `hello.defaultMode()`。
7. **启动本地代理（端口回退重试 2 次）**：
   ```java
   for (int attempt = 0; attempt < 2; attempt++) {
       ClientConfig attemptConfig = copyConfig();
       attemptConfig.mode = "wintun";
       attemptConfig.rules.domains = new ArrayList<>(snapshot.domains());
       attemptConfig.rules.ports = new ArrayList<>(snapshot.ports().isEmpty() ? cfg.ports() : snapshot.ports());
       attemptConfig.transparent.ipCidrs = new ArrayList<>();
       if (attempt == 1) attemptConfig.proxy.listenPort = freeLoopbackPort();
       attemptConfig.validate();
       LocalProxyServer candidate = new LocalProxyServer(attemptConfig, token, LocalProxyServer.Mode.parse(mode()));
       try { proxyPort = candidate.start(); newProxy = candidate; break; }
       catch (IOException e) { bindError = e; candidate.close(); }
   }
   if (newProxy == null) throw bindError == null ? new IOException("无法启动本地代理") : bindError;
   ```
   - 第一次用 `client.json` 的 `proxy.listenPort`（默认 17890）；失败第二次用 `freeLoopbackPort()`（回环临时端口）。回退端口**只用于本次连接**，不写回 `client.json`；`attemptConfig` 是副本，`this.config` 不变。
   - 代理的规则来自**服务器快照**（`rules.ports` 若快照为空则用 `cfg.ports()`）。
8. **启动数据面**：`newEngine = new WindowsTunEngine(engineDir, runtimeDir, proxyPort)`；`newEngine.start(WindowsTunEngine.Mode.parse(mode()))`（内部还有管理员/组件/日志就绪检查）。
9. **提交状态**：`localProxy = newProxy`、`engine = newEngine`、`latencyMs = firstLatency`、`state = CONNECTED`、`connectedAtMs = now`、`lastStats = newProxy.stats().snapshot()`、`lastStatsAtMs = now`、`lastError = ""`；`startTimer()`；记录活动（`"已连接 · 全局模式/智能模式 · 服务器 host:port"`）；`Log.info("已连接：模式=..., 规则版本=..., 本地代理端口=...")`。
10. **失败回滚（`catch (Exception e)`）**：`newEngine.stop()`（若已创建）、`newProxy.close()`、`controlCreatedHere && newControl != null` 时 `newControl.close()` 并把 `this.control = null`；`localProxy = null`、`engine = null`；`state = ERROR`、`lastError = message(e)`、`latencyMs = -1`；记录"连接失败：…"活动；`Log.error`；抛出原 `IOException`（非 IOException 包装为 `new IOException(lastError, e)`）。
    - 复用已有控制连接（`controlCreatedHere == false`）时，失败回滚**不会**关闭该控制连接；新建的控制连接失败时才关闭并置空。

### `disconnect()`

`synchronized (lifecycle)`：

1. `stopTimer()`；
2. 依次取出并置空：`engine`、`localProxy`、`control`；
3. 先 `currentEngine.stop()` → 恢复系统路由/DNS；再 `currentProxy.close()`；最后 `currentControl.close()`（顺序：**Wintun 数据面 → 本地代理 → 控制连接**，与 `RelayApplication` 注释一致）；
4. 若 `state` 为 `CONNECTED`/`CONNECTING`/`ERROR` → `state = DISCONNECTED`；
5. 清零：`latencyMs = -1`、`speedUpBps = 0`、`speedDownBps = 0`、`activeConnections = 0`、`tunneledConnections = 0`、`directConnections = 0`、`connectedAtMs = 0`；
6. 记录活动"已断开 VPN，系统网络已恢复"与日志；不重置 `domains/ports/rulesVersion/serverConfig`（保留最近一次服务器快照供界面显示与下次连接参考）。

### `setMode(String requested)`

`public String setMode(String requested) throws IOException`：

1. 归一化：`"global".equalsIgnoreCase(requested) ? "global" : "smart"`。
2. `synchronized (lifecycle)`；`next.equalsIgnoreCase(mode())` → 直接返回 `next`（幂等）。
3. 若 `state == CONNECTED` 且 `engine`、`localProxy` 都非 null：
   - `previous = mode()`；
   - `currentEngine.restart(WindowsTunEngine.Mode.parse(next))` → `currentProxy.updateMode(LocalProxyServer.Mode.parse(next))`；
   - 任一步抛 `IOException`：尝试 `currentEngine.restart(Mode.parse(previous))` + `currentProxy.updateMode(Mode.parse(previous))` 回滚（回滚失败忽略），然后抛出原异常。
4. `selectedMode = next`；活动文案：全局"已切换到全局模式 · 所有 TCP 流量经服务器，UDP 已阻断"；智能"已切换到智能模式 · 资源规则命中走服务器，其余直连"；`Log.info("模式已切换：" + next)`；返回 `next`。
5. 未连接时只记录 `selectedMode`，下次 `connect()` 按该模式启动。

> 顺序是**先重启数据面、再更新代理模式**：`restart` 会生成新配置/新网卡并按新模式的 UDP 策略启动；数据面启动成功后代理再切到新模式的 `shouldTunnel`。重启窗口约 1–3 秒（见 `README-Windows.txt`）。

> 直连白名单（`DirectBypassDomains`，2026-12-27）由 `LocalProxyServer` 内部维护：智能模式下白名单域名优先于服务器规则直连，全局模式下白名单不生效；`setMode` 只调用 `LocalProxyServer.updateMode` 切换语义，不重建/不清空白名单（切到全局时自然不生效，切回智能立即恢复）。该白名单不进入 `RelayController` 的状态、事件或界面（`RelayUiSource` 无白名单 getter/动作），活动文案仍为“资源规则命中走服务器，其余直连”；详见 `structure/core/DirectBypassDomains.md`。

## 七、服务器权威规则与配置

### `applyServerState(serverDefaultMode, helloRulesVersion, helloConfigVersion, cfg, snapshot, notifyActivity)`

- `serverDefaultMode` 非空白时归一化为 `"global"` 或 `"smart"` 写入 `defaultMode`；
- `serverConfig = cfg`；
- 版本优先取 `snapshot.rulesVersion`，否则 `cfg.rulesVersion`，否则 `helloRulesVersion`；
- 列表优先取 `snapshot`，否则 `cfg`，否则沿用当前 `domains/ports/ipCidrs`；
- 调 `applyRules(version, domains, ports, ipCidrs, notifyActivity)`。

### `applyRules(version, nextDomains, nextPorts, nextCidrs, activityOnChange)`

- `changed = (version != rulesVersion) || !copyOf(nextDomains).equals(domains) || !(nextPorts==null? [] : nextPorts).equals(ports)`（未比较 `ipCidrs`）；
- 更新 `rulesVersion / domains / ports / ipCidrs`（均 `List.copyOf` 防御性拷贝）；
- 若 `localProxy != null`：`localProxy.updateRules(domains, ports)`（异常只记 warn，不让规则事件失败）；
- 若 `changed && activityOnChange`：记录 `"服务器规则已热更新 · v<version> · <N> 个域名"` 活动。
- 注意：**`applyRules` 只在内存 + 本地代理中生效，不写 `client.json`、不重启 `WindowsTunEngine`**。

### `onControlEvent(ApiEvent event)`（控制连接读线程回调）

- 只处理 `ApiMessages.EVENT_RULES_CHANGED`（`"rules.changed"`）：`ApiMessages.mapper().treeToValue(event.data(), RulesSnapshot.class)` → `applyRules(snapshot.rulesVersion(), domains, ports, ipCidrs, true)`；`Log.info("收到服务器规则热更新：v...，域名 N 个")`；解析异常只记 warn。
- 事件回调在 `ControlClient` 的读线程同步执行，必须快速返回（不要在此发起阻塞 `ControlClient.call()`）。

### `addRule(String domain)` / `removeRule(String domain)`

- `synchronized (ruleLock)`；
- 空/空白 → `IllegalArgumentException("请输入要添加的域名" / "缺少要移除的域名")`（`RelayAirFrame` 的规则页 `addRule()` 先做空值即时提示；直接调用 `RelayController.addRule/removeRule` 的异常由 `RelayAirFrame.runAsync` 失败回调显示为页内错误/弹窗）；
- `ControlClient c = ensureControl()`（未连接 VPN 也可操作）；
- `c.rulesAdd(domain.trim())` / `c.rulesRemove(domain.trim())` → 返回 `RulesAddResult` / `RulesRemoveResult`；
- `applyRules(result.rulesVersion(), result.domains(), result.ports(), result.ipCidrs(), false)`（服务器已广播 `rules.changed`，本端的 `onControlEvent` 还会再应用一次；幂等）；
- 活动文案：新增 `"添加 <domain> · 已保存到服务器 · 热更新到 <N> 个通道"` 或 `"已存在 <domain> · 已保存到服务器 · 热更新到 <N> 个通道"`；移除 `"移除 <domain> · …"` 或 `"已不存在 <domain> · …"`（`N = connectedChannelCount()`）；
- 返回 `new RulesSnapshot(result.rulesVersion(), result.domains(), result.ports(), result.ipCidrs())` 供 `RelayAirFrame` 规则页（`source.addRule/removeRule`）使用；原生界面直接使用快照，不再经 JSON HTTP 接口。

### `refreshRules()` / `refreshConfig()`

- `refreshRules()`：`synchronized(ruleLock)`；`ensureControl()` → `rulesList()` → `applyRules(...)` → 返回快照（`RelayAirFrame` 规则页点击刷新、或 `rulesVersion` 变化后自动调用）。
- `refreshConfig()`：`ensureControl()` → `configGet()`；`serverConfig = cfg`；`defaultMode = cfg.defaultMode()==null ? "smart" : cfg.defaultMode()`；返回 `cfg`（`RelayAirFrame` 配置页进入时若 `serverConfig == null` 自动调用，或点“从服务器刷新”）。

### `channels()`

- `ensureControl()` → `channelsList()`；**只保留 `connected=true`** 的通道；
- 判断 Windows 主通道：`clientId == null || blank || "windows".equalsIgnoreCase(clientId)`；
- `ChannelView` 字段映射：
  - `id` = `channelId`；
  - `name` = `"Windows VPN · 主通道"` 或 `"应用通道 · " + clientId`；
  - `kind` = `"本机接管"`（Windows）或 `"应用握手"`；
  - `mode` = 当前 `CONNECTED` 时 `mode()`，否则 `"—"`；
  - `status` = `"在线"`；
  - `detail` = `"已认证 · " + remote + " · 凭据 " + credentialId`。
- `connectedChannelCount()`：若 `control` 已连接，`channelsList()` 统计 `connected=true` 的条数，返回 `Math.max(1, count)`；否则或异常返回 1。

### `ensureControl()`

`private ControlClient ensureControl() throws IOException`（`synchronized (controlLock)`）：

1. `closed` → `IOException("应用已关闭")`；
2. 若 `control != null && control.isConnected()` → 返回它；
3. 否则关闭旧 `control`；检查 `serverConfigured()`（否则 `"尚未配置服务器连接信息，请先导入连接配置"`）与令牌非空（否则 `"客户端令牌缺失，请重新导入连接配置"`）；
4. `new ControlClient(config, token)` → `addEventListener(this::onControlEvent)` → `connect()` → `hello()` → `configGet()` → `rulesList()` → `applyServerState(...)`（`notifyActivity=false`）→ `control = created`；`selectedMode` 为空时设为 `hello.defaultMode()`；
5. 失败：`created.close()` 后抛出（`IOException`/`ControlApiException`）。

> 该连接**不启动 VPN**：未连接时可读取/增删服务器规则、读配置、列通道；原生界面规则页/配置页/通道页在未连接时也会通过 `ensureControl()` 触发它。

## 八、延迟与速率采样

### `startTimer()` / `stopTimer()`

- `startTimer()`：先 `stopTimer()`；`lastStatsAtMs = now`；创建单线程 `ScheduledExecutorService`（daemon，线程名 `shadowrelay-metrics`）；`scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS)`（1 秒后开始，每 1 秒一次）。
- `stopTimer()`：置空并 `shutdownNow()`。

### `tick()`（每秒，在 `shadowrelay-metrics` 线程）

若 `state == CONNECTED && localProxy != null`：

1. `snapshot = current.stats().snapshot()`；`now = now`；`seconds = Math.max(0.2, (now - lastStatsAtMs) / 1000.0)`；
2. `up = snapshot.bytesUp() - lastStats.bytesUp()`；`down = snapshot.bytesDown() - lastStats.bytesDown()`；负数归零；
3. `speedUpBps = Math.round(up / seconds)`；`speedDownBps = Math.round(down / seconds)`（单位为 **字节/秒**）；
4. `activeConnections = (int) snapshot.active()`；`tunneledConnections = current.tunneledActive()`；`directConnections = current.directActive()`；
5. `lastStats = snapshot`；`lastStatsAtMs = now`；
6. `if (++pingCounter >= 2) { pingCounter = 0; Thread.ofVirtual().name("shadowrelay-ping").start(this::pingOnce); }`（约每 2 秒异步 ping 一次）；
7. 任何 `Throwable` 只 `Log.debug("采样指标失败：…")`，不让定时器终止。

否则（未连接）：把 `speedUpBps/speedDownBps/activeConnections/tunneledConnections/directConnections` 全部置 0。

### `pingOnce()`（虚拟线程）

- `pingBusy.compareAndSet(false, true)` 防重入；`state != CONNECTED` 直接返回；
- `ControlClient c = ensureControl()`；`latencyMs = c.ping()`（`call("ping")` 的往返毫秒）；
- 异常：`latencyMs = -1`，`Log.debug("控制通道探活失败：…")`；`finally` 释放 `pingBusy`。
- 延迟在 `connect()` 中先由 `firstLatency = newControl.ping()` 初始化；之后约每 2 秒刷新；控制连接若断开，`ensureControl()` 会重连（可能阻塞到超时），因此 `pingOnce` 放在独立虚拟线程，不阻塞 `tick`。

### 速率与界面显示契约

- 状态字段 `speedUpBps` / `speedDownBps` 是**每秒字节数**（不是比特，也不是每秒帧数）。
- 原生界面 `RelayAirTheme.fmtRate(bytesPerSecond)`：`< 1 MB/s`（`1048576 B/s`）显示 `Math.min(1023, Math.round(v/1024)) + " KB/s"`；`≥ 1 MB/s` 显示 1 位小数 `MB/s`（规则与旧设计稿一致，见 `structure/client/RelayAirTheme.md`）。`RelayAirFrame.updateTopbar` 在未连接且无延迟样本时把上行/下行显示为 `—`。
- `latencyMs`：`-1` 表示尚无样本；`RelayAirTheme.fmtLatency` 对负值显示 `—`，`0 ms` 视为有效样本显示 `0 ms`。
- 速率来自 `RelayStats` 差分，**直连字节也计入**（见 `LocalProxyServer` 文档第八节）。

## 九、主题、活动与提权提示

### `setTheme(String requested)`

- `"dark".equalsIgnoreCase(requested) ? "dark" : "light"`；写 `this.theme`、`uiPreferences.theme`，并 `uiPreferences.save(configDir)`（`relay-ui.json`，原子写）。
- `RelayController` 构造时加载已有主题；`theme()` 由 `RelayUiSource` 暴露；`RelayAirFrame` 构造器用 `source.theme()` 选初始调色板，`tick()` 检测 `source.theme()` 变化后 `applyTheme` 重建，偏好页 `changeTheme` 调 `setTheme` 后立即重建。

### `addActivity(String type, String text)` / `activity()`

- `synchronized (activity)`：`addFirst(new ActivityEvent(nowTime(), type, text))`；`while (activity.size() > 120) removeLast()`。
- `time` 格式 `HH:mm:ss`（本地时区）；`type` 为 `system` / `handshake` / `rules` 等自由字符串；`activity()` 返回副本。
- 事件示例：`system`（启动/连接配置保存/连接失败/模式切换/断开）、`handshake`（正在连接/已连接）、`rules`（服务器规则热更新/添加/移除）。

### `elevateMessage()`

返回固定提示："请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd（或 ShadowRelay.exe）；Wintun 虚拟网卡与系统路由接管必须由管理员权限完成。" 原生界面在“查看处理办法/管理员引导”时通过 `showElevateInfo()` 弹窗显示该消息，**不会自行提权**；用户需手动以管理员启动。

## 十、并发模型与锁顺序

- **`lifecycle`**：`connect`、`disconnect`、`setMode`、`importBootstrap`、`updateConnection` 互斥；持有期间可能做网络握手与进程启动，是粗粒度锁（`RelayAirFrame` 的 `SwingWorker` 后台线程等待连接完成，不阻塞 EDT）。
- **`controlLock`**：`ensureControl` 串行；可能与 `lifecycle` 嵌套（`connect` 内调 `addEventListener`/`ping`/`hello` 不经过 `ensureControl`；但 `tick`/`pingOnce` 在另一个线程调 `ensureControl`，`lifecycle` 未被 `tick` 持有，因此两者不会互相等待同一把锁——`addRule` 持 `ruleLock` 调 `ensureControl` 持 `controlLock`；`onControlEvent` 在读线程调 `applyRules` 不取 `ruleLock`/`controlLock`；`refreshConfig/channels` 调 `ensureControl`）。
- **`ruleLock`**：`addRule/removeRule/refreshRules` 串行；不覆盖 `refreshConfig/channels`。
- **`activity`** 独立锁，只在短临界区内加锁。
- **`pingBusy`**：无锁 CAS。
- **`config` / `state` / `control` / `localProxy` / `engine`** 等 volatile 字段用于跨线程可见性；`tick`、`pingOnce` 与 UI 读取不加 `lifecycle`。
- **`pingCounter`** 只在 `tick` 的定时线程读写，无同步。
- **`lastStats`/`lastStatsAtMs`** 只在 `tick` 线程访问（`startTimer` 重置 `lastStatsAtMs` 在调用线程——`connect` 持有 `lifecycle` 时写，`tick` 首轮在 1 秒后执行，实际无竞争）。

## 十一、错误处理汇总

| 场景 | 行为 |
| --- | --- |
| 未配置服务器 / 无令牌 / 非管理员 / 缺引擎 | `connect()` 抛 `IOException`，`state=ERROR`，`lastError` 为中文提示，界面显示失败 |
| 控制连接 TLS 失败/指纹不匹配 | `TunnelClient` 已包装为"无法与香港服务器建立安全连接：…"；`connect` 捕获后置 `ERROR` |
| `hello/ping/rulesList` 返回业务错误 | `ControlApiException`（`IOException` 子类）→ 捕获 → `ERROR` |
| `LocalProxyServer.start()` 端口被占用 | 第一次失败后第二次换随机回环端口；仍失败则 `ERROR`（消息含原绑定错误） |
| `WindowsTunEngine.start()` 非管理员/缺组件/启动超时 | 抛 `IOException` → `connect` 清理并 `ERROR` |
| 控制连接中途断开 | 读循环失败所有 pending；`pingOnce` 的 `ensureControl` 尝试重建；`state` 仍为 `CONNECTED` 直到用户断开或事件重连失败（`pingOnce` 只把 `latencyMs=-1`，不会自动断开 VPN） |
| 规则操作失败 | `ControlApiException`/`IOException` 由 `RelayAirFrame` 的 `runAsync` 失败回调显示（规则页 `flash`：“添加/移除失败，服务器规则未改变：…”；`refreshLive` 自动刷新失败仅静默）；本地规则状态不变 |
| `localProxy.updateRules` 失败 | 只记 warn；控制器的 `domains/ports` 已更新（本地代理可能与控制器短暂不一致，日志可见） |
| `setMode` 引擎重启失败 | 尝试回滚旧模式，向调用方抛 `IOException`；`RelayAirFrame.chooseMode` 以“切换模式失败”弹窗提示 |
| 活动/日志 | 关键事件都写入活动时间线；日志级别由 `client.json.logging.level` 决定 |

## 十二、已知边界与常见坑

- **仅 Windows Wintun 新入口**：`RelayController` 直接依赖 `WindowsTunEngine` 与 `WindowsSystemProxy`；旧 Linux 终端与 `--menu` 走 `ClientApp`，不经过本类。
- **控制连接与数据面生命周期解耦**：`ensureControl` 必须在未连接时可用；`disconnect()` 会关掉控制连接（`control = null`），之后规则/配置操作会重新建立控制连接（不启动 VPN）。
- **延迟只在 CONNECTED 时刷新**；`latencyMs` 初始 `-1`，失败也 `-1`；不要用 `0` 表示无效（`RelayAirTheme.fmtLatency` 对负值显示 `—`，`0` 是有效延迟）。
- **速率差分的最小时间窗 0.2 秒**：首次 tick 与 `lastStatsAtMs` 可能只差约 1 秒，偶尔因调度抖动出现较大瞬时值，属正常。
- **`received` 速率含直连流量与隧道流量**：`RelayStats` 由 `LocalProxyServer` 的 `FrameRelay`/`pump` 累计，不区分路径。
- **`mode` 的 `selectedMode` 不持久化**：重启应用后 `selectedMode` 为 null（回到"跟随服务器 `defaultMode`"）；普通 `disconnect()` 不清 `selectedMode`（再次连接仍用用户选定的模式）；`importBootstrap`/`updateConnection` → `applyConnection` 会把它重置为 null。`client.json` 不保存用户选定模式；服务器 `defaultMode` 来自 `server.json`（可由服务端 `--default-mode` 或控制台修改）。
- **端口回退不写回 `client.json`**：每次连接都会先试 `proxy.listenPort`（默认 17890）；若长期被占用，每次连接都会回退随机端口（日志与 `windowsTunEngine` 配置中的 `server_port` 是实际端口）。
- **连接/切换并发由 `lifecycle` 串行化**：`RelayAirFrame` 用 `busy` 布尔阻止连接/断开/切模式的重入；若从其它途径并发调用 `connect()`/`setMode()`，`lifecycle` 会串行执行——`connect()` 在 `state == CONNECTED` 时直接返回，`setMode()` 在 `CONNECTED` 时触发模式切换（重启引擎），在 `CONNECTING` 阶段等待前一次 `connect()` 完成后再按 `selectedMode` 处理。不要依赖并发调用的先后语义。
- **会话/单实例**：`RelayController.open` 的第二实例会因 `client.lock` 失败；`RelayApplication` 的 `shadowrelay.noUi=true` 模式下不创建窗口、无退出接口（旧 `/api/quit` 已随 WebUI 删除），需由外部终止进程触发关闭钩子 `controller.close()`。
- **关闭顺序**：`disconnect()` 内部先停 `engine` 再关 `proxy` 最后关 `control`；不要调整成先关代理（代理里可能还有直连连接，且 Wintun 默认路由尚在，先停引擎才能恢复系统网络）。
- **`onControlEvent` 线程约束**：见 `ControlClient` 文档；事件回调中不要做重网络调用。

## 十三、调用关系

- **`Main`**：Windows GUI 默认 / `--ui` → `RelayApplication.run(configPath)` → `RelayController.open`。
- **`RelayApplication`**：`RelayController.open(configPath)`；在 EDT 用 `controller`（作为 `RelayUiSource`）构造 `RelayAirFrame(controller, exit::countDown)`；JVM 关闭钩子调 `disconnect()`+`close()`。
- **`RelayUiSource` / `RelayAirFrame`**：原生界面通过该接口读取状态/getter（`state/lastError/theme/.../serverPin()`）并调用动作（`connect/disconnect/setMode/setTheme/addRule/removeRule/refreshRules/refreshConfig/channels/importBootstrap/updateConnection/elevateMessage/close`）；`RelayController` 实现了接口全部方法（新增 `serverPin()`）。详见 `structure/client/RelayUiSource.java.md`、`RelayAirFrame.md`。
- **`ControlClient`**：`connect` / `hello` / `configGet` / `rulesList` / `ping` / `rulesAdd` / `rulesRemove` / `channelsList` / 事件监听。
- **`LocalProxyServer`**：构造、`start`、`updateRules`、`updateMode`、`stats`、`tunneledActive`、`directActive`、`close`。
- **`WindowsTunEngine`**：`locateEngineDir`、`isAdministrator`、`isAvailable`、`start`、`restart`、`stop`。
- **`WindowsSystemProxy`**（旧）：仅 `restoreIfOwned` 清理旧 PAC 残留。
- **`RelayUiPreferences`**：加载/保存主题（`relay-ui.json`，仅 `light`/`dark`）。
- **`TokenStore` / `ConfigStore` / `Bootstrap` / `ClientConfig` / `Hashes`**：配置与令牌持久化/校验。
- **测试**：本类没有专门的 JUnit 用例；本次通过受控 Wintun 真机联调验证（见 `structure/README.md`）。
