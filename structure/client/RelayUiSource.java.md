# RelayUiSource.java（Relay Air 原生界面与业务控制器之间的最小接口）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayUiSource.java`
- 所属模块：`shadowrelay-client`（包级接口 `interface RelayUiSource`，非 `public`）
- 本次新增：把原生 Swing 界面（`RelayAirFrame`）与业务控制器（`RelayController`）解耦；生产实现是 `RelayController`，测试可注入内存 Mock（`RelayAirPreviewTest.MockSource`），从而在不启动 Wintun、不连接服务器的情况下渲染全部页面状态。

## 一、定位

```java
interface RelayUiSource {
    RelayController.State state();
    ...
}
```

- 只声明**状态读取 + 业务动作**的最小集合，不暴露 Socket/进程/文件写入等实现细节；`RelayAirFrame` 的所有数据都从 `RelayUiSource` 读取、所有动作都经它触发（在 `SwingWorker` 后台线程执行）。
- 生产实现：`public final class RelayController implements AutoCloseable, RelayUiSource`（见 `structure/client/RelayController.md`）。
- 测试实现：`RelayAirPreviewTest.MockSource`（见 `structure/client/RelayAirPreviewTest.md`）。
- 界面不再通过 HTTP/JSON API 或 WebView 取数据（原 `RelayWebServer`、`RelayEdgeLauncher` 已删除）；本接口就是 UI 层与控制器之间的全部契约。

## 二、读取方法（`RelayAirFrame` 在 EDT 上直接调用）

| 方法 | 返回 | 说明 / 对应 `RelayController` 字段或方法 |
| --- | --- | --- |
| `state()` | `RelayController.State` | `DISCONNECTED / CONNECTING / CONNECTED / ERROR`；用于状态卡、页面刷新判定 |
| `lastError()` | `String` | 最近错误文案（连接失败/操作失败后显示在连接页/弹窗） |
| `theme()` | `String` | `"light"` / `"dark"`；`RelayAirFrame.tick()` 中发现变化会切换主题并重建 |
| `isAdministrator()` | `boolean` | `WindowsTunEngine.isAdministrator()`；决定是否显示管理员引导 |
| `engineAvailable()` | `boolean` | `sing-box.exe` + `wintun.dll` 是否存在 |
| `serverConfigured()` | `boolean` | host + 64 hex 指纹 + 非空令牌；未配置时连接页显示 `SetupHero` |
| `serverHost()` / `serverPort()` | `String` / `int` | 服务器地址与端口 |
| `serverPinMasked()` | `String` | 指纹掩码（前 8 + `…` + 后 4 大写；过短为 `—`），用于只读展示 |
| `serverPin()` | `String` | **完整证书 SHA-256**（不是秘密，用于“手动填写连接信息”对话框回填）；`RelayController.serverPin()` 返回 `config.server.tlsCertSha256` 或空串 |
| `mode()` | `String` | 当前模式（`selectedMode` 或 `defaultMode`） |
| `defaultMode()` | `String` | 服务器默认模式 |
| `latencyMs()` | `long` | 最近一次控制 `ping` 的毫秒数；`-1` 表示无样本 |
| `speedUpBps()` / `speedDownBps()` | `long` | 上行/下行速率（**字节/秒**，`RelayStats` 每秒差分） |
| `activeConnections()` / `tunneledConnections()` / `directConnections()` | `int` | 最近一次 `tick` 采样的连接数 |
| `connectedSeconds()` | `long` | 已连接秒数（仅 CONNECTED 时非 0） |
| `rulesVersion()` | `long` | 服务器规则版本 |
| `domains()` / `ports()` / `ipCidrs()` | `List<String>` / `List<Integer>` / `List<String>` | 服务器规则快照（内存） |
| `activity()` | `List<RelayController.ActivityEvent>` | 活动时间线（新→旧，最多 120 条） |
| `serverConfig()` | `ApiMessages.ConfigData` | 最近一次 `config.get` 结果（可能为 null） |
| `configPath()` / `configDir()` / `engineDir()` | `Path` | 本地路径展示（连接配置、配置目录、引擎目录） |
| `loadToken()` | `String` | 读取独立令牌文件内容（失败返回 `""`）；用于手动对话框令牌回填 |

## 三、动作方法（`RelayAirFrame` 通过 `runAsync` 在后台线程调用；抛 `IOException`）

| 方法 | 行为（生产实现） | UI 触发位置 |
| --- | --- | --- |
| `connect()` | `RelayController.connect()`（连接服务器 + 启动本地代理 + Wintun） | 连接页“开启 Windows VPN / 重试连接” |
| `disconnect()` | 停止引擎/代理/控制连接，恢复系统网络 | 连接页“断开 VPN”；退出流程 |
| `setMode(String)` | 智能/全局切换（会重启 Wintun 数据面） | 连接页模式卡 `chooseMode` |
| `addRule(String)` | 服务器 `rules.add`，返回 `RulesSnapshot` | 分流规则页“添加到服务器” |
| `removeRule(String)` | 服务器 `rules.remove`，返回 `RulesSnapshot` | 规则行“移除” |
| `refreshRules()` | 读取最新服务器规则，返回 `RulesSnapshot` | 规则页刷新按钮 / 版本变化自动刷新 |
| `refreshConfig()` | `config.get`，返回 `ConfigData` | 配置页“从服务器刷新”/首次自动加载 |
| `channels()` | 读取当前在线通道，返回 `List<ChannelView>` | 通道页进入/刷新 |
| `setTheme(String)` | 保存 `relay-ui.json` 并更新内存主题 | 偏好页主题选择 |
| `elevateMessage()` | 返回管理员启动提示（不自行提权） | “查看处理办法/管理员引导” |
| `importBootstrap(String json)` | 校验 bootstrap 后保存连接信息与令牌（清空本地规则副本） | 首次启用/偏好页“导入 bootstrap…” |
| `updateConnection(host, port, pin, token)` | 校验并保存连接信息与令牌 | 手动填写对话框“保存并应用” |
| `close()` | 关闭控制器（释放实例锁等） | 退出流程（`requestExit` 先 `disconnect` 再 `close`） |

所有可能耗时/阻塞的动作（连接、规则同步、通道读取、配置读取、bootstrap 导入、连接信息保存）都必须在后台线程执行；`RelayAirFrame.runAsync(Callable, success, failure)` 用 `SwingWorker` 包装，成功/失败回调回到 EDT。

## 四、线程与所有权约定

- **读取**：`RelayAirFrame` 的构造、`showPage`、`rebuildContent`、`tick()` 都在 EDT，直接调用 `state()/theme()/...`，实现方需保证这些 getter 线程安全（`RelayController` 用 `volatile` 字段与 `List.copyOf` 快照）。
- **动作**：`SwingWorker.doInBackground` 调 `connect/setMode/addRule/...`；完成回调在 EDT 更新 `busy`、`lastState` 并重建页面；失败回调显示 `JOptionPane` 或页内错误文本。
- **主题**：`RelayAirFrame.changeTheme` 在 EDT 调 `source.setTheme(next)` 后立即 `applyTheme(next)` 重建；生产实现 `RelayController.setTheme` 同步写 `relay-ui.json`，不会抛 `IOException`（失败静默）。
- **`theme()` 变化检测**：`tick()` 每秒检查一次，若与当前帧主题不同（例如其它途径改了 controller 主题），自动 `applyTheme`。
- **`loadToken()` 在 EDT 调用**：读取小令牌文件；生产实现吞掉 IOException 返回空串，不阻塞。
- **`serverConfig()` 返回 `ApiMessages.ConfigData`**（不可变 record）；不要修改。
- 接口不提供 `quit()`：退出由 `RelayAirFrame.requestExit()` 调 `disconnect()` + `close()` 后执行 `onExit`（`RelayApplication` 的 `exit.countDown()`）。

## 五、与旧界面的区别（迁移时注意）

| 旧 WebUI 结构 | 新原生结构 |
| --- | --- |
| 前端 `app.js` 每秒 `GET /api/status` | `RelayAirFrame` 的 `javax.swing.Timer(1000, tick)` 直接读 `RelayUiSource` |
| `RelayWebServer` 校验 `X-SR-Token`、解析 JSON | 无 HTTP 服务、无 token、无 JSON 编解码（`ApiMessages` DTO 直接传递） |
| `POST /api/rules/add`、`/api/rules/remove` 等 | 直接 `source.addRule/removeRule/...`（后台线程） |
| `/api/preferences` | `source.setTheme(...)` |
| `/api/status.theme` 决定主题 | `source.theme()` + `RelayAirFrame.tick()` 检测变化 |
| `POST /api/quit` | `RelayAirFrame.requestExit()` → `onExit.run()` |
| 前端 `?mock=1` 演示数据 | `RelayAirPreviewTest.MockSource`（测试内，不随应用打包） |

旧 `structure/client/RelayWebServer.md`、`RelayEdgeLauncher.md`、`structure/client-web/*` 已随源码删除，不再有效。

## 六、常见坑

1. **接口是包级**：`RelayAirFrame`、`RelayController` 与测试 `RelayAirPreviewTest`（含 `MockSource`）同在 `org.shadowrelay.client` 包；跨包无法实现/调用。新增实现类需放在同包。
2. **动作必须在后台线程**：`connect()` 可能耗时数秒（TLS、握手、引擎启动），在 EDT 直接调用会冻结界面；统一用 `runAsync`。
3. **`busy` 由 `RelayAirFrame` 自己维护**：`source` 没有 busy 状态；界面通过 `busy` 布尔值与按钮禁用/重建防止重复提交（连接、断开、切模式、规则增删、bootstrap/手动保存）；`RelayApp` 的 Android 端有相似但独立的 `busy`。
4. **`state()` 可能在动作完成后与预期不同**：`connect()` 失败会抛异常并把控制器置 `ERROR`；`RelayAirFrame` 在失败回调里重置 `lastState = source.state()` 后重建，显示错误状态。
5. **`serverPin()` 返回完整指纹**：只用于手动对话框回填；界面其他位置只显示 `serverPinMasked()`。不要把完整指纹写日志。
6. **不要给接口加与 UI 无关的方法**（如直接操作 Socket/进程）：保持 UI 与控制器边界清晰；新增 UI 状态先考虑是否可从现有 getter 派生。
7. **测试 Mock 需同步接口**：接口增删方法时，`RelayController` 与 `RelayAirPreviewTest.MockSource` 都要更新，且更新 `RelayAirPreviewTest` 的截图覆盖。
