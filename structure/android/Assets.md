# Android assets 与资源（WebView 四主题界面）

- 路径：`android/app/src/main/assets/`（`index.html`、`style.css`、`app.js`、`icon-128.png`、`icon-256.png`、`mascot-dragon.png`、`mascot-claude.png`）与 `android/app/src/main/res/`（`mipmap-*/ic_launcher.png`、`drawable/ic_notification.xml`、`values/strings.xml`、`values/styles.xml`）。
- 加载方式：`MainActivity` 用 `WebView.loadUrl("file:///android_asset/index.html")`；页面只加载本地 assets，**无任何 CDN/远程字体/远程图片/网络请求**。
- **与桌面 Relay Air 无关**：桌面 `shadowrelay-client` 已改为 Swing/Java2D 原生 `RelayAirFrame`（两主题、无 WebView）；Android 仍是 WebView + 四主题 Web 前端（`neon`/`frost`/`noir`/`lilac`），两套 UI 的文档不要混用。

## 一、`index.html`（页面骨架）

- `<head>`：`<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover, maximum-scale=1">`、`<meta name="theme-color" content="#050A14">`、`<title>ShadowRelay</title>`、`<link rel="stylesheet" href="style.css">`；末尾 `<script src="app.js">`。
- 内联 SVG `<symbol>` 图标集：`ic-menu`、`ic-grid`、`ic-routes`、`ic-settings`、`ic-logs`、`ic-globe`、`ic-plus`、`ic-close`、`ic-shield`、`ic-upload`、`ic-wifi` 等（供 `<svg class="ic"><use xlink:href="#ic-..">` 使用）。
- `#splash`：启动过场（overline `S E C U R E   R E L A Y   ·   A N D R O I D`、`splash-word`“ShadowRelay”+ `splash-pen` 书写动画、tagline“安全 · 轻量 · 透明”、`splash-bar`、caption“正在编织你的加密通道…”）；`app.js` 启动 2.7 秒后加 `hide` 类并在 650 ms 后移除节点。
- `#drawer-scrim` + `aside#drawer`（侧栏抽屉）：logo `icon-128.png`、看板娘 `mascot-dragon.png`/`mascot-claude.png`、4 个导航项 `data-nav="overview|rules|settings|logs"`（概览/分流规则/连接设置/运行日志；规则项带 `#drawerRuleCount`）。
- `#app`：顶栏（`#menuBtn`、`#pageTitle`、`#pageSubtitle`、状态药丸 `#statusPill`+`#statusText`、`#activity` 活动条）、`main#main` 四个 `.page`：
  - `#page-overview`（概览）：hero（`#heroTitle`、`#heroSub`、看板娘 `mascot-dragon.png`/`mascot-claude.png`、`#connectBtn`/`#connectSpinner`/`#connectText`、`#testBtn`）、统计卡片（`#statActive`、`#statTotal`、`#statUp`、`#statDown`）、节点卡（`#nodeTag`、`#nodeServer`、`#nodeLatency`）、分流规则预览（`#rulePreviewText`、`#previewChips`、`data-goto="rules"` 的“管理规则”）、看板娘助手卡（`mascot-claude.png`、`#assistantTip`）。
  - `#page-rules`（分流规则）：独立规则文件卡（`#importRulesBtn`“导入规则 JSON”、`#exportRulesBtn`“导出当前规则”）、端口编辑（`#portsInput`、`#applyPortsBtn`）、域名添加（`#domainInput`、`#addDomainBtn`）、`#ruleBusyHint`、列表头 `#ruleListCount`、`#rulesList`。
  - `#page-settings`（连接设置）：连接配置卡（`#setServer`、`#setFingerprint`、`#setPorts`、`#setLatency`、`#importBtn`“导入 client-bootstrap.json”、`#settingsTestBtn`“测试节点”）、外观主题（4 个 `.theme-option[data-theme=neon|frost|noir|lilac]`，名称 01 霓虹玻璃 / 02 晴空霜光 / 03 绯月典藏 / 04 紫罗兰星轨）、关于 · 方案 A 卡。
  - `#page-logs`（运行日志）：日志卡（`#logText`）。
- `#toast`：全局 toast 文本容器（`toast()` 控制 `.show`）。
- 所有动态内容由 `app.js` 写入；不引用外部地址。

## 二、`style.css`（四主题样式）

- 默认主题 `neon` 的 CSS 变量定义在 `:root`（`--bg #050A14`、`--bg2 #08172E`、`--bg-deep #02050B`、`--card`、`--border`、`--text`、`--muted`、`--accent #00E5FF`、`--accent-2 #38BDF8`、`--accent-3 #8B5CF6`、`--success`、`--warning`、`--danger`、`--hero1/hero2/hero-border`、`--input-bg`、`--btn-secondary*`、`--glow1/2/3`、`--sidebar1/2`、`--shadow`、`--scrim`、`--live`、`--log-bg/log-text` 等）。
- 主题覆盖：`body[data-theme="frost"]`（浅蓝霜白，`--bg #EAF3FF`）、`body[data-theme="noir"]`（象牙暖纸，`--bg #F5EBDD`）、`body[data-theme="lilac"]`（暮紫，`--bg #120F2E`）；由 `app.js.applyThemeDom(theme)` 设置 `body[data-theme]` 与 `meta[name=theme-color]`（与 `ThemeColors` 的系统栏色一致）。
- 关键布局/组件：`#app`、`#main`、`.page { display:none }` / `.page.active { display:block; animation: pageIn .28s }`、`.card`、`.stat-grid`/`.stat-card`、`.status-pill.ok/.warn/.err/.off`、`.btn.primary/.ghost/.secondary/.small`、`.spinner`、`.activity-line`、`#drawer`（`position:fixed; left:0; width:84vw; max-width:310px; transform:translateX(-106%)`；`.open` 滑入）、`#drawer-scrim`、`#splash`（`z-index:100`、`.hide` 淡出）、`#toast`、`#logText`。
- 动画 keyframes：`spin`、`pageIn`、`pulse`、`trace`（书写揭示）、`pen`（笔尖移动）、`bar`（进度条）、`activity`（活动条）。
- 响应式：`@media (max-width: 365px)` 窄屏调整；`@media (min-width: 720px)` 平板/横屏 4 列/双列布局；`@media (prefers-reduced-motion: reduce)` 减弱动画。
- 看板娘：`index.html` 通过 `<img>` 引用 `mascot-dragon.png`/`mascot-claude.png`（抽屉、概览 hero、助手卡），CSS 负责圆形裁切/定位；应用图标 `icon-128.png`（抽屉 logo）；`res/mipmap-*/ic_launcher.png` 为各密度桌面图标（龙娘头像）。
- 与 Java 的对应：`ThemeColors`（系统栏背景/浅色标志）、`app.js` 的 `applyThemeDom`/`selectTheme`。

## 三、`app.js`（WebView 前端逻辑，404 行，IIFE）

运行环境：Android WebView（Chromium）；本地文件；无第三方库、无打包。启动：

```js
var bridge = window.ShadowBridge || null;
var mockMode = !bridge;
...
bindEvents();
if (mockMode) { state = mockState(); /* 支持 ?theme= / ?page= */ render(); }
else { refreshState(); setInterval(refreshState, 450); }
setTimeout(() => { splash.classList.add("hide"); setTimeout(remove splash, 650); }, 2700);
```

- **`bridge`**：`window.ShadowBridge`（由 `MainActivity` 注入）；不存在时进入浏览器预览 mock 模式（`mockState()`：configured=true、vpnRunning=false、theme=neon、host `hk.shadowrelay.example`、12 个域名、`[443,80]`、统计、示例日志；支持 `?theme=neon|frost|noir|lilac`、`?page=overview|rules|settings|logs`）。
- **状态与轮询**：`refreshState()` 调 `bridge.getState()` 取 `RelayApp.stateJson()` 并 `JSON.parse` → `render()`；真实设备每 450 ms 轮询。
- **主题**：`applyThemeDom(theme)` 归一化四主题并设 `body[data-theme]`、`meta[name="theme-color"]`、`.theme-option.active`；`selectTheme(theme)` 调 `applyThemeDom` + `bridge.setTheme(theme)`（mock 模式改 `state.theme`）+ toast“已切换主题：霓虹玻璃/晴空霜光/绯月典藏/紫罗兰星轨”。
- **导航**：`setPage(page)` 切 `.page.active`、`#pageTitle`/`#pageSubtitle`、`.nav-item.active`、滚动到顶、关闭抽屉；`handleAndroidBack()`：抽屉开着→关并返回 true；非概览→回概览返回 true；否则 false（`MainActivity.onBackPressed` 据此决定是否 `finish()`）。
- **写操作（全部委托 `ShadowBridge`）**：
  - 连接/断开：`handleConnect()` → `bridge.toggleVpn()`（未配置且未运行时跳设置页 + toast；`isBusy()` 时忽略）；
  - 测试节点：`handleTest()` → `bridge.testNode()`（未配置 toast；busy 忽略）；
  - 导入 bootstrap：`handleImport()` → busy/已连接时 toast“请先断开 VPN 再导入连接配置”；否则 `bridge.pickBootstrap()`；
  - 导入规则：`handleImportRules()` → busy 时 toast busyText；否则 `bridge.pickRules()`；
  - 导出规则：`handleExportRules()` → 未配置 toast；busy toast；否则 `bridge.exportRules()`；
  - 添加域名：`handleAddDomain()` → busy 提示 / `validateDomain` / 重复检查 → `bridge.addDomain(d)` 并清空输入（mock 模式直接改 `state` 并 `render()`）；
  - 移除域名：`handleRemoveDomain(domain)` → busy / 至少保留一个域名 → `bridge.removeDomain(domain)`；
  - 应用端口：`handleApplyPorts()` → busy / `validatePorts` → `bridge.setPorts(ports.join(","))`。
- **校验（前端仅提示，最终以 Java 侧为准）**：`validateDomain`（trim/lower、去 `*.`、去尾点、≤253、正则、拒绝 IPv4/`..`）；`validatePorts`（按 `[,\s]+` 拆分、整数 1–65535、去重升序、非空）。
- **`render()` 关键规则**：
  - 状态药丸：`running → ok`；`starting || busy → warn`；`lastError → err`；否则 `off`；文本：已连接/连接中…/处理中…/未连接；`#activity` 在 starting/busy 时激活。
  - Hero 文案随 `running/configured` 变化；按钮文本：断开连接/正在连接…/启动安全通道/去设置导入；`connectBtn` 在 starting/busy 时禁用；`testBtn` 在未配置/starting/busy 时禁用。
  - 统计 `active/total/up/down`（`fmtBytes` 到 KB/MB/GB/TB，>=100 取整、否则 1 位小数）。
  - `ruleLocked = busy || starting`：锁定规则输入框/添加/应用端口/导入规则按钮；`exportRulesBtn` 未配置时禁用；`ruleBusyHint` 文案按连接态/忙碌态切换。
  - 规则列表：按 `domains.join("|") + locked + running` 生成 key，变化才重绘；每行 `data-remove` 由事件委托触发 `handleRemoveDomain`。
  - 节点（`nodeServer/nodeLatency/nodeTag`）、规则预览（前 5 个 chip + `+N`）、看板娘助手文案（运行中“N 条规则已经热同步到节点啦”/已配置“随时可以启动”/未配置“导入连接配置后…”）。
  - 设置页（`setServer/setFingerprint` 前 12…后 8 位、`setPorts/setLatency`、`importBtn`/`settingsTestBtn` 禁用规则）、日志（`logText` 内容变化时才更新，日志页时自动滚到底）。
  - 错误与通知：`state.lastError` 变化才 toast 一次；`state.lastNotice` + `noticeSeq` 变化才 toast（避免重复）。
- **原生回调钩子**：`window.onNativeToast(message)`（toast + `refreshState()`）、`window.goPage`（`setPage`）、`window.refreshState`、`window.handleAndroidBack`（返回 bool）。
- **mock 模式**：`handleConnect` 在无 bridge 时只切换 `state.vpnRunning` 并追加 `[预览]` 日志；测试/导入/导出按钮在 mock 下 toast“[预览]…”；不发起任何网络请求。

## 四、资源文件

| 文件 | 说明 |
| --- | --- |
| `assets/icon-128.png`、`assets/icon-256.png` | 应用图标（龙娘头像；`drawer-logo` 引用 128；PWA/图标尺寸备用） |
| `assets/mascot-dragon.png`、`assets/mascot-claude.png` | 看板娘素材（透明底头像，手机比例裁切；抽屉、概览 hero、助手卡） |
| `res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` | 桌面/启动器图标（各密度） |
| `res/drawable/ic_notification.xml` | 前台通知小图标（`ShadowVpnService.buildNotification` 用） |
| `res/values/strings.xml` | `app_name = ShadowRelay` |
| `res/values/styles.xml` | `ShadowRelayTheme`（父 `@android:style/Theme.Material.NoActionBar`）：`windowBackground`/`statusBarColor`/`navigationBarColor` `#050A14`、`windowLightStatusBar=false`、`windowLightNavigationBar=false`、`colorAccent=#38BDF8`、`fontFamily=sans` |

## 五、调用关系

- `MainActivity`：`WebView.loadUrl("file:///android_asset/index.html")`；JS 调用 `ShadowBridge`（`getState` 返回 `RelayApp.stateJson()`）；原生→JS `onNativeToast`；返回键 `handleAndroidBack`。
- `ThemeColors` ↔ `style.css`/`app.js` 的主题色（三处同步）。
- `RelayApp.stateJson()` 的字段对应 `render()` 读取的 `state` 结构（`configured/vpnRunning/vpnStarting/busy/busyText/lastError/lastNotice/noticeSeq/latency/theme/host/port/fingerprint/domains/ports/stats{active,total,up,down}/logs`）。
- 资源只被 Android WebView/系统使用；不参与桌面 `shadowrelay-client` 的打包（桌面 UI 在 `shadowrelay-client/src/main/java/org/shadowrelay/client/RelayAir*.java`，图标在 `assets/icon-256.png`）。

## 六、注意点

1. **不要与桌面原生 UI 混淆**：`android/app/src/main/assets/`（WebView、四主题、Web UI）与 `shadowrelay-client`（Swing/Java2D 原生、浅/暗两主题）是两套独立实现；任务“检查其他客户端实现”时 Android 是旧 WebView 方案，结构文档只用于 Android。
2. **JS 与原生桥契约**：桥名 `ShadowBridge`；方法签名见 `structure/android/MainActivity.md`；`getState()` 返回 JSON 字符串；`addDomain/removeDomain/setPorts/testNode/setTheme` 为同步 void 调用，结果通过下一次 `getState()` 轮询体现；`toggleVpn/pickBootstrap/pickRules/exportRules` 触发原生 UI/文件选择。
3. **4 个主题的 CSS 与 Java（`ThemeColors`）必须保持一致**；新增/改主题需同步 `RelayConfig.isTheme`、`ThemeColors`、`app.js.applyThemeDom`/`selectTheme`、`style.css`、`index.html` 的 `.theme-option` 与本文档。
4. **轮询间隔 450 ms**：`setInterval(refreshState, 450)`；每次 `getState()` 会序列化日志（最近 120 行）→ 若状态序列化慢/日志多，JS 轮询开销增加；无节流/去重（除 DOM 变化判断）。
5. **`render()` 用 key 避免重复重绘规则列表**；规则输入在 `ruleLocked` 时禁用；`busy` 时按钮 show busy 文案（如“正在处理…”）。
6. **`state.lastNotice`/`noticeSeq` 一次性 toast**：`RelayApp` 的 `notice()` 递增序号；JS 比较 `lastNoticeSeq` 防止重复；`lastError` 变化也只 toast 一次（成功清除后重置）。
7. **文件相关操作由原生完成**：JS 只调用 `bridge.pickBootstrap()/pickRules()/exportRules()`；文件读取/写入、大小限制（512 KiB）、解析/校验在 `MainActivity` + `RelayApp` + `RulesFile`；mock 模式下导入/导出只 toast“[预览]”。
8. **预览模式**（`mockMode`）用于浏览器直接打开 `assets/index.html`（无 `ShadowBridge`），不发起网络请求；可配合 `?theme=`/`?page=`；不用于真机。
9. **无远程资源/无外部导航**：`MainActivity.WebViewClient` 拦截非 `file:///android_asset/` URL；`index.html`/`style.css`/`app.js` 不引用外部 CDN。
10. **`splash` 2.7 秒**：启动过场是纯前端定时移除；不阻塞 `refreshState` 轮询；`prefers-reduced-motion` 下动画减弱（CSS）。
11. **Android 项目 `android.useAndroidX=false`**：无 AndroidX/AppCompat；`MainActivity` 直接 `extends Activity`；`styles.xml` 用平台 Material 主题。
12. **真实端到端未验收**：见 `structure/android/README.md` 与 `android/README.md` 的真机测试清单；界面截图仅在 Chromium 手机视口模拟过。
