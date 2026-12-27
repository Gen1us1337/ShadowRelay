# MainActivity.java（Android WebView 容器、ShadowBridge 与系统交互）

- 路径：`android/app/src/main/java/org/shadowrelay/android/MainActivity.java`
- 所属包：`org.shadowrelay.android`；`public class MainActivity extends Activity`（非 AppCompat/AndroidX；`android.useAndroidX=false`）
- 角色：加载本地 `file:///android_asset/index.html`（WebView 前端），通过 `ShadowBridge` 暴露状态/动作给 JS；处理 VPN 授权、bootstrap/规则文件选择/导出、通知权限、返回键与系统栏主题。

## 一、字段与常驻

| 常量/字段 | 说明 |
| --- | --- |
| `REQ_VPN=1001`、`REQ_FILE=1002`、`REQ_NOTIFICATION=1003`、`REQ_RULES_IMPORT=1004`、`REQ_RULES_EXPORT=1005` | `onActivityResult`/权限请求码 |
| `web`（`WebView`） | 唯一内容视图；`app = RelayApp.get(this)` |
| `web` 设置 | `setJavaScriptEnabled(true)`、`setDomStorageEnabled(true)`、`setAllowFileAccess(true)`、`setAllowContentAccess(true)`、禁缩放（`setSupportZoom/setBuiltInZoomControls/setDisplayZoomControls(false)`、`setTextZoom(100)`）、`setMediaPlaybackRequiresUserGesture(false)` |
| `WebViewClient.shouldOverrideUrlLoading` | 只允许 `file:///android_asset/` 开头的 URL 由 WebView 加载；**其它 URL 返回 true 被拦截**（当前实现不另启动外部浏览器） |
| `WebChromeClient` | 默认（`new WebChromeClient()`） |
| JS 接口 | `web.addJavascriptInterface(new Bridge(), "ShadowBridge")`；`WebView.setWebContentsDebuggingEnabled(true)`（调试 WebView 已开启，发行也如此） |
| 通知权限 | `Build.VERSION.SDK_INT >= 33` 且未授予 `POST_NOTIFICATIONS` → `requestPermissions(..., REQ_NOTIFICATION)`（拒绝不影响 VPN） |

## 二、`onCreate`

1. `app = RelayApp.get(this)`；`applySystemBars(app.config().theme)`。
2. 创建 `WebView`（透明背景）；配置 settings/WebChromeClient/WebViewClient/JS 接口；`setContentView(web)`；`web.loadUrl("file:///android_asset/index.html")`。
3. 请求通知权限（Android 13+，未授予时）。
4. `onDestroy`：`web.removeJavascriptInterface("ShadowBridge")` 后 `super.onDestroy()`。

### `applySystemBars(String theme)`

- `bg = ThemeColors.background(theme)`；`setStatusBarColor(bg)`、`setNavigationBarColor(bg)`；
- `ThemeColors.isLight(theme)` 时给 `DecorView.systemUiVisibility` 加 `SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR`，否则清掉；
- 由 `onCreate`（初始主题）和 `Bridge.setTheme`（切主题时 `runOnUiThread`）调用；主题切换不重建 WebView（同 `configChanges` 保持）。

## 三、VPN 控制

### `toggleVpn()`

1. `app.isVpnRunning() || app.isVpnStarting()` → `startService(Intent(ShadowVpnService).setAction(ACTION_STOP))`；`app.log("正在断开 VPN…")`；返回。
2. `!app.isConfigured()` → `app.clearError()`；`app.log("请先导入 client-bootstrap.json")`；`toast("请先在“设置”里导入 client-bootstrap.json")`；返回。
3. `app.clearError()`；`Intent prepare = VpnService.prepare(this)`：
   - 非 null → `startActivityForResult(prepare, REQ_VPN)`（系统 VPN 授权弹窗）；
   - null → 已授权 → `launchVpn()`。

### `launchVpn()`

- `app.setVpnStarting(true)`；`app.clearError()`；`app.log("正在启动 VPN…")`；`startForegroundService(Intent(this, ShadowVpnService).setAction(ACTION_START))`。
- 服务端 bootstrap（`ShadowVpnService.bootstrap`）再处理 ping/syncRules/startProxy/establish。

### `onActivityResult`

- `REQ_VPN`：`RESULT_OK` → `launchVpn()`；否则 `app.setVpnStarting(false)`、`clearError()`、`log("未获得 VPN 权限")`、toast“必须允许 ShadowRelay 创建 VPN 连接才能代理全部浏览器”。
- `REQ_FILE`（bootstrap）：`readUri(data.getData())` → `app.importBootstrap(text)` → toast `"导入成功：host:port · 规则 N 条"`；异常 → `log("导入失败：…")`、toast。
- `REQ_RULES_IMPORT`：`readUri` → 若 `app.isBusy()` toast“正在处理其他操作，请稍候再导入规则”；否则 `app.importRulesAsync(text)` + toast“正在导入规则…将先热同步到服务器/将保存到本机”；读取异常 → `log("规则文件读取失败：…")`、toast。
- `REQ_RULES_EXPORT`：`writeRulesExport(uri)`；异常 → `log("规则文件导出失败：…")`、toast。

## 四、文件选择与读写

- `pickBootstrap()` / `pickRulesImport()`：`Intent(ACTION_OPEN_DOCUMENT)` + `CATEGORY_OPENABLE` + `setType("*/*")` + `startActivityForResult(..., REQ_FILE / REQ_RULES_IMPORT)`。
- `exportRules()`：`!app.isConfigured()` → log/toast“请先导入 client-bootstrap.json 后再导出规则”；`app.isBusy()` → toast“正在处理其他操作，请稍候”；否则 `Intent(ACTION_CREATE_DOCUMENT)` + `CATEGORY_OPENABLE` + `setType("application/json")` + `EXTRA_TITLE="shadowrelay-rules.json"` + `REQ_RULES_EXPORT`。
- `writeRulesExport(Uri)`：`app.exportRulesJson()` → `getContentResolver().openOutputStream(uri, "wt")`（null → `IllegalStateException("无法写入所选文件")`）→ 写 UTF-8 + `\n` + flush；`log("已导出分流规则 JSON：N 个域名，端口 …")`；toast“已导出当前规则：N 个域名”。
- `readUri(Uri)`：`openInputStream`；8 KiB 缓冲读取，超过 512 KiB 抛 `IllegalArgumentException("导入文件过大（超过 512 KiB）")`；返回 UTF-8 字符串；null 流 → `IllegalArgumentException("无法读取所选文件")`。
- bootstrap 导入要求**先断开 VPN**（`RelayApp.importBootstrap` 自身也会在 `vpnRunning/vpnStarting` 时抛“请先断开 VPN 再导入连接配置”；`MainActivity` 的 toast 异常文本会显示该消息）。

## 五、`ShadowBridge`（`@JavascriptInterface`）

`public final class Bridge`（内部类，非 static，可访问 `MainActivity.this`/`app`）：

| 方法 | 行为 |
| --- | --- |
| `String getState()` | 直接返回 `app.stateJson()`（在 WebView JS 桥线程同步调用；JSON 字符串） |
| `void toggleVpn()` | `runOnUiThread(MainActivity.this::toggleVpn)` |
| `void pickBootstrap()` | `runOnUiThread(this::pickBootstrap)` |
| `void pickRules()` | `runOnUiThread(this::pickRulesImport)` |
| `void exportRules()` | `runOnUiThread(this::exportRules)` |
| `void addDomain(String domain)` | 直接 `app.addDomainAsync(domain)`（`RelayApp` 内部同步/串行 worker） |
| `void removeDomain(String domain)` | 直接 `app.removeDomainAsync(domain)` |
| `void setPorts(String ports)` | 直接 `app.setPortsAsync(ports)` |
| `void testNode()` | 直接 `app.testNodeAsync()` |
| `void setTheme(String theme)` | `app.setTheme(theme)`；`runOnUiThread(() -> applySystemBars(theme))` |

- JS 侧调用：`window.ShadowBridge.getState()/toggleVpn()/pickBootstrap()/pickRules()/exportRules()/addDomain()/removeDomain()/setPorts()/testNode()/setTheme()`（桥名 `ShadowBridge`）。
- **JS 桥线程 ≠ UI 线程**：`getState` 在 JS 调用线程直接读 `RelayApp`（volatile/同步保护）；需要启动 Activity/弹窗/Dialog 的方法都 `runOnUiThread`；`addDomainAsync` 等只改 `RelayApp` 状态（内部同步/worker），无需 UI 线程（不直接触碰 View）。
- `toast(String)`（原生→JS）：`web.post(() -> web.evaluateJavascript("window.onNativeToast && window.onNativeToast(" + JSONObject.quote(message) + ")", null))`。

## 六、返回键与系统栏

- `onBackPressed()`：若 `web == null` → `super.onBackPressed()`；否则 `web.evaluateJavascript("(window.handleAndroidBack && window.handleAndroidBack()) ? '1' : '0'", value -> { if (!"\"1\"".equals(value)) finish(); })`——JS 的 `handleAndroidBack` 先关抽屉、再回概览；都不处理时返回 `0`，原生 `finish()` 退出 Activity（仅关闭界面，不停止 VPN 服务；VPN 由用户/系统/VPN 服务管理）。
- 主题与系统栏：见上 `applySystemBars` / `ThemeColors`。
- 清单 `configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|uiMode"`：旋转/尺寸/键盘/暗色模式变化不重建 Activity/WebView。

## 七、调用关系

- **`RelayApp`**：`get(this)`、`config().theme`、`isVpnRunning/isVpnStarting/isConfigured/isBusy`、`setVpnStarting/clearError/log/importBootstrap/importRulesAsync/exportRulesJson/exportRulesJson`、`addDomainAsync/removeDomainAsync/setPortsAsync/testNodeAsync/setTheme/stateJson`。
- **`ShadowVpnService`**：通过 `Intent` 启动/停止（`ACTION_START/ACTION_STOP`）；`VpnService.prepare` 授权结果。
- **`ThemeColors`**：系统栏颜色/浅色标志。
- **`WebView` + assets**：`index.html`/`app.js`/`style.css`；JS 侧接口与状态字段见 `structure/android/Assets.md`。
- **`RelayConfig` / `RulesFile`**：不直接调用（经 `RelayApp`）。

## 八、注意点与已知限制

1. **`WebView.setWebContentsDebuggingEnabled(true)` 始终开启**（包括 release）；可通过 `chrome://inspect`/adb 调试 WebView；不希望生产环境开启时需改动（本次未改）。
2. **非本地 URL 导航被拦截**（`shouldOverrideUrlLoading` 返回 true），但**不会**自动跳转外部浏览器；WebView 只加载本地资产。
3. **`getState` 的同步 JSON**：JS 每 450 ms 轮询一次（`setInterval(refreshState, 450)`，见 `Assets.md`）；WebView 桥线程读取 `RelayApp.stateJson()`；`logs` 只返回最近 120 行，避免过大。
4. **`onBackPressed` 已废弃（API 33+）**：当前 `androidx=false`，没有迁移 OnBackPressedDispatcher；行为见上。返回键不会停止 VPN。
5. **`pickBootstrap`/`pickRulesImport` 用 `*/*`**：系统文件选择器可任选文件；解析由 `RelayApp`/`RulesFile` 校验；读取上限 512 KiB。
6. **导入 bootstrap 前需断开 VPN**：`RelayApp.importBootstrap` 内检查；`MainActivity` 的失败 toast 会显示“请先断开 VPN 再导入连接配置”。
7. **规则导出需要已配置**（`isConfigured()`，即含 domains/ports/token 等）；未配置时提示先导入连接配置。
8. **无网络权限动态请求**：`INTERNET` 为安装时权限；`POST_NOTIFICATIONS` 仅 Android 13+ 运行时请求，拒绝不影响 VPN（但通知可能不显示）。
9. **Activity 与 Service 生命周期**：划掉任务/返回退出 Activity 不停止 `ShadowVpnService`（服务独立运行）；VPN 停止由 `toggleVpn` 发 `ACTION_STOP`、系统撤销（`onRevoke`）或系统设置完成。
10. **无自动化测试/UI 测试**：WebView 交互与原生桥依赖手工真机清单（见 `android/README.md`）；目前只有编译与 APK 检查记录。
11. **`AndroidManifest.xml` 的 `android:exported`**：`MainActivity` launcher exported；`ShadowVpnService` exported 但受 `BIND_VPN_SERVICE` 权限保护（只有系统可绑定）。
