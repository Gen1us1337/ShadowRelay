# RelayAirFrame.java（Relay Air 原生 Swing/Java2D 主窗口）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayAirFrame.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`，包私有 final 类，继承 `javax.swing.JFrame`）
- 本次新增（约 2860 行，核心 UI）：替代已删除的 `RelayWebServer` + `RelayEdgeLauncher` + WebUI 资源。**不依赖浏览器/WebView/Edge、不启动本地 HTTP 服务、不使用任何远程内容**；窗口、导航、卡片、流程图、表单、弹窗、toast 与主题全部由 Swing/Java2D 在本机绘制。2026-12-27 紧凑化：窗口基准 1220×800、最小 1120×780，页面支持竖向滚动，`RelayAirTheme.font/mono` 增加字号可读性补偿（详见下文与 `RelayAirTheme.md`）。
- 数据来源：`RelayUiSource`（生产为 `RelayController`，测试为 `RelayAirPreviewTest.MockSource`）；所有业务动作在后台线程（`SwingWorker`）执行，不阻塞 EDT。

## 一、顶层状态与生命周期

| 字段 | 说明 |
| --- | --- |
| `source`（`RelayUiSource`） | 控制器/Mock；`Objects.requireNonNull` |
| `onExit`（`Runnable`） | 退出流程完成后调用（`RelayApplication` 传入 `exit::countDown`） |
| `p`（`RelayAirTheme.Palette`） | 当前主题调色板；`applyTheme` 时整体替换 |
| `theme` | 当前主题（`light`/`dark`） |
| `currentPage` | 当前页面，初值 `"connect"`；取值 `connect / rules / config / channels / activity / preferences` |
| `lastState` | 上一次观察到的 `RelayController.State`；`tick()` 据此判断是否重建内容页 |
| `busy` | 全局动作互斥（连接/断开/切模式），动作完成后复位 |
| `closing` | 退出流程已开始，阻止重复 `requestExit` 与 `tick` |
| `root` / `topbarPanel` / `contentHost` | 根面板（BorderLayout，背景 `p.bg`）、顶栏、内容宿主 |
| `activePage` | 当前页面实例（`ConnectPage` 等），`refreshLive` 每 tick 调用 |
| `ticker` | `javax.swing.Timer(1000, e -> tick())`，构造器内启动；`disposeForPreview`/`requestExit` 停止 |
| `topLatency` / `topUp` / `topDown` | 顶栏指标 `JLabel`（由 `updateTopbar` 更新） |
| `statusChip` | 顶栏状态胶囊（`StatusChip`） |
| `channelCache` / `channelsLoading` / `channelsError` | 通道数据缓存/加载中/错误；进入 `channels` 页或刷新时清空 |

常量：`NAV_KEYS = {"connect","rules","config","channels","activity"}`；`NAV_LABELS = {"连接","分流规则","节点配置","通道","活动"}`。

### 构造器 `RelayAirFrame(RelayUiSource source, Runnable onExit)`

1. 校验 `source` 非 null；记录 `onExit`；`theme = normalizeTheme(source.theme())`（非 `dark` 一律 `light`）；`lastState = source.state()`。
2. `RelayAirTheme.install(theme)`；`p = RelayAirTheme.palette(theme)`。
3. 窗口：标题 `"ShadowRelay · Relay Air"`；`DO_NOTHING_ON_CLOSE`（关闭事件由 `WindowAdapter.windowClosing` 调 `requestExit()` 接管）；图标 `loadWindowIcon()`（classpath `/org/shadowrelay/client/assets/icon-256.png`，读取失败返回 null）。
4. 内容：`getContentPane().setPreferredSize(1220×800)`；`root = new JPanel(new BorderLayout())` 背景 `p.bg`；`contentHost` 透明、占 CENTER；`root.setPreferredSize(1220×800)`；`rebuildTopbar()`（NORTH）+ `rebuildContent()`（CENTER；每个页面经 `RelayAirWidgets.scroll(next, p.bg)` 包进竖向滚动容器）；`pack()`。
5. **按屏幕可用区域适配**：`Rectangle usable = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds()`；若宽高 > 0：`setSize(min(当前宽, usable.width), min(当前高, usable.height))`，`setMinimumSize(min(1120, usable.width), min(780, usable.height))`；否则最小 1120×780。`setLocationRelativeTo(null)` 居中。
6. 绑定窗口关闭（`windowClosing → requestExit()`）；启动 `ticker`（每 1000 ms 调 `tick`）。
7. 构造必须在 EDT（`RelayApplication.run` 通过 `SwingUtilities.invokeAndWait` 创建；预览测试同样在 EDT）。

### 页面切换 `showPage(String key)`

- 只接受 `rules / config / channels / activity / preferences`，其它（含 null/未知）回退 `"connect"`。
- 切到 `channels` 时清空 `channelCache/channelsError/channelsLoading`（让通道页重新读取）。
- 设置 `currentPage` → `rebuildTopbar()`（刷新导航高亮）→ `rebuildContent()`（重建页面：按 `currentPage` 新建 `Page` 实例，清空 `contentHost` 后加入 `RelayAirWidgets.scroll(next, p.bg)`——页面被包进竖向滚动容器；每次重建都会新建 `JScrollPane`，**滚动位置回到顶部**）。

### 主题切换 `applyTheme(String requested)`

- `normalizeTheme` → `theme = next`；`RelayAirTheme.install(next)`；`p = palette(next)`；`root.setBackground(p.bg)`；`lastState = source.state()`；`rebuildTopbar()`；`rebuildContent()`。**整帧所有组件重建**；`RelayAirWidgets` 无运行时换色逻辑。

### 每秒 `tick()`（EDT，由 Swing Timer 调用）

1. `closing` 为 true → 返回。
2. 读 `source.theme()`：与当前 `theme` 不同 → `applyTheme(actualTheme)` 并**返回**（下一 tick 再更新指标）。
3. `updateTopbar()`（延迟/上下行/状态胶囊）。
4. `state = source.state()`：若与 `lastState` 不同（连接/断开/失败/重连）→ 更新 `lastState` 并 `rebuildContent()`，**返回**。
5. 否则 `activePage.refreshLive()`（各页面按需刷新：连接页指标与延迟曲线；规则页版本变化自动刷新；配置页不处理；通道页不处理；活动页签名变化重建列表；偏好页不处理）。

> 设计：**页面只在切换、连接状态变化、主题变化、动作成功后重建**；平时每秒只改指标文本，避免整页重建导致闪烁与输入丢失。各页 `refreshLive` 的细节见下文。

## 二、顶栏与基础组件

### `TopBar`（`JPanel`，BorderLayout）

- `EmptyBorder(0,22,0,12)`，首选高 64、首选宽 1200；`paintComponent` 填 `p.topbar` 并在底部画 1px `p.line`。
- **左侧**：`BrandMark`（38×38，`blue→violet` 渐变圆角 12 + 白色 `bolt` 22px）+ 品牌文字（`ShadowRelay` 16 BOLD `ink`；等宽小字 `WINDOWS VPN` 8 `muted`）+ 5 个 `RelayAirWidgets.NavButton`（点击 → `showPage(key)`；`active = currentPage.equals(key)`；内边距 18,10,16,10、首选高 64）。
- **右侧**：三个 `MetricChip`（`bolt` 延迟 / `up` 上行 / `down` 下行；值 `JLabel` 由 `updateTopbar` 更新）+ `StatusChip` + `RelayAirWidgets.IconButton(p,"gear","偏好设置",34,18)`（点击 → `showPage("preferences")`）。

### `MetricChip`（`RoundPanel`）

- `arc=12`、`card`/`line`；`BoxLayout.X`；`EmptyBorder(6, 9, 6, 10)`；`IconCanvas(icon,13,p.muted)` + 名称（10 PLAIN muted）+ 值（10.5 BOLD ink）；最大 240×38。

### `StatusChip`（`RoundPanel`）

`update(State state, String mode)`：

| 状态 | 背景 | 前景 | 描边 | 圆点 | 文本 |
| --- | --- | --- | --- | --- | --- |
| `CONNECTED` | `greenSoft` | `greenInk` | `alpha(green,70)` | `green` | `已连接 · 智能/全局`（`modeLabel(mode, true)`） |
| `CONNECTING` | `warmSoft` | `warm` | `alpha(warm,60)` | `warm` | `正在连接…` |
| `ERROR` | `redSoft` | `redInk` | `alpha(red,60)` | `red` | `连接失败` |
| 其它（`DISCONNECTED`/null） | `card` | `muted` | `line` | `faint` | `未连接` |

构造器 `EmptyBorder(6, 9, 6, 12)`、最大 220×38、圆点 6px；更新通过 `setCardColors(bg,border)`、`text.setForeground/setText`、`dot.setColor` 完成。

### 原生小组件（内部类）

| 组件 | 说明 |
| --- | --- |
| `BrandMark` | 38×38，渐变圆角块 + 白色闪电（`RelayAirIcons.paint("bolt",22)`） |
| `Dot` | 固定尺寸实心圆（`Ellipse2D` 居中）；`setColor` 动态换色（StatusChip/StagePanel/Capture/Activity） |
| `IconCanvas` | 固定尺寸透明画布，`RelayAirIcons.paint(icon,0,0,size,color)`（指标图标、toast 对勾） |
| `IconBadge` | 圆角方块背景（`box`×`box`，圆角 `box*0.34`）+ 居中图标（默认 `round(box*0.48)`）；用于模式卡、CaptureCard 行、通道页、规则信息卡 |
| `RadioDot` | 20×20 单选圆（选中：`blue` 2px 圈 + 实心点；未选中：`lineStrong` 1.3px 圈） |
| `letterChip(String letter, boolean ip)` | 30×30 圆角 chip：`ip=true` 画 `server` 图标（violetSoft/violet）；否则画首字母（blueSoft/blue） |

### 页面基类与公共片段

- `private abstract class Page extends JPanel implements Scrollable`：`BorderLayout(0,16)`、`EmptyBorder(16,32,18,32)`、透明；`void refreshLive() {}`（默认空，页面可覆盖）。`Scrollable` 实现：`getPreferredScrollableViewportSize()` 返回 `getPreferredSize()`；`getScrollableUnitIncrement`=24、`getScrollableBlockIncrement`=120；`getScrollableTracksViewportWidth()`=`true`（横向铺满）；`getScrollableTracksViewportHeight()` 在父容器是 `JViewport` 且 `getPreferredSize().height <= viewport.getHeight()` 时为 `true`——内容不足时铺满视口高度，内容超出时按内容高度并在 `RelayAirWidgets.scroll(...)` 的容器中出现竖向滚动条。`rebuildContent()` 始终用 `RelayAirWidgets.scroll(next, p.bg)` 包装页面（无边框、禁横向滚动、滚动条透明）。
- `buildHeader(breadcrumb, title, subtitle, right)`：左列（面包屑 9 PLAIN muted、标题 24 BOLD ink、副标题 11 PLAIN muted），右侧组件（若有）放 EAST。
- `serverMetaPill(boolean configured, String extra)`：右上角 `Pill`（点色 `configured?green:faint`），文本 `host:port`（或“未配置服务器”）+ `" · " + extra`（extra 非空时）；下方两行小字：已配置 → “服务器配置已同步”/“规则保存在服务器”，未配置 → “尚未配置连接”/“请导入 bootstrap 或手动填写”。
- `para(text, columns, px, color, rows)`：只读/不可聚焦的透明 `JTextArea`，自动换行（`setLineWrap(true)`, `setWrapStyleWord(true)`），最大高度 `round(px*1.55*rows)+6`。
- 辅助：`transparentX()`/`transparentY()`（透明 BoxLayout 面板）、`label`/`monoLabel`/`gap`（透传 `RelayAirTheme`）、`leftAlign(panel)`（子组件统一 `LEFT_ALIGNMENT`）、`lockHeights(panel)`（子组件最大高度锁定为首选高度）、`addClickListener(component, listener)`（递归给复合卡片安装点击监听）。

## 三、异步动作、弹窗与退出

### `runAsync(Callable<T>, Consumer<T> success, Consumer<Throwable> failure)`

`SwingWorker<T,Void>`：`doInBackground` 执行 `task.call()`；`done()` 中 `get()` 成功 → `success.accept(value)`；`InterruptedException` → 恢复中断标志并 `failure.accept(e)`；`ExecutionException` → `failure.accept(cause 或 e)`，`failure` 为 null 时 `showError("操作失败", message(cause))`。成功/失败回调都在 EDT。

### `showError(title, text)` / `showElevateInfo()` / `toast(text)`

- `showError`：`JOptionPane.showMessageDialog(this, text, title, ERROR_MESSAGE)`。
- `showElevateInfo`：信息框（标题“需要管理员权限”，内容 `source.elevateMessage()`）。
- `toast`：非焦点 `JWindow(this)` + `RoundPanel`（`card`/`line` + 阴影）、绿色 `check` 图标 + 文本；定位在窗口右下角（`x = 窗口x + 窗口宽 - toast宽 - 30`，`y = 窗口y + 窗口高 - toast高 - 28`）；`setAlwaysOnTop(true)`、`setFocusableWindowState(false)`；2600 ms 后 `dispose`；窗口未显示（`!isShowing()`，如预览）直接返回；异常吞掉。

### `showBootstrapDialog()`

1. 若 `state` 为 `CONNECTED`/`CONNECTING` → `showError("导入失败", "请先断开 VPN 再导入连接配置")` 并返回。
2. `JFileChooser(source.configDir().toFile())`，标题“选择 client-bootstrap.json”，过滤器 `ShadowRelay bootstrap (*.json)`；取消则返回。
3. 在 EDT 用 `Files.readString(file, UTF_8)` 读内容（IOException → `showError("导入失败", …)`）。
4. `runAsync(() -> source.importBootstrap(content))` → 成功：清 `channelCache/channelsError`、`toast("bootstrap 配置已导入")`、`rebuildTopbar()`、`rebuildContent()`；失败：`showError("导入失败", message(error))`。

### `showManualDialog()`

1. `CONNECTED`/`CONNECTING` 时 `showError("无法修改", "请先断开 VPN 再修改连接配置")` 并返回。
2. 模态 `JDialog`（标题“连接服务器”，`DISPOSE_ON_CLOSE`，不可调整大小，520×560，相对主窗口居中，`setVisible(true)` 阻塞在 EDT 内的事件泵）。
3. 表单：服务器地址 `RelayTextField`（回填 `source.serverHost()`，占位“例如 203.0.113.10 或 vpn.example.com”）、端口（回填 `serverPort`，缺省 19443，占位“例如 19443”）、证书 SHA-256 指纹（回填 `source.serverPin()` 完整指纹）、客户端令牌 `RelayPasswordField`（回填 `source.loadToken()`）；底部错误标签（红）+ “取消”（SECONDARY）与“保存并应用”（PRIMARY）。
4. 保存逻辑：读 host/port/pin/token；端口 `Integer.parseInt` 失败 → 错误标签“端口必须是数字”；令牌为空白 → 使用 `source.loadToken()`；禁用保存/取消、错误标签“正在保存…”；`runAsync(() -> source.updateConnection(hostText, portNumber, pinText, finalToken))`：
   - 成功：`dialog.dispose()`、清 `channelCache/channelsError`、`toast("连接配置已保存")`、`rebuildTopbar()`、`rebuildContent()`；
   - 失败：重新启用按钮，把 `message(ex)` 写入错误标签（对话框保持打开，不重建页面）。

> 端口范围/主机格式/指纹格式/令牌长度由 `RelayController.updateConnection` 校验并抛 `IllegalArgumentException`/`IOException`，界面只显示错误。

### `requestExit()`（窗口关闭 / 退出）

1. `closing` 已为 true → 返回；`live = state == CONNECTED || CONNECTING`。
2. 若 `live`：确认对话框（YES_NO，标题“ShadowRelay”，消息“正在使用 VPN。退出会断开连接并恢复系统网络，确定退出？”）；非 YES → 返回（不退出）。
3. `closing = true`；停止 `ticker`；光标 `WAIT_CURSOR`。
4. `SwingWorker<Void,Void>` 后台：`source.disconnect()`（吞 `RuntimeException`）→ `source.close()`（吞 `RuntimeException`）；`done()`（EDT）：`dispose()`（窗口）→ 若 `onExit != null` 则 `onExit.run()`（`RelayApplication` 的 `exit.countDown()`）。
5. 退出期间主线程（`RelayApplication.run`）在 `exit.await()` 阻塞；返回后执行 `removeShutdownHook` 并返回 0。若 `noUi=true` 或 JVM 被信号终止，由 `RelayApplication` 的关闭钩子执行 `controller.disconnect()+close()`。

### `disposeForPreview()`（测试用）

停止 `ticker` 并 `dispose()` 窗口；**不**调用 `disconnect/close/onExit`。仅 `RelayAirPreviewTest` 使用。

## 四、连接页 `ConnectPage`

构成（`BorderLayout`，NORTH header + CENTER body；body 垂直堆叠）：

1. **Header**：`CONNECTION  /  连接`、标题“连接”、副标题“所有应用的流量先进入 Windows VPN，再由它决定从哪里出口。”；右侧 `serverMetaPill(serverConfigured, serverConfig==null ? "" : "cfg-N")`。
2. **模式卡**（`GridLayout(1,2,14,0)`，高 118、首选宽 1100）：
   - `ModeCard(false, !global)`（智能）与 `ModeCard(true, global)`（全局）；`global = "global".equalsIgnoreCase(source.mode())`。
   - `ModeCard`：`RoundPanel`（选中 `cardBlue`/`blue`，未选中 `card`/`line`）；`IconBadge`（`split` 蓝 / `globe` 紫）+ 等宽编号 `01 / SMART` 或 `02 / GLOBAL` + 标题“智能模式/全局模式”+ 描述（“规则命中走服务器，其余保持本机直连。”/“忽略规则，所有应用和流量都经服务器出去。”）+ `RadioDot`；底部说明 + `Pill`（“推荐”蓝 /“全流量”暖）；整卡点击 → `chooseMode("smart"/"global")`；悬停仅未选中时换色 `cardSoft`/`lineStrong`。
3. **Hero（高 262、首选宽 1100）**：`serverConfigured == false` → `SetupHero`；否则 `StagePanel`。
   - `SetupHero`：`FIRST RUN / 首次启用`、标题“先连接一台服务器”、说明（规则/端口/网络配置由服务器保存；导入 `client-bootstrap.json` 或手动填写地址/指纹/令牌）；步骤 chips `1 导入 bootstrap`、`2 连接服务器`、`3 开启 Windows VPN`；环境状态（非管理员→暖色提示 `ShadowRelay.cmd`；缺引擎→红色提示 `engineDir`；否则绿色“运行环境正常：管理员权限 · Wintun 引擎可用”）；右侧按钮“导入 bootstrap…”（PRIMARY `file` → `showBootstrapDialog`）、“手动填写连接信息…”（SECONDARY `config` → `showManualDialog`）与提示“导入内容只包含地址、端口、证书指纹与令牌；本机不会保存 rules.json。”
   - `StagePanel`：`RoundPanel`（`card`/`line`，`withShadow(p.shadow)`），左侧状态区（首选宽 420）+ 右侧 `FlowDiagram`（首选 620×220）。
     - **已连接**：绿色圆点“已连接”+ 等宽时长（`durationLabel`，“00:00:00”）+“主通道 01”；标题“智能分流中/全局转发中”+ 说明（智能：“命中规则的连接去你的服务器，其余的留在本机——所有应用都先过 Windows VPN 这一道门。”；全局：“所有公网 TCP 流量都经服务器；本机与私网目标保持直连。”）；指标面板 `cardSoft`：三列 `metricBox` 延迟/上行/下行 + `Sparkline`（高 18）+ 高 82；操作行：PRIMARY `power`“断开 VPN” → `disconnectNow()` + 提示“切换模式会重启接管约 1 秒”。
     - **未连接**（`DISCONNECTED`/`CONNECTING`/`ERROR`）：状态点（错误红/连接中暖/未连接灰）与状态文本（“连接失败/正在连接…/尚未连接”）；标题（“正在接管 Windows 网络…/连接没有成功/让 Windows VPN 接管流量”）；描述（错误显示 `lastError` 或默认；连接中“正在启动 Wintun 虚拟网卡与本地代理；第一次接管通常需要 2–5 秒。”；未连接说明）；按钮（CONNECTING：禁用“正在连接…”`refresh`；否则 PRIMARY `power`“重试连接/开启 Windows VPN” → `connectNow()`）；若 `!isAdministrator() || !engineAvailable()` 显示 SECONDARY“查看处理办法” → `showElevateInfo()`；底部提示（非管理员→暖色“需要管理员权限：请通过 ShadowRelay.cmd 启动。”；缺引擎→红色“未找到引擎组件：<engineDir>”；否则灰“网络接管：Wintun 虚拟网卡 · 系统路由与 DNS”）。
     - `StagePanel.refreshLive()`：`durationLabel = fmtDuration(connectedSeconds)`；`latencyLabel = fmtLatency(latencyMs)`；上行/下行 `fmtRate`；`spark.add(latencyMs)`；`flowDiagram.repaint()`。`latencyLabel == null`（未连接时未创建）直接返回。
   - `Sparkline`：保存最多 40 个样本（`add(max(0,latencyMs))`，超过移除首个）；绘制归一化折线（min..max，若相等则 max=min+1），蓝色 1.6px，圆头圆角。
   - `FlowDiagram`：宽度 <260 或高度 <100 不绘制。几何随卡片尺寸自适应：`appW = clamp(w/6, 112, 124)`、`appH=98`、`vpnW=158`、`vpnH=110`、`gapA=22`、`gapB=24`；`lanesX = vpnX+vpnW+gapB`、`lanesW = max(120, w-lanesX)`；所有文字经 `RelayAirTheme.font/mono` 的可读性补偿渲染。绘制：
     - 应用卡片（宽 112–124、高 98）：“FROM PC”、“所有应用”、**两个** chips“浏览器”“终端”（旧版的“下载器”chip 已去掉）、“先进入虚拟网卡”；
     - “Windows VPN”卡片（158×110）：上方 `CAPTURE`，`shield` 图标，“Windows VPN”，“Wintun · 全局流量”，状态点+“接管正常/尚未接管”，说明“规则不参与分流”（全局）/“智能分流 · 规则优先”（智能）；
     - 箭头 + 分流 lane：
       - 智能模式两条（各高 54、间隔 10）：`命中规则 <domains+ipCidrs>`（右侧 `服务器 <shortHost>` 已连接 / “等待连接”）；`未命中规则 <max(0,directConnections)>`（右侧“本机直连/等待连接”）；
       - 全局模式一条（高 78）：`全部 TCP 流量`（右侧 `服务器 <shortHost>`/“等待连接”，并画“经服务器转发”“智能规则已暂时忽略”）。
     - 右侧主机标签：`shortHost(host, lanesW < 270 ? 6 : 20)`——窄车道（lanesW < 270）最多 6 个字符，否则 20 个；超过时截为前 `maxChars-1` 个字符 + `…`（6 字符时即前 5 个 + `…`）。连接状态/模式/服务器/规则数来自 `source`（`repaint` 时实时读取）。
4. **底部三卡片**（`GridLayout(1,3,14,0)`，高 204、首选宽 1100；模式卡→hero→底部三卡之间各 `gap(12)`）：
   - `ServerHeldCard`（`Card`）：`SERVER-HELD`“配置只存在服务器。”+ Pill“服务器保存”；说明“规则、端口与网络配置由服务器统一保存；本机不保留可编辑的配置副本，每次连接都先读取服务器。”；三列统计：规则版本（`fmtVersion(rulesVersion)`）、允许端口（`fmtPorts(ports)`）、配置版本（`serverConfig == null ? "—" : fmtConfigVersion(configVersion)`）；`refreshLive` 更新三值。
   - `CaptureCard`（`Card`）：`CAPTURE LAYER`“接管链路”+ Pill（已连接“全部正常”绿/未连接“未接管”灰）；三行：Wintun 虚拟网卡（已启用 · IPv4 接管/等待连接）、Windows 系统路由（所有应用已接管/等待连接）、DNS 解析（由虚拟网卡接管/等待连接）；底部说明（断开后恢复/连接后接管）。
   - `RecentCard`（`Card`）：`HOT UPDATE`“最近热更新”+ GHOST 按钮“全部活动 →”（`showPage("activity")`）；`RecentEvents`：从 `activity()` 取前 4 条 `type` 为 `rules`/`system`/`handshake` 的事件，按 `time|text` 签名去重后重绘；每行圆点（rules 蓝，其它绿）+ 文本 + 等宽时间；空则“暂无热更新记录”；底部“规则修改由服务器保存并实时广播。”；`refreshLive` → `events.refresh()`。
5. `ConnectPage.refreshLive`：`stage.refreshLive()`、`serverHeldCard.refreshLive()`、`recentCard.refreshLive()`（存在才调）。

### 连接动作

- `chooseMode(next)`：`busy` 则忽略；与当前 `source.mode()` 相同则忽略；`busy=true`；`runAsync(() -> source.setMode(next))`：成功 → `busy=false`、`lastState=source.state()`、`toast("已切换到智能模式/全局模式")`、`rebuildTopbar()`、`rebuildContent()`；失败 → `busy=false`、`showError("切换模式失败", message)`（不重建）。
- `connectNow()`：`busy` 防重；`runAsync(() -> source.connect())`：成功 → `busy=false`、`lastState`、rebuild；失败 → `busy=false`、`lastState`、`showError("连接失败", message)`、rebuild（让页面显示 `ERROR`/`lastError`）。
- `disconnectNow()`：`busy` 防重；`runAsync(() -> source.disconnect())`：成功 → `busy=false`、`lastState`、`toast("已断开 VPN，系统网络已恢复")`、rebuild；失败 → `busy=false`、`lastState`、`showError("断开失败", message)`、rebuild。

## 五、分流规则页 `RulesPage`

- **Header**：`SERVER RULES  /  分流规则`、“分流规则”、“规则与配置保存在服务器；在这里添加或移除，立即热更新到每个通道。”；右侧 `serverMetaPill(configured, "当前：智能/全局 · 规则生效")`。
- **布局**：`BorderLayout(14,0)`：CENTER 规则库卡片；EAST 380 宽侧栏（热更新记录卡 310 高 + 规则信息卡 230 高 + 弹簧）。
- **规则库卡片**（`Card`）：
  - 头：`SERVER RULE LIBRARY` + “服务器规则库” + `Pill`“<domains+ipCidrs> 条” + 右侧刷新 `IconButton("refresh","刷新规则",30,16)` → `reloadRules(true)`。
  - 输入区：`RelayTextField` 占位“添加域名或后缀，例如 fanbox.cc”（回车也触发添加）+ PRIMARY `plus`“添加到服务器” → `addRule()` + 提示“保存后立即热更新”；下方 `flash` 行（初始“规则保存成功后才会更新列表；失败时不会改动本机显示。”）。
  - 列表（`RelayAirWidgets.scroll(VerticalStack)`）：`buildList()`：
    - 每个 `domains()` 一条 `ruleRow(domain, false)`；每个 `ipCidrs()` 一条 `ruleRow(cidr, true)`；空列表显示“服务器上还没有规则。添加一个域名开始分流。”。
    - `ruleRow`：`RoundPanel(arc 13, card/line)`，高 54；左侧 `letterChip`（域名首字母大写；IP 用 `server` 图标）；中间规则名 + 副标题（域名：“命中 <rule> 及其全部子域 · 经服务器”；IP：“IP/CIDR · 由服务器控制台管理”）；右侧 `Pill`（“服务器保存”/“IP 规则”）；**仅域名行**有 DANGER `trash`“移除” → `removeRule(rule)`（IP/CIDR 行没有移除按钮）。
  - 底部：“共 N 条规则 · 域名由服务器保存，IP/CIDR 由控制台管理”。
- **热更新记录卡**：`HOT-UPDATE LOG`“热更新记录”+ Pill“实时”；列出 `activity()` 中 `type=="rules"` 的前 5 条（圆点 + 等宽时间 + 蓝色 `RULES` + 文本 `para`）；空则“暂无规则热更新记录”；底部“服务器保存成功后才会广播；失败时不会改动本机或服务器。”；可滚动。
- **规则信息卡**：`WHERE IT LIVES`“规则存在服务器，不在本机。”；说明“服务器保存规则并负责热更新；本机不保存 rules.json，也没有本地规则文件导入入口。”；迷你流程：`本机客户端`（保存/提交变更）→ `arrow` → `服务器`（rules + 配置）。
- **动作**：
  - `addRule()`：`ruleBusy` 防重；`domain = input.getText().trim()` 为空 → flash 红“请输入要添加的域名，例如 fanbox.cc”；否则 `ruleBusy=true`、flash“正在保存到服务器…”；`runAsync(() -> source.addRule(domain))`：成功 → `ruleBusy=false`、`input.setText("")`、`toast(domain + " 已保存到服务器")`、`rebuildTopbar()`、`rebuildContent()`（新 RulesPage 用新规则与版本重建）；失败 → `ruleBusy=false`、flash 红“添加失败，服务器规则未改变：<message>”。
  - `removeRule(domain)`：同结构；开始 flash“正在从服务器移除 <domain> …”；成功 `toast(domain + " 已从服务器移除")` 并 rebuild；失败 flash 红“移除失败，服务器规则未改变：<message>”。
  - `reloadRules(boolean manual)`：`ruleBusy` 防重；非手工模式距上次尝试不足 3000 ms 跳过；`lastReloadAttempt = now`；`ruleBusy=true`；手工时 flash“正在从服务器刷新规则…”；`runAsync(() -> source.refreshRules())`：成功 → `ruleBusy=false`、手工 `toast("规则已刷新 · v" + snapshot.rulesVersion())`、rebuild；失败 → `ruleBusy=false`、仅手工模式把 flash 设为红“刷新失败：<message>”。
  - `refreshLive()`：`!ruleBusy && source.rulesVersion() != shownVersion`（`shownVersion` 为构造时快照）→ `reloadRules(false)`。即服务器规则版本变化后最多 3 秒内自动刷新页面（本端 add/remove 成功已直接 rebuild）。

## 六、节点配置页 `ConfigPage`

- **Header**：`NODE CONFIG  /  节点配置`、“节点配置”、“配置保存在服务器，客户端只读；规则与网络参数由服务器统一下发。”；右侧 `serverMetaPill(configured, cfg==null ? "" : "cfg-N")`。
- **布局**：CENTER 配置卡；EAST 360 宽侧栏用 `new GridLayout(2, 1, 0, 14)` 把 `whoCard()` 与 `localCard()` **两卡等高**显示（修复上一版右列只显示一张的问题；不再写死 190/310 高度）。
- **初始加载**：构造时若 `cfg == null && source.serverConfigured() && !requested` → `requested=true; loading=true; SwingUtilities.invokeLater(this::loadConfig)`；`loadConfig()` 设 `loading=true`，`runAsync(() -> source.refreshConfig())`：成功 `loading=false; error=null` + rebuild；失败 `loading=false; error=ex` + rebuild（重建后 `serverConfig()` 可能已由 controller 更新；若仍为 null 显示错误）。
- **配置卡**（`Card`）：头 `SERVER CONFIG`“服务器下发的节点与网络配置” + Pill“等待读取/服务器保存”。
  - 未配置服务器：显示“尚未配置服务器连接。”+ 说明 + PRIMARY `arrow`“前往连接页”→ `showPage("connect")`。
  - 已配置但 `cfg==null`：显示“正在从服务器读取配置…”/“尚未读取服务器配置”+ 说明或“读取失败：…”+ PRIMARY `refresh`“从服务器刷新”→ `loadConfig()`。
  - 有配置：`kvRow` 列表（可滚动）：默认模式（`modeLabel`）、规则版本/配置版本（`vN / cfg-M`）、允许端口（`fmtPorts`）、域名规则（“N 个”）、IP/CIDR 规则（“无”或 `String.join("，", ipCidrs)`）、公网入口（`publicHost` 空白显示“自动” + `:` + `publicPort`）、最大连接/帧上限（`maxConnections / frameBytes B`）、连接超时/空闲超时（`connectMs ms / idleMs ms`）；底部 SECONDARY `refresh`“从服务器刷新”+ 提示“客户端只读；修改配置请在服务器控制台操作。”。
- **`whoCard`**：`WHO CAN EDIT`“谁可以修改？”；“只有服务器控制台可以改网络配置、默认模式与端口。客户端界面里的‘节点配置’是只读快照；规则例外——规则可在本机增删并由服务器保存。”
- **`localCard`**：`LOCAL FILES`“本机只保存连接信息”；行：服务器（host:port 或“未配置”）、证书指纹（`serverPinMasked`）、连接配置（`shortPath(configPath)`）、令牌文件（固定显示“secrets/client.token”）、引擎目录（`shortPath(engineDir)`）。`shortPath` 取 `parentName/fileName`（无父目录时只显示文件名）。

## 七、通道页 `ChannelsPage`

- **Header**：`CHANNELS  /  通道`、“通道”、“当前与服务器建立的控制会话，以及系统 VPN 的接管状态。”；右侧 `serverMetaPill(...)`。
- **布局**：CENTER 通道卡片；EAST 360 宽说明卡（`APP CHANNELS`“应用通道仍在演进”：“当前版本展示的是真实的控制会话（每个客户端一条主通道）与 Wintun 接管状态。应用级画廊通道、多通道 API 已具备协议与通道登记基础，但尚未开放真实应用通道注册。”）。
- **加载**：构造时若 `!serverConfigured` → `channelsError="请先配置服务器连接"`；否则若 `channelCache == null && !channelsLoading` → `channelsLoading=true`，`runAsync(() -> source.channels())`：成功缓存列表/清错，失败记录 `channelsError=message`；两者都在 `currentPage.equals("channels")` 时 `rebuildContent()`（防止用户切走后重建错页面）。
- **卡片**：`CONTROL SESSIONS`“已连接的通道”+ 右侧刷新 `IconButton("refresh","刷新通道",30,16)`（清缓存/错误/加载中 → `rebuildContent()`）；列表：`channelCache==null && channelsError==null` → “正在读取通道…”；错误 → 红“读取通道失败：…”；空 → “当前没有已连接的控制会话。”；否则每行 `channelRow`（`RoundPanel(arc14,cardSoft/line)`，高 76）：`IconBadge("channels")` + 名称（`name` 空用 `id`）+ 副行 `kind · 模式 · detail`（`kind` 缺省 `control`、`mode` 缺省 `—` 经 `modeLabel(short=true)`）+ 右侧 `Pill`（`status` 缺省“已连接”）；底部“主通道由当前客户端与服务器的持久控制连接维护。”。

## 八、活动页 `ActivityPage`

- **Header**：`ACTIVITY  /  活动`、“活动”、“连接、规则热更新与系统事件的时间线；每次状态变化都会记录在这里。”；右侧 `serverMetaPill(configured, "活动时间线")`。
- **卡片**：`EVENT TIMELINE`“全部活动”+ Pill“实时刷新”；列表 `VerticalStack`（滚动）；底部“本地活动历史上限 120 条；不包含网络载荷与令牌。”。
- **行**：事件按类型着色（`rules` 蓝、`handshake` 绿、`system` 暖、其它 `faint`）；圆点 + 文本（10.2 PLAIN `ink2`）+ 类型小字（8.2 `faint`）+ 右侧等宽时间（`fmtClock`）；空则“暂无活动记录。”。
- **刷新**：`buildRows()` 重算签名（每事件 `time|type|text` + `\n`）；`refreshLive()` 比较签名不同则 `buildRows()`（仅活动变化时重建列表，不整页重建）。

## 九、偏好页 `PreferencesPage`

- **Header**：`PREFERENCES  /  偏好`、“偏好”、“外观与连接配置。规则和节点配置不在这里，它们在服务器。”；右侧 `serverMetaPill(configured, "Relay Air 原生界面")`。
- **布局**：CENTER 主题卡（最大 760×365）+ `Box` 弹簧；EAST 420 宽侧栏（连接配置卡 300 + 运行环境卡 230）。
- **主题卡**（`Card`）：`APPEARANCE`“外观主题”；两行 `ThemeChoice`：`ThemeChoice(false, LIGHT.equals(theme))`（浅色 · Light）与 `ThemeChoice(true, DARK.equals(theme))`（暗色 · Dark）；每项含 `ThemePreview`（104×66，按对应 `Palette` 画的迷你界面示意）、标题/描述、`RadioDot`；整项点击 → `changeTheme(dark ? DARK : LIGHT)`；底部说明“主题只保存在本机：`%APPDATA%\ShadowRelay\relay-ui.json`；不会同步到服务器。”与“界面全部由本机 Java2D / Swing 绘制，不依赖 Edge 或其他浏览器。”。
- **连接配置卡**：`CONNECTION`“连接配置”；行：服务器（host:port/未配置）、证书指纹（`serverPinMasked`）、令牌（“独立令牌文件”）、规则/节点配置（“由服务器提供，不存本机”）；按钮“导入 bootstrap…”（PRIMARY `file`）与“手动填写…”（SECONDARY `config`）——当状态为 `CONNECTED` 或 `CONNECTING` 时**按钮禁用**（`setEnabled(false)`），否则点击分别打开 `showBootstrapDialog()` / `showManualDialog()`（这两个对话框自身也会在已连接/连接中拒绝并提示“请先断开 VPN”）。
- **运行环境卡**：`RUNTIME`“运行环境”；`envRow`：管理员权限（绿点“已具备”/暖点“未具备”）、Wintun 引擎组件（绿点“可用”/暖点“未找到”）；`infoRow` 引擎目录（`String.valueOf(engineDir)`）；按钮 SECONDARY `shield`“管理员引导” → `showElevateInfo()`；GHOST `refresh`“重新检测” → `rebuildContent()`（重新读取 `isAdministrator/engineAvailable`）。
- **`changeTheme(next)`**：`normalized = normalizeTheme(next)`；与当前 `theme` 相同则返回；`source.setTheme(normalized)`（写 `relay-ui.json`）→ `applyTheme(normalized)`（重建整帧）。主题切换不重启 VPN/连接（`RelayController.setTheme` 只存偏好）。

## 十、已知边界（如实）

1. **无 UI 自动化测试**：只有 `RelayAirPreviewTest` 的离屏渲染（不点击、不校验交互逻辑）；按钮/表单/弹窗/键盘行为依赖手工验收。`RelayController` 等业务逻辑有单元/集成测试，但不覆盖 Swing 事件。
2. **鼠标优先，无完整键盘导航**：`RelayButton` 关闭了焦点绘制，`NavButton`/`ModeCard`/`ThemeChoice` 用鼠标监听；没有为全部控件配置 `InputMap/ActionMap` 或自定义焦点遍历。Tab/Enter 只在输入框/按钮的默认 Swing 行为范围内可用；无障碍（屏幕阅读器）未适配。
3. **整页重建**：页面切换、主题切换、连接状态变化、规则增删/刷新成功、bootstrap/手动保存成功、断开成功都会 `rebuildContent()`；重建会**丢弃当前页未提交的输入**（例如规则页输入框文本、`flash` 提示文本回到初始文案），并新建滚动容器（**滚动位置回到顶部**）；`addRule`/`removeRule` 失败与 `reloadRules(false)` 失败不重建，保留输入与错误提示。每秒 `tick` 仅在指标/局部列表变化时更新文本或局部重建（活动列表、规则页版本变化）。
4. **紧凑尺寸、字号补偿与竖向滚动**：设计基准 **1220×800**，最小 **1120×780**；启动时按屏幕 `getMaximumWindowBounds()` 限制窗口尺寸与最小尺寸。所有页面在 `rebuildContent()` 中经 `RelayAirWidgets.scroll(next, p.bg)` 放进滚动容器，`Page implements Scrollable`：横向铺满、内容不足时高度铺满视口、内容超出时出现**竖向滚动条**（滚动单位 24 / 块 120）；页面切换/重建会新建滚动容器，滚动位置回到顶部。布局按 1220×800 做了紧凑化（模式卡 118、hero 262、底部卡 204、段间距 12、页面内边距 16/32/18/32、标题 24、顶栏内边距 0/22/0/12、连接页首选宽 1100、StagePanel 左列首选宽 420、`FlowDiagram` 按 112–124/158 几何适配），**不做列重排**；比最小宽度更窄时由横向压缩/局部裁剪承担。`RelayAirTheme.font/mono` 做了字号可读性补偿（见 `RelayAirTheme.md`）。偏好页的 `ThemePreview`（104×66）、配置侧栏（360）、规则/偏好侧栏（380/420）等固定尺寸组件不随窗口伸缩；`ConfigPage` 右侧两卡由 `GridLayout(2,1,0,14)` 等高显示。
5. **`noUi` 与真实 UI 无关**：`RelayApplication` 的 `shadowrelay.noUi=true` 不创建 `RelayAirFrame`（仅保持控制面存活）；本类不读取该属性。
6. **关闭窗口即退出**：`windowClosing → requestExit()`；连接中/已连接会先弹确认；无最小化到托盘/后台保活。退出确认取消时窗口保持。
7. **`toast` 不是系统通知**：非焦点 `JWindow` 叠层，2.6 秒后销毁；窗口不可显示（预览）时不出现；不进入通知中心。
8. **`showManualDialog` 的端口格式校验仅“必须是数字”**：范围/主机/指纹/令牌校验在 `RelayController.updateConnection`，错误显示在对话框内；令牌留空表示使用现有令牌文件内容。
9. **规则页 IP/CIDR 规则只读**：可展示（来自 `ipCidrs()`），移除按钮只对域名行渲染；服务端 IP/CIDR 白名单通过控制台/离线工具维护。
10. **通道页“应用通道”没有真实注册**：`ChannelsPage` 只展示 `RelayController.channels()` 返回的已连接控制会话（`api-N`），说明卡明确写“应用级画廊通道、多通道 API 有协议/通道登记基础，尚未开放真实应用通道注册”。
11. **配置页“令牌文件”固定显示 `secrets/client.token`**：不读取 `client.json` 的 `auth.tokenFile` 自定义值（默认路径展示）；实际路径以 `RelayController.tokenFile()` 为准（本地卡片的“连接配置/引擎目录”来自 `source` 路径）。
12. **服务器配置页只读**：没有在界面修改网络配置/默认模式/端口的入口（提示“修改配置请在服务器控制台操作”）；规则例外可增删。
13. **`ConfigPage` 的自动加载只触发一次**：`requested` 防止在 `serverConfig==null` 时反复自动刷；之后可点“从服务器刷新”。若首次失败，页面保留错误并提供手动重试。
14. **`RulesPage.refreshLive` 自动刷新节流 3 秒**：服务器 `rulesVersion` 变化会触发 `refreshRules()`（重建页面）；本端 add/remove 成功后已立即重建，不等节流。
15. **智能模式直连白名单不在 UI 中展示/控制（2026-12-27）**：`DirectBypassDomains`（内置 DSH/模型 API 域名 + 只读 DSH `/v1` 配置发现 + 属性/环境变量追加）由 `LocalProxyServer` 在智能模式内优先于服务器规则应用；`RelayUiSource`/`RelayController` 不暴露白名单状态，界面没有开关/列表；白名单命中的连接走直连并计入 `directConnections`（FlowDiagram 智能模式“未命中规则”lane 使用该计数，因此包含白名单直连与 IPv4 直连）。详见 `structure/core/DirectBypassDomains.md`。
15. **不支持缩放/高对比度多主题**：只有浅色/暗色两套调色板（`RelayAirTheme`），旧四主题/自定义主题不适用于原生 UI。
16. **没有旧 WebUI 的 mock/?token 等入口**：应用不启动 HTTP 服务，不监听本地端口，也没有浏览器访问方式；调试/预览用 `RelayAirPreviewTest`（测试内 Mock）。
17. **`RelayAirTheme` 静态字体列表在类加载时读取**：需要非 headless 图形环境（与 `JFrame` 要求一致）。
18. **无拖拽/动画**：除 `toast` 定时消失、按钮 hover 变色、`Sparkline` 折线更新外，未实现页面切换动画/窗口动画（与旧 Android WebView 客户端不同）。

## 十一、调用关系

- **`RelayApplication.run`**：在 EDT `RelayAirTheme.install(controller.theme())` → `new RelayAirFrame(controller, exit::countDown)` → `setVisible(true)`；等待 `exit`；异常关闭控制器；关闭钩子 `controller.disconnect()+close()`。
- **`RelayController`**（作为 `RelayUiSource`）：提供全部状态与动作；`connect/disconnect/setMode/addRule/removeRule/refreshRules/refreshConfig/channels/setTheme/importBootstrap/updateConnection/elevateMessage/close`。
- **`RelayAirTheme`**：调色板/字体/格式化/install/antialias。
- **`RelayAirWidgets`**：RoundPanel/Card/RelayButton/IconButton/NavButton/Pill/RelayTextField/RelayPasswordField/scroll/VerticalStack。
- **`RelayAirIcons`**：所有图标。
- **`RelayUiSource`**：数据/动作契约。
- **`RelayAirPreviewTest`**：离屏注入 `MockSource` 渲染截图（`showPage`、`disposeForPreview`）。
- **`ApiMessages.ConfigData`**：`serverConfig()` 的返回类型（`configVersion/defaultMode/domains/ports/ipCidrs/publicHost/publicPort/limits/timeouts`）。
- **`javax.swing`**：`JFrame/JPanel/JScrollPane/JTextField/JPasswordField/JTextArea/JDialog/JFileChooser/JOptionPane/JWindow/SwingWorker/Timer`。
- **`java.awt` / Java2D**：`Graphics2D`、`RoundRectangle2D`、`Ellipse2D`、`Line2D`、`Path2D`、`GradientPaint`、`BufferedImage`（测试截图）。
- 已删除的旧依赖：`RelayWebServer`、`RelayEdgeLauncher`、`web/index.html|app.css|app.js`、`java.awt.Desktop.browse`、`HttpServer` 不再被本类或 `RelayApplication` 使用。

## 十二、常见坑与维护注意点

1. **EDT 约束**：所有 Swing 创建/更新（`new RelayAirFrame`、`showPage`、`rebuild*`、弹窗、`toast`、`requestExit` 的 done）必须在 EDT；后台只跑 `runAsync` 的 task。`RelayApplication` 用 `invokeAndWait`；预览测试同样。
2. **`tick` 内不要做阻塞 I/O/网络**：它只读 `source` 的 getter 与更新文本/局部重绘；`ensureControl` 等控制连接工作由 `RelayController.pingOnce` 在后台线程做，不在 EDT。`RulesPage.refreshLive` 触发的 `refreshRules` 走 `runAsync` 后台。
3. **`busy` 与 `ruleBusy` 是不同锁**：`busy` 只保护连接/断开/切模式；`ruleBusy` 保护规则刷新/增删；`channelsLoading` 保护通道读取。动作失败后必须复位对应布尔，否则按钮/后续操作会被锁住（现有回调都已复位）。
4. **重建会丢输入**：不要在用户输入过程中无条件 `rebuildContent()`（例如每秒 tick 仅在状态/主题变化时重建）；`RulesPage` 输入框在 add/remove/成功刷新后清空/重置是预期行为。
5. **`StagePanel` 的 `latencyLabel` 只在已连接时创建**：`refreshLive` 中判空；从已连接切到断开时整页重建，旧 StagePanel 被丢弃。
6. **`FlowDiagram` 与 `Sparkline` 是自绘组件**：绘制前判宽度/高度为 0（预览/首帧布局前可能为 0）；数据从 `source` 实时读，修改 `source` 后需 `repaint`（`StagePanel.refreshLive` 已调用）。
7. **`addClickListener` 递归**：给 `ModeCard`/`ThemeChoice` 整卡安装点击；若内部再有可点击按钮，事件会同时触发（当前这些卡片内没有按钮；新增时要避免重复触发）。
8. **`BoxLayout` 对齐**：`leftAlign`/`lockHeights` 必须在子组件加完后调用（现有页面均遵守）；否则文字会被居中/拉开（尤其 `SetupHero` 的步骤与 `RecentEvents` 行）。
9. **`JWindow` toast 的定位**依赖主窗口在屏幕上（`getLocationOnScreen`）；窗口未显示或移动后 toast 位置不变；异常被吞掉。
10. **端口/输入校验分层**：界面只做“非空”“端口是数字”的即时报错，其他交给 `RelayController`（领域校验集中）；不要把业务校验搬进 UI 而绕过控制器。
11. **修改 `RelayUiSource` 接口**：同步 `RelayController`、`MockSource`、本类与 `RelayUiSource.md`；新增页面要更新 `NAV_KEYS/NAV_LABELS`、`showPage` 白名单、`rebuildContent` switch、`Rebuild` 与 `README` 索引，并加 `RelayAirPreviewTest` 截图项。
12. **样式改动走 `RelayAirTheme`/`RelayAirWidgets`**：不要在 `RelayAirFrame` 里散落硬编码颜色；两套主题的对比度要验证（浅色/暗色截图）；图标在 `RelayAirIcons` 新增。
13. **`ShadowRelay.noUi` 属性不进入本类**：本类只被 `RelayApplication` 在非 noUi 时构造；预览测试直接用 Mock 构造（不受 `noUi` 影响）。
14. **`requestExit` 的 finally/异常**：后台 `disconnect`/`close` 的 `RuntimeException` 被吞掉；即使关闭失败也会 `dispose()` 与 `onExit.run()`（随后 `RelayApplication` 的关闭钩子/进程退出兜底）。
15. **已删除的旧文档/源码**：`structure/client/RelayWebServer.md`、`RelayEdgeLauncher.md`、`structure/client-web/*` 不再存在；讨论 UI 时只引用本文件及 `RelayAirTheme/Widgets/Icons/UiSource/PreviewTest`。
