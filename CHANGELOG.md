# Changelog

本文件记录 ShadowRelay 面向用户的主要变更。更详细的技术说明见 [`docs/releases/`](docs/releases/) 与 [`structure/README.md`](structure/README.md)。

## [Unreleased]

### Fixed

- **智能模式直连白名单（DSH 模型请求重试）**：新增 `DirectBypassDomains`，在智能模式下把 DSH 官方域名（`deepseek.com`）、DSH 配置中含 `/v1` 路径的模型 API 域名（自动读取 `~/.dsh/.credentials.yaml` 与 `~/.dsh/profiles/*/cordis*.yml`，当前会识别 `4sapi.ai`、`ai.rainyun.com`）以及内置的常见 `/v1` 模型 API 域名加入直连白名单，**优先于服务器规则直接连接**，避免开启 VPN 后 DSH 模型请求被误送进隧道而反复重试。
- 可通过 `-Dshadowrelay.direct.whitelist=domain1,domain2` 或环境变量 `SHADOWRELAY_DIRECT_WHITELIST` 追加自定义直连域名；`-Dshadowrelay.dsh.home=<dir>` 可覆盖 DSH 配置目录。
- **全局模式不受影响**：`OPEN_GLOBAL` 仍按原语义转发全部公网 TCP，直连白名单只作用于智能模式。
- 新增 `DirectBypassDomainsTest`（3 项）与 `DirectBypassRoutingTest`（智能覆盖规则、全局不生效）；core 测试增至 18，全量 44 项（42 通过、2 skipped）。

## [0.3.0] - 2026-12-27

主题：**Relay Air 原生桌面 UI + Wintun 系统 VPN + 服务器权威规则/配置**。

### Added

- **Relay Air 原生桌面界面**：浅色/暗色双主题，由本机 Java Swing/Java2D 绘制，包含连接、分流规则、节点配置、通道、活动、偏好与首次启用页面；删除对 Edge/WebView/本地 Web 服务的依赖。
- **Wintun 系统 VPN（Windows）**：智能模式（规则命中走服务器、其余本机直连）与全局模式（公网 TCP 全部经服务器）；随包提供 Wintun 0.14.1 与 sing-box 1.14.11 数据面，自研 Java 控制面/本地代理/测速/UI。
- **服务器权威规则与配置**：新增控制 API（`TYPE_API_REQUEST=10 / API_RESPONSE=11 / API_EVENT=12 / OPEN_GLOBAL=13`），支持 `hello/ping`、`rules.list/add/remove`、`config.get`、`channels.list`；规则原子持久化、版本递增、`rules.changed` 广播；旧 `RULE_SYNC` 路径保留兼容。
- **延迟与速率显示**：顶栏和连接页实时显示延迟（ms）与上/下行速率；低于 1 MB/s 显示 KB/s，达到 1 MB/s 显示 MB/s。
- **首次启用与手动配置**：原生 `JFileChooser` 导入 `client-bootstrap.json`，或手动填写服务器地址、端口、证书 SHA-256 指纹与令牌。
- **Linux 服务端发行**：新增 server-only `ShadowRelay-Server-Linux-x64-0.3.0.tar.gz`（Temurin JRE 25），Linux 服务端与 Windows 服务端共用同一 `shadowrelay-server.jar`，已包含控制 API、服务器权威规则/配置与 `OPEN_GLOBAL`。
- **文档**：`structure/` 扩充至 47 篇逐文件/模块中文说明与总览索引，新增原生 UI、Android 客户端、Linux 打包文档及 Android 客户端结构说明。
- **视觉回归测试**：`RelayAirPreviewTest` 离屏渲染 10 张原生页面截图（1220×800）。
- 原生界面 10 张截图、`CHANGELOG.md`、`docs/releases/v0.3.0.md` 发布说明。

### Changed

- **Windows 客户端 UI 紧凑化与可读性**：默认内容区从 1440×900 收紧为 **1220×800**（最小 1120×780），自动适配可用桌面；字体按可读性补偿放大（小字至少 11 CSS px、等宽至少 10.5 CSS px），页面超出视口时竖向滚动；流程图、测速卡片、规则列表、配置与偏好页同步适配。
- **规则/配置存储**：规则与网络配置只保存在服务器；客户端 `client.json` 仅保留连接信息，令牌写入独立 `secrets/client.token`，不再读取或生成本地 `rules.json`。
- **Linux 发行**：从“客户端 + 服务端”改为 **server-only**；已弃用的 Linux 终端客户端不再分发。Linux 说明更新为控制 API、服务器权威规则、systemd 与 bootstrap 流程。
- **文档与配置同步**：根 README、Windows/Linux 包内 README、第三方声明、结构文档同步移除 Edge/Web UI 描述；Windows 启动器仍为 `ShadowRelay.cmd`（UAC）。

### Fixed

- 修复 **FakeIP 导致本机直连失败**：`LocalProxyServer` 直连分支与 `TlsSupport` 服务器主机解析改用独立 `DirectDnsResolver`（公共 DNS，绕过被 Wintun 劫持的系统解析器）；修复 DNS 响应头字段数错误导致的解析超时。
- 修复 **Wintun 同名网卡残留**：每次启动使用唯一网卡名 `ShadowRelayVpn<后缀>`，规避 `open interface take too much time`。
- 修复 **Java 进程 DNS 查询被 TUN 劫持**：Java 进程直连规则放在 DNS 劫持之前，避免客户端/服务端同机测试时解析出 FakeIP；额外旁路进程仍保留在劫持之后。
- 修复 **sing-box 日志冲突**：`log.output` 与 stdout 重定向不再指向同一文件，日志分别落到 `runtime/wintun-engine.log` / `.out`。
- 修复 **本地端口 17890 被占用**：客户端自动回退到随机空闲回环端口，不写回 `client.json`。
- 修复 `RelayController` 连接失败后的控制连接泄漏；`--restore-proxy` 在 GUI 分支前处理旧系统代理清理。
- 修复服务端 `rules.add/remove` 失败回滚与幂等语义（无变化不递增版本、不广播）；`OPEN_GLOBAL` 保留公网/SSRF 校验。
- 修复 Windows 原生窗口在 1600×900 桌面上超出屏幕的问题（按 `getMaximumWindowBounds()` 自动收缩）。

### Removed

- 删除 Windows 客户端的 `RelayEdgeLauncher`、`RelayWebServer`、`src/main/resources/.../client/web/`（HTML/CSS/JS）；不再需要 Microsoft Edge、WebView2 或本地 `127.0.0.1` UI 服务。
- 删除 `structure/client-web/`、`structure/client/RelayWebServer.md`、`structure/client/RelayEdgeLauncher.md` 等已无源码对应的文档。
- Linux 终端客户端从 Linux 发行包中移除（源码保留但已弃用，不迁移新 UI/控制 API）。
- 客户端本地 `rules.json` 规则文件路径、规则导入/导出入口不再作为当前 Windows 客户端路径（旧测试/兼容代码保留在源码中）。

### Tests & Verification

- Maven：core 14、server 16、client 9（1 skipped，含原生 UI 视觉回归）、platform-windows 1 skipped；合计 40 项，38 通过、2 skipped。
- 受控 Wintun 联调（同一 `RelayController` 逻辑）：智能模式 `example.com` / `www.iana.org` 走服务器 200、`example.org` 本机直连 200；全局模式 `example.org` 200（tunneled 2 / direct 0）；规则热更新；延迟约 7 ms；断开后默认路由恢复。
- 打包后的 `ShadowRelay.exe` 实际打开原生窗口（客户区 1222×832，无 Edge/Web 服务），全部内容一屏可见。
- Android：`gradlew assembleDebug assembleRelease` 构建成功（源码未改，APK 与 0.2.1 相同）；未做真机验收。
- Linux：server-only tar 由 JRE 25 + `shadowrelay-server.jar` 生成；在 Windows 上未做 Linux 实机运行验证。

### Known Limitations

- Wintun 数据面使用独立 GPLv3 可执行文件 sing-box 1.14.11，不是从零实现的 TCP/IP 栈；控制面、协议、规则、原生 UI、本地代理与测速为自研。
- UDP 不转发：智能模式拒绝 QUIC 443（强制回落 TCP）、其他 UDP 直连；全局模式阻断除 DNS 外的 UDP；IPv6 禁用、AAAA 拒绝并回落 IPv4。
- 原生 UI 尚无完整键盘导航/焦点环与 UI 自动化；仅离屏渲染与真实窗口启动验证。
- 旧 Swing 界面、旧浏览器代理/PAC、旧 `--menu` 终端路径仍在源码中，仅作兼容/旧测试；Windows 默认入口不使用。
- Android 仍为旧 `RULE_SYNC` + 本地 `rules.json` 客户端，未迁移控制 API；未做真机验收。
- Linux 客户端已弃用且不再分发；Linux 包未在 Linux 实机验证。

## 历史版本

- [0.2.3](docs/releases/v0.2.3.md) — Linux 启动脚本 CRLF 修复
- [0.2.2](docs/releases/v0.2.2.md) — 独立规则文件导入/导出等
- [0.2.1](docs/releases/v0.2.1.md) — Android 首次发布
