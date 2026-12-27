# ShadowRelay 结构文档 · 总览与索引

> 面向开发者，以及上下文耗尽后接手本仓库的模型。每个 `structure/**/*.md` 对应一个（或一组）源码/脚本/打包文件：功能、调用关系、实现方法、数据结构、错误处理与注意点。**本文是唯一总索引**；修改代码时同步更新对应文件文档与本文。
>
> 版本基线：0.3.0（Windows：原生 Relay Air + Wintun 系统 VPN；服务端：控制 API + 服务器权威规则/配置；Android：0.2.1-android 方案 A 旧协议客户端；Linux：server-only 发行）。本文档对应 2026-12-27 工作区状态（含未提交改动；`RelayWebServer`/`RelayEdgeLauncher`/`client-web` 已删除）。

## 1. 项目现状

- **Windows 客户端 0.3.0（新架构）**：
  - **UI**：Relay Air **Swing/Java2D 原生桌面窗口**（`RelayAirFrame`、`RelayAirTheme`、`RelayAirWidgets`、`RelayAirIcons`），由 `RelayApplication` 在 EDT 创建。**不依赖浏览器/WebView/Edge，不启动本地 HTTP 服务，不使用 token/URL**；窗口、导航、卡片、流程图、弹窗、toast 与主题全部由本机 Java2D/Swing 绘制；7 个视图（连接、分流规则、节点配置、通道、活动、偏好、首次启用引导）；浅色/暗色两套主题（`RelayAirTheme.Palette`）。
  - **入口**：`Main` → Windows GUI 默认 / `--ui` → `RelayApplication`（`RelayController.open`、EDT 创建 `RelayAirFrame`、`exit.await()`、JVM 关闭钩子）；旧 `--menu`/`--cli` 与非 Windows 默认仍走旧 `ClientApp` + `ClientTerminal`/旧 Swing 代码。
  - **UI 与控制器解耦**：`RelayAirFrame` 只依赖 `RelayUiSource` 接口（读取状态 + 触发动作）；生产实现是 `RelayController`（`implements AutoCloseable, RelayUiSource`，新增 `serverPin()`）；测试实现是 `RelayAirPreviewTest.MockSource`（离屏渲染截图，不启动 Wintun/不连网）。
  - **系统 VPN**：Wintun 虚拟网卡由随包分发的 **sing-box 1.14.11** 子进程（`app/engine/sing-box.exe` + `wintun.dll`）提供数据面；Java 侧自研控制面（`WindowsTunEngine` 生成配置并管理子进程）。
  - **服务器权威规则/配置**：规则与配置只保存在服务器 `server.json`；客户端用控制 API（`rules.list/add/remove`、`config.get`、`channels.list`、`ping/hello`）读写，服务器保存后热更新并广播 `rules.changed`；`RULE_SYNC` 旧路径保留兼容。
  - **模式**：智能模式——**先应用本机直连白名单**（`DirectBypassDomains`：内置 DSH/模型 API 域名 + 只读 DSH `/v1` 配置发现 + 可选系统属性/环境变量追加），命中的域名（含子域、任意端口）优先本机直连；其余按服务器规则——命中走服务器，未命中与 IPv4 目标本机直连。全局模式——除本机/私网目标外所有 TCP 经服务器（`OPEN_GLOBAL`），**不应用直连白名单**；切换模式会重启 Wintun 数据面（约 1–3 秒）。白名单只影响本机路由，不进入服务器规则/协议/UI，详见 `structure/core/DirectBypassDomains.md`。
  - **延迟与速率**：延迟来自持续控制连接的 `ControlClient.ping()`（`RelayController` 每约 2 秒刷新，`latencyMs`）；速率来自本地代理 `RelayStats` 的每秒差分（`speedUpBps`/`speedDownBps`，B/s；`RelayAirTheme.fmtRate`：`<1 MB/s` 显示 `KB/s`、`≥1 MB/s` 显示 `MB/s`，断开 `—`）。原生界面每秒 `RelayAirFrame.tick()` 直接读 `RelayUiSource`（无 HTTP 轮询）。
  - **不再写系统代理/PAC**：启动时只通过 `WindowsSystemProxy.restoreIfOwned()` 清理旧版 `proxy-state.properties` 残留；不安装 CA、不做 HTTPS MITM。
  - **首次启用**：原生连接页/引导区支持“导入 bootstrap…”（`JFileChooser` 选 `client-bootstrap.json`）或“手动填写连接信息…”（`JDialog` 表单：服务器地址/端口/证书 SHA-256 指纹/令牌）；管理员权限或引擎缺失时界面提示“查看处理办法/管理员引导”，不自动提权。
- **服务端**：同一 TLS 1.3 端口按首帧类型分流 `PING`/`OPEN`/`OPEN_GLOBAL`/`RULE_SYNC`/`API_REQUEST`；控制 API 持久连接；规则写盘失败回滚；`channels.list` 通道登记。**Linux 与 Windows 服务端是同一份 `shadowrelay-server.jar`**；Linux 发行改为 **server-only**（JRE 25、systemd 示例、`scripts/package-linux.py`），Linux 终端客户端已弃用、不迁移、不打包。
- **Android 客户端（0.2.1-android）**：WebView + 本地 assets（四主题）+ `VpnService.setHttpProxy` 方案 A；**仍是旧 `RULE_SYNC` + 本地 `rules.json` 实现**，本次只编译/打包，不迁移到 Control API；服务端保留 `RULE_SYNC` 兼容所以仍能连接（但会整表覆盖服务器规则，详见 `android/README.md`）。
- **旧客户端/旧规则文件代码**：`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame` 等仍留在仓库（`--menu`/旧路径/旧测试使用），新 Windows GUI 入口不调用它们（见 `client/LegacyClient.md`）。
- **结构文档规则**：每个新增/修改的生产源码、脚本或打包文件都要有对应 `structure/...md`（脚本与打包文件可合并为 `engine/ENGINE.md`、`server/LinuxPackaging.md` 这类集中文档；Android 9 个 Java 文件各自成文）；修改代码必须同步更新对应文档与本文索引；文档只写代码里真实存在的类名/方法名/字段/JSON 字段，不臆造未实现功能。本总索引必须列出所有 `structure/**/*.md`。

## 2. 模块与目录地图

| 模块/目录 | 职责 | 关键源码与文档 |
| --- | --- | --- |
| `shadowrelay-protocol` | 应用层协议 v1：帧格式、帧类型/上限常量、控制负载（`ControlPayloads`、`RelayStatus`） | `Protocol.java`、`FrameIO.java` → `protocol/*.md` |
| `shadowrelay-core` | 服务端核心（`RelayServer`、`ServerConfig`）、控制 API（`ApiMessages`、`ControlClient`、`ControlApiException`）、客户端核心（`ClientConfig`、`LocalProxyServer`、`DirectBypassDomains`（智能模式直连白名单）、`TunnelClient`、`TlsSupport`、`DirectDnsResolver`、`PublicUpstreamConnector`）、配置/令牌/日志/统计 | `core/*.md` |
| `shadowrelay-platform-windows` | Windows 数据面 `WindowsTunEngine`（sing-box 子进程控制）；旧系统代理 `WindowsSystemProxy`、旧透明模式 `WindowsTransparentProxy`/`WinDivertNative` | `platform-windows/WindowsTunEngine.md`；旧平台类见 `client/LegacyClient.md` |
| `shadowrelay-platform-linux` | Linux 系统代理（`LinuxSystemProxy`，旧客户端路径，不进入新 Linux 包） | 见 `client/LegacyClient.md`、`server/LinuxPackaging.md` |
| `shadowrelay-platform-api` | 系统代理/透明重定向接口 | 既有基线（未单列文档） |
| `shadowrelay-client` | 新入口（`Main`→`RelayApplication`→`RelayAirFrame`/`RelayAirTheme`/`RelayAirWidgets`/`RelayAirIcons` + `RelayUiSource`→`RelayController`）、`RelayUiPreferences`；资源 `src/main/resources/org/shadowrelay/client/assets/icon-256.png`；旧客户端（`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame` 等）；测试 `RelayAirPreviewTest` | `client/*.md` |
| `shadowrelay-server` | 服务端入口 `Main`、控制台 `ServerConsole`、初始化/离线管理 `ServerSetup` 与集成测试（与 Linux 发行同一份 jar） | `server/*.md` |
| `android/` | Android 10+ 独立 Gradle 工程（方案 A：`VpnService.setHttpProxy` + 本地 HTTP 代理 + 旧协议 `RULE_SYNC`/`OPEN`；WebView 四主题 UI） | `android/*.md` |
| `scripts/` | `fetch-windows-engine.py`（下载/校验 Windows 引擎二进制）、`package-linux.py`（Linux server-only 发行打包） | `engine/ENGINE.md`、`server/LinuxPackaging.md` |
| `packaging/windows/` | `ShadowRelay.cmd`（UAC 启动器）、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`engine/`（二进制不入 Git + 说明/许可证）、旧 `windivert/`、图标 | `engine/ENGINE.md` |
| `packaging/linux/` | `shadowrelay-server`（启动脚本）、`README-Linux.txt`、`THIRD-PARTY-NOTICES.txt`、遗留 `shadowrelay-client`/`ShadowRelay.png`（不再打包） | `server/LinuxPackaging.md` |
| `docs/`、`dist/`、`android/*.log` 等 | docs 参考/历史文档（部分待 lead 同步）；`dist/` 为构建输出（被 `.gitignore` 忽略）；根目录 `*.log` 为历史构建日志 | 不在 structure 文档范围 |
| `structure/` | 本目录：逐文件中文说明 + 本总览 | 本文 |

模块依赖（编译期，自下而上）：`protocol` → `core` → `platform-api` → `platform-windows`/`platform-linux` → `client`；`server` 依赖 `core`（`shadowrelay-server/pom.xml` 的直接依赖）。`android/` 独立 Gradle 工程，不参与根 Maven 构建。根工程构建需 **JDK 25+**（`maven.compiler.release=25`，本机用 JDK 27）、Maven 3.9+；Android 需 **JDK 17** + Android SDK 35 + Gradle 8.9。

## 3. 新架构组件图与数据流（原生 UI）

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ RelayAirFrame（Swing/Java2D 原生窗口；EDT；javax.swing.Timer 每 1s tick）       │
│  顶栏：品牌/导航（连接·分流规则·节点配置·通道·活动）+ 延迟/上/下行/状态/齿轮    │
│  页面：ConnectPage / RulesPage / ConfigPage / ChannelsPage / ActivityPage /   │
│        PreferencesPage；弹窗：bootstrap 文件选择、手动连接、退出确认、toast     │
│  数据/动作只经 RelayUiSource（Java 方法调用；无 HTTP、无 JSON API、无 token）   │
└───────────────────────────────┬──────────────────────────────────────────────┘
                                │ RelayUiSource（读取 getter + 后台 SwingWorker 动作）
┌───────────────────────────────▼──────────────────────────────────────────────┐
│ RelayController（implements AutoCloseable, RelayUiSource；连接生命周期、        │
│  State、规则/配置内存快照、活动、主题、指标；open() 持有 client.lock 单实例锁）  │
│                                                                              │
│  ├─ ControlClient ─── TLS 1.3 + 证书指纹固定 ──▶ RelayServer（控制 API 持久连接）│
│  │     hello/ping/rules.list/rules.add/rules.remove/config.get/channels.list │
│  │     ◀── TYPE_API_EVENT rules.changed（热更新事件）                           │
│  │                                                                           │
│  ├─ LocalProxyServer（127.0.0.1:17890，冲突时随机回退端口）                     │
│  │     ├─ 智能直连白名单（DirectBypassDomains）命中 ─▶ connectDirect（优先于服务器规则；仅智能模式）│
│  │     ├─ 智能命中 / 全局公网 ─▶ TunnelClient ─ OPEN / OPEN_GLOBAL + DATA/FIN/RST ─▶ RelayServer ─▶ 目标 │
│  │     └─ 智能未命中 / 全局私网 ─▶ connectDirect（DirectDnsResolver 解析真实 IPv4）─▶ 目标              │
│  │                                                                           │
│  └─ WindowsTunEngine                                                         │
│        ├─ 写 runtime/wintun-engine.json（buildConfigJson 生成）               │
│        ├─ 启动 sing-box.exe run -c ...（数据面）+ wintun.dll                  │
│        └─ Wintun 网卡 ShadowRelayVpn<后缀>：接管默认路由/DNS（FakeIP 198.18/15）│
│             应用 TCP ─▶ HTTP 出站 127.0.0.1:<proxyPort> ─▶ LocalProxyServer   │
│             Java/ShadowRelay 进程（process_name）直连，DNS 绕开 FakeIP          │
└──────────────────────────────────────────────────────────────────────────────┘
```

文字版数据流：

1. **控制面（进程内直连）**：`RelayAirFrame` 在 EDT 调用 `RelayUiSource` 的 getter 渲染页面；用户动作通过 `SwingWorker`（`runAsync`）在后台线程调用 `RelayController` 的方法（`connect/disconnect/setMode/addRule/removeRule/refreshRules/refreshConfig/channels/setTheme/importBootstrap/updateConnection/elevateMessage/close`）。`RelayController` 再通过 `ControlClient`（TLS 1.3）与 `RelayServer` 交互。**没有 `RelayWebServer`、没有 `/api/*`、没有随机 token、没有 Edge/WebView**。
2. **数据面（隧道）**：应用 → Wintun（sing-box）→ HTTP 出站 `127.0.0.1:<proxyPort>` → `LocalProxyServer` 判定走隧道 → `TunnelClient` 每条连接新建 TLS 1.3 会话并发送 `OPEN` / `OPEN_GLOBAL` → `RelayServer` 认证、白名单（`OPEN`）或跳白名单（`OPEN_GLOBAL`）、目标校验/公网 DNS、连接上游 → `FrameRelay` 双向帧中继。
3. **数据面（直连）**：`LocalProxyServer` 判定直连（智能模式下先查直连白名单 `DirectBypassDomains`，命中即直连、优先于服务器规则；全局模式不应用该白名单）→ `DirectDnsResolver` 解析真实 IPv4（或直接 IPv4 字面量）→ 本机 `Socket.connect` → 明文双向 `pump`，不进服务器。
4. **DNS**：应用 DNS 被 Wintun 的 FakeIP（`198.18.0.0/15`）接管，sing-box 把 TCP 还原成域名交给本地代理（`CONNECT 域名:端口`），所以代理能按域名规则分流；Java 进程在 `hijack-dns` 之前被 `process_name` 直连，且 `DirectDnsResolver`/`TlsSupport` 绕开系统解析器拿真实 IPv4，避免直连假地址。
5. **事件回流**：`RelayServer` 保存规则成功后向所有已认证控制会话广播 `rules.changed` → `ControlClient` 读线程 → `RelayController.onControlEvent` → `applyRules` → `LocalProxyServer.updateRules`（不重启 Wintun，已有连接不中断，新连接生效）。
6. **UI 刷新**：`RelayAirFrame.tick()` 每秒检查 `source.theme()`/`source.state()`：主题变化 → 整帧重建；状态变化 → 重建内容页；否则只更新顶栏指标并调用当前页 `refreshLive()`（连接页指标/延迟曲线；规则页 `rulesVersion` 变化后刷新；活动页按签名重建列表）。页面切换、动作成功后也重建（见第 5 节）。

## 4. 完整文件索引（全部 `structure/**/*.md`）

> 新读者建议顺序：`client/RelayAirFrame.md` → `client/RelayUiSource.java.md` → `client/RelayController.md` → `client/RelayApplication.md` → `platform-windows/WindowsTunEngine.md` → `core/LocalProxyServer.md` → `core/ControlClient.md` → `core/RelayServer.md` → `core/ApiMessages.md` → `protocol/Protocol.md` + `protocol/FrameIO.md` → `engine/ENGINE.md`、`server/LinuxPackaging.md`、`android/README.md`。

### 4.1 协议层（`shadowrelay-protocol`）
- [protocol/Protocol.md](protocol/Protocol.md) — 协议常量、帧类型（含 10–13）、`MAX_API_PAYLOAD`、`isKnownType`/`isApiType`
- [protocol/FrameIO.md](protocol/FrameIO.md) — 帧读写、按类型负载上限（DATA/RULE_SYNC/API/其它控制）、写帧线程安全

### 4.2 核心层（`shadowrelay-core`）
- [core/ApiMessages.md](core/ApiMessages.md) — 控制 API JSON 信封、DTO、编解码、错误码
- [core/RelayServer.md](core/RelayServer.md) — 服务端：鉴权、OPEN/OPEN_GLOBAL、RULE_SYNC 兼容、控制 API 持久连接、规则权威与广播
- [core/ServerConfig.md](core/ServerConfig.md) — 服务端配置模型：`defaultMode`、`rulesVersion`/`configVersion`、`policy.allowGlobal` 与校验
- [core/ControlClient.md](core/ControlClient.md) — 控制 API 长连接客户端：请求 id 匹配、事件分发、业务辅助、超时/关闭
- [core/ControlApiException.md](core/ControlApiException.md) — 控制 API 业务错误异常（`code` + `message`）
- [core/ClientConfig.md](core/ClientConfig.md) — `client.json` 模型：Wintun 默认模式、校验放宽、只存连接信息与本地参数
- [core/LocalProxyServer.md](core/LocalProxyServer.md) — 本地 HTTP 代理：智能/全局分流、智能直连白名单优先、直连 DNS、`updateRules`/`updateMode`、统计与连接计数
- [core/DirectBypassDomains.md](core/DirectBypassDomains.md) — 智能模式直连白名单：内置 DSH/模型 API 域名、只读 DSH 配置 `/v1` 发现、`-Dshadowrelay.direct.whitelist`/环境变量追加、30 秒 TTL、后缀匹配与 IP 拒绝
- [core/DirectBypassDomainsTest.md](core/DirectBypassDomainsTest.md) — 白名单单元测试（3 个用例）：内置域名/子域/IP 拒绝、DSH 配置发现、系统属性追加
- [core/DirectBypassRoutingTest.md](core/DirectBypassRoutingTest.md) — 路由单元测试（1 个用例）：反射验证 `shouldTunnel` 的智能模式白名单优先与全局模式不生效
- [core/TunnelClient.md](core/TunnelClient.md) — 数据隧道客户端：`open/openIpv4/openGlobal/openGlobalIpv4`、`TunnelSession`、旧 `probe`/`syncRules`
- [core/PublicUpstreamConnector.md](core/PublicUpstreamConnector.md) — 服务端公网出口：DNS 超时、全部地址公网校验、多地址共享连接预算
- [core/DirectDnsResolver.md](core/DirectDnsResolver.md) — 直连独立 UDP A 记录解析器：缓存、DNS 报文解析、绕过 FakeIP
- [core/TlsSupport.md](core/TlsSupport.md) — TLS 1.3、自签证书与指纹固定、服务器域名解析先走 `DirectDnsResolver`
- [core/ProxyIntegrationTest.md](core/ProxyIntegrationTest.md) — 代理 + 服务端 + 直连的端到端集成测试（6 个用例）

### 4.3 平台层（`shadowrelay-platform-windows`）
- [platform-windows/WindowsTunEngine.md](platform-windows/WindowsTunEngine.md) — Wintun 数据面控制器：引擎定位、`buildConfigJson`、启动/就绪/停止/重启、网卡唯一命名、管理员检测、测试属性

### 4.4 客户端（`shadowrelay-client`，原生 Relay Air）
- [client/RelayApplication.md](client/RelayApplication.md) — 原生桌面入口：EDT 创建 `RelayAirFrame`、主题安装、退出信号、JVM 关闭钩子、`shadowrelay.noUi`
- [client/RelayAirFrame.md](client/RelayAirFrame.md) — 原生主窗口：7 页面、顶栏、卡片/流程图/折线图、弹窗、toast、退出确认、每秒 tick、已知边界；1220×800/最小 1120×780、页面竖向滚动、`ConfigPage` 双卡等高、`FlowDiagram` 紧凑几何
- [client/RelayAirTheme.md](client/RelayAirTheme.md) — 浅/暗 `Palette`（31 色 token）、FlatLaf 安装、字号可读性补偿（`font`/`mono`）、抗锯齿、格式化（`fmtRate`/`fmtLatency`/…）
- [client/RelayAirWidgets.md](client/RelayAirWidgets.md) — 自绘组件库：`RoundPanel`/`Card`/`RelayButton`/`IconButton`/`NavButton`/`Pill`/输入框/滚动（页面级 `scroll()` 容器与 `Page Scrollable`）
- [client/RelayAirIcons.md](client/RelayAirIcons.md) — Java2D 24×24 矢量图标库（名称与用途、实现方式）
- [client/RelayUiSource.java.md](client/RelayUiSource.java.md) — UI 与控制器的最小接口（读取/动作/线程约定/Mock）
- [client/RelayAirPreviewTest.md](client/RelayAirPreviewTest.md) — 离屏视觉回归：`MockSource`、10 张 1220×800 截图、运行方式与边界
- [client/RelayController.md](client/RelayController.md) — 连接生命周期、服务器规则/配置内存、端口回退、模式切换、指标采样、活动、首次启用、主题、锁模型、`RelayUiSource` 实现
- [client/RelayUiPreferences.md](client/RelayUiPreferences.md) — 主题偏好 `relay-ui.json`（仅 `light`/`dark`）
- [client/Main.md](client/Main.md) — 客户端入口：参数解析、`--restore-proxy` 优先清理、GUI/终端分派、退出码
- [client/LegacyClient.md](client/LegacyClient.md) — 旧 Swing/终端/`rules.json`/旧主题/旧系统代理/WinDivert 代码与迁移边界

### 4.5 服务端（`shadowrelay-server` 与 Linux 打包）
- [server/Main.md](server/Main.md) — 服务端入口：`--init`/`--run`/`--print-bootstrap`/`--default-mode`/`--config`
- [server/ServerConsole.md](server/ServerConsole.md) — 交互控制台与 `runForeground`（服务器规则权威文案、默认模式）
- [server/ServerSetup.md](server/ServerSetup.md) — 初始化、证书/令牌轮换、bootstrap、离线规则与默认模式编辑、版本递增
- [server/ApiMessagesTest.md](server/ApiMessagesTest.md) — 控制 API 信封/DTO 单元测试（6 个）
- [server/ControlApiIntegrationTest.md](server/ControlApiIntegrationTest.md) — 控制 API/OPEN_GLOBAL/RULE_SYNC 广播端到端测试（6 个）
- [server/ServerSetupTest.md](server/ServerSetupTest.md) — 服务端配置默认值/校验/版本语义测试（4 个）
- [server/LinuxPackaging.md](server/LinuxPackaging.md) — **Linux server-only 发行**：`scripts/package-linux.py`、`packaging/linux/shadowrelay-server`、`README-Linux.txt`、`THIRD-PARTY-NOTICES.txt`、JRE 25、systemd、遗留 `shadowrelay-client`、同步状态

### 4.6 引擎与 Windows 打包
- [engine/ENGINE.md](engine/ENGINE.md) — **集中说明**：`scripts/fetch-windows-engine.py`、`packaging/windows/engine/README.md` + 二进制 + 许可证、`ShadowRelay.cmd`、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`.gitignore` 引擎忽略规则、数据流、发行布局、合规与常见坑

### 4.7 Android 客户端（`android/`，WebView 方案 A，旧协议）
- [android/README.md](android/README.md) — Android 总览：方案 A、旧 `RULE_SYNC` + 本地 `rules.json`（会覆盖服务器规则）、数据流、存储、构建、已知边界
- [android/RelayApp.md](android/RelayApp.md) — 进程级状态中心：配置/日志/规则文件/统计/串行 worker/`stateJson`
- [android/RelayConfig.md](android/RelayConfig.md) — 配置模型与校验（host/指纹/域名/端口、四主题、prefs 明文令牌）
- [android/RulesFile.md](android/RulesFile.md) — 独立 `rules.json` 解析/写入（兼容 bootstrap 只取规则、512 KiB 上限）
- [android/RelayClient.md](android/RelayClient.md) — 协议 v1 子集：TLS 固定指纹、`PING`、`RULE_SYNC`、`OPEN`、`DATA/FIN/RST`、`Tunnel`
- [android/LocalProxy.md](android/LocalProxy.md) — `127.0.0.1:17890` 本地 HTTP 代理：命中隧道/未命中直连、错误与统计
- [android/Remote.md](android/Remote.md) — 本地代理上游抽象（`RelayClient.Tunnel` / `SocketRemote`）
- [android/ShadowVpnService.md](android/ShadowVpnService.md) — 前台 VPN 服务：`PING → RULE_SYNC → startProxy → setHttpProxy`、通知、撤销清理
- [android/MainActivity.md](android/MainActivity.md) — WebView 容器、`ShadowBridge`、VPN 授权、文件选择/导出、返回键、系统栏主题
- [android/ThemeColors.md](android/ThemeColors.md) — 四主题系统栏色映射
- [android/Assets.md](android/Assets.md) — `index.html`/`style.css`/`app.js`（四主题、桥接、mock 预览、轮询 450ms）与图片/资源
- [android/Build.md](android/Build.md) — Gradle/AGP/Wrapper、`AndroidManifest`、构建命令、产物与签名、背景/版本

### 4.8 未单列文档的既有基线（本次未改动；按需读源码）

- `shadowrelay-protocol`：`Frame`、`ControlPayloads`、`RelayStatus`、`ProtocolException`（在 `Protocol.md`/`FrameIO.md`/`TunnelClient.md`/`RelayServer.md` 中被引用）
- `shadowrelay-core`：`ConfigStore`、`TokenStore`、`Bootstrap`、`Hashes`、`HostRules`、`IpRules`、`TargetPolicy`、`UpstreamConnector`、`UpstreamException`、`FrameRelay`、`CertTools`、`Log`、`JsonSupport`、`FilePermissions`、`RelayStats`、`PacScript`、`TunnelOpenException`
- `shadowrelay-client`：`AppPaths`（**仍被 `Main` 使用**）、`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame`、`UiWidgets`、`MascotAssets`（旧路径，见 `client/LegacyClient.md`）
- `shadowrelay-platform-*`：`WindowsSystemProxy`、`WindowsTransparentProxy`、`WinDivertNative`、`LinuxSystemProxy`、`SystemProxyController`、`TransparentRedirector`（旧路径/清理残留用，见 `client/LegacyClient.md`）
- 其它：`docs/`、`packaging/linux/ShadowRelay.png`、根 `README.md`（**头部已更新为 0.3.0 原生 UI 说明；下半部分目录结构/构建/发布/当前发布等仍保留旧历史描述，待 lead 同步**）

> 上述文件属于既有基线且本次未被要求修改；如果后续对这些文件做行为改动，应补充对应 `structure/**` 文档并更新本索引。`AppPaths` 仍被 `Main` 使用，`WindowsSystemProxy.restoreIfOwned` 仍被 `RelayController` 用于清理旧 PAC 残留。

## 5. 关键流程

### 5.1 首次配置（服务器初始化 → 原生界面导入连接信息）

1. **服务端**（`structure/server/ServerSetup.md`、`server/Main.md`）：`ServerSetup.initialize(...)` 生成/轮换 `server.crt`/`server.key`、客户端令牌（`server.json` 的 `auth.clients` 只存 SHA-256）并写 `client-bootstrap.json`（含 `serverHost`、`serverPort`、`tlsCertSha256`、`token`、规则等字段）；`--print-bootstrap` 可重新导出；默认模式由 `--default-mode` / 控制台写入 `server.json.defaultMode`。
2. **客户端首次打开**：`RelayController.open` 读 `client.json`；`serverConfigured()` 为 false（缺 host / 指纹非 64 hex / 令牌空）时 `RelayUiSource.serverConfigured()` 为 false；`RelayAirFrame` 连接页显示 `SetupHero`（“首次启用”：导入 bootstrap / 手动填写 / 三步指引 / 环境状态：非管理员→暖色提示 `ShadowRelay.cmd`，缺引擎→红色提示 `engineDir`，否则绿色“运行环境正常”）。
3. **导入 bootstrap**：连接页/偏好页点“导入 bootstrap…” → `RelayAirFrame.showBootstrapDialog()`：若状态为 `CONNECTED`/`CONNECTING` 直接提示“请先断开 VPN 再导入连接配置”；否则 `JFileChooser`（初始目录 `configDir`，过滤器 `*.json`）读取文件文本 → `runAsync(() -> source.importBootstrap(content))` → `RelayController.importBootstrap`：`Bootstrap.validate()` 后只取连接四字段 → `applyConnection`：`copyConfig` → 清空本地 `rules.domains/ports` 与 `transparent.ipCidrs` → 置 `mode="wintun"` → `validate()` → `TokenStore.save(configDir/secrets/client.token)` → `ConfigStore.save(client.json)` → 重置内存规则/默认模式/`selectedMode`。**bootstrap 中的规则字段不落本机**（规则在服务器）。成功：清 `channelCache`、toast“bootstrap 配置已导入”、重建顶栏与内容。
4. **或手动填写**：连接页/偏好页点“手动填写连接信息…”/“手动填写…” → `showManualDialog()` 模态表单（服务器地址、端口、证书 SHA-256 指纹、客户端令牌；回填 `source.serverHost()`、`serverPort`、`source.serverPin()` 完整指纹、`source.loadToken()`）→ 点击“保存并应用”：端口必须为数字（否则对话框内红字“端口必须是数字”）；令牌留空则沿用 `source.loadToken()`；`runAsync(() -> source.updateConnection(hostText, portNumber, pinText, finalToken))` → `RelayController.updateConnection` 校验 host（`ClientConfig.normalizeConnectHost`）、端口（1–65535）、指纹（`Hashes.normalizeFingerprint`，64 hex）、令牌长度 16–512 → `applyConnection`（同上）。成功关闭对话框、toast“连接配置已保存”、重建；失败在对话框内显示错误并重新启用按钮。
5. **管理员权限/引擎缺失**：`RelayUiSource.isAdministrator()` 为 false 时连接页/引导区显示管理员提示，点“查看处理办法/管理员引导” → `showElevateInfo()` 弹窗显示 `RelayController.elevateMessage()`（“请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd（或 ShadowRelay.exe）；…”）——**不会自动提权**，用户需关闭后以管理员运行 `ShadowRelay.cmd`（UAC 启动 `ShadowRelay.exe`）。`engineAvailable=false` 显示“未找到引擎组件：<engineDir>”，检查 `sing-box.exe`/`wintun.dll`/`libcronet.dll` 与 `python scripts/fetch-windows-engine.py`。

### 5.2 连接（`RelayAirFrame.connectNow()` → Wintun 接管）

1. 连接页状态为 `DISCONNECTED`/`ERROR` 时按钮文案“开启 Windows VPN/重试连接”；点击 → `connectNow()`：`busy` 防重，`runAsync(() -> source.connect())` 在后台调用 `RelayController.connect()`。
2. `RelayController.connect()`（`lifecycle` 锁）：`state=CONNECTING`；前置检查顺序：`serverConfigured()` → `isAdministrator()` → `engineAvailable()` → `loadToken()` 非空。
3. 控制连接：复用/新建 `ControlClient`（`addEventListener(onControlEvent)`、`connect()`），随后 `ping()`（首延迟）、`hello()`、`configGet()`、`rulesList()`；`applyServerState(...)` 把默认模式、规则快照、`ConfigData` 写入内存；`selectedMode` 为空时用 `hello.defaultMode()`。
4. 本地代理：两次尝试 `LocalProxyServer(attemptConfig, token, Mode.parse(mode()))`：`attemptConfig` 副本填入服务器规则快照（`rules.ports` 空时用 `cfg.ports()`）、清空 `transparent.ipCidrs`；第一次用 `client.json` 的 `proxy.listenPort`（默认 17890），绑定失败第二次改用 `freeLoopbackPort()` 随机端口；端口不写回 `client.json`。实际端口 `proxyPort` 返回给引擎。
5. 数据面：`new WindowsTunEngine(engineDir, runtimeDir, proxyPort).start(Mode.parse(mode()))`：生成唯一网卡名 `ShadowRelayVpn<后缀>` → `buildConfigJson` 写 `runtime/wintun-engine.json` → 清空日志 → 启动 `sing-box.exe run -c` → 等待 `inbound/tun[tun-in]: started`（18 秒）→ 接管默认路由/DNS。
6. 提交：`state=CONNECTED`、`connectedAtMs`、`latencyMs=firstLatency`、`lastStats`、`startTimer()`（1 秒 tick、约 2 秒 ping）、活动与日志。
7. 失败：`catch` 中按新资源逐项停止（Wintun 引擎 → 本地代理 → 仅当本次新建的控制连接）、`state=ERROR`、`lastError`、`latencyMs=-1`，记录“连接失败”活动，抛出 `IOException`；`RelayAirFrame` 失败回调重置 `busy`/`lastState`、`showError("连接失败", message)` 并重建（页面显示 `ERROR` 与 `lastError`）。
8. 成功后：`RelayAirFrame` 重置 `busy`/`lastState` 并重建；此后 `tick()` 每秒读状态/指标（页面 `StagePanel.refreshLive` 更新时长、延迟、上下行、Sparkline、FlowDiagram）。

### 5.3 智能 / 全局切换

1. 连接页点击模式卡 → `RelayAirFrame.chooseMode(next)`：`busy` 防重；与 `source.mode()` 相同则忽略；`runAsync(() -> source.setMode(next))` → `RelayController.setMode(requested)`：归一化（`"global"` 忽略大小写，否则 `"smart"`）；同当前模式直接返回。
2. 若 `CONNECTED` 且 engine/proxy 非空：**先** `engine.restart(WindowsTunEngine.Mode.parse(next))`（sing-box 以新模式的 UDP 策略重启、新网卡名），**再** `localProxy.updateMode(LocalProxyServer.Mode.parse(next))`；失败时尝试 `restart(previous)` + `updateMode(previous)` 回滚并抛出。
3. `selectedMode=next`（不持久化；重启应用后回到服务器 `defaultMode`；`applyConnection` 也会重置为 null），记录活动/日志；`RelayAirFrame` 成功回调 `toast("已切换到智能模式/全局模式")` 并重建顶栏/内容；失败 `showError("切换模式失败", message)`。
4. 未连接时只改 `selectedMode`，下一次 `connect()` 按新模式启动代理与引擎。
5. 语义差异：`smart` 先查直连白名单 `DirectBypassDomains`（命中域名优先直连，**优先于服务器规则**）；未命中则规则命中域名走 `OPEN`，未命中域名与 IPv4 直连。`global` 域名全部 `OPEN_GLOBAL`（**不应用直连白名单**）、公网 IPv4 也 `OPEN_GLOBAL(IPV4)`、私网/回环 IPv4 直连；数据面 UDP 策略见 `WindowsTunEngine.md`。模式切换期间重启数据面约 1–3 秒；白名单不随模式切换重建（切到全局时自然不生效，切回智能立即恢复）。

### 5.4 规则增删热更新（服务器权威）

1. 规则页输入域名 → Enter 或点“添加到服务器” → `RelayAirFrame.RulesPage.addRule()`（`ruleBusy` 防重；空输入红字提示“请输入要添加的域名，例如 fanbox.cc”）→ `runAsync(() -> source.addRule(domain))` → `RelayController.addRule`（`ruleLock` 串行；空域名抛 `IllegalArgumentException`；`ensureControl()`——未连接时也建立控制连接但不启动 VPN）→ `ControlClient.rulesAdd`。每行“移除”→ `removeRule` 同理；IP/CIDR 行只展示、无移除按钮。
2. `RelayServer.dispatchApi` 在 `policyLock` 内：`HostRules.normalizeDomain` 规范化 → 幂等检查（已存在/不存在则不写盘不广播、版本不变）→ 数量/空集合等校验 → 版本递增（`rulesVersion`、`configVersion` 各 +1）→ `validateAndSaveRules`（编码事件长度校验 + `ConfigStore.save` 原子写 `server.json`，失败回滚内存与版本）→ 生成本次快照。
3. 服务端先向**请求方**写 `TYPE_API_RESPONSE`（`RulesAddResult`/`RulesRemoveResult` 含快照与 `added/removed`），随后 `broadcastRulesChanged(snapshot, "api")` 向所有已认证控制会话（含请求方）发 `TYPE_API_EVENT {event:"rules.changed", data:RulesSnapshot}`；单个会话发送失败只关闭该会话。
4. 客户端 `ControlClient` 读线程收到事件 → `RelayController.onControlEvent` → 解析 `RulesSnapshot` → `applyRules(...)`：更新内存 `domains/ports/ipCidrs/rulesVersion`（`changed` 判定），并调用 `localProxy.updateRules(domains, ports)`（仅更新代理内存/PAC，不重启 Wintun；新连接立即按新规则，已有连接不受影响）；记录“服务器规则已热更新”活动。
5. `addRule/removeRule` 还在响应路径调用 `applyRules(...)`（与事件幂等）并记录“添加/移除 … 已保存到服务器 · 热更新到 N 个通道”活动；`RelayAirFrame` 成功回调清空输入、toast、重建顶栏与页面（规则列表按新快照重建，热更新记录/最近热更新来自 `source.activity()`）；失败时页内 `flash` 显示“添加/移除失败，服务器规则未改变：…”。
6. 规则页 `refreshLive()` 发现 `source.rulesVersion() != shownVersion` 时自动 `refreshRules()`（节流 3 秒）；顶部刷新按钮可手动刷新；失败手动提示“刷新失败：…”，自动刷新失败静默。
7. 旧客户端 `TunnelClient.syncRules` / Android `RelayClient.syncRules` → `TYPE_RULE_SYNC`：服务端比较后整表替换、递增版本、写盘、广播 `rules.changed(source="RULE_SYNC")`（相同规则幂等）；`server.json` 的规则在重启后仍生效（`ControlApiIntegrationTest` 覆盖）。**Android 的 `RULE_SYNC` 会覆盖服务器规则**（见 `android/README.md`）。
8. 服务端离线编辑（`ServerSetup`/`ServerConsole`）与在线 API 写同一 `server.json` 与同一套版本号，但离线编辑**不热更新运行中的服务端内存**，需重启。
9. **直连白名单不受服务器规则影响（2026-12-27）**：`LocalProxyServer.updateRules` 只替换服务器规则快照；智能模式直连白名单 `DirectBypassDomains` 由本机维护（内置 + DSH 配置 + 属性/环境变量，30 秒 TTL 重扫 DSH 文件），判断在 `shouldTunnel` 中**先于**服务器规则。因此智能模式下即使把白名单域名（如 `api.deepseek.com`）加入服务器规则，仍本机直连；全局模式下白名单不生效（公网域名仍 `OPEN_GLOBAL`）。详见 `structure/core/DirectBypassDomains.md`。

### 5.5 延迟与速率采样（指标链路）

1. `RelayController.connect()` 成功后 `startTimer()`：单线程 daemon `shadowrelay-metrics` 执行 `scheduleAtFixedRate(tick, 1, 1, SECONDS)`。
2. 每次 `tick`（1 秒）：读取 `localProxy.stats().snapshot()`；`seconds = max(0.2, (now-lastStatsAtMs)/1000)`；`up/down = ΔbytesUp/ΔbytesDown`（负值归零）；`speedUpBps/speedDownBps = round(delta/seconds)`（字节/秒）；`activeConnections = snapshot.active()`、`tunneledConnections = tunneledActive()`、`directConnections = directActive()`；保存 `lastStats`/`lastStatsAtMs`。
3. 每 2 次 `tick` 启动虚拟线程 `shadowrelay-ping` 执行 `pingOnce()`：`pingBusy` 防重入；`state==CONNECTED` 时 `ensureControl()` → `ControlClient.ping()`（`call("ping")` 往返毫秒）→ `latencyMs`；失败 `latencyMs=-1` 并 debug 日志（不改变 `state`）。
4. `RelayAirFrame.tick()`（EDT，每 1 秒）调 `updateTopbar()`：`topLatency = fmtLatency(latencyMs)`；`hasTraffic = state==CONNECTED || latencyMs >= 0` → 上行/下行显示 `fmtRate(speedUpBps/speedDownBps)`，否则 `—`；`statusChip.update(state, mode)`。随后状态变化则重建内容页，否则 `activePage.refreshLive()`：连接页 `StagePanel.refreshLive()` 更新时长/延迟/上下行/Sparkline/FlowDiagram；规则页按版本刷新；活动页按签名重建；其它页为空实现。
5. 格式化（`RelayAirTheme`）：`fmtRate(bps)`：`< 1 MB/s`（`1048576 B/s`）→ `Math.min(1023, Math.round(v/1024)) + " KB/s"`；`≥ 1 MB/s` → `String.format(Locale.ROOT, "%.1f MB/s", v/1048576.0)`；`fmtLatency(ms)`：负值 → `—`，否则 `ms + " ms"`；`fmtDuration`：`HH:MM:SS`（可超 99 小时）。
6. 断开或未连接时：`disconnect()` 清零；`tick` 的非 CONNECTED 分支也清零并保持为 0。
7. 注意速率统计包含**直连 + 隧道**（`RelayStats` 由 `LocalProxyServer` 的 `FrameRelay` 与 `pump` 累计，`bytesUp` 客户端→目标，`bytesDown` 目标→客户端）；延迟是**到服务器的控制 API 往返**，不是目标网站延迟。

### 5.6 断开与退出恢复

1. 连接页点“断开 VPN” → `RelayAirFrame.disconnectNow()`（`busy` 防重）→ `runAsync(() -> source.disconnect())` → `RelayController.disconnect()`（`lifecycle`）：`stopTimer()` → 置空并停止 `engine.stop()`（sing-box 退出，Wintun 网卡/默认路由/DNS 恢复）→ `localProxy.close()`（关闭监听与已接受连接）→ `control.close()`（结束控制连接）→ `state=DISCONNECTED` → 清零 `latencyMs/speedUpBps/speedDownBps/active/tunneled/direct/connectedAtMs` → 记录活动“已断开 VPN，系统网络已恢复”；成功回调 `toast("已断开 VPN，系统网络已恢复")`、重建页面。
2. 退出应用：用户关闭原生窗口 → `RelayAirFrame.requestExit()`：已连接/连接中先确认“正在使用 VPN。退出会断开连接并恢复系统网络，确定退出？”；取消则不退出；`closing=true`、停止 `ticker`、等待光标；`SwingWorker` 后台 `source.disconnect()` + `source.close()`（吞 `RuntimeException`）；`done()`（EDT）`dispose()` 窗口 → `onExit.run()`（`RelayApplication` 的 `exit.countDown()`）→ 主线程 `exit.await()` 返回 → 移除关闭钩子 → 返回 0。
3. JVM 关闭钩子（Ctrl+C、系统注销/关机、外部终止）：`RelayApplication` 注册 `shadowrelay-relay-shutdown` → `controller.disconnect()` + `controller.close()`（捕获 `RuntimeException` 记 warn；不调用 `onExit`）。
4. `shadowrelay.noUi=true`：不创建窗口，`RelayController.open` 后注册 `controller::close` 钩子并永久等待（无退出接口，需外部终止进程）；`RelayController.close()` 内部 `disconnect()` 仍按“引擎 → 代理 → 控制连接”释放。
5. 异常退出/强杀：关闭钩子不运行；Wintun 网卡/路由通常由 sing-box 退出清理或系统回收，可能残留 `ShadowRelayVpn*` 网卡（设备管理器卸载或重启；正常断开自动清理）；`client.lock` 由操作系统释放。
6. 已实测：断开后默认路由恢复（见第 10 节）。

## 6. 协议 v1 扩展（兼容旧客户端）

- **版本号不变**：帧头 `version(1)=1 + type(1) + length(u16) + payload`；`Protocol.VERSION=1`。
- **新帧类型**（`Protocol.java`）：
  - `TYPE_API_REQUEST=10`（客户端→服务端 JSON 请求信封）、`TYPE_API_RESPONSE=11`（服务端→客户端响应信封）、`TYPE_API_EVENT=12`（服务端→客户端事件，当前只有 `rules.changed`）；
  - `TYPE_OPEN_GLOBAL=13`（负载与 `TYPE_OPEN` 相同：`ControlPayloads.OpenRequest`；结果仍是 `TYPE_OPEN_RESULT(2)`；服务端跳过域名/端口/CIDR 白名单，但仍做认证、`allowGlobal` 开关、地址合法性、公网/SSRF 校验）。
- **`isKnownType`** 范围扩展到 1–13；**`isApiType`** 判定 10/11/12；**`MAX_API_PAYLOAD=32_768`**。
- **`FrameIO.read` 读取上限**：`DATA(3)` → `clamp(dataFrameMaxBytes, 1, 65535)`；`RULE_SYNC(8)` → 32_768；API 帧 → 32_768（不受 `limits.frameBytes` 影响）；其余控制帧 → 2_048。`FrameIO.write` 只校验类型已知与 `<= MAX_WIRE_PAYLOAD(65535)`；业务层（`boundedResponse`、规则写盘前检查）保证 API 响应/事件 ≤ 32 768。
- **控制 API 信封**（`ApiMessages.java`，详见 `structure/core/ApiMessages.md`）：
  - 请求 `{"id":1,"op":"rules.add","token":"…","args":{…},"clientId":"windows"}`（`args` 缺省 `{}`；`token` 首帧必填，后续可省；`clientId` 可选）；
  - 成功响应 `{"id":1,"ok":true,"data":{…},"error":null}`；失败响应 `{"id":1,"ok":false,"data":null,"error":{"code":"BAD_REQUEST|UNAUTHORIZED|INTERNAL_ERROR","message":"…"}}`；
  - 事件 `{"event":"rules.changed","data":RulesSnapshot}`。
- **操作**：`hello`、`ping`、`rules.list`、`rules.add(domain)`、`rules.remove(domain)`、`config.get`、`channels.list`；鉴权令牌 SHA-256 常量时间比较；首帧认证失败不建通道；未知 op/参数错误为 `BAD_REQUEST` 且会话保持；写盘失败回滚并 `INTERNAL_ERROR`；`dispatchApi` 先回响应再广播（请求方也收到事件）；`channels.list` 含已断开会话，通道数上限 128。
- **兼容路径**：`RULE_SYNC(8)`→`RULE_SYNC_RESULT(9)` 旧整表同步保留：校验后与现有规则比较，相等幂等成功不写盘不广播；有变化则递增版本、持久化、广播 `rules.changed`；旧 `PING(6)/PONG(7)`、`OPEN(1)`、`DATA(3)/FIN(4)/RST(5)` 语义不变。旧客户端（Android、`--menu` 兼容路径）只需不变即可继续工作；新 Windows 客户端优先走控制 API。
- 契约细节与错误处理见：`structure/protocol/Protocol.md`、`structure/protocol/FrameIO.md`、`structure/core/ApiMessages.md`、`structure/core/RelayServer.md`、`structure/core/ControlClient.md`、`structure/core/TunnelClient.md`；Android 的旧协议子集见 `structure/android/RelayClient.md`。

## 7. 配置、令牌、规则与数据存储位置

### 服务端（默认 `data/`，可用 `--config <路径>` 覆盖 `server.json` 位置）

| 文件 | 内容/权威 |
| --- | --- |
| `data/server.json` | **规则与配置的唯一权威**：`listen`、`tls.certFile/keyFile`、`auth.clients[]`（`id` + `tokenSha256`，仅令牌 SHA-256，不含原始令牌）、`policy.allowedDomainSuffixes/allowedPorts/allowedIpCidrs/allowGlobal`、`defaultMode`、`rulesVersion`、`configVersion`、`timeouts`、`limits`、`publicHost/publicPort` 等；控制 API 写它，离线工具也写它（需重启生效） |
| `data/server.crt`、`data/server.key` | 服务器 EC P-256 自签证书与私钥（`CertTools` 生成；客户端用证书 SHA-256 指纹固定；私钥 600，请备份） |
| `data/client-token.txt` | 原始客户端令牌（600，必须保密；`ServerSetup.TOKEN_FILE`） |
| `data/client-bootstrap.json` | 导入文件（含原始 `token` 与规则快照）；`ServerSetup`/`--print-bootstrap` 生成；含敏感令牌，应安全传输，不提交 Git |
| `data/logs/server.log`（默认） | 服务端日志（`ServerConfig.logging.file` 默认 `logs/server.log`，相对 `baseDir`；`ServerConsole.runForeground` 调 `Log.configure(level, baseDir.resolve(file))`） |

### Windows 客户端（默认 `%APPDATA%\ShadowRelay\`；`--config <路径>` 会把该路径的父目录作为 `configDir`）

| 文件 | 内容/说明 |
| --- | --- |
| `client.json` | **只保存连接信息与本地传输参数**：`server.host/port/tlsCertSha256`、`auth.tokenFile`（默认 `secrets/client.token`）、`proxy.listenHost/listenPort/autoConfigureSystemProxy`、`timeouts`、`limits`、`logging`、`mode`（默认 `wintun`）。`RelayController.applyConnection` 会清空 `rules.domains/ports` 与 `transparent.ipCidrs`；**不含令牌、不含服务器规则与配置副本**。`rules`/`transparent` 字段仅为旧 `browser-proxy`/`ClientApp` 兼容保留。 |
| `secrets/client.token` | 客户端原始令牌（`TokenStore`，独立文件，受保护写入）；不由 `client.json` 保存 |
| `relay-ui.json` | Relay Air 主题偏好（`RelayUiPreferences`，`schemaVersion`、`theme`=`light/dark`）；与旧 `ui-preferences.json` 不同；由 `RelayAirTheme` 应用 |
| `client.lock` | 单实例文件锁（`FileChannel.tryLock`；新旧入口共用） |
| `logs/client.log` | 客户端日志（连接元数据、规则版本/数量、错误；不记录载荷与令牌） |
| `runtime/wintun-engine.json` | sing-box 数据面配置（`WindowsTunEngine.buildConfigJson` 每次启动重写） |
| `runtime/wintun-engine.log` | sing-box 自身日志（`log.output`；可能含目标域名） |
| `runtime/wintun-engine.out` | sing-box stdout+stderr 重定向（诊断兜底；必须与 `.log` 不同文件） |
| 旧残留：`rules.json`、`ui-preferences.json`、`proxy-state.properties`、`edge-ui-profile/` | 旧版 `ClientApp`/Swing/系统代理/WebUI 留下；新入口**不读写** `rules.json`/`ui-preferences.json`；启动时仅对 `proxy-state.properties` 调 `restoreIfOwned()` 清理旧 PAC；`edge-ui-profile/` 不再创建，可手动删除 |

> Windows 原生 UI **不再启动本机 HTTP 服务、不再有随机 token/URL、不创建 `edge-ui-profile`**；旧 WebUI 的 `client/web/` 资源已删除，图标移到 `shadowrelay-client/src/main/resources/org/shadowrelay/client/assets/icon-256.png`。

### Android（应用私有；详见 `structure/android/README.md`）

| 位置 | 内容 |
| --- | --- |
| `SharedPreferences("shadowrelay")` → `shadowrelay_config_v1` | `serverHost/serverPort/tlsCertSha256/token`（**明文**，应用私有）/`domains[]`/`ports[]`/`theme`（neon/frost/noir/lilac） |
| `filesDir/rules.json` | 独立规则文件（`schemaVersion/kind/domains/ports`；不含服务器/令牌）；启动优先加载并回写 prefs；可导入/导出 |
| `filesDir/client.log` | 运行日志（内存最多 300 行；状态返回最近 120 行） |

### Linux 服务端（server-only 包内）

`ShadowRelay-Server-Linux-x64/{shadowrelay-server, README-Linux.txt, THIRD-PARTY-NOTICES.txt, lib/shadowrelay-server.jar, data/.keep, runtime/}`；运行时 `data/` 与上表服务端数据相同（`server.json`、`server.crt/key`、`client-token.txt`、`client-bootstrap.json`、`logs/server.log`）。详见 `structure/server/LinuxPackaging.md`。

### “客户端不保存规则文件/配置副本”的准确含义（Windows）

- **服务器 `server.json` 是规则与配置的唯一权威**。新客户端不创建、不写入、不读取 `rules.json`，也没有本地规则导入/导出入口；`RelayAirFrame` 规则页/配置页的文案也明确“规则存在服务器，不在本机”“本机不保存 rules.json”。
- 新客户端只在**内存**中保存最近一次服务器快照：`RelayController.domains/ports/ipCidrs/rulesVersion/serverConfig`；连接时把规则临时填入 `attemptConfig` 副本交给 `LocalProxyServer`，**不写回 `client.json`**。断开后保留最后一次内存快照用于界面展示，重启后重新从服务器读取。
- 规则增删通过控制 API 提交服务器；服务器保存成功后更新自身内存并广播 `rules.changed`；客户端仅热更新本地代理规则（`LocalProxyServer.updateRules`）。
- `client.json` 只存连接地址、端口、证书指纹、令牌文件路径、本地传输参数；令牌在独立文件 `secrets/client.token`；主题在独立文件 `relay-ui.json`。客户端也没有服务器配置（默认模式、限额、超时等）的本地副本：节点配置页优先来自 `serverConfig`（`config.get`），仅在控制连接未建立时以本地 `ClientConfig` 兜底或显示“等待读取/读取失败”。
- 旧 `--menu`/非 Windows 路径仍可能使用 `rules.json`（旧 `ClientApp`/`RulesStore`）；这属于旧兼容路径，**新 Windows GUI 入口不使用**（见 `structure/client/LegacyClient.md`）。
- `client-bootstrap.json` 中的规则字段仅用于旧路径/兼容；新客户端 `importBootstrap`/`applyConnection` 只取连接四字段，不把 bootstrap 规则写入本机规则文件（服务器上已有规则）。
- **智能模式直连白名单（`DirectBypassDomains`，不落盘、不来自服务器）**：来源为（1）内置 DSH/模型 API 域名；（2）只读扫描 `~/.dsh/.credentials.yaml` 与 `~/.dsh/profiles/*/cordis*.yml|yaml` 中路径含 `/v1` 的 URL 主机（`-Dshadowrelay.dsh.home` 可覆盖 DSH 目录）；（3）构造时读取的显式追加项（`-Dshadowrelay.direct.whitelist`、`SHADOWRELAY_DIRECT_WHITELIST`，逗号/分号/空白分隔，域名或 URL 均可，不要求 `/v1`）与名称含 `BASE_URL`/`BASEURL`/`API_BASE`/`API_URL` 或以 `_ENDPOINT` 结尾的环境变量中路径含 `/v1` 的 URL 主机。不写入 `client.json`/`server.json`/UI/PAC/`sing-box` 配置；DSH 配置只读、不解析 YAML 结构、不记录密钥；DSH 文件变更最多 30 秒后（下次 `matches()`/`domains()` 调用）生效，系统属性/环境变量只在构造 `LocalProxyServer`（连接）时读一次。
- **Android 例外**：Android 仍以本机 `rules.json` 为规则来源，并通过 `RULE_SYNC` 整表覆盖服务器白名单（`structure/android/README.md`）；它不属于新的“服务器唯一真源”模型。

## 8. Wintun 数据面真相与运行边界

- **数据面 = sing-box 1.14.11 子进程 + wintun.dll 0.14.1（+ libcronet.dll）**；控制面（连接生命周期、TLS 隧道、服务器权威规则/配置、智能/全局分流、本地代理、原生 UI（Swing/Java2D）、引擎封装与打包）为 Java 自研。**不是自写 TCP/IP 协议栈**。
- `WindowsTunEngine.buildConfigJson` 生成的数据面配置包含：FakeIP DNS `198.18.0.0/15`（A→fakeip，AAAA→reject，`strategy=ipv4_only`）、TUN `tun-in`（`ShadowRelayVpn<后缀>`、`172.19.0.1/30`、`mtu=9000`、`stack=mixed`、`auto_route/strict_route=true`、`dns_mode=hijack`）、HTTP 出站 `proxy → 127.0.0.1:<proxyPort>`、直连出站 `direct`；路由规则顺序：`sniff` → Java 进程（`java.exe`/`javaw.exe`/`ShadowRelay.exe`）直连（在 `hijack-dns` 之前）→ `hijack-dns` → 可选额外旁路进程（在 `hijack-dns` 之后）→ UDP 规则（智能：拒绝 UDP 443 后其它 UDP 直连；全局：拒绝全部 UDP）→ 最终 `proxy`。
- **规则不写入 sing-box 配置**：服务器规则与智能模式直连白名单（`DirectBypassDomains`）都由 `LocalProxyServer` 在本地判断，不写入数据面配置；因此服务器规则热更新/白名单变化都不重启数据面；只有智能/全局切换（UDP 策略不同）重启数据面（`restart`）。
- **测试/排障属性**（正常发行不设置）：`shadowrelay.engine.noRoute=true`（不建路由/不劫持 DNS，仅建网卡）；`shadowrelay.engine.bypassProcesses=a.exe,b.exe`（在 `hijack-dns` 后追加直连旁路进程）；`shadowrelay.engine.dir`/`SHADOWRELAY_ENGINE_DIR`（覆盖引擎目录）；`shadowrelay.direct.dns`（覆盖直连 DNS 服务器）；`shadowrelay.dns.mode=public`（服务端出口改用 `DirectDnsResolver`）；`shadowrelay.noUi=true`（不打开原生窗口，仅保持控制面存活；需外部终止进程）。
- **engine 二进制不入 Git**（`.gitignore` 忽略 `packaging/windows/engine/*.exe`、`*.dll`），由 `scripts/fetch-windows-engine.py` 下载校验或由发行包携带；`packaging/windows/engine/README.md` 与 `THIRD-PARTY-NOTICES.txt` 保留许可证与合规声明（见 `structure/engine/ENGINE.md`）。
- **管理员权限**：Wintun 驱动与路由接管必须管理员；`ShadowRelay.cmd` 以 UAC 启动 `ShadowRelay.exe`；`WindowsTunEngine.isAdministrator()` 用 `shell32.IsUserAnAdmin`（`java.lang.foreign`，运行命令带 `--enable-native-access=ALL-UNNAMED`）。
- **网卡唯一名**：每次 `start()`（含 `restart`）生成 `ShadowRelayVpn` + 0–99999 随机后缀，避免强杀残留同名设备导致打开卡死。
- **原生 UI 与浏览器无关**：窗口、字体（`RelayAirTheme.fontFamily` 系统字体候选）、图标（`RelayAirIcons` Java2D 矢量）、主题（`Palette`）全在本机 JVM 内；**无需 Edge/WebView2/Chrome，不监听本机端口，不使用 `token`/URL**。

## 9. 已知边界（未实现或受限）

### 网络策略边界
- **服务器隧道只承载 TCP**：UDP 不走服务器。智能模式拒绝 UDP 443（QUIC）强制回落 TCP，其它 UDP 直连；全局模式除 DNS 外拒绝全部 UDP（防 UDP 泄漏），QUIC 同样回落 TCP。不支持 UDP 游戏/VoIP 等 UDP 应用；HTTP/3 站点回落 HTTP/2/1.1。
- **IPv6 不启用**：TUN 只有 IPv4（`172.19.0.1/30`），AAAA 查询被拒，`strategy: ipv4_only`；`LocalProxyServer` 拒绝 IPv6 字面量 `CONNECT`；服务端只支持域名或 IPv4 目标（`OPEN/OPEN_GLOBAL` 对 IPv6 返回 `BAD_REQUEST`）。
- **单节点**：只有一台服务器（`client.json.server`），**没有出口轮换、节点订阅、节点延迟查询、多节点选择、分应用路由**（除数据面 Java/旁路进程直连规则与智能模式直连白名单 `DirectBypassDomains` 外）；延迟只是到当前服务器的控制连接往返，不是目标延迟。
- **无远程管理/多用户**：原生 UI 只在本机窗口；每台客户端一个令牌（`auth.clients` 可配多个凭据），无多租户/计费/配额系统；无托盘/后台保活/最小化到通知区。
- **数据面崩溃不自动恢复**：`WindowsTunEngine` 不监控 `sing-box` 存活并自动重启；子进程异常退出后需断开/重连；模式切换会短暂断网（约 1–3 秒）。
- **系统代理/PAC 不再使用**：新入口不写系统代理/PAC、不装 CA、不做 HTTPS MITM；`LocalProxyServer` 仅保留旧 `/proxy.pac` 端点供旧路径/测试，原生界面不使用。
- **服务器端旧版兼容**：`RULE_SYNC` 仍被接受；旧 `--menu` 客户端/Android 仍可整表同步规则；离线编辑 `server.json` 不会热加载到运行中的服务端，需重启。
- **智能模式直连白名单（`DirectBypassDomains`，2026-12-27）**：仅智能模式生效且**优先于服务器规则**（命中域名即使被规则包含也直连）；全局模式完全不应用（公网仍 `OPEN_GLOBAL`、私网 IPv4 仍直连）。**域名粒度**：HTTPS 只暴露 `CONNECT host:port`，无法按 URL 路径判断，命中后该域名/所有子域/任意端口均直连（不限于 `/v1` 或 443）；不匹配 IP 字面量（`matches` 对 IP/空值返回 false，`localhost`/IP 不会加入白名单）。来源：内置域名（`deepseek.com` 覆盖 api./harness./platform. 等子域、OpenAI/Anthropic/Gemini、多个 DSH provider 与国内模型 API）、只读 DSH 配置发现（`~/.dsh/.credentials.yaml`、`~/.dsh/profiles/*/cordis*.yml|yaml` 中路径含 `/v1` 的 URL 主机；不解析 YAML 结构、不读取/记录密钥）、构造时读取的显式追加项（`-Dshadowrelay.direct.whitelist` / `SHADOWRELAY_DIRECT_WHITELIST`，接受域名或 URL，不要求 `/v1`）与 `*BASE_URL*`/`*BASEURL*`/`*API_BASE*`/`*API_URL*`/`*_ENDPOINT` 环境变量中路径带 `/v1` 的 URL 主机；`-Dshadowrelay.dsh.home` 可覆盖 DSH 目录。DSH 文件最多 30 秒后（下次 `matches()`/`domains()` 调用）生效；系统属性/环境变量只在构造 `LocalProxyServer`（连接）时读取一次，变更需重启/重连。不进入服务器规则/协议/UI/PAC/`sing-box` 配置；没有界面开关；测试仅覆盖匹配/发现/路由（`DirectBypassDomainsTest` 3 + `DirectBypassRoutingTest` 1），未做真实 DSH 环境/真机白名单连接联调（详见 `structure/core/DirectBypassDomains.md`）。

### 原生 UI 边界（如实）
- **无 UI 自动化测试**：只有 `RelayAirPreviewTest` 的离屏渲染（1220×800 的 10 张截图、断言文件非空）；点击/表单/弹窗/键盘/焦点等交互无自动化断言，靠手工验收。`RelayController` 等业务逻辑有 `ProxyIntegrationTest`/`ControlApiIntegrationTest` 等，但不覆盖 Swing 事件。
- **鼠标优先，无完整键盘导航**：`RelayButton` 不绘制焦点环，`NavButton`/`ModeCard`/`ThemeChoice` 用鼠标监听；未为全部控件配置 `InputMap/ActionMap` 或自定义焦点遍历；无屏幕阅读器无障碍适配。
- **整页重建**：页面切换/主题切换/连接状态变化/动作成功（连接、断开、切模式、规则增删/刷新、bootstrap/手动保存）都会 `rebuildContent()`；重建会丢弃当前页未提交输入（规则页输入框文本、页内 `flash` 文案回到初始），并新建滚动容器（滚动位置回到顶部）；每秒 tick 只更新指标/局部列表（规则页版本变化自动刷新、活动页签名变化），不整页重建（除非状态/主题变化）。
- **窗口尺寸、紧凑布局与竖向滚动**：设计基准 **1220×800**，最小 **1120×780**；启动时按屏幕 `getMaximumWindowBounds()` 限制窗口尺寸/最小尺寸。布局按 1220×800 做了紧凑化：顶栏内边距 0/22/0/12、页面内边距 16/32/18/32、标题 24f、连接页首选宽 1100（模式卡 118、hero 262、底部卡 204、段间距 12/12）、`StagePanel` 左列首选宽 420、`FlowDiagram` 按 `appW 112–124 / appH 98 / vpnW 158 / vpnH 110` 与 lane 54（智能两条，间隔 10）/78（全局一条）适配，应用卡只保留“浏览器”“终端”两个 chip，窄车道主机名截为 6 字符（`lanesW < 270` 时，否则 20）。**所有页面均支持竖向滚动**：`RelayAirFrame.rebuildContent()` 用 `RelayAirWidgets.scroll(next, p.bg)` 包装页面；`Page implements Scrollable`——横向铺满、内容不足时高度铺满视口、内容超出视口时出现竖向滚动条（滚动单位 24、块 120）。**不做列重排**（比最小宽度更窄时靠横向压缩/局部裁剪；`ConfigPage` 右侧两卡由 `GridLayout(2,1,0,14)` 等高显示）；`ThemePreview`（104×66）等固定尺寸组件不随窗口伸缩。
- **字号可读性补偿**：`RelayAirTheme.font(px, style)` 先对 CSS px 补偿（`<12` 时 +2，且最少按 11 CSS px；其余 ×1.05），再 ×0.75 转 Java 点并下限 9pt；`mono(px)`（`<10` 时 +2，且最少 10.5 CSS px；其余 ×1.04），×0.75 并下限 8pt。**不再是固定 0.75×px**；调用方仍按设计稿 CSS px 传值，细节/示例表见 `structure/client/RelayAirTheme.md`。
- **主题**：只有浅色/暗色两套（`RelayAirTheme`）；旧 WebUI 四主题/自定义主题不适用于原生 UI；主题切换只重建 UI，不重启 VPN。
- **无 WebUI/浏览器访问方式**：不启动 HTTP 服务、不监听本地端口、无 `?token=`；调试用 `RelayAirPreviewTest`（测试内 Mock）或直接运行桌面应用；`shadowrelay.noUi=true` 时无窗口、无退出接口。
- **`RelayAirTheme` 静态字体列表在类加载时读取**、`RelayAirFrame` 需要非 headless 图形环境（`RelayAirPreviewTest` 同样需要）；headless CI 上预览测试会失败（不是跳过）。
- **配置页“令牌文件”固定显示 `secrets/client.token`**（不读取自定义 `auth.tokenFile`）；IP/CIDR 规则在规则页只展示不可增删；“应用通道”未开放真实注册（通道页只列控制会话）；`toast` 是 2.6 秒 `JWindow`，非系统通知；无拖拽/页面动画/缩放。

### 其它平台/旧代码边界
- **旧 Swing/终端/旧规则文件代码仍存在但不被新入口使用**：`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame`、`UiWidgets`、`MascotAssets`、`WindowsTransparentProxy`/`WinDivertNative` 等仍在仓库；`ClientApp`/`ClientTerminal` 仍被 `Main` 的 `--menu`/非 Windows 默认路径使用（旧浏览器代理兼容路径，不是新 Wintun VPN）；旧 `rules.json`/`ui-preferences.json` 不会被新入口读取或迁移；`AppPaths` 仍被 `Main` 使用；`WindowsSystemProxy.restoreIfOwned` 仍被 `RelayController` 用于清理旧 PAC。详见 `structure/client/LegacyClient.md`。
- **Linux 客户端已弃用、不迁移**：Linux 发行包只含服务端（`scripts/package-linux.py` 不复制 `packaging/linux/shadowrelay-client` 与 `shadowrelay-client.jar`）；旧启动脚本与 `ShadowRelay.png` 仍在仓库但不再打包；`--menu` 旧终端路径仅存在于客户端 jar（Windows 兼容）。根 `README.md` 头部已更新为 0.3.0 原生 UI 说明，但其下半部分（目录结构/构建/发布/当前发布 v0.2.3）与 `docs/USAGE.md` 的部分打包/发布描述仍为旧版，待 lead 同步（`structure/server/LinuxPackaging.md`）。
- **Android（方案 A，未迁移）**：旧 `RULE_SYNC` + 本地 `rules.json` + 四主题 WebView；不调用控制 API/`OPEN_GLOBAL`/不处理 `rules.changed`；`RULE_SYNC` 整表覆盖服务器规则；依赖应用遵守 Android 系统 HTTP 代理（`setHttpProxy` 只是推荐）；不处理 UDP/QUIC/WebRTC；未在实体真机端到端验收（仅编译/签名/静态检查/Chromium 视口截图）；release 用 debug key 自签名；令牌明文存私有 SharedPreferences；无自动化测试（见 `structure/android/README.md`）。
- **`--restore-proxy`**：在进入 GUI/终端分派**之前**处理（`Main.run` 的 try 块首部）：以旧 `ClientApp.open(configPath)` → `cleanupStaleProxy()` 清理旧 PAC → `close()` 后返回 0；不打开 Relay Air、不启动 VPN，也不需要 `--menu`。唯一例外是 `--ui --restore-proxy` 在 headless 环境会先因 `forceUi && headless` 返回 2。新入口正常启动时也会自动 `cleanupLegacySystemProxy()`。
- **单实例**：`client.lock` 使新旧入口互斥，不能同时运行（Android 是独立设备端应用，不受此限制）。
- **控制 API 帧上限 32 KiB**：单次响应/事件超限会被降级为 `INTERNAL_ERROR`/跳过广播；规则数量上限（域名 256 等）由 `ServerConfig` 约束。
- **配置/令牌变更**：服务器重新初始化会轮换令牌和/或证书，旧客户端会 401 或指纹不匹配，需要重新导入最新 `client-bootstrap.json`。
- **根 README/docs**：根 `README.md` 与 `docs/USAGE.md` 仍包含旧浏览器代理/Linux 客户端/旧发布（v0.2.3）描述，根 README 当前发布资产不是 0.3.0 新包；以本文件、各平台 README 与代码为准，待 lead 更新。

## 10. 构建、测试、打包与发布命令（及实测记录）

### 10.1 环境与本机工具

- 根 Maven 工程：JDK 25+（本机 JDK 27）、Maven 3.9+（`<workspace>/.tools/apache-maven-3.9.9/bin/mvn`）。
- Android：JDK 17、Android SDK Platform 35 / Build-Tools 35.0.0、Gradle 8.9（本机 `.tools/jdk17`、`.tools/android-sdk`、`.tools/gradle-8.9`）。
- 打包工具/运行时：`.tools/linux-jre25`（Linux x64 Temurin JRE 25 解压目录）、`.tools/win-runtime`、`.tools/jpackage-input`、`.tools/win-appimage-stage`（Windows JRE/jpackage 相关，历史工作区工具）；`.tools` 不在仓库内。
- Windows 引擎：`python scripts/fetch-windows-engine.py`（下载/校验 sing-box 1.14.11 + wintun 0.14.1；产物在 `packaging/windows/engine/`，二进制被 `.gitignore` 忽略）。

### 10.2 Maven（根工程）

```bash
# 全量测试（JDK 25+；本机用 JDK 27）
mvn -B -ntp -f pom.xml test

# 打包客户端与服务端（跳过测试）——产物：shadowrelay-client/target/shadowrelay-client.jar（含依赖）、shadowrelay-server/target/shadowrelay-server.jar
mvn -B -ntp -f pom.xml -pl :shadowrelay-client,:shadowrelay-server -am package -DskipTests
# 或全量：mvn -B -ntp -f pom.xml -DskipTests package

# 仅服务端（Linux 打包前）：
mvn -B -ntp -f pom.xml -pl :shadowrelay-server -am package -DskipTests

# 运行客户端（需 native access：shell32.IsUserAnAdmin）
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client/target/shadowrelay-client.jar
```

### 10.3 Windows 发行包（jpackage app-image）

按根 `README.md` 与 `.tools/make_release_assets.py` 的历史流程：

1. 准备只含 `shadowrelay-client.jar` 的输入目录（本机 `.tools/jpackage-input`）；
2. `jpackage --type app-image --name ShadowRelay --input <输入目录> --main-jar shadowrelay-client.jar --main-class org.shadowrelay.client.Main --icon packaging/windows/ShadowRelay.ico --runtime-image <Windows JRE> --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-Dfile.encoding=UTF-8"`（输出 `ShadowRelay/` app-image；本机 `.tools/win-appimage-stage`/`winpack` 等历史产物目录）；
3. 把 `packaging/windows/README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`ShadowRelay.cmd` 复制到发行根；`packaging/windows/engine/`（sing-box.exe、libcronet.dll、wintun.dll、LICENSE-*、README）放到 `ShadowRelay/app/engine/`（或 `ShadowRelay/engine/`，`WindowsTunEngine.locateEngineDir` 都能找到）；
4. 压缩为 `dist/ShadowRelay-Windows-x64.zip`（顶层目录 `ShadowRelay/`）；校验必需条目（`ShadowRelay/ShadowRelay.exe`、`app/ShadowRelay.cfg`、`app/shadowrelay-client.jar`、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`runtime/bin/java.exe`、`app/engine/sing-box.exe`、`app/engine/wintun.dll`）。

- 仓库内**没有** Windows 发行打包脚本（`scripts/` 只有 `fetch-windows-engine.py` 与 `package-linux.py`）；本机历史发布使用工作区 `.tools/make_release_assets.py`、`.tools/audit_windows_dir.py`、`.tools/audit_release.py`（不在仓库）。资产名/目录布局以 lead 最终执行为准；旧 `dist/ShadowRelay-Windows-x64-0.3.0-wintun.zip` 是上一轮 WebUI 版产物（已被原生 UI 版本取代，需重新打包）。
- 安装包内 `README-Windows.txt`（2026-12-27 版）已写明“界面是 Swing/Java2D 原生桌面窗口，不启动本地 Web 服务，不依赖 Edge、WebView2、Chrome 或任何浏览器”。

### 10.4 Linux 服务端发行包（server-only）

```bash
python scripts/package-linux.py \
  --jre "C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/linux-jre25" \
  --out dist/ShadowRelay-Server-Linux-x64.tar.gz
```

- 依赖 `shadowrelay-server/target/shadowrelay-server.jar`；输出包结构见 `structure/server/LinuxPackaging.md`（顶层 `ShadowRelay-Server-Linux-x64/`，含 `shadowrelay-server`、`lib/shadowrelay-server.jar`、`runtime/`（JRE 25）、`data/.keep`、`README-Linux.txt`、`THIRD-PARTY-NOTICES.txt`；不含客户端/Windows 二进制）。
- 校验：`tar -tzf dist/ShadowRelay-Server-Linux-x64.tar.gz | head`；Windows 上不能运行 Linux JRE，只做清单/哈希；Linux 上 `./shadowrelay-server --version` 冒烟。
- systemd/数据/权限见 `structure/server/LinuxPackaging.md` 与 `packaging/linux/README-Linux.txt`。

### 10.5 Android（Gradle）

```bash
# 环境：JDK 17、Android SDK 35（本机 .tools/jdk17、.tools/android-sdk；或 JAVA_HOME/ANDROID_HOME/local.properties）
cd android
./gradlew assembleDebug      # Windows: gradlew.bat assembleDebug
./gradlew assembleRelease    # 自签名测试版（signingConfig signingConfigs.debug）
# 输出：android/app/build/outputs/apk/debug/app-debug.apk、.../release/app-release.apk
```

- 详见 `structure/android/Build.md`；本次只编译/打包，不迁移协议/UI；发布资产名以 lead 实际上传为准（旧名 `ShadowRelay-0.2.1-android-debug.apk`、`ShadowRelay-0.2.1-android-release-selfsigned.apk`）。

### 10.6 GitHub Release 上传与 SHA256SUMS（发布步骤示例）

> 仓库当前没有发布脚本、没有 v0.3.0 的 Release 说明；`gh` CLI 可用性/登录态由 lead 环境决定（`.tools/gh-cli` 为历史目录）。以下为通用命令，**tag、资产名、notes 以 lead 最终执行为准**；上传前确认所有包均为最新源码构建（尤其是重新打包的 Windows 原生 UI 包/Linux server-only 包/Android APK）。

```bash
# 1. 生成校验和（Git Bash；或 PowerShell Get-FileHash -Algorithm SHA256）
cd dist
sha256sum ShadowRelay-Windows-x64.zip ShadowRelay-Server-Linux-x64.tar.gz \
  <android-debug.apk> <android-release.apk> > SHA256SUMS.txt
# 说明：若有其它资产（如 SHA256SUMS 自身除外），按实际清单追加；不要混入旧版本文件。

# 2. 创建 Release 并上传资产（示例；tag 以实际版本为准）
gh release create v0.3.0 \
  ShadowRelay-Windows-x64.zip \
  ShadowRelay-Server-Linux-x64.tar.gz \
  <android-debug.apk> <android-release.apk> \
  SHA256SUMS.txt \
  --repo Gen1us1337/ShadowRelay --title "ShadowRelay 0.3.0" --notes-file docs/releases/v0.3.0.md
# 已存在 Release 时只上传/覆盖资产：
gh release upload v0.3.0 dist/SHA256SUMS.txt --repo Gen1us1337/ShadowRelay --clobber
```

- 不要把 `client-bootstrap.json`、`client.token`、`server.json`、`data/`、证书/私钥或任何 `*.log` 上传 Release；资产只含发行包与 `SHA256SUMS.txt`。
- `SHA256SUMS.txt` 的文件名要与上传资产名完全一致（下载后 `sha256sum -c SHA256SUMS.txt` 可校验；Windows 可用 `certutil -hashfile <file> SHA256` 对照）。
- 当前 `dist/` 中存在旧轮次产物（`ShadowRelay-Linux-x64.tar.gz` 旧 client+server、`ShadowRelay-Windows-x64-0.3.0-wintun.zip` WebUI 版、`dist/android/` 旧 APK）；发布前应以新构建覆盖/命名清晰，避免上传过时包（建议清空/重命名旧文件）。

### 10.7 本轮实测记录（2026-12-27）

全量 `mvn test` **全部通过**（测试计数已与 `shadowrelay-*/target/surefire-reports` 核对；`shadowrelay-core` 最新报告为 2026-12-27 11:00–11:01，含新增直连白名单测试；platform-windows/client/server 报告沿用此前通过的结果，其中 `RelayAirPreviewTest` 在紧凑化后于 09:45 重跑通过）：

| 模块 | 测试 | 结果 |
| --- | --- | --- |
| `shadowrelay-core` | 18（`CoreBasicsTest` 7、`ProxyIntegrationTest` 6、`RuleSyncIntegrationTest` 1、`DirectBypassDomainsTest` 3、`DirectBypassRoutingTest` 1） | 通过 |
| `shadowrelay-platform-windows` | 1（`WindowsSystemProxyTest`） | **skipped**（不失败） |
| `shadowrelay-client` | 9（`ClientAppFlowTest` 1、`ClientAppRulesFileTest` 1、`RelayAirPreviewTest` 1、`RulesStoreTest` 5、`WinDivertTransparentIntegrationTest` 1） | 通过，其中 1 skipped |
| `shadowrelay-server` | 16（`ApiMessagesTest` 6、`ControlApiIntegrationTest` 6、`ServerSetupTest` 4） | 通过 |

合计 44 个测试：42 通过、2 skipped。`RelayAirPreviewTest`（原生 UI 离屏渲染）已通过并产出 `shadowrelay-client/target/relay-air-preview/` 下 10 张 **1220×800** PNG（connect-light/dark、connect-disconnected、connect-setup、connect-global-dark、rules-light、config-dark、channels-light、activity-dark、preferences-dark；2026-12-27 09:45 紧凑化后重跑通过，耗时 11.65 s）；该测试只验证渲染/文件非空，不验证交互。新增直连白名单测试（`DirectBypassDomainsTest` 3 个、`DirectBypassRoutingTest` 1 个）于 2026-12-27 11:00–11:01 通过（耗时 0.293 s / 0.180 s），`shadowrelay-core` 合计 18 个测试全部通过；未做真实 DSH 环境/真机白名单连接联调（白名单行为由上述单测覆盖）。

**受控 Wintun 真机联调（由 lead 执行，通过；原生 UI 改造前的一轮记录）**：

- 智能模式：`example.com`、`www.iana.org` 经隧道返回 **200**；`example.org` 本机直连返回 **200**。
- 全局模式：`example.org` 经服务器返回 **200**，连接计数 `tunneled 2 / direct 0`。
- 规则增删：通过控制 API 添加/移除域名后**热更新生效**（无需重启数据面）。
- 指标：`latency`（`ControlClient.ping()`）有值；`speedUpBps`/`speedDownBps`（`RelayStats` 差分）有值。
- 断开：`disconnect` 后**默认路由恢复**。
- 数据面配置由 `WindowsTunEngine.buildConfigJson` 生成；`engine` 二进制不入 Git（`.gitignore`），由 `scripts/fetch-windows-engine.py` 下载或由发行包携带。
- 本轮（原生 UI 改造后）**未重新执行** Wintun 真机联调与 Linux 包运行冒烟；最终交付以 lead 的重新打包/实测为准。Android 仅编译/打包/静态检查，真机未验收。

> 如果后续重跑测试/联调/打包，请同步更新本节与 `structure/engine/ENGINE.md`、`structure/server/LinuxPackaging.md`、`structure/android/README.md`、`structure/client/RelayAirPreviewTest.md` 中的结果描述。

## 11. 维护约定

1. **代码-文档同步**：每次新增/修改生产源码、脚本或打包文件，必须在 `structure/` 新增/更新对应文档（至少包含：文件路径与所属模块、职责、关键字段/方法/JSON 字段、调用关系、实现要点、错误处理、注意点与常见坑）；UI 改动同步 `RelayAirFrame/Theme/Widgets/Icons/UiSource/PreviewTest` 文档与截图清单；Android 改动同步 `android/*`；Linux 打包改动同步 `server/LinuxPackaging.md`；直连白名单改动同步 `core/DirectBypassDomains.md`、`DirectBypassDomainsTest.md`、`DirectBypassRoutingTest.md` 与本文档的索引/测试计数；测试改动同步对应测试文档或源码文档的“测试覆盖”。
2. **总览索引同步**：新增/重命名/删除 `structure/**/*.md` 时必须更新本文件第 4 节分类索引；索引必须能链接到 `structure/**` 下全部 `.md`（不含本文件自身）。已删除的旧文档（`client/RelayWebServer.md`、`client/RelayEdgeLauncher.md`、`client-web/*`）不得再出现在索引中。
3. **不臆造**：只写代码中实际存在的类名、方法名、字段名、JSON 字段、系统属性、文件名；未实现/未验证的功能明确写“未实现/未验证/既有基线未单列”。UI 相关禁止再写 Edge/WebView/HTTP API/随机 token/`/api/*`（除非说明“旧版本已删除/Android 的 WebView 独立实现”）。
4. **不覆盖无关文档**：只对本次改动相关文档做补漏/纠错；`structure/core/{ApiMessages,RelayServer,ServerConfig}.md`、`structure/protocol/*`、`structure/server/{Main,ServerConsole,ServerSetup,ApiMessagesTest,ControlApiIntegrationTest,ServerSetupTest}.md` 等既有文档保持其结构；发现与代码不一致时做最小纠错并保留其他内容。
5. **写入范围**：结构文档任务仅写 `structure/**`；不修改代码/配置/README/脚本，不做 `git commit`。
6. **写入后自检**：运行 `git status --short` 与 `find structure -name '*.md'`，对照改动/新增/删除的代码、脚本、打包文件，确认都有对应文档或基线条目；核对本索引链接与文件一一对应；检查文档中是否残留已删除类/路径（Edge、RelayWebServer、RelayEdgeLauncher、client-web、`/api/` 等）。
7. **实测记录**：测试/联调/发布结果变化时更新第 10 节（注明日期与命令），并保持各文档中引用的数字一致。
8. **参考根 README 与打包说明**：`README.md`（头部已更新为 0.3.0 原生 UI 说明；下半部分仍保留旧历史说明，待 lead 同步）、`packaging/windows/README-Windows.txt`（已更新为原生 UI）、`packaging/linux/README-Linux.txt`（已更新为 server-only/0.3.0）、`packaging/windows/engine/README.md`、`android/README.md` 面向用户；它们与代码冲突时以代码与 `structure/` 为准，并回写修正。

## 12. 常见坑（必读）

1. **Wintun 同名残留 → 唯一网卡名**：进程被强杀后 Windows 可能残留同名 Wintun 设备，下次打开会卡在 `open interface take too much time`。`WindowsTunEngine.start()` 每次生成 `ShadowRelayVpn` + 0–99999 随机后缀（`restart` 也重新生成）；不要改成固定名。残留网卡在设备管理器卸载或重启系统；正常断开/退出会清理。
2. **FakeIP + 直连必须用 `DirectDnsResolver`**：Wintun 的 FakeIP DNS 返回 `198.18.0.0/15`；Java 直连域名目标（`LocalProxyServer.connectDirect`）与解析服务器域名（`TlsSupport.dial`）都不能直接用系统解析器。`LocalProxyServer` 在系统解析回退结果落入 `198.18.0.0/15` 时拒绝使用（`isFakeIpv4`）；`TlsSupport` 先走 `DirectDnsResolver`、失败才回退（回退无 FakeIP 检测）；`PublicUpstreamConnector` 用 `-Dshadowrelay.dns.mode=public` 切换。同时数据面配置里 Java 进程 `process_name` 直连规则必须在 `hijack-dns` **之前**，额外旁路进程在**之后**（`shadowrelay.engine.bypassProcesses` 仅测试属性）。
3. **DNS 响应头字段数（12 字节 / 6 个 16 位字段）**：`DirectDnsResolver.parseResponse` 必须按顺序读取 `id`、`flags`、`qdCount`、`anCount`，再跳过 `nsCount` 与 `arCount`（共 12 字节），然后按 `qdCount` 跳过问题、按 `anCount` 遍历答案（`skipName` + 至少 10 字节、按 `rdLength` 跳过非 A 记录，CNAME/AAAA 不能当失败）。头部字段数/长度错位会导致 qd/an 循环错位、解析失败或误解析——历史坑，改动后必须用真实响应/抓包验证。
4. **stdout 重定向与 `log.output` 同文件冲突**：`WindowsTunEngine` 把 sing-box 的 stdout/stderr 合并重定向到 `runtime/wintun-engine.out`，配置里的 `log.output` 是 `runtime/wintun-engine.log`，**二者必须不同**；相同文件时 sing-box 在 Windows 上无法以追加方式打开日志而静默退出（表现为启动等待超时，错误提示只给日志末尾）。改路径时保持分离。
5. **17890 端口占用 → 自动回退**：`RelayController.connect()` 先试 `client.json` 的 `proxy.listenPort`（默认 17890），绑定失败第二次用 `freeLoopbackPort()` 随机空闲回环端口；实际端口传给 `WindowsTunEngine`（写入数据面 `server_port`），**不写回 `client.json`**。若 17890 长期被其他程序占用，每次连接都会走内存回退；端口冲突错误文本仍可在日志中看到。
6. **TLS 主机名解析绕开 FakeIP**：服务器地址是域名时，`TlsSupport.dial` 先 `DirectDnsResolver.resolve`（默认 `223.5.5.5,119.29.29.29,1.1.1.1,8.8.8.8`，可用 `-Dshadowrelay.direct.dns=...` 覆盖），失败才回退 `InetAddress.getByName`。IP 字面量与 `localhost` 不走该解析。若服务器域名连不上且日志出现 `198.18.x`，检查公共 DNS 可达性与该属性。
7. **原生 UI 的线程规则**：`RelayAirFrame` 的构造、页面切换、`tick`、弹窗、toast、`requestExit` 的完成回调都在 EDT；耗时动作必须走 `runAsync`（`SwingWorker` 后台线程调 `RelayUiSource`）；不要在 `tick`/`refreshLive` 中做阻塞 I/O——`RulesPage.refreshLive` 触发的 `refreshRules` 也走 `runAsync`。控制事件回调仍在 `ControlClient` 读线程，不要在其中做重活。
8. **原生 UI 重建语义**：页面切换/状态变化/主题切换/成功动作会整页重建（丢弃未提交输入，并新建滚动容器、滚动位置回到顶部）；`busy`（连接/断开/切模式）与 `ruleBusy`（规则增删/刷新）是不同锁，动作失败必须复位，否则按钮/后续操作被锁。`RelayAirFrame` 每 tick 仅在主题或状态变化时重建，否则只更新指标/局部刷新。
9. **新增资源/主题走 `RelayAirTheme`/`RelayAirWidgets`/`RelayAirIcons`，视觉常量同步**：不要在 `RelayAirFrame` 硬编码颜色；`RelayAirTheme` 的 `Palette` 字段、`LIGHT_PALETTE`、`DARK_PALETTE` 要同步；窗口图标是 `src/main/resources/org/shadowrelay/client/assets/icon-256.png`（不是已删除的 `web/assets/`）；字号补偿在 `RelayAirTheme.font/mono`（font 最少按 11 CSS px、mono 最少 10.5，再 ×0.75 且下限 9/8pt，见 `RelayAirTheme.md`）；窗口/页面尺寸、边距与滚动规则在 `RelayAirFrame`（1220×800/1120×780、`rebuildContent` 用 `scroll()` 包页面）；`RelayAirPreviewTest` 依赖非 headless 图形环境（创建 `JFrame` + 读取系统字体），改动字号/尺寸后重跑并更新 1220×800 截图说明。
10. **Windows 原生 UI 不再依赖浏览器**：`RelayWebServer`/`RelayEdgeLauncher`/`client/web/`/`/api/*`/`X-SR-Token`/`edge-ui-profile`/`Desktop.browse` 已全部删除；若在旧笔记/旧文档看到这些，请以本文件与 `structure/client/RelayAir*.md` 为准。`--restore-proxy` 前置逻辑与 `shadowrelay.noUi=true`（无窗口、无退出接口）另见 `structure/client/Main.md`、`RelayApplication.md`。
11. **`frameBytes` 与 `MAX_API_PAYLOAD`**：`limits.frameBytes` 只约束 DATA 帧；API 帧固定 32 KiB 上限（`FrameIO` 按 `isApiType`）；调小 `frameBytes` 不会截断规则快照，但**客户端与服务端 `limits.frameBytes` 要相互兼容**（默认 32768；过大帧会被对端 `FrameIO.read` 拒绝）。
12. **规则热更新不是重启数据面**：`LocalProxyServer.updateRules` 只替换内存规则/PAC，已有连接继续用旧规则建立时的路径；只有模式切换重启 sing-box。若发现新规则未生效，先确认事件是否到达（控制连接是否在线、日志是否有“收到服务器规则热更新”）与服务器 `rulesVersion` 是否递增；原生规则页在 `rulesVersion` 变化后最多约 3 秒自动刷新（节流）。
13. **服务端离线编辑不热加载**：`ServerSetup`/`ServerConsole` 直接改 `server.json`，运行中的 `RelayServer` 内存不更新（需重启）；在线改规则请用控制 API/界面。
14. **令牌与指纹轮换**：服务器重新初始化（`--force`/控制台重新生成）会轮换令牌和/或证书；客户端会 401 或 TLS 指纹不匹配，需要重新导入最新 `client-bootstrap.json`（或手动对话框填新值）。`client.json` 不含令牌，只有独立文件 `secrets/client.token`。
15. **`client.json` 的 `mode` 区分大小写**：只接受 `wintun` / `browser-proxy`；写错（如 `Wintun`）会在 `validate()` 报错导致启动失败。
16. **单实例锁**：新旧入口共用 `client.lock`；同时启动第二个实例（包括 `--menu` 与 GUI 混用）会失败并提示“已经有另一个实例在运行”。
17. **`--restore-proxy` 先于 GUI 分派生效**：`Main.run` 在 `if (gui)` 之前处理 `restoreOnly`——以旧 `ClientApp.open` 打开配置、`cleanupStaleProxy()` 清理旧 PAC 后退出 0（不会打开 Relay Air、不会启动 VPN）；不需要 `--menu`。`--ui --restore-proxy` 在 headless 环境仍会先因 `forceUi && headless` 返回 2。新入口正常启动时也会自动 `cleanupLegacySystemProxy()`。
18. **关闭原生窗口即退出应用**：`RelayAirFrame.requestExit()` 在 `CONNECTED`/`CONNECTING` 时先确认，随后后台 `disconnect`+`close`、窗口 `dispose`、`onExit` 释放主线程；JVM 关闭钩子再兜底 `disconnect`+`close`。无托盘/后台保活；`shadowrelay.noUi=true` 无窗口需外部终止。
19. **`isAvailable()` 不检查 `libcronet.dll`**：缺它时 `engineAvailable=true` 但启动 sing-box 失败；引擎目录三个文件都要有；`locateEngineDir` 属性/环境变量覆盖时不做存在性校验。
20. **FakeIP 时代理只看到域名（CONNECT 域名），看不到真实目标 IP**：`LocalProxyServer` 的规则匹配基于域名后缀+端口；服务器侧再做上游 DNS 与公网校验（`PublicUpstreamConnector`），`OPEN_GLOBAL` 跳过的只是白名单，不是公网/SSRF 防护。 智能模式直连白名单同理：只按域名后缀判断（不检查端口/URL 路径），详见第 26 条。
21. **日志中的域名**：`wintun-engine.log` 可能含目标域名；`logs/client.log` 不含载荷/令牌；分享日志/截图前注意脱敏。原生 UI 不再打印带 token 的 URL。
22. **发布合规**：Windows/Linux 发行包保留 `THIRD-PARTY-NOTICES.txt`、`app/engine/LICENSE-sing-box.txt`、`LICENSE-wintun.txt`、`README-*.txt`；sing-box 是 GPLv3 独立可执行文件（提供对应源码链接）；不要把旧 WinDivert 驱动作为新包一部分；Linux 包不再包含已弃用的 Linux 客户端。
23. **Linux 打包（server-only）**：`package-linux.py` 需 `--jre`（Linux x64 JRE 25 目录，本机 `.tools/linux-jre25`）和已构建的 `shadowrelay-server/target/shadowrelay-server.jar`；Windows 上只能打包不能运行；默认输出 `dist/ShadowRelay-Server-Linux-x64.tar.gz`（旧 `ShadowRelay-Linux-x64.tar.gz` 是 v0.2.x 旧包）。`packaging/linux/shadowrelay-client`/`ShadowRelay.png` 仍在仓库但不打包；根 README/docs 的打包描述待 lead 同步。
24. **Android 旧客户端**：仍是 `RULE_SYNC` 整表 + 本地 `rules.json`；每次连接/改规则会把本机规则整表推给服务器（**覆盖**服务器当前白名单，含 Windows/控制台通过控制 API 添加的规则），反之亦然；不迁移到 Control API。方案 A 依赖应用遵守 Android 系统 HTTP 代理；不处理 UDP/QUIC/WebRTC；release 用 debug key 自签名；未真机验收；`android/README.md` 的发布/验证部分是历史记录。详见 `structure/android/README.md`。
25. **不要修改/删除旧路径代码而不更新 `Main`/文档/测试**：`--menu`、非 Windows 默认仍依赖 `ClientApp`/`ClientTerminal`；`AppPaths` 与 `WindowsSystemProxy.restoreIfOwned` 仍被新入口使用；旧 `RulesStore`/`UiPreferences`/`UiTheme`/`ShadowRelayFrame` 仍在仓库但新入口不调用。
26. **智能模式直连白名单（`DirectBypassDomains`）只在智能模式优先于服务器规则**：`shouldTunnel` 顺序为「全局分支 → 智能白名单 → 服务器规则」；白名单命中即直连，即使服务器规则也包含该域名/端口；`GLOBAL` 下不调用白名单（公网仍 `OPEN_GLOBAL`）。白名单是**域名粒度**（HTTPS 只看到 `CONNECT host:port`，不能按 `/v1` 路径判断；同域名所有路径/端口直连），不匹配 IP/`localhost`。来源含内置 `deepseek.com` 等、只读 DSH 配置（`~/.dsh`，可用 `-Dshadowrelay.dsh.home` 覆盖）、构造时的 `-Dshadowrelay.direct.whitelist`/`SHADOWRELAY_DIRECT_WHITELIST` 显式项与 `*BASE_URL*`/`*API_URL*`/`*_ENDPOINT` 环境变量中带 `/v1` 的 URL；DSH 文件 30 秒 TTL，属性/环境变量仅构造 `LocalProxyServer` 时读一次。它不写入服务器规则/协议/UI/PAC/`sing-box` 配置，也没有界面开关；改 `BUILT_IN` 或判断顺序时同步 `DirectBypassDomainsTest`/`DirectBypassRoutingTest`、`LocalProxyServer.md` 与本文档。
