# ShadowRelay 结构文档 · 总览与索引

> 面向开发者，以及上下文耗尽后接手本仓库的模型。每个 `structure/**/*.md` 对应一个（或一组）源码/脚本/打包文件：功能、调用关系、实现方法、数据结构、错误处理与注意点。**本文是唯一总索引**；修改代码时同步更新对应文件文档与本文。
>
> 版本基线：0.3.0（Windows：Relay Air + Wintun 系统 VPN；服务端：控制 API + 服务器权威规则/配置）。本文档对应 2026-12-27 工作区状态（含未提交改动）。

## 1. 项目现状

- **Windows 客户端 0.3.0 新架构**：
  - **UI**：Relay Air 网页界面（`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/` 的 `index.html`、`app.css`、`app.js`，浅色/暗色双主题、连接/分流规则/节点配置/通道/活动/偏好/首次启用视图），由本机 Edge 的 **app 窗口**显示；宿主为仅监听 `127.0.0.1` 随机端口的 `RelayWebServer`，每次运行随机 `X-SR-Token`。
  - **入口**：`Main` → Windows GUI 默认 / `--ui` → `RelayApplication`（打开 `RelayController`、启动 `RelayWebServer`、`RelayEdgeLauncher` 打开 Edge app 窗口）；旧 `--menu`/`--cli` 与非 Windows 默认仍走旧 `ClientApp` + `ClientTerminal`/旧 Swing 代码。
  - **系统 VPN**：Wintun 虚拟网卡由随包分发的 **sing-box 1.14.11** 子进程（`app/engine/sing-box.exe` + `wintun.dll`）提供数据面；Java 侧自研控制面（`WindowsTunEngine` 生成配置并管理子进程）。
  - **服务器权威规则/配置**：规则（域名后缀/IP-CIDR/端口）与配置（`defaultMode`、限额、超时等）只保存在服务器 `server.json`；客户端用控制 API（`rules.list/add/remove`、`config.get`、`channels.list`、`ping/hello`）读写，服务器保存后热更新并广播 `rules.changed`；`RULE_SYNC` 旧路径保留兼容。
  - **模式**：智能模式——命中服务器规则走服务器，其余（以及 IPv4 目标）本机直连；全局模式——除本机/私网目标外所有 TCP 经服务器（`OPEN_GLOBAL`）；切换模式会重启 Wintun 数据面（约 1–3 秒）。
  - **延迟与速率**：延迟来自持续控制连接的 `ControlClient.ping()`（`RelayController` 每约 2 秒刷新，`latencyMs`）；速率来自本地代理 `RelayStats` 的每秒字节差分（`speedUpBps`/`speedDownBps`，单位 B/s；UI 按 `<1 MB/s` 显示 `KB/s`、`≥1 MB/s` 显示 `MB/s`，断开显示 `—`）。
  - **不再写系统代理/PAC**：启动时只通过 `WindowsSystemProxy.restoreIfOwned()` 清理旧版 `proxy-state.properties` 残留；不安装 CA、不做 HTTPS MITM。
  - **首次启用**：界面支持导入 `client-bootstrap.json` 或手动填写服务器地址/端口/证书指纹/令牌；`/api/elevate` 仅提示以管理员启动器运行，不自动提权。
- **服务端**：同一 TLS 1.3 端口按首帧类型分流 `PING`/`OPEN`/`OPEN_GLOBAL`/`RULE_SYNC`/`API_REQUEST`；控制 API 为持久连接；规则写盘失败回滚；`channels.list` 通道登记。
- **结构文档规则**：每个新增/修改的生产源码、脚本或打包文件都要有对应 `structure/...md`（脚本与打包文件可合并为 `engine/ENGINE.md` 这类集中文档；测试可在对应源码文档或独立测试文档中说明）；修改代码必须同步更新对应文档与本文索引；文档只写代码里真实存在的类名/方法名/字段/JSON 字段，不臆造未实现功能。本总索引必须列出所有 `structure/**/*.md`。

## 2. 模块与目录地图

| 模块/目录 | 职责 | 关键源码与文档 |
| --- | --- | --- |
| `shadowrelay-protocol` | 应用层协议 v1：帧格式、帧类型/上限常量、控制负载（`ControlPayloads`、`RelayStatus`） | `Protocol.java`、`FrameIO.java` → `protocol/*.md` |
| `shadowrelay-core` | 服务端核心（`RelayServer`、`ServerConfig`）、控制 API（`ApiMessages`、`ControlClient`、`ControlApiException`）、客户端核心（`ClientConfig`、`LocalProxyServer`、`TunnelClient`、`TlsSupport`、`DirectDnsResolver`、`PublicUpstreamConnector`）、配置/令牌/日志/统计 | `core/*.md` |
| `shadowrelay-platform-windows` | Windows 数据面 `WindowsTunEngine`（sing-box 子进程控制）；旧系统代理 `WindowsSystemProxy`、旧透明模式 `WindowsTransparentProxy`/`WinDivertNative` | `platform-windows/WindowsTunEngine.md`；旧平台类见 `client/LegacyClient.md` |
| `shadowrelay-platform-linux` | Linux 系统代理（`LinuxSystemProxy`，旧客户端路径） | 见 `client/LegacyClient.md` |
| `shadowrelay-platform-api` | 系统代理/透明重定向接口 | 既有基线（未单列文档） |
| `shadowrelay-client` | 新入口（`Main`→`RelayApplication`→`RelayController`/`RelayWebServer`/`RelayEdgeLauncher`/`RelayUiPreferences`）、前端资源 `src/main/resources/org/shadowrelay/client/web/`；旧客户端（`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame` 等） | `client/*.md`、`client-web/*.md` |
| `shadowrelay-server` | 服务端入口 `Main`、控制台 `ServerConsole`、初始化/离线管理 `ServerSetup` 与集成测试 | `server/*.md` |
| `scripts/` | `fetch-windows-engine.py`（下载/校验引擎二进制）、`package-linux.py`（Linux 发行打包，既有） | `engine/ENGINE.md` |
| `packaging/windows/` | `ShadowRelay.cmd`（UAC 启动器）、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`engine/`（二进制不入 Git + 说明/许可证）、旧 `windivert/`、图标 | `engine/ENGINE.md` |
| `packaging/linux/`、`android/`、`docs/` | 旧 Linux 发行文件、Android 独立客户端（旧方案 A）、docs 下的参考/历史文档与截图（其中 `docs/architecture.md`/`docs/protocol.md` 由 lead 另行维护） | 不在本次 structure 任务范围 |
| `structure/` | 本目录：逐文件中文说明 + 本总览 | 本文 |

模块依赖（编译期，自下而上）：`protocol` → `core` → `platform-api` → `platform-windows`/`platform-linux` → `client`；`server` 依赖 `core`（`shadowrelay-server/pom.xml` 的直接依赖）。构建需 **JDK 25+**（当前 Maven 配置 `maven.compiler.release=25`，本机实测用 JDK 27 编译与运行）、Maven 3.9+。

## 3. 新架构组件图与数据流

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ Edge app 窗口（Relay Air：index.html / app.css / app.js，浅色·暗色）            │
│  每 1s GET /api/status；所有 /api 请求带 X-SR-Token（URL ?token= 提供）          │
└───────────────────────────────┬──────────────────────────────────────────────┘
                                │ HTTP 127.0.0.1:<随机端口>
┌───────────────────────────────▼──────────────────────────────────────────────┐
│ RelayWebServer（仅回环；静态资源来自 jar 内 /org/shadowrelay/client/web/）       │
│  /api/status rules config channels activity connect disconnect mode          │
│  preferences bootstrap connection rules/add rules/remove elevate quit        │
└───────────────────────────────┬──────────────────────────────────────────────┘
                                │ 方法调用 / 读取 volatile 字段
┌───────────────────────────────▼──────────────────────────────────────────────┐
│ RelayController（连接生命周期、State、规则/配置内存快照、活动、主题、指标）        │
│                                                                              │
│  ├─ ControlClient ─── TLS 1.3 + 证书指纹固定 ──▶ RelayServer（控制 API 持久连接）│
│  │     hello/ping/rules.list/rules.add/rules.remove/config.get/channels.list │
│  │     ◀── TYPE_API_EVENT rules.changed（热更新事件）                           │
│  │                                                                           │
│  ├─ LocalProxyServer（127.0.0.1:17890，冲突时随机回退端口）                     │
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

文字版端到端数据流：

1. **控制面**：`Edge/app.js` → `RelayWebServer` → `RelayController` → `ControlClient` → TLS 1.3 → `RelayServer`（控制 API）。规则/配置读写、延迟测量、通道列表都走这条持久连接。
2. **数据面（隧道）**：应用 → Wintun（sing-box）→ HTTP 出站 `127.0.0.1:<proxyPort>` → `LocalProxyServer` 判定走隧道 → `TunnelClient` 每条连接新建 TLS 1.3 会话并发送 `OPEN` / `OPEN_GLOBAL` → `RelayServer` 认证、白名单（`OPEN`）或跳白名单（`OPEN_GLOBAL`）、目标校验/公网 DNS、连接上游 → `FrameRelay` 双向帧中继。
3. **数据面（直连）**：`LocalProxyServer` 判定直连 → `DirectDnsResolver` 解析真实 IPv4（或直接 IPv4 字面量）→ 本机 `Socket.connect` → 明文双向 `pump`，不进服务器。
4. **DNS**：应用 DNS 被 Wintun 的 FakeIP（`198.18.0.0/15`）接管，sing-box 把 TCP 还原成域名交给本地代理（`CONNECT 域名:端口`），所以代理能按域名规则分流；Java 进程在 `hijack-dns` 之前被 `process_name` 直连，且 `DirectDnsResolver`/`TlsSupport` 绕开系统解析器拿真实 IPv4，避免直连假地址。
5. **事件回流**：`RelayServer` 保存规则成功后向所有已认证控制会话广播 `rules.changed` → `ControlClient` 读线程 → `RelayController.onControlEvent` → `applyRules` → `LocalProxyServer.updateRules`（不重启 Wintun，已有连接不中断，新连接生效）。

## 4. 完整文件索引（全部 `structure/**/*.md`）

> 新读者建议顺序：`client/RelayController.md` → `client/RelayWebServer.md` → `platform-windows/WindowsTunEngine.md` → `core/LocalProxyServer.md` → `core/ControlClient.md` → `core/RelayServer.md` → `core/ApiMessages.md` → `protocol/Protocol.md` + `protocol/FrameIO.md` → `engine/ENGINE.md`；前端看 `client-web/*`。

### 4.1 协议层（`shadowrelay-protocol`）
- [protocol/Protocol.md](protocol/Protocol.md) — 协议常量、帧类型（含新增 10–13）、`MAX_API_PAYLOAD`、`isKnownType`/`isApiType`
- [protocol/FrameIO.md](protocol/FrameIO.md) — 帧读写、按类型负载上限（DATA/RULE_SYNC/API/其它控制）、写帧线程安全

### 4.2 核心层（`shadowrelay-core`）
- [core/ApiMessages.md](core/ApiMessages.md) — 控制 API JSON 信封、DTO、编解码、错误码
- [core/RelayServer.md](core/RelayServer.md) — 服务端：鉴权、OPEN/OPEN_GLOBAL、RULE_SYNC 兼容、控制 API 持久连接、规则权威与广播
- [core/ServerConfig.md](core/ServerConfig.md) — 服务端配置模型：`defaultMode`、`rulesVersion`/`configVersion`、`policy.allowGlobal` 与校验
- [core/ControlClient.md](core/ControlClient.md) — 控制 API 长连接客户端：请求 id 匹配、事件分发、业务辅助、超时/关闭
- [core/ControlApiException.md](core/ControlApiException.md) — 控制 API 业务错误异常（`code` + `message`）
- [core/LocalProxyServer.md](core/LocalProxyServer.md) — 本地 HTTP 代理：智能/全局分流、直连 DNS、`updateRules`/`updateMode`、统计与连接计数
- [core/TunnelClient.md](core/TunnelClient.md) — 数据隧道客户端：`open/openIpv4/openGlobal/openGlobalIpv4`、`TunnelSession`、旧 `probe`/`syncRules`
- [core/ClientConfig.md](core/ClientConfig.md) — `client.json` 模型：Wintun 默认模式、校验放宽、只存连接信息与本地参数的语义
- [core/PublicUpstreamConnector.md](core/PublicUpstreamConnector.md) — 服务端公网出口：DNS 总超时、全部地址公网校验、多地址共享连接预算
- [core/DirectDnsResolver.md](core/DirectDnsResolver.md) — 直连独立 UDP A 记录解析器：缓存、DNS 报文解析、绕过 FakeIP
- [core/TlsSupport.md](core/TlsSupport.md) — TLS 1.3、自签证书与指纹固定、服务器域名解析先走 `DirectDnsResolver`
- [core/ProxyIntegrationTest.md](core/ProxyIntegrationTest.md) — 代理 + 服务端 + 直连的端到端集成测试（6 个用例）

### 4.3 平台层（`shadowrelay-platform-windows`）
- [platform-windows/WindowsTunEngine.md](platform-windows/WindowsTunEngine.md) — Wintun 数据面控制器：引擎定位、`buildConfigJson`、启动/就绪/停止/重启、网卡唯一命名、管理员检测、测试属性

### 4.4 客户端（`shadowrelay-client`）
- [client/Main.md](client/Main.md) — 客户端入口：参数解析、`--restore-proxy` 优先清理、GUI/终端分派、退出码
- [client/RelayApplication.md](client/RelayApplication.md) — 新桌面应用入口：控制器/Web/Edge 启动、退出信号与 `dispose` 顺序、`shadowrelay.noUi`
- [client/RelayController.md](client/RelayController.md) — 连接生命周期、服务器规则/配置内存、端口回退、模式切换、指标采样、活动、首次启用、主题、锁模型
- [client/RelayWebServer.md](client/RelayWebServer.md) — 本机 UI 服务：令牌鉴权、静态资源、全部 `/api/*` 契约与字段、错误与安全
- [client/RelayEdgeLauncher.md](client/RelayEdgeLauncher.md) — Edge app 窗口启动（参数、独立 profile、回退）
- [client/RelayUiPreferences.md](client/RelayUiPreferences.md) — 主题偏好 `relay-ui.json`（仅 `light`/`dark`）
- [client/LegacyClient.md](client/LegacyClient.md) — 旧 Swing/终端/`rules.json`/旧主题/旧系统代理/WinDivert 代码与迁移边界

### 4.5 前端资源（`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/`）
- [client-web/index.html.md](client-web/index.html.md) — 页面骨架、7 视图 section、全部 `id` 与图标精灵
- [client-web/app.css.md](client-web/app.css.md) — 浅色/暗色主题变量、布局、组件样式与新增样式规则
- [client-web/app.js.md](client-web/app.js.md) — 状态机、`/api` 客户端、轮询、mock 数据、渲染、格式化（`fmtRate`/`fmtLatency`）、交互

### 4.6 服务端（`shadowrelay-server`）
- [server/Main.md](server/Main.md) — 服务端入口：`--init`/`--run`/`--print-bootstrap`/`--default-mode`/`--config`
- [server/ServerConsole.md](server/ServerConsole.md) — 交互控制台与 `runForeground`（服务器规则权威文案、默认模式）
- [server/ServerSetup.md](server/ServerSetup.md) — 初始化、证书/令牌轮换、bootstrap、离线规则与默认模式编辑、版本递增
- [server/ApiMessagesTest.md](server/ApiMessagesTest.md) — 控制 API 信封/DTO 单元测试（6 个）
- [server/ControlApiIntegrationTest.md](server/ControlApiIntegrationTest.md) — 控制 API/OPEN_GLOBAL/RULE_SYNC 广播端到端测试（6 个）
- [server/ServerSetupTest.md](server/ServerSetupTest.md) — 服务端配置默认值/校验/版本语义测试（4 个）

### 4.7 引擎、脚本与 Windows 打包（`scripts/`、`packaging/windows/`）
- [engine/ENGINE.md](engine/ENGINE.md) — **集中说明**：`scripts/fetch-windows-engine.py`、`packaging/windows/engine/README.md` + 二进制 + 许可证、`ShadowRelay.cmd`、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt`、`.gitignore` 引擎忽略规则、数据流、发行布局、合规与常见坑

### 4.8 尚未单列文档的既有基线（本次未改动；理解新架构时按需读源码）

- `shadowrelay-protocol`：`Frame`、`ControlPayloads`、`RelayStatus`、`ProtocolException`（在 `Protocol.md`/`FrameIO.md`/`TunnelClient.md`/`RelayServer.md` 中被引用）
- `shadowrelay-core`：`ConfigStore`、`TokenStore`、`Bootstrap`、`Hashes`、`HostRules`、`IpRules`、`TargetPolicy`、`UpstreamConnector`、`UpstreamException`、`FrameRelay`、`CertTools`、`Log`、`JsonSupport`、`FilePermissions`、`RelayStats`、`PacScript`、`TunnelOpenException`
- `shadowrelay-client`：`AppPaths`（**仍被 `Main` 使用**）、`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame`、`UiWidgets`、`MascotAssets`（旧路径，见 `client/LegacyClient.md`）
- `shadowrelay-platform-*`：`WindowsSystemProxy`、`WindowsTransparentProxy`、`WinDivertNative`、`LinuxSystemProxy`、`SystemProxyController`、`TransparentRedirector`（旧路径/清理残留用，见 `client/LegacyClient.md`）
- 其它：`android/`（独立客户端）、`docs/`、`design/`、`packaging/linux/`、`scripts/package-linux.py`、根 `README.md`（新架构说明在头部，下半保留 0.2.x 历史说明）

> 上述文件属于既有基线且本次未被要求修改；如果后续对这些文件做行为改动，应补充对应 `structure/**` 文档并更新本索引。`AppPaths` 仍被 `Main` 使用，`WindowsSystemProxy.restoreIfOwned` 仍被 `RelayController` 用于清理旧 PAC 残留。

## 5. 关键流程

### 5.1 首次配置（服务器初始化 → 客户端导入连接信息）

1. **服务端**（`structure/server/ServerSetup.md`、`server/Main.md`）：`ServerSetup.initialize(...)` 生成/轮换 `server.crt`/`server.key`、客户端令牌（`server.json` 的 `auth.clients` 只存 SHA-256）并写 `client-bootstrap.json`（含 `serverHost`、`serverPort`、`tlsCertSha256`、`token`、规则等字段）；`--print-bootstrap` 可重新导出；默认模式由 `--default-mode` / 控制台写入 `server.json.defaultMode`。
2. **客户端首次打开**：`RelayController.open` 读 `client.json`；`serverConfigured()` 为 false（缺 host / 指纹非 64 hex / 令牌空），`/api/status` 返回 `serverConfigured:false`；前端（`app.js`）据此进入首次启用引导（同时参考 `admin`、`engineAvailable`）。
3. **导入**：用户在引导页选择 `client-bootstrap.json` 文件 → `POST /api/bootstrap {content}` → `RelayWebServer` → `RelayController.importBootstrap`：`Bootstrap.validate()` 后只取连接四字段 → `applyConnection`：`copyConfig` → 清空本地 `rules.domains/ports` 与 `transparent.ipCidrs` → 置 `mode="wintun"` → `validate()` → `TokenStore.save(configDir/secrets/client.token)` → `ConfigStore.save(client.json)` → 重置内存规则/默认模式/`selectedMode`。**bootstrap 中的规则字段不落本机**（规则在服务器）。
4. **或手动填写**：`POST /api/connection {host, port, tlsCertSha256, token}` → `RelayController.updateConnection`：校验 host（`ClientConfig.normalizeConnectHost`）、端口（1–65535）、指纹（`Hashes.normalizeFingerprint`，64 hex）、令牌长度 16–512 → `applyConnection`（同上）。
5. **管理员权限**：`/api/status.admin` 为 false 时界面显示引导；`POST /api/elevate` 只返回 `elevateMessage()` 文本（`ok:false`），用户需关闭后以管理员运行 `ShadowRelay.cmd`（UAC 启动 `ShadowRelay.exe`）。
6. **引擎缺失**：`engineAvailable=false` 时界面提示检查 `sing-box.exe`/`wintun.dll`/`libcronet.dll` 与 `python scripts/fetch-windows-engine.py`。

### 5.2 连接（`POST /api/connect` → Wintun 接管）

1. UI（连接页）→ `POST /api/connect {mode?}`；`RelayWebServer` 若请求带非空 `mode` 且当前非 `CONNECTED` 先 `setMode(mode)`，再 `connect()`。
2. `RelayController.connect()`（`lifecycle` 锁）：`state=CONNECTING`；前置检查顺序：`serverConfigured()` → `isAdministrator()` → `engineAvailable()` → `loadToken()` 非空。
3. 控制连接：复用/新建 `ControlClient`（`addEventListener(onControlEvent)`、`connect()`），随后 `ping()`（首延迟）、`hello()`、`configGet()`、`rulesList()`；`applyServerState(...)` 把默认模式、规则快照、`ConfigData` 写入内存；`selectedMode` 为空时用 `hello.defaultMode()`。
4. 本地代理：两次尝试 `LocalProxyServer(attemptConfig, token, Mode.parse(mode()))`：`attemptConfig` 副本填入服务器规则快照（`rules.ports` 空时用 `cfg.ports()`）、清空 `transparent.ipCidrs`；第一次用 `client.json` 的 `proxy.listenPort`（默认 17890），绑定失败第二次改用 `freeLoopbackPort()` 随机端口；端口不写回 `client.json`。实际端口 `proxyPort` 返回给引擎。
5. 数据面：`new WindowsTunEngine(engineDir, runtimeDir, proxyPort).start(Mode.parse(mode()))`：生成唯一网卡名 `ShadowRelayVpn<后缀>` → `buildConfigJson` 写 `runtime/wintun-engine.json` → 清空日志 → 启动 `sing-box.exe run -c` → 等待 `inbound/tun[tun-in]: started`（18 秒）→ 接管默认路由/DNS。
6. 提交：`state=CONNECTED`、`connectedAtMs`、`latencyMs=firstLatency`、`lastStats`、`startTimer()`（1 秒 tick、约 2 秒 ping）、活动与日志。
7. 失败：`catch` 中按新资源逐项停止（Wintun 引擎 → 本地代理 → 仅当本次新建的控制连接）、`state=ERROR`、`lastError`、`latencyMs=-1`，记录"连接失败"活动，向 `/api/connect` 抛回 `IOException`（HTTP 200 `{ok:false,message}`）。
8. UI 轮询 `/api/status` 显示 `state`、`latencyMs`、速率、连接数、`rulesVersion`、`configVersion`、`activity` 等。

### 5.3 智能 / 全局切换

1. UI 点击模式卡或 `POST /api/mode {mode}` → `RelayController.setMode(requested)`：归一化（`"global"` 忽略大小写，否则 `"smart"`）；同当前模式直接返回。
2. 若 `CONNECTED` 且 engine/proxy 非空：**先** `engine.restart(WindowsTunEngine.Mode.parse(next))`（sing-box 以新模式的 UDP 策略重启、新网卡名），**再** `localProxy.updateMode(LocalProxyServer.Mode.parse(next))`；失败时尝试 `restart(previous)` + `updateMode(previous)` 回滚并抛出。
3. `selectedMode=next`（不持久化；重启后回到服务器 `defaultMode`），记录活动/日志；UI 下一次轮询看到新 `mode`。
4. 未连接时只改 `selectedMode`，下一次 `connect()` 按新模式启动代理与引擎。
5. 语义差异：`smart` 仅规则命中域名走 `OPEN`，未命中域名与 IPv4 直连；`global` 域名全部 `OPEN_GLOBAL`、公网 IPv4 也 `OPEN_GLOBAL(IPV4)`、私网/回环 IPv4 直连；数据面 UDP 策略见 `WindowsTunEngine.md`。

### 5.4 规则增删热更新（服务器权威）

1. 规则页提交 → `POST /api/rules/add|remove {domain}` → `RelayWebServer`（仅 POST）→ `RelayController.addRule/removeRule`（`ruleLock` 串行；空域名抛 `IllegalArgumentException`）→ `ensureControl()`（未连接时也建立控制连接但不启动 VPN）→ `ControlClient.rulesAdd/rulesRemove`。
2. `RelayServer.dispatchApi` 在 `policyLock` 内：`HostRules.normalizeDomain` 规范化 → 幂等检查（已存在/不存在则不写盘不广播、版本不变）→ 数量/空集合等校验 → 版本递增（`rulesVersion`、`configVersion` 各 +1）→ `validateAndSaveRules`（编码事件长度校验 + `ConfigStore.save` 原子写 `server.json`，失败回滚内存与版本）→ 生成本次快照。
3. 服务端先向**请求方**写 `TYPE_API_RESPONSE`（`RulesAddResult`/`RulesRemoveResult` 含快照与 `added/removed`），随后 `broadcastRulesChanged(snapshot, "api")` 向所有已认证控制会话（含请求方）发 `TYPE_API_EVENT {event:"rules.changed", data:RulesSnapshot}`；单个会话发送失败只关闭该会话。
4. 客户端 `ControlClient` 读线程收到事件 → `RelayController.onControlEvent` → 解析 `RulesSnapshot` → `applyRules(...)`：更新内存 `domains/ports/ipCidrs/rulesVersion`（`changed` 判定），并调用 `localProxy.updateRules(domains, ports)`（仅更新代理内存/PAC，不重启 Wintun；新连接立即按新规则，已有连接不受影响）；记录"服务器规则已热更新"活动。
5. `addRule/removeRule` 还在响应路径调用 `applyRules(...)`（与事件幂等）并记录"添加/移除 … 已保存到服务器 · 热更新到 N 个通道"活动；`/api/rules/add|remove` 返回 `{ok:true, message, data:{version,domains,ports,count}}`，前端刷新规则列表。
6. 旧客户端 `TunnelClient.syncRules` → `TYPE_RULE_SYNC`：服务端比较后整表替换、递增版本、写盘、广播 `rules.changed(source="RULE_SYNC")`（相同规则幂等）；`server.json` 的规则在重启后仍生效（`ControlApiIntegrationTest` 覆盖）。
7. 服务端离线编辑（`ServerSetup`/`ServerConsole`）与在线 API 写同一 `server.json` 与同一套版本号，但离线编辑**不热更新运行中的服务端内存**，需重启。

### 5.5 延迟与速率采样（指标链路）

1. `RelayController.connect()` 成功后 `startTimer()`：单线程 daemon `shadowrelay-metrics` 执行 `scheduleAtFixedRate(tick, 1, 1, SECONDS)`。
2. 每次 `tick`（1 秒）：读取 `localProxy.stats().snapshot()`；`seconds = max(0.2, (now-lastStatsAtMs)/1000)`；`up/down = ΔbytesUp/ΔbytesDown`（负值归零）；`speedUpBps/speedDownBps = round(delta/seconds)`（字节/秒）；`activeConnections = snapshot.active()`、`tunneledConnections = tunneledActive()`、`directConnections = directActive()`；保存 `lastStats`/`lastStatsAtMs`。
3. 每 2 次 `tick` 启动虚拟线程 `shadowrelay-ping` 执行 `pingOnce()`：`pingBusy` 防重入；`state==CONNECTED` 时 `ensureControl()` → `ControlClient.ping()`（`call("ping")` 往返毫秒）→ `latencyMs`；失败 `latencyMs=-1` 并 debug 日志（不改变 `state`）。
4. `RelayWebServer.status()` 输出 `latencyMs`、`speedUpBps`、`speedDownBps`、`activeConnections`、`tunneledConnections`、`directConnections`、`connectedSeconds`；`/api/config` 的数值来自 `serverConfig`/本地兜底。
5. 前端每秒 `GET /api/status`：`fmtRate(bps, live)`（断线 `—`；`<1048576 B/s` → `round(v/1024)` 钳制 1023 的 `KB/s`；`≥1048576` → 1 位小数 `MB/s`）；`fmtLatency(ms, live)`（`—` 或 `round(ms) ms`）；连接页/顶栏使用同一函数。
6. 断开或未连接时：`disconnect()` 清零；`tick` 的非 CONNECTED 分支也清零并保持为 0。
7. 注意速率统计包含**直连 + 隧道**（`RelayStats` 由 `LocalProxyServer` 的 `FrameRelay` 与 `pump` 累计，`bytesUp` 客户端→目标，`bytesDown` 目标→客户端）；延迟是**到服务器的控制 API 往返**，不是目标网站延迟。

### 5.6 断开与退出恢复

1. `POST /api/disconnect` → `RelayController.disconnect()`（`lifecycle`）：`stopTimer()` → 置空并停止 `engine.stop()`（sing-box 退出，Wintun 网卡/默认路由/DNS 恢复）→ `localProxy.close()`（关闭监听与已接受连接）→ `control.close()`（结束控制连接）→ `state=DISCONNECTED` → 清零 `latencyMs/speedUpBps/speedDownBps/active/tunneled/direct/connectedAtMs` → 记录活动"已断开 VPN，系统网络已恢复"。
2. 退出应用：`RelayApplication.dispose`（同一流程只执行一次）：`edgeProcess.destroy()`（若活着）→ `web.close()`（HTTP 服务停止）→ `controller.close()`（`stopTimer` → `disconnect()` → 释放 `client.lock` → 关闭 channel）→ `exit.countDown()`。
3. 关闭信号来源：用户关闭 Edge app 窗口（`edgeProcess.onExit()`）、`POST /api/quit`（响应后 150 ms 调用 `onQuit`）、JVM 关闭钩子（`shadowrelay-relay-shutdown`）。
4. 异常退出/强杀：关闭钩子不运行；Wintun 网卡/路由通常由 sing-box 退出清理或系统回收，可能残留 `ShadowRelayVpn*` 网卡（设备管理器卸载或重启；正常断开自动清理）；`client.lock` 由操作系统释放。
5. 已实测：断开后默认路由恢复（见第 10 节）。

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
- **兼容路径**：`RULE_SYNC(8)`→`RULE_SYNC_RESULT(9)` 旧整表同步保留：校验后与现有规则比较，相等幂等成功不写盘不广播；有变化则递增版本、持久化、广播 `rules.changed`；旧 `PING(6)/PONG(7)`、`OPEN(1)`、`DATA(3)/FIN(4)/RST(5)` 语义不变。旧客户端只需不变即可继续工作；新客户端优先走控制 API。
- 契约细节与错误处理见：`structure/protocol/Protocol.md`、`structure/protocol/FrameIO.md`、`structure/core/ApiMessages.md`、`structure/core/RelayServer.md`、`structure/core/ControlClient.md`、`structure/core/TunnelClient.md`。

## 7. 配置、令牌、规则与数据存储位置

### 服务端（默认 `data/`，可用 `--config <路径>` 覆盖 `server.json` 位置）

| 文件 | 内容/权威 |
| --- | --- |
| `data/server.json` | **规则与配置的唯一权威**：`listen`、`tls.certFile/keyFile`、`auth.clients[]`（`id` + `tokenSha256`，仅令牌 SHA-256，不含原始令牌）、`policy.allowedDomainSuffixes/allowedPorts/allowedIpCidrs/allowGlobal`、`defaultMode`、`rulesVersion`、`configVersion`、`timeouts`、`limits`、`publicHost/publicPort` 等；控制 API 写它，离线工具也写它（需重启生效） |
| `data/server.crt`、`data/server.key` | 服务器自签证书与私钥（`CertTools` 生成；客户端用证书 SHA-256 指纹固定） |
| `data/client-bootstrap.json` | 导入文件（含原始 `token` 与规则快照）；`ServerSetup`/`--print-bootstrap` 生成；含敏感令牌，应安全传输，不提交 Git |
| `data/logs/server.log`（默认） | 服务端日志（`ServerConfig.logging.file` 默认 `logs/server.log`，相对 `baseDir`；`ServerConsole.runForeground` 调 `Log.configure(level, baseDir.resolve(file))`） |
| 令牌哈希 | `server.json` 的 `auth.clients[].tokenSha256`（原始令牌只在 `client-bootstrap.json` 与客户端 `secrets/client.token`） |

### 客户端（默认 `%APPDATA%\ShadowRelay\`；`--config <路径>` 会把该路径的父目录作为 `configDir`）

| 文件 | 内容/说明 |
| --- | --- |
| `client.json` | **只保存连接信息与本地传输参数**：`server.host/port/tlsCertSha256`、`auth.tokenFile`（默认 `secrets/client.token`）、`proxy.listenHost/listenPort/autoConfigureSystemProxy`、`timeouts`、`limits`、`logging`、`mode`（默认 `wintun`）。`RelayController.applyConnection` 会清空 `rules.domains/ports` 与 `transparent.ipCidrs`；**不含令牌、不含服务器规则与配置副本**。`rules`/`transparent` 字段仅为旧 `browser-proxy`/`ClientApp` 兼容保留。 |
| `secrets/client.token` | 客户端原始令牌（`TokenStore`，独立文件，受保护写入）；不由 `client.json` 保存 |
| `relay-ui.json` | Relay Air 主题偏好（`RelayUiPreferences`，`schemaVersion`、`theme`=`light/dark`）；与旧 `ui-preferences.json` 不同 |
| `client.lock` | 单实例文件锁（`FileChannel.tryLock`；新旧入口共用） |
| `logs/client.log` | 客户端日志（连接元数据、规则版本/数量、错误；不记录载荷与令牌） |
| `runtime/wintun-engine.json` | sing-box 数据面配置（`WindowsTunEngine.buildConfigJson` 每次启动重写） |
| `runtime/wintun-engine.log` | sing-box 自身日志（`log.output`；可能含目标域名） |
| `runtime/wintun-engine.out` | sing-box stdout+stderr 重定向（诊断兜底；必须与 `.log` 不同文件） |
| `edge-ui-profile/` | Edge app 窗口的独立用户数据目录（可删除，下次重建） |
| 旧残留：`rules.json`、`ui-preferences.json`、`proxy-state.properties` | 旧版 `ClientApp`/Swing/系统代理留下；新入口**不读写** `rules.json`/`ui-preferences.json`；启动时仅对 `proxy-state.properties` 调 `restoreIfOwned()` 清理旧 PAC |

### “客户端不保存规则文件/配置副本”的准确含义

- **服务器 `server.json` 是规则与配置的唯一权威**。新客户端不创建、不写入、不读取 `rules.json`，也没有本地规则导入/导出入口；`/api/config` 的 `local.storesRules` 固定为 `false`，`/api/rules` 的 `source` 固定为 `"server"`。
- 新客户端只在**内存**中保存最近一次服务器快照：`RelayController.domains/ports/ipCidrs/rulesVersion/serverConfig`；连接时把规则临时填入 `attemptConfig` 副本交给 `LocalProxyServer`，**不写回 `client.json`**。断开后保留最后一次内存快照用于界面展示，重启后重新从服务器读取。
- 规则增删通过控制 API 提交服务器；服务器保存成功后更新自身内存并广播 `rules.changed`；客户端仅热更新本地代理规则（`LocalProxyServer.updateRules`）。
- `client.json` 只存连接地址、端口、证书指纹、令牌文件路径、本地传输参数；令牌在独立文件 `secrets/client.token`；主题在独立文件 `relay-ui.json`。客户端也没有服务器配置（默认模式、限额、超时等）的本地副本：`/api/config` 优先来自 `serverConfig`（`config.get`），仅在控制连接未建立时用本地 `ClientConfig` 兜底显示。
- 旧 `--menu`/非 Windows 路径仍可能使用 `rules.json`（旧 `ClientApp`/`RulesStore`）；这属于旧兼容路径，**新 Windows GUI 入口不使用**（见 `structure/client/LegacyClient.md`）。
- `client-bootstrap.json` 中的规则字段仅用于旧路径/兼容；新客户端 `importBootstrap`/`applyConnection` 只取连接四字段，不把 bootstrap 规则写入本机规则文件（服务器上已有规则）。

## 8. Wintun 数据面真相与运行边界

- **数据面 = sing-box 1.14.11 子进程 + wintun.dll 0.14.1（+ libcronet.dll）**；控制面（连接生命周期、TLS 隧道、服务器权威规则/配置、智能/全局分流、本地代理、UI、引擎封装与打包）为 Java 自研。**不是自写 TCP/IP 协议栈**。
- `WindowsTunEngine.buildConfigJson` 生成的数据面配置包含：FakeIP DNS `198.18.0.0/15`（A→fakeip，AAAA→reject，`strategy=ipv4_only`）、TUN `tun-in`（`ShadowRelayVpn<后缀>`、`172.19.0.1/30`、`mtu=9000`、`stack=mixed`、`auto_route/strict_route=true`、`dns_mode=hijack`）、HTTP 出站 `proxy → 127.0.0.1:<proxyPort>`、直连出站 `direct`；路由规则顺序：`sniff` → Java 进程（`java.exe`/`javaw.exe`/`ShadowRelay.exe`）直连（在 `hijack-dns` 之前）→ `hijack-dns` → 可选额外旁路进程（在 `hijack-dns` 之后）→ UDP 规则（智能：拒绝 UDP 443 后其它 UDP 直连；全局：拒绝全部 UDP）→ 最终 `proxy`。
- **规则不写入 sing-box 配置**：规则由 `LocalProxyServer` 执行，因此规则热更新不重启数据面；只有智能/全局切换（UDP 策略不同）重启数据面（`restart`）。
- **测试/排障属性**（正常发行不设置）：`shadowrelay.engine.noRoute=true`（不建路由/不劫持 DNS，仅建网卡）；`shadowrelay.engine.bypassProcesses=a.exe,b.exe`（在 `hijack-dns` 后追加直连旁路进程）；`shadowrelay.engine.dir`/`SHADOWRELAY_ENGINE_DIR`（覆盖引擎目录）；`shadowrelay.direct.dns`（覆盖直连 DNS 服务器）；`shadowrelay.dns.mode=public`（服务端出口改用 `DirectDnsResolver`）；`shadowrelay.noUi=true`（不打开 Edge，仅跑 Web 服务等待 `/api/quit`）。
- **engine 二进制不入 Git**（`.gitignore` 忽略 `packaging/windows/engine/*.exe`、`*.dll`），由 `scripts/fetch-windows-engine.py` 下载校验或由发行包携带；`packaging/windows/engine/README.md` 与 `THIRD-PARTY-NOTICES.txt` 保留许可证与合规声明（见 `structure/engine/ENGINE.md`）。
- **管理员权限**：Wintun 驱动与路由接管必须管理员；`ShadowRelay.cmd` 以 UAC 启动 `ShadowRelay.exe`；`WindowsTunEngine.isAdministrator()` 用 `shell32.IsUserAnAdmin`（`java.lang.foreign`，运行命令带 `--enable-native-access=ALL-UNNAMED`）。
- **网卡唯一名**：每次 `start()`（含 `restart`）生成 `ShadowRelayVpn` + 0–99999 随机后缀，避免强杀残留同名设备导致打开卡死。

## 9. 已知边界（未实现或受限）

### 网络策略边界
- **服务器隧道只承载 TCP**：UDP 不走服务器。智能模式拒绝 UDP 443（QUIC）强制回落 TCP，其它 UDP 直连；全局模式除 DNS 外拒绝全部 UDP（防 UDP 泄漏），QUIC 同样回落 TCP。不支持 UDP 游戏/VoIP 等 UDP 应用；HTTP/3 站点回落 HTTP/2/1.1。
- **IPv6 不启用**：TUN 只有 IPv4（`172.19.0.1/30`），AAAA 查询被拒，`strategy: ipv4_only`；`LocalProxyServer` 拒绝 IPv6 字面量 `CONNECT`；服务端只支持域名或 IPv4 目标（`OPEN/OPEN_GLOBAL` 对 IPv6 返回 `BAD_REQUEST`）。
- **单节点**：只有一台服务器（`client.json.server`），**没有出口轮换、节点订阅、节点延迟查询、多节点选择、分应用路由**（除数据面 Java/旁路进程直连规则外）；延迟只是到当前服务器的控制连接往返，不是目标延迟。
- **无远程管理/多用户**：UI 只监听 `127.0.0.1` 且带随机 token；每台客户端一个令牌（`auth.clients` 可配多个凭据），无多租户/计费/配额系统。
- **无出口轮换/订阅/节点延迟节点查询**：界面的连接/通道页只展示本机主通道与服务器 `channels.list` 返回的已认证会话；没有节点列表/测速选节点功能。
- **数据面崩溃不自动恢复**：`WindowsTunEngine` 不监控 `sing-box` 存活并自动重启；子进程异常退出后需断开/重连；模式切换会短暂断网（约 1–3 秒）。
- **系统代理/PAC 不再使用**：新入口不写系统代理/PAC、不装 CA、不做 HTTPS MITM；只保留旧 PAC 端点 `/proxy.pac` 与启动时清理旧残留。
- **服务器端旧版兼容**：`RULE_SYNC` 仍被接受；旧 `--menu` 客户端仍可整表同步规则；离线编辑 `server.json` 不会热加载到运行中的服务端，需重启。

### UI 与运行环境边界
- **Edge 依赖**：Windows 需安装 Microsoft Edge 才能用 app 窗口；找不到时回退系统默认浏览器（不是独立窗口体验）；Edge 不随包分发。`RelayEdgeLauncher` 只查两个 Program Files 路径，不查注册表/用户级安装。
- **管理员权限**：非管理员可打开界面但无法启用 VPN；`/api/elevate` 只提示，不自动提权。关闭 Edge 窗口即退出应用（无最小化到托盘/后台保活）。
- **旧 Swing UI/终端/旧规则文件代码仍存在但不被新入口使用**：`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame`、`UiWidgets`、`MascotAssets`、`WindowsTransparentProxy`/`WinDivertNative` 等仍在仓库；其中 `ClientApp`/`ClientTerminal` 仍被 `Main` 的 `--menu`/非 Windows 默认路径使用（不是新 Wintun VPN，只是浏览器代理兼容路径）；旧 `rules.json`/`ui-preferences.json` 不会被新入口读取或迁移；`AppPaths` 仍被 `Main` 使用；`WindowsSystemProxy.restoreIfOwned` 仍被 `RelayController` 用于清理旧 PAC。详见 `structure/client/LegacyClient.md`。
- **Android**：独立旧方案（`android/`），不在本新架构范围内；不共享本仓库的新控制 API/UI 代码（以实际源码为准）。
- **`--restore-proxy`**：在进入 GUI/终端分派**之前**处理（`Main.run` 的 try 块首部）：以旧 `ClientApp.open(configPath)` → `cleanupStaleProxy()` 清理旧 PAC → `close()` 后返回 0；不打开 Relay Air、不启动 VPN，也不再需要配合 `--menu`。唯一例外是 `--ui --restore-proxy` 在 headless 环境会先因 `forceUi && headless` 返回 2。新入口正常启动时仍会自动 `cleanupLegacySystemProxy()`。
- **单实例**：`client.lock` 使新旧入口互斥，不能同时运行。
- **控制 API 帧上限 32 KiB**：单次响应/事件超限会被降级为 `INTERNAL_ERROR`/跳过广播；规则数量上限（域名 256 等）由 `ServerConfig` 约束。
- **配置/令牌变更**：服务器重新初始化会轮换令牌和/或证书，旧客户端会 401 或指纹不匹配，需要重新导入最新 `client-bootstrap.json`。

## 10. 构建、测试、打包与实测记录

### 命令

```bash
# 全量测试（JDK 25+；本机用 JDK 27 编译；Maven 路径示例见下）
mvn -B -ntp -f pom.xml test

# 只打包客户端与服务端（跳过测试）——产物：shadowrelay-client/target/shadowrelay-client.jar（含全部依赖）、shadowrelay-server/target/shadowrelay-server.jar
mvn -B -ntp -f pom.xml -pl :shadowrelay-client,:shadowrelay-server -am package -DskipTests

# 下载并 SHA-256 校验 Wintun 数据面二进制（sing-box 1.14.11 + wintun.dll 0.14.1）
python scripts/fetch-windows-engine.py
# 镜像：python scripts/fetch-windows-engine.py --mirror-prefix https://ghproxy.net/

# 运行客户端（需 native access 供 shell32.IsUserAnAdmin 调用）
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client/target/shadowrelay-client.jar
```

本机使用的 Maven：`C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9/bin/mvn`。Windows 预编译发行包（含 `ShadowRelay.exe`、`ShadowRelay.cmd`、`app/engine/` 等）通过 GitHub Releases 或 jpackage 流程生成；仓库内没有 Windows 发行打包脚本，`dist/` 被 `.gitignore` 忽略。

### 本轮实测结果（2026-12-27）

全量 `mvn test` **全部通过**（测试计数与 `shadowrelay-*/target/surefire-reports` 核对一致）：

| 模块 | 测试 | 结果 |
| --- | --- | --- |
| `shadowrelay-core` | 14（`CoreBasicsTest` 7、`ProxyIntegrationTest` 6、`RuleSyncIntegrationTest` 1） | 通过 |
| `shadowrelay-platform-windows` | 1（`WindowsSystemProxyTest`） | **skipped**（不失败） |
| `shadowrelay-client` | 8（`ClientAppFlowTest` 1、`ClientAppRulesFileTest` 1、`RulesStoreTest` 5、`WinDivertTransparentIntegrationTest` 1） | 通过，其中 1 skipped |
| `shadowrelay-server` | 16（`ApiMessagesTest` 6、`ControlApiIntegrationTest` 6、`ServerSetupTest` 4） | 通过 |

（客户端 8 个测试均为旧路径测试；新入口 `RelayController`/`RelayWebServer`/`RelayApplication`/`RelayEdgeLauncher`/`RelayUiPreferences` 当前没有 JUnit 用例。）

**受控 Wintun 真机联调（由 lead 执行，通过）**：

- 智能模式：`example.com`、`www.iana.org` 经隧道返回 **200**；`example.org` 本机直连返回 **200**。
- 全局模式：`example.org` 经服务器返回 **200**，连接计数 `tunneled 2 / direct 0`。
- 规则增删：通过控制 API 添加/移除域名后**热更新生效**（无需重启数据面）。
- 指标：`latency`（`ControlClient.ping()`）有值；`speedUpBps`/`speedDownBps`（`RelayStats` 差分）有值。
- 断开：`disconnect` 后**默认路由恢复**。
- 数据面配置由 `WindowsTunEngine.buildConfigJson` 生成；`engine` 二进制不入 Git（`.gitignore`），由 `scripts/fetch-windows-engine.py` 下载或由发行包携带。

> 如果后续重跑测试/联调，请同步更新本节与 `structure/engine/ENGINE.md`、各测试文档中的结果描述。

## 11. 维护约定

1. **代码-文档同步**：每次新增/修改生产源码、脚本或打包文件，必须在 `structure/` 新增/更新对应文档（至少包含：文件路径与所属模块、职责、关键字段/方法/JSON 字段、调用关系、实现要点、错误处理、注意点与常见坑）；测试改动同步对应测试文档或源码文档的“测试覆盖”。
2. **总览索引同步**：新增/重命名/删除 `structure/**/*.md` 时必须更新本文件第 4 节分类索引；索引必须能链接到 `structure/**` 下全部 `.md`（不含本文件自身）。
3. **不臆造**：只写代码中实际存在的类名、方法名、字段名、JSON 字段、系统属性、文件名；未实现/未验证的功能明确写“未实现/未验证/既有基线未单列”。
4. **不覆盖无关文档**：只对本次改动相关文档做补漏/纠错；server-api/web-ui 已有的 `structure/core/{ApiMessages,RelayServer,ServerConfig}.md`、`structure/protocol/*`、`structure/server/*`、`structure/client-web/*` 保持其结构；发现与代码不一致时做最小纠错并保留其他内容。
5. **写入范围**：结构文档任务仅写 `structure/**`；不修改代码/配置，不做 `git commit`。
6. **写入后自检**：运行 `git status --short` 与 `find structure -name '*.md'`，对照改动/新增的代码、脚本、打包文件，确认都有对应文档或基线条目；核对本索引链接与文件一一对应。
7. **实测记录**：测试/联调结果变化时更新第 10 节（注明日期与命令），并保持各文档中引用的数字一致。
8. **参考根 README 与打包说明**：`README.md` 头部、`packaging/windows/README-Windows.txt`、`packaging/windows/engine/README.md` 面向用户；它们与代码冲突时以代码与 `structure/` 为准，并回写修正。

## 12. 常见坑（必读）

1. **Wintun 同名残留 → 唯一网卡名**：进程被强杀后 Windows 可能残留同名 Wintun 设备，下次打开会卡在 `open interface take too much time`。`WindowsTunEngine.start()` 每次生成 `ShadowRelayVpn` + 0–99999 随机后缀（`restart` 也重新生成）；不要改成固定名。残留网卡在设备管理器卸载或重启系统；正常断开/退出会清理。
2. **FakeIP + 直连必须用 `DirectDnsResolver`**：Wintun 的 FakeIP DNS 返回 `198.18.0.0/15`；Java 直连域名目标（`LocalProxyServer.connectDirect`）与解析服务器域名（`TlsSupport.dial`）都不能直接用系统解析器。`LocalProxyServer` 在系统解析回退结果落入 `198.18.0.0/15` 时拒绝使用（`isFakeIpv4`）；`TlsSupport` 先走 `DirectDnsResolver`、失败才回退（回退无 FakeIP 检测）；`PublicUpstreamConnector` 用 `-Dshadowrelay.dns.mode=public` 切换。同时数据面配置里 Java 进程 `process_name` 直连规则必须在 `hijack-dns` **之前**，额外旁路进程在**之后**（`shadowrelay.engine.bypassProcesses` 仅测试属性）。
3. **DNS 响应头字段数（12 字节 / 6 个 16 位字段）**：`DirectDnsResolver.parseResponse` 必须按顺序读取 `id`、`flags`、`qdCount`、`anCount`，再跳过 `nsCount` 与 `arCount`（共 12 字节），然后按 `qdCount` 跳过问题、按 `anCount` 遍历答案（`skipName` + 至少 10 字节、按 `rdLength` 跳过非 A 记录，CNAME/AAAA 不能当失败）。头部字段数/长度错位会导致 qd/an 循环错位、解析失败或误解析——历史坑，改动后必须用真实响应/抓包验证。
4. **stdout 重定向与 `log.output` 同文件冲突**：`WindowsTunEngine` 把 sing-box 的 stdout/stderr 合并重定向到 `runtime/wintun-engine.out`，配置里的 `log.output` 是 `runtime/wintun-engine.log`，**二者必须不同**；相同文件时 sing-box 在 Windows 上无法以追加方式打开日志而静默退出（表现为启动等待超时，错误提示只给日志末尾）。改路径时保持分离。
5. **17890 端口占用 → 自动回退**：`RelayController.connect()` 先试 `client.json` 的 `proxy.listenPort`（默认 17890），绑定失败第二次用 `freeLoopbackPort()` 随机空闲回环端口；实际端口传给 `WindowsTunEngine`（写入数据面 `server_port`），**不写回 `client.json`**。若 17890 长期被其他程序占用，每次连接都会走内存回退；端口冲突错误文本仍可在日志中看到。
6. **TLS 主机名解析绕开 FakeIP**：服务器地址是域名时，`TlsSupport.dial` 先 `DirectDnsResolver.resolve`（默认 `223.5.5.5,119.29.29.29,1.1.1.1,8.8.8.8`，可用 `-Dshadowrelay.direct.dns=...` 覆盖），失败才回退 `InetAddress.getByName`。IP 字面量与 `localhost` 不走该解析。若服务器域名连不上且日志出现 `198.18.x`，检查公共 DNS 可达性与该属性。
7. **控制事件回调不要阻塞**：`ControlClient` 的监听器在读线程同步执行；`RelayController.onControlEvent` 只做解码 + 内存更新 + `LocalProxyServer.updateRules`（不访问网络）；不要在事件回调里调用 `ControlClient.call()`（死锁/超时）。
8. **`frameBytes` 与 `MAX_API_PAYLOAD`**：`limits.frameBytes` 只约束 DATA 帧；API 帧固定 32 KiB 上限（`FrameIO` 按 `isApiType`）；调小 `frameBytes` 不会截断规则快照，但**客户端与服务端 `limits.frameBytes` 要相互兼容**（默认 32768；过大帧会被对端 `FrameIO.read` 拒绝）。
9. **规则热更新不是重启数据面**：`LocalProxyServer.updateRules` 只替换内存规则/PAC，已有连接继续用旧规则建立时的路径；只有模式切换重启 sing-box。若发现新规则未生效，先确认事件是否到达（控制连接是否在线、日志是否有"收到服务器规则热更新"）与服务器 `rulesVersion` 是否递增。
10. **服务端离线编辑不热加载**：`ServerSetup`/`ServerConsole` 直接改 `server.json`，运行中的 `RelayServer` 内存不更新（需重启）；在线改规则请用控制 API/界面。
11. **令牌与指纹轮换**：服务器重新初始化（`--force`/控制台重新生成）会轮换令牌和/或证书；客户端会 401 或 TLS 指纹不匹配，需要重新导入最新 `client-bootstrap.json`（或 `/api/connection` 手动填新值）。`client.json` 不含令牌，只有独立文件 `secrets/client.token`。
12. **`client.json` 的 `mode` 区分大小写**：只接受 `wintun` / `browser-proxy`；写错（如 `Wintun`）会在 `validate()` 报错导致启动失败。
13. **单实例锁**：新旧入口共用 `client.lock`；同时启动第二个实例（包括 `--menu` 与 GUI 混用）会失败并提示"已经有另一个实例在运行"。
14. **Edge 窗口关闭即退出**：关闭 Edge app 窗口会触发 `RelayApplication.dispose`（销毁 Edge → 关 Web → `controller.close()` 断开 VPN、恢复网络）。需要保活时不要关窗口；`shadowrelay.noUi=true` 时不启动 Edge，需 `/api/quit` 或终止进程退出；随机端口 URL（含 token）从 stdout/日志获取。
15. **`--restore-proxy` 先于 GUI 分派生效**：`Main.run` 在 `if (gui)` 之前处理 `restoreOnly`——以旧 `ClientApp.open` 打开配置、`cleanupStaleProxy()` 清理旧 PAC 后退出 0（不会打开 Relay Air、不会启动 VPN）；不需要 `--menu`。`--ui --restore-proxy` 在 headless 环境仍会先因 `forceUi && headless` 返回 2。新入口正常启动时也会自动 `cleanupLegacySystemProxy()`。
16. **`isAvailable()` 不检查 `libcronet.dll`**：缺它时 `engineAvailable=true` 但启动 sing-box 失败；引擎目录三个文件都要有；`locateEngineDir` 属性/环境变量覆盖时不做存在性校验。
17. **FakeIP 时代理只看到域名（CONNECT 域名），看不到真实目标 IP**：`LocalProxyServer` 的规则匹配基于域名后缀+端口；服务器侧再做上游 DNS 与公网校验（`PublicUpstreamConnector`），`OPEN_GLOBAL` 跳过的只是白名单，不是公网/SSRF 防护。
18. **日志中的 token/域名**：`RelayApplication` 打印带 token 的本机 UI URL；`wintun-engine.log` 可能含目标域名；分享日志/截图前注意脱敏。`client.log` 不包含载荷与令牌。
19. **发布合规**：发行包保留 `app/engine/LICENSE-sing-box.txt`、`LICENSE-wintun.txt`、`THIRD-PARTY-NOTICES.txt`；sing-box 是 GPLv3 独立可执行文件（提供对应源码链接）；不要把旧 WinDivert 驱动作为新发行包的一部分。
20. **不要修改/删除旧路径代码而不更新 `Main`/文档/测试**：`--menu`、非 Windows 默认仍依赖 `ClientApp`/`ClientTerminal`；`AppPaths` 与 `WindowsSystemProxy.restoreIfOwned` 仍被新入口使用。
