# ShadowRelay 架构设计（v0.1.0）

> **历史文档（0.2.x 浏览器代理架构）**：Windows 0.3.0 已改为 Wintun 系统 VPN + Relay Air UI，
> 规则/配置以服务器为唯一真源并新增控制 API、OPEN_GLOBAL。新的逐文件说明与架构总览见
> [`structure/README.md`](../structure/README.md)；本文保留用于理解旧 PAC/Swing/规则文件路径。

## 1. 目标与范围

已实现：

* Windows 图形客户端：Edge 通过按域名分流的 PAC 使用本地代理，再走 TLS 1.3 隧道到自己的香港服务器。
* Linux 服务端：终端编号菜单，负责 TLS 入口、认证、域名/IPv4 CIDR/端口白名单、DNS、SSRF 防护、上游连接。
* Linux 客户端终端菜单：与 Windows 共用 `ClientApp` 与核心逻辑。
* **RULE_SYNC 热同步**：客户端把完整期望白名单发给服务端；服务端验证令牌后整表替换内存策略并原子持久化到 `server.json`，失败回滚。启动时与连接中增删域名/端口时都会触发，无需重启服务端。
* **视觉与交互**：四套主题（霓虹玻璃 / 晴空霜光 / 绯月典藏 / 紫罗兰星轨）、启动描边动画、页面过渡、页面活动进度条、自动隐藏侧栏、响应式窗口（最小约 440×500）；侧栏与概览使用项目作者提供的龙娘与 Claude 大小姐素材。
* 配置持久化、令牌分离、系统代理自动设置/恢复（时间戳 PAC URL 防缓存、清理异常残留）、日志、测试与发行包。

实验性（未启用/未完成验收）：Windows WinDivert 透明 IP 引擎、IPv4 隧道 `OPEN` 与 IP/CIDR 白名单已有实现代码与协议字段，但当前 UI 未暴露、发行包未启用，不应视为可用功能；Linux 透明模式未实现。浏览器代理模式是当前唯一支持的使用路径。

## 2. 组件

```text
Microsoft Edge（Windows）
  │  系统 PAC：命中规则域名 → HTTP CONNECT 127.0.0.1:17890
  ▼
shadowrelay-client
  ├─ ShadowRelayFrame (Swing + FlatLaf：四主题/动画/看板娘/设置) 或 ClientTerminal（Linux 编号菜单）
  ├─ ClientApp  配置/令牌/生命周期/节点探活/PAC 安装与恢复
  ├─ LocalProxyServer  回环 HTTP 代理、/proxy.pac、CONNECT/普通 HTTP
  ├─ TunnelClient  TLS 1.3 指纹固定 + 令牌 + OPEN/PING/RULE_SYNC
  ├─ FrameRelay    DATA/FIN/RST 与本地 Socket 的双向中继
  └─ WindowsSystemProxy / LinuxSystemProxy（平台 SPI）
            │  TLS 1.3：每本地连接 1 条独立连接
            ▼
shadowrelay-server（香港 Linux）
  ├─ ServerConsole / ServerSetup  初始化、证书、令牌、bootstrap、允许域名
  ├─ RelayServer  TLS 监听、认证、域名后缀/IPv4 CIDR/端口白名单、并发/超时、热同步落盘
  ├─ PublicUpstreamConnector  服务端 DNS 解析、全地址公网校验、上游连接
  └─ FrameRelay    帧 ↔ 上游 TCP
            ▼
目标网站（如 www.pixiv.net，HTTPS 端到端加密）
```

共享模块：

* `shadowrelay-protocol`：协议常量、帧读写边界、OPEN/OPEN_RESULT/PING/PONG 与 RULE_SYNC/RULE_SYNC_RESULT 编解码。
* `shadowrelay-core`：配置模型和持久化、日志、证书/TLS、TunnelClient、RelayServer、Proxy、PAC。
* `shadowrelay-platform-api`：系统代理和未来透明拦截接口。

## 3. 一次 HTTPS 请求流程

1. 启动时客户端先探活：TLS 握手（校验证书指纹）+ `PING`（令牌）→ `PONG`；随后发送 `RULE_SYNC` 把完整白名单热同步到服务端；成功后才启动本地代理并安装 PAC。
2. Edge 请求 `www.pixiv.net`，PAC 计算命中 `pixiv.net` → 返回 `PROXY 127.0.0.1:17890`。
3. 浏览器向本地代理发送 `CONNECT www.pixiv.net:443`，此时不需要本机解析目标 DNS。
4. 客户端用一条新 TLS 连接向香港服务器发送 `OPEN(connId, port, DOMAIN, host, token)`（实验性透明模式使用 `addressType=IPv4` 与 IP/CIDR 白名单，当前不启用）。
5. 服务端：验证令牌 → 规范化目标 → 检查域名后缀或 IPv4 CIDR + 端口白名单 → 在线程超时内 DNS 解析（IP 字面量直接校验公网）→
   要求所有解析结果为公网单播 → 连接上游 → 返回 `OPEN_RESULT(OK)`。
6. 客户端回浏览器 `200 Connection Established`；两端在本地 Socket（或上游 Socket）与 TLS 帧之间中继。
   HTTPS 的 TLS 由浏览器与 pixiv 端到端握手，ShadowRelay 只是透明字节通道；不安装根证书、不替换证书、不解密。
7. 关闭：一侧 EOF → DATA 发完后发 FIN → 对端 `shutdownOutput()` 半关闭；双方完成后关闭。异常发 RST 并回收。

## 4. 关键设计决策

* **浏览器代理优先**：域名、CDN、QUIC 更适合在 HTTP 代理层解决；无需内核驱动/管理员权限，跨平台稳定。
* **每连接独立 TLS**：避免自定义多路复用的状态、队头阻塞和跨流影响；首版更可靠。
* **Pinning + 令牌**：自签 EC P-256 证书，客户端固定 SHA-256 指纹；TLS 内发送随机令牌；服务端存摘要。
* **不做 MITM**：维持目标网站 HTTPS 的端到端认证，避免证书风险和隐私暴露。
* **白名单两端执行**：本地代理只放行客户端规则；服务端再强制允许域名后缀和端口，不信任客户端。
* **SSRF 防护**：域名必须在服务器端解析，所有解析地址必须为公网单播；拒绝回环、私网、链路本地、
  组播、CGNAT、文档/基准测试段、IPv6 ULA/链路本地/文档等；解析与连接共享超时预算。
* **Java 25 LTS 字节码基线**：用 JDK 27 编译（`--release 25`），服务端用 Temurin JRE 25；虚拟线程让每个连接
  的阻塞式 TLS/Socket 代码简单直白，省去 Netty/响应式复杂度。
* **平台隔离**：核心不依赖 Win32/WinDivert；平台模块只实现 `SystemProxyController`；Linux 服务端纯 Java。
* **配置安全**：原始令牌只保存在独立文件（`client.token` / `client-token.txt`），配置 JSON 不含令牌；
  手工编辑严格校验；写入先 fsync 临时文件、保留 `.bak`、原子替换。

## 5. 并发、超时与清理

| 项 | 默认 | 说明 |
|---|---|---|
| 客户端连接/探活超时 | 10 s | config `timeouts.connectMs` |
| 服务端上游连接超时 | 10 s | DNS 解析 + 连接共享预算 |
| 空闲超时 | 300 s | 两端 Socket 读超时；可配 |
| 服务端握手超时 | 10 s | TLS 握手与首帧 |
| 客户端并发 | 256 | LocalProxyServer 统计/限制字段；服务端独立限制 1024 |
| 最大帧负载 | 32 KiB | 范围 1–64 KiB 以内可配，u16 长度 |

每个本地连接由虚拟线程处理；`LocalProxyServer` 记录 active/total/成功/失败/上行/下行统计供 UI 展示。
`RelayServer` 用 Semaphore 限制最大并发，超限直接关闭新连接并记录警告；活跃 Socket 集合用于关闭时统一清理。
动态连接状态仅在内存。`connId` 随机 64 位非零，在日志中用于关联同一连接；回程不会靠源端口猜连接。

## 6. 本地代理细节

* 绑定 `127.0.0.1:17890`（可配置）；拒绝从非回环代码路径发起的请求规则。
* 请求头最多 32 KiB；读取超时 15 s；只接受标准 HTTP 代理请求行。
* CONNECT：仅允许域名:端口（当前不支持 IP 字面量/IPv6 字面量）；未命中客户端规则立即 403，不创建隧道。
* 普通 HTTP：仅支持 `http://` 绝对 URI，转发为 origin-form，去除 Proxy-Connection/Proxy-Authorization，
  强制 `Connection: close`；把重建后的请求头作为 DATA 帧发给服务端；之后双向中继。
* `/proxy.pac`（忽略查询参数）由同一本地回环端口提供（GET/HEAD），`application/x-ns-proxy-autoconfig`，禁止缓存。`LocalProxyServer.updateRules` 以 volatile 规则集与 PAC 文本热更新，已有连接不中断。
  PAC 仅使用 ES5 基础语法，不依赖 dnsDomainIs 等扩展函数；规则后缀同时匹配根域和子域。

## 7. Windows 系统代理适配器

* 仅修改当前用户 `HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings\AutoConfigURL`。
* 每次连接写入 `http://127.0.0.1:<port>/proxy.pac?v=<timestamp>` 的新 PAC URL（本地代理忽略 query），避免 Edge/Chromium 缓存旧的失败 PAC 或旧规则导致“显示已连接但请求不到本地代理”。
* 应用前将原值/不存在状态保存到 `proxy-state.properties`；异常退出残留的旧状态（含本程序曾写入的无快照失效 PAC）会被识别并清理，不再把失效 URL 当作“用户原设置”写回。
* 恢复时只有当前值仍等于本应用写入的 PAC 时才恢复或删除；否则不覆盖外部新值并删除快照。
* 通过 JDK FFM 显式加载 `wininet.dll` 的 `InternetSetOptionW`，调用 `INTERNET_OPTION_SETTINGS_CHANGED(39)` 与
  `INTERNET_OPTION_REFRESH(37)` 通知系统刷新；启动脚本/exe 带 `--enable-native-access=ALL-UNNAMED`。
* `ClientApp.open` 在取得单实例文件锁后清理上次异常退出残留；关闭时 `restore()`；UI 退出线程与 shutdown hook 均幂等。

## 8. Linux 适配预留

* 核心/协议/服务端无平台专属类；`platform-api` 的 `SystemProxyController` 与 `TransparentRedirector` 是边界。
* `platform-linux` 的终端适配器不会擅自改桌面设置，输出 PAC 和本地 HTTP 代理地址。
* Windows 实验性子系统（`WinDivertNative`/`WindowsTransparentProxy`）尝试按 IP/CIDR 过滤器抓取 TCP、NAT 改写并回注，但端到端投递尚未验收，UI 未暴露、发行包未启用；这部分不属于当前支持范围。
* Linux 透明模式尚未实现；如未来实现，可用 nftables `redirect`/TPROXY + `SO_ORIGINAL_DST`，复用 IPv4 `OPEN`/CIDR 白名单。

## 9. 已知边界

* 仅浏览器代理模式；`AppPaths`/UI 面向 Windows 与 Linux 终端。
* 一条隧道对应一个本地连接，没有多路复用、TLS session 复用、UDP/QUIC、HTTP/2 代理。
* 无 mTLS；仅证书指纹固定 + 随机令牌，适合个人自用。
* 安全能力不包含抗审查混淆、流量伪装、限速；仅 TLS 1.3 + 固定身份。
* 第三方网站可用性受目标站点策略影响；例如 pixiv 对 VPS/数据中心 IP 的风控不由此项目控制。
* 默认域名清单覆盖 Pixiv、YouTube、Google/Gmail、Spotify、TikTok、Yandex、Pornhub、Instagram/Facebook、X、Telegram、Discord 及所需 CDN；域名规则为后缀匹配，具体站点内容/地区/登录可用性仍受第三方限制，Discord 等 WebRTC/UDP 语音不保证经 HTTP 代理可用。
* 四套主题共享同一 Swing 布局骨架，主要差异为配色、背景、玻璃质感与强调色，并非完全独立界面。
