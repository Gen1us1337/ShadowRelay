# ShadowRelay

**轻量、端到端加密的个人分流代理。**  
Windows 客户端（0.3.0：Relay Air 新 UI + Wintun 系统 VPN）+ Android 客户端（方案 A，Android 10+）+ Linux 服务端。

> **0.3.0 起，Windows 客户端进入 Wintun 系统 VPN 架构：**
> - 新入口为 Relay Air **原生桌面界面**（Swing/Java2D，浅色/暗色，无 Edge/WebView 依赖）+ Wintun 虚拟网卡，智能模式「规则命中走服务器、其余直连」，全局模式「TCP 全部经服务器」；
> - **规则与配置以服务器为唯一真源**：客户端只负责添加/移除规则，服务器保存成功后热更新并广播给所有控制会话；客户端不再使用本地 `rules.json`，也没有本地规则导入/导出；
> - 延迟、上下行速率（低速 KB/s、高速 MB/s）、双主题与首次启用引导已实现在新界面；
> - **智能模式直连白名单**：DSH / DeepSeek 与 DSH 配置中含 `/v1` 路径的模型 API 域名（如 `4sapi.ai`、`ai.rainyun.com`）自动直连，优先于服务器规则；全局模式不受影响，避免开启 VPN 后 DSH 模型请求被误路由而重试。
> - 用户态数据面使用随包分发的 sing-box 1.14.11（Wintun + FakeIP + HTTP 出站），控制面、协议、规则与 UI 为自研；UDP/IPv6 的边界见下文与 `packaging/windows/README-Windows.txt`。
> - **逐文件详细说明、调用关系与实现方法见 [`structure/README.md`](structure/README.md)。**
>
> 本文件下半部分仍保留 0.2.x 浏览器代理（PAC）、旧 Swing 界面、旧规则文件的历史说明，仅用于理解兼容代码与迁移来源；**新架构以 `structure/README.md` 与 `packaging/windows/README-Windows.txt` 为准**。

> 仅用于转发你有权访问的流量，请遵守所在地法律及目标网站服务条款。  
> 本项目采用 **PolyForm Noncommercial License 1.0.0**：允许个人非商业使用、修改和再发布，**禁止售卖或用于商业获利**。

![ShadowRelay 概览界面（霓虹玻璃主题）](docs/images/overview.png)

## 目录

- [它解决什么问题](#它解决什么问题)
- [功能亮点](#功能亮点)
- [工作方式与安全模型](#工作方式与安全模型)
- [快速开始](#快速开始)
- [分流规则与 RULE_SYNC 热同步](#分流规则与-rule_sync-热同步)
- [外观主题](#外观主题)
- [Android 客户端（方案 A）](#android-客户端方案-a)
- [最大并发与调优](#最大并发与调优)
- [常见问题](#常见问题)
- [目录结构](#目录结构)
- [从源码构建与测试](#从源码构建与测试)
- [已知限制与路线](#已知限制与路线)
- [许可证与第三方声明](#许可证与第三方声明)
- [更多文档](#更多文档)

## 它解决什么问题

`pixiv.net`、YouTube 这类站点按域名访问，IP 随 CDN 变化，HTTPS 端到端加密。与其在系统层伪造 IP 包或安装根证书，ShadowRelay 使用更简单可靠的**浏览器代理 + 远端域名白名单**架构：

1. Windows 客户端在 `127.0.0.1:17890` 启动本地 HTTP 代理，并设置 Windows 自动代理 PAC；
2. PAC 只让规则命中的域名走本地代理，其余请求保持直连；
3. 本地代理收到 `CONNECT 域名:端口` 后，通过固定证书指纹的 TLS 1.3 隧道向你的 Linux 服务端发送 `OPEN`；
4. 服务端校验客户端令牌、域名/端口白名单，在服务器端解析 DNS、确认目标为公网地址后再连接目标网站；
5. 数据以 DATA/FIN/RST 帧传输，浏览器到目标的 HTTPS **始终端到端加密**，ShadowRelay 不做 MITM、不装根证书、不改 DNS。

因此客户端**不需要管理员权限**；浏览器流量可以与你电脑上被污染的 DNS 解耦。

## 功能亮点

- **浏览器分流代理**：HTTPS `CONNECT` + 普通 HTTP；只监听回环地址；本地规则强制 + 服务端白名单双重兜底。
- **RULE_SYNC 规则热同步**：连接中在“分流规则”页添加/移除域名或修改端口，客户端把完整期望白名单发送给服务端；服务端校验令牌后**热替换内存白名单并原子写回 `server.json`**，已有连接不受影响、新连接立即生效、保存失败自动回滚；**无需重启客户端或服务端**。
- **默认域名清单**：内置 Pixiv、YouTube、Google 账号/Gmail、Spotify、TikTok、Yandex、Pornhub、Instagram/Facebook、X（Twitter）、Telegram、Discord 及所需 CDN/静态资源域名，可随时在线增删。
- **Windows 图形客户端（Swing + FlatLaf）**：
  - 概览、分流规则、连接设置、运行日志四页；
  - 分流规则独立保存为 `%APPDATA%\ShadowRelay\rules.json`（域名/端口/透明 IP/CIDR，不含令牌），规则页支持**导入规则 JSON / 导出当前规则**，也兼容 Android 导出的规则文件与 `client-bootstrap.json`（只提取规则）；
  - **四套外观主题**：`霓虹玻璃`、`晴空霜光`、`绯月典藏`、`紫罗兰星轨`，设置中一键切换并保存；
  - 启动时连笔字描边动画、页面切换过渡、加载进度条、可收起/自动隐藏侧边栏；
  - 响应式布局，窗口最小可缩到 **440 × 500**，概览页可纵向滚动；
  - 看板娘素材（龙娘 / Claude 大小姐）与应用图标（龙娘头像）。
- **系统代理安全恢复**：断开/退出恢复原 PAC；异常退出残留自动清理；每次连接使用带时间戳的 PAC URL，避免浏览器缓存旧 PAC/失败结果导致“连上但不走代理”。
- **加密与身份校验**：TLS 1.3、自签 EC P-256 证书、客户端固定服务器证书 SHA-256 指纹、随机 256 位令牌；服务端只保存令牌 SHA-256，使用常量时间比较。
- **服务端防护**：域名后缀 + 端口白名单；拒绝私网/回环/链路本地/文档/组播等非公网目标（防 SSRF / DNS 重绑定）；限制握手、帧长、并发与空闲时间；日志只记录连接元数据。
- **Linux 服务端**自带终端控制台：初始化、前台运行、导出 bootstrap、查看/离线维护白名单；可配合 systemd。Linux 客户端提供终端菜单（无桌面 GUI），手动配置 PAC 或本地代理。
- **配置安全**：严格 JSON、临时文件原子写入并保留 `.bak`；客户端令牌与服务端私钥均独立存放，不写入普通配置，不提交到 Git。

## 工作方式与安全模型

```text
浏览器（Edge / Chromium）
   │  PAC 仅把规则域名交给本地代理；其余 DIRECT
   ▼
127.0.0.1:17890 本地 HTTP 代理（仅回环）
   │  TLS 1.3 + 证书指纹固定 + 客户端令牌
   │  OPEN(domain, port) / DATA / FIN / RST / PING / PONG / RULE_SYNC
   ▼
你的 Linux 服务端
   │  校验令牌与白名单 → 在服务器侧解析 DNS → 校验目标为公网地址
   ▼
目标网站（HTTPS 由浏览器到目标端到端加密）
```

- **客户端令牌**：导入 `client-bootstrap.json` 后保存到受保护文件；不会写入 `client.json`，不会出现在日志中。
- **服务端身份**：客户端固定服务器证书 SHA-256 指纹；`client-bootstrap.json` 包含服务器地址、端口、证书指纹、令牌与规则，**请通过 scp 等加密方式传递，不要公开分享或提交到 Git**。
- **不记录载荷**：日志只记录连接目标、字节数、耗时与规则同步元数据。
- **仅个人使用**：没有经过第三方安全审计，不建议作为面向公众的开放代理或商业服务。

## 快速开始

更详细的步骤见 **[docs/USAGE.md](docs/USAGE.md)**，包内说明见 [Windows 说明](packaging/windows/README-Windows.txt) 与 [Linux 说明](packaging/linux/README-Linux.txt)。

### 0. 前置条件

- 一台可访问的 **Linux x86_64 服务器**（用于服务端；香港或其他地区均可，第三方站点可用性取决于当地网络与该站策略）。
- 一台 **Windows 10/11 x64** 电脑用于图形客户端；Linux 客户端仅终端菜单。
- 使用预编译包时无需安装 Java；从源码构建需要 **JDK 25+**（本项目以 JDK 27 编译，目标为 `--release 25`）与 **Maven 3.9+**。

### 1. 获取/构建

**从源码构建：**

```bash
mvn -B -ntp -DskipTests package
# 产物：
# shadowrelay-client/target/shadowrelay-client.jar  （已含所有依赖）
# shadowrelay-server/target/shadowrelay-server.jar
```

也可以运行服务端/客户端 JAR：

```bash
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-server/target/shadowrelay-server.jar
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client/target/shadowrelay-client.jar
```

> `dist/` 已被 `.gitignore` 忽略，不纳入源码仓库。预编译发行包（带运行时、启动脚本/EXE、图标与说明）请查看 GitHub **[Releases](https://github.com/Gen1us1337/ShadowRelay/releases/latest)**，或按 [docs/USAGE.md](docs/USAGE.md) 的“打包”小节自行生成。

### 2. 在 Linux 服务器上初始化并启动

在服务器终端进入目录后运行服务端控制台：

```bash
./shadowrelay-server          # 预编译包；或 java -jar shadowrelay-server.jar
```

选择 `[1]` 初始化：

1. **服务器公网 IP 或域名**：客户端可访问的地址（不要带 `http://` 或端口）；
2. **监听端口**：默认 `8443`；在云安全组/防火墙放行 TCP 入站；
3. **允许访问的域名后缀**：默认已包含大量常用域名，可直接回车采用，也可自行填写逗号分隔列表；
4. **目标端口**：默认 `443,80`。

初始化生成（均在 `data/` 下）：

| 文件 | 用途 |
|---|---|
| `server.json` | 服务端配置（只保存令牌 SHA-256，不保存原始令牌） |
| `server.crt` / `server.key` | 自签 EC P-256 证书与私钥（私钥请保持 600 权限） |
| `client-token.txt` | 原始客户端令牌（需保密） |
| `client-bootstrap.json` | 给 Windows 客户端的导入文件（含令牌，**需保密**） |

然后：

- 选择 `[2]` 在前台启动服务端；或参考 [使用教程](docs/USAGE.md) 配置 systemd（`--run`）。看到“服务端已启动”后保持运行。
- 用 `scp` 安全下载 `data/client-bootstrap.json` 到 Windows 电脑（不要公开上传）。

### 3. Windows 客户端连接

1. 启动 `ShadowRelay.exe`（预编译包）或 `java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client.jar`；
2. **连接设置 → 导入连接配置…**，选择 `client-bootstrap.json`；
3. 回到 **概览**，点击 **启动安全通道**。客户端会验证 TLS 指纹与令牌、把当前白名单热同步到服务端、启动本地代理并设置 Windows PAC；
4. 在 Edge（或使用系统代理的 Chromium 浏览器）中打开目标网站，例如 `https://www.pixiv.net/`；成功后界面显示“已连接”，日志显示“已放行”；
5. 断开或退出时点击“断开连接”即可恢复原系统代理设置；确认退出时会自动恢复。

首次设置后请**彻底关闭并重新打开 Edge**（或至少刷新页面）以确保 PAC 生效。若浏览器仍不走代理，请看[常见问题](#常见问题)。

### 4. 分流规则在线修改（无需重启）

连接状态下打开 **分流规则**：

- 输入域名（如 `fanbox.cc`、`youtube.com`）点击 **添加**；或点击规则右侧 **移除**；
- 在顶部 **允许端口** 填写逗号分隔端口（如 `443,80`）并点击 **应用端口**；
- 客户端先通过新的 TLS 连接发送 `RULE_SYNC` 给服务端；服务端热应用并写回 `server.json`，成功后更新本地配置与 PAC；
- 失败时不会在客户端应用修改，并显示错误。

### 5. 停止服务端

前台模式 `Ctrl+C`；systemd 使用 `sudo systemctl stop shadowrelay`。服务端会关闭监听并清理连接。

## 分流规则与 RULE_SYNC 热同步

### 规则语义

- 域名规则是**后缀匹配**：`pixiv.net` 同时匹配 `pixiv.net` 和 `*.pixiv.net`，不匹配 `evilpixiv.net`；
- 端口白名单为全局共享（默认 `443,80`）；域名与端口需同时允许；
- 默认清单在 `shadowrelay-core/.../ClientConfig.java` 的 `DEFAULT_DOMAINS` 中维护。当前包含：
  - **Pixiv / YouTube**：`pixiv.net`、`pximg.net`、`pixiv.org`、`youtube.com`、`youtube.com.hk`、`youtube.hk`、`youtu.be`、`googlevideo.com`、`ytimg.com`、`ggpht.com`、`gstatic.com`、`googleapis.com`、`googleusercontent.com`
  - **Google 账号 / Gmail**：`google.com`（覆盖 accounts./mail./myaccount. 等子域）、`gmail.com`、`googlemail.com`、`recaptcha.net`
  - **Spotify**：`spotify.com`、`scdn.co`、`spotifycdn.com`、`spotifycdn.net`、`pscdn.co`、`spoti.fi`、`spotify.link`、`spotifycharts.com`、`spotifystatus.com`
  - **TikTok**：`tiktok.com`、`tiktokv.com`、`tiktokv.us`、`tiktokcdn.com`、`tiktokcdn-us.com`、`tiktokcdn-eu.com`、`tiktokrow-cdn.com`、`tiktoklivecdn.com`、`ttwstatic.com`、`byteoversea.com`、`byteimg.com`、`bytedance.com`、`bytedns.net`、`ibytedtos.com`
  - **Yandex**：`yandex.com`、`yandex.ru`、`yandex.net`、`yastatic.net`、`ya.ru`、`yandex.by`、`yandex.kz`、`yandex.com.tr`、`yandexcloud.net`
  - **Pornhub**：`pornhub.com`、`phncdn.com`、`pornhubpremium.com`
  - **Instagram / Facebook**：`instagram.com`、`cdninstagram.com`、`ig.me`、`facebook.com`、`fbcdn.net`、`facebook.net`
  - **X（Twitter）**：`x.com`、`twitter.com`、`twimg.com`、`t.co`、`twttr.com`
  - **Telegram**：`telegram.org`、`telegram.me`、`telegram.dog`、`t.me`、`telegra.ph`、`telesco.pe`、`telegram-cdn.org`、`cdn-telegram.org`
  - **Discord**：`discord.com`、`discord.gg`、`discordapp.com`、`discordapp.net`、`discordcdn.com`、`discord.media`、`discordstatus.com`
- 各站点仍有自己的地区/版权/登录策略；默认域名只解决“走代理”的问题，不保证所有内容或账号功能均可用。

### RULE_SYNC 协议（type=8 / result type=9）

客户端把**完整的期望白名单**（域名列表、IPv4/CIDR 列表、端口列表）放在一个帧中发送；服务端校验后整表替换并持久化，返回 `RULE_SYNC_RESULT`。

- 客户端：启动连接时先同步一次；连接中修改规则再次同步；只有服务端成功后才会写入本地配置与更新 PAC；
- 服务端：令牌校验（失败 `AUTH_FAILED`）→ 规则规范化 ← 数量/长度限制 → 在锁内替换内存策略 → 原子写入 `server.json` → 失败回滚旧规则并返回错误；
- 已有连接继续使用旧建立时的目标；**新连接**立即按新白名单匹配；
- 服务端须为支持 `RULE_SYNC` 的新版（旧版会拒绝未知帧类型）。

详细帧格式见 [docs/protocol.md](docs/protocol.md)。

## 外观主题

Windows 客户端 **连接设置 → 外观主题** 提供四套预设：

| 名称 | 风格 |
|---|---|
| `01 霓虹玻璃 · iQOO 控制台` | 深空蓝黑、电光青、玻璃与光斑 |
| `02 晴空霜光 · Apple 亮色` | 霜白浅蓝、柔和留白、清透毛玻璃 |
| `03 绯月典藏 · 动漫杂志` | 象牙暖纸、酒红封面、衬线标题气质 |
| `04 紫罗兰星轨 · 极光玻璃` | 暮紫星云、粉蓝极光、双看板娘同框 |

![霓虹玻璃](docs/images/theme-neon.png)
![晴空霜光](docs/images/theme-frost.png)
![绯月典藏](docs/images/theme-noir.png)
![紫罗兰星轨](docs/images/theme-lilac.png)

- 点击即生效并保存到 `%APPDATA%\ShadowRelay\ui-preferences.json`（或 Linux 配置目录的 `ui-preferences.json`）；
- 切换只重建界面，**不会断开连接、清空规则或停止本地代理**；
- 应用图标与侧栏/概览插画使用项目作者提供的龙娘与 Claude 大小姐原图，应用 `.ico` 为龙娘头像。

> 注意：Swing 界面使用同一布局骨架，四套主题主要改变配色、背景、玻璃质感与强调色，并非四套完全独立的重排版。

## Android 客户端（方案 A）

**最低 Android 10（API 29）**，目标 SDK 35，无需 root，**服务器保持现有版本不变**。Android 没有桌面式全局 PAC；客户端使用 `VpnService.Builder.setHttpProxy` 把 `127.0.0.1:17890` 宣告为 VPN 网络的系统 HTTP 代理：

- 遵守系统代理的浏览器（Chrome/Edge/系统 WebView 系等）把 HTTP/HTTPS 请求交给本机代理；
- **规则内域名** → 经 TLS 1.3 + 证书指纹固定 + 令牌的现有 ShadowRelay 协议隧道到你的服务器；**规则外域名** → 手机本地直连，不经过服务器；
- 连接中增删域名/端口同样走 `RULE_SYNC` 热同步，失败不改本机规则；导入仍使用服务端生成的 `client-bootstrap.json`；
- **分流规则独立配置**：域名/端口单独保存为 `rules.json`（不含令牌），在“分流规则”页支持**导入规则 JSON / 导出当前规则**，也支持从 `client-bootstrap.json` 只提取规则；连接中导入会先 `RULE_SYNC` 成功再应用。
- 已移植**四套主题**、龙娘/Claude 看板娘、龙娘应用图标、启动连笔字/进度条、页面过渡、侧栏抽屉、加载动画，并做手机比例/横竖屏适配；
- 原生层为 Android Java 客户端（不直接运行 Windows JAR）：TLS 指纹固定、`OPEN/DATA/FIN/RST/PING/PONG/RULE_SYNC` 与现有服务端逐字段核对一致；UI 用本地 WebView 资源，无远程依赖。

![Android 霓虹玻璃主题](docs/images/android-neon.png)

> **限制**：`setHttpProxy` 只是系统“推荐代理”，部分浏览器/App 可能忽略；不处理 UDP/QUIC/WebRTC；VPN 开启时，不遵守系统代理的 App 可能无法联网（方案 A 的预期限制，断开 VPN 即恢复）。Android 8.0–9 没有该 API，已按你的确认把最低要求提高到 Android 10。当前提供 debug/自签名 Release 侧载测试 APK，**尚未在实体 Android 手机上完成端到端验收**；真机测试清单、安装步骤、构建方法、排障与已知限制详见 **[Android 客户端文档](android/README.md)**。

## 最大并发与调优

- `limits.maxConnections`：**同一时间允许的活跃隧道连接数**（每一条本地浏览器连接对应一条 TLS 隧道），由服务端 `Semaphore` 限制，默认 **1024**；并发满时会拒绝新连接并在日志中警告“并发连接已达上限”。它不是网速，也不是域名数量。
- 个人浏览一般 1024 足够；若多设备/多标签/下载并发很大，可调高：
  1. 编辑服务端 `data/server.json` 的 `limits.maxConnections`（允许范围 **1–20000**，例如 `4096`）；
  2. **重启一次服务端进程**使该字段生效（该字段不在 RULE_SYNC 内热同步）；
  3. 客户端 `client.json` 的 `limits.maxConnections` 默认 `256`，允许范围 **1–10000**，可按需调整。
- 其他相关配置：`timeouts.connectMs`（默认 10000）、`timeouts.idleMs`（默认 300000）、`limits.frameBytes`（默认 32768）。

## 常见问题

### 显示“已连接”，但浏览器完全没用代理 / 打不开 pixiv 或 YouTube
按顺序排查：

1. 看客户端日志 `%APPDATA%\ShadowRelay\logs\client.log`：如果浏览器访问期间**没有任何**“已放行/已拒绝”记录，说明请求没到本地代理。先**彻底退出所有 Edge 窗口再重新打开**；
2. 确认“连接设置”里“自动设置 Windows 系统代理（PAC 分流）”保持勾选；注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings\AutoConfigURL` 应指向 `http://127.0.0.1:17890/proxy.pac?v=...`；
3. 新版使用带时间戳的 PAC URL 并清理旧版失效残留；如果仍不行，可执行 `ShadowRelay.exe --restore-proxy` 清理残留后重连；
4. 若你安装了其它全局代理/VPN/代理扩展，它们可能覆盖系统代理，请逐一停用排查。

### 某个网站/视频打不开，但其它规则域名正常
- 打开 **运行日志** 或 `client.log`，搜索“已拒绝不在规则内的连接：域名:端口”——把该域名加入“分流规则”即可（连接中自动热同步）。
- **YouTube 单个视频黑屏**：若页面与图片能开但视频无法播放，先试一个已知可播放视频；某些视频在当前出口地区不可用/被删除/设为私享时，YouTube 页面会返回 `playabilityStatus=ERROR`，并非缺少域名。
- 登录/验证码/支付环节可能调用额外域名（如 Google 登录会访问 `accounts.google.com`，Discord 登录可能使用 `hcaptcha.com`）。日志里出现拒绝记录时按提示添加对应域名。
- **Spotify Web** 需要浏览器 DRM（Widevine，Edge/Chrome 支持）；**TikTok、Yandex、Pornhub 等** 可能对服务器出口 IP 或地区有限制，不是代理协议本身的问题。

### Discord 语音/屏幕共享
Discord 的文字、登录、图片正常，但 WebRTC 语音可能使用 UDP；本项目的 HTTP/PAC 代理不代理 UDP，语音/屏幕共享可能无法使用或自动降级。这是当前浏览器代理模式的已知限制。

### 原生客户端（Telegram Desktop 等）不生效
本代理通过浏览器 PAC/HTTP 代理工作；不会自动接管 Telegram Desktop、Spotify Desktop 等独立应用，也不会自动配置 Linux 桌面代理。

### 服务端“并发连接已达上限”
参考[最大并发与调优](#最大并发与调优)提高 `limits.maxConnections` 并重启服务端。

## 目录结构

```text
ShadowRelay/
├─ pom.xml                               Maven 多模块父子工程（Java release 25）
├─ shadowrelay-protocol/                 协议 v1：帧 IO、控制负载（含 RULE_SYNC）、状态码
├─ shadowrelay-core/                     配置、TLS、隧道客户端/中继、RelayServer、本地代理、PAC 脚本
├─ shadowrelay-client/                   Windows Swing GUI、终端客户端、主题与看板娘资源
├─ android/                               Android 10+ 客户端（Gradle；原生 VPN/代理核心 + 本地 WebView 界面）
├─ shadowrelay-server/                   ServerSetup / ServerConsole / Main（Linux 终端服务端）
├─ shadowrelay-platform-api/             系统代理与透明重定向 SPI
├─ shadowrelay-platform-windows/         Windows 系统代理、实验性 WinDivert 透明引擎（未启用）
├─ shadowrelay-platform-linux/           Linux 代理适配
├─ packaging/windows/, packaging/linux/  发布包 README、图标、启动脚本、第三方声明
├─ scripts/package-linux.py              Linux 发行 tar.gz 打包脚本
├─ docs/                                 架构、协议、ADR、使用教程
└─ README.md, LICENSE
```

> Windows 客户端源码中的 `WinDivertNative` / `WindowsTransparentProxy` 属于**实验性 WIP**，当前 UI 未暴露入口、发布包未启用，不保证可用；相关测试默认跳过。日常使用请只依赖浏览器代理模式。

## 从源码构建与测试

环境：**JDK 25+**（本项目在 JDK 27 上以 `--release 25` 编译）、**Maven 3.9+**。

```bash
mvn -B -ntp -DskipTests package     # 生成两个 shaded JAR
mvn -B -ntp test                    # 单元/集成测试（部分平台测试默认跳过）
```

- 主要测试：`CoreBasicsTest`、`ProxyIntegrationTest`、`RuleSyncIntegrationTest`（RULE_SYNC 热同步/IPv4 目标/非法 CIDR 回滚）、`ClientAppFlowTest`（连接中热加规则与 PAC 更新）。
- Windows 系统代理真实注册表测试（会短暂修改当前用户系统代理并恢复）：

```powershell
$env:SHADOWRELAY_WINPROXY_TEST = 'true'
mvn -B -ntp -pl :shadowrelay-platform-windows -am test '-Dtest=WindowsSystemProxyTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

- 透明 IP（WinDivert）实验测试默认跳过，需管理员权限并显式设置 `SHADOWRELAY_TRANSPARENT_TEST=true` 与 `SHADOWRELAY_WINDIVERT_DIR`；**当前实验实现未完成端到端验收，不建议运行/依赖**。
- 测试不保证覆盖所有环境；在真机/真服务器部署前请自行验证。

### Android 客户端构建

需要 **JDK 17**、**Android SDK Platform 35**、**Build-Tools 35.0.0**；Gradle 8.9 Wrapper 已随工程提交（下载源默认腾讯云镜像并带 SHA-256 校验，可改回 `services.gradle.org`）：

```bash
cd android
./gradlew assembleDebug      # Windows: gradlew.bat assembleDebug
./gradlew assembleRelease    # 自签名测试版（使用 debug key）
```

输出：`android/app/build/outputs/apk/debug/app-debug.apk`、`android/app/build/outputs/apk/release/app-release.apk`。详细安装、首次使用、真机测试清单和限制见 [android/README.md](android/README.md)。

### 发布包（自行构建，可选）

- **全部 Maven 模块（客户端 + 服务端）**：`mvn -B -ntp -f pom.xml test`，发布前再执行 `mvn -B -ntp -f pom.xml -DskipTests package`。
- **Windows x64（原生 Relay Air UI + Wintun）**：`jpackage --type app-image --name ShadowRelay --input <仅含 shadowrelay-client.jar 的目录> --main-jar shadowrelay-client.jar --main-class org.shadowrelay.client.Main --app-version 0.3.0 --icon packaging/windows/ShadowRelay.ico --add-modules java.se,jdk.unsupported,jdk.zipfs`，`--java-options --enable-native-access=ALL-UNNAMED`、`-Dfile.encoding=UTF-8`；把 `packaging/windows/engine/` 复制到 `app/engine/`，把 `ShadowRelay.cmd`、`README-Windows.txt`、`THIRD-PARTY-NOTICES.txt` 放到顶层，压缩为 `ShadowRelay-Windows-x64-0.3.0-wintun.zip`。
- **Linux x86_64 服务端（server-only）**：`python scripts/package-linux.py --jre .tools/linux-jre25/jdk-25.0.5.1+2-jre --out dist/ShadowRelay-Server-Linux-x64-0.3.0.tar.gz`。使用 JRE 25；Linux 终端客户端已弃用、不再分发。
- **Android 10+**：`cd android && gradlew.bat assembleDebug assembleRelease`（JDK 17 + Android SDK 35）；产物复制为 `ShadowRelay-0.2.1-android-debug.apk` / `ShadowRelay-0.2.1-android-release-selfsigned.apk`。
- **发布**：以上四个资产 + `SHA256SUMS.txt` 上传到 GitHub Release。仓库目前无自动发布脚本；`dist/` 被忽略，需运行上述命令生成。
- `packaging/windows/icons/` 与 `packaging/linux/ShadowRelay.png` 为龙娘头像图标；`.ico` 由 `IconExport` 生成。

## 已知限制与路线

- **Windows 0.3.0 为 Wintun 系统 VPN**：数据面使用随包分发的 sing-box 1.14.11（GPLv3）子进程；控制面、协议、规则、本地代理、测速与原生 Swing/Java2D UI 为自研，不是从零实现的 TCP/IP 协议栈。
- **UDP / IPv6 边界**：服务器隧道只承载 TCP；智能模式拒绝 QUIC 443（强制回落 TCP）、其他 UDP 直连；全局模式阻断除 DNS 外的 UDP；IPv6 禁用、AAAA 拒绝并回落 IPv4。UDP 游戏/VoIP 不支持。
- **Linux 客户端已弃用**，Linux 发行只含服务端；旧 Swing/终端/浏览器代理/PAC/`rules.json` 代码仍在源码中供旧路径与旧测试使用，不属于新 Windows 默认入口（`--menu` 为旧终端兼容路径）。
- **Android** 仍是旧 `RULE_SYNC` + 本地 `rules.json` 实现（兼容现有服务端）；本次只编译/打包，未迁移到控制 API，也未做实体机验收。Android 方案 A 依赖系统 HTTP 代理，不处理 UDP/QUIC/WebRTC。
- **原生 UI** 只有浅/暗两主题、Linux/Windows 字体按系统；无完整键盘导航/焦点环与 UI 自动化；窗口缩放或主题切换会重建页面，未提交输入会丢失。
- 无 TLS 会话复用/多路复用；高并发/高延迟场景可能有性能开销；管理界面中的通道仅展示控制会话，应用级通道尚未开放。
- 无第三方安全审计；自签证书指纹固定 + 随机令牌适合个人自用，不建议开放给公众或用于商业服务。
- 各目标站点可能按地区、IP 类型（机房/数据中心）与版权策略限制访问；本项目不保证任何特定网站或内容的可用性。
- 发布包目前不随仓库提交（`dist/` 被忽略）；请从 Releases 获取已构建包（若存在）或按文档构建。
- **当前发布**：[v0.3.0](https://github.com/Gen1us1337/ShadowRelay/releases/tag/v0.3.0) — Relay Air 原生 UI + Wintun 系统 VPN + 服务器权威规则/配置；Linux 服务端 server-only；Android APK 与 v0.2.1 相同。发布说明见 [docs/releases/v0.3.0.md](docs/releases/v0.3.0.md)，更新日志见 [CHANGELOG.md](CHANGELOG.md)。

## 许可证与第三方声明

本项目源代码与文档采用 **[PolyForm Noncommercial License 1.0.0](LICENSE)**：

- ✅ 允许个人非商业使用、修改、再发布（需保留许可证与版权声明）；
- ❌ **禁止售卖、收费分发、或用于商业获利/商业产品**；
- 详细定义与例外以完整 [LICENSE](LICENSE) 文本为准。

第三方组件许可见 [packaging/windows/THIRD-PARTY-NOTICES.txt](packaging/windows/THIRD-PARTY-NOTICES.txt)（Windows 包）和 [packaging/linux/THIRD-PARTY-NOTICES.txt](packaging/linux/THIRD-PARTY-NOTICES.txt)（Linux 包），主要包括 FlatLaf（Apache-2.0）、Jackson（Apache-2.0）、Bouncy Castle（MIT-style）、Eclipse Temurin JRE（GPLv2+CE），仓库中 `packaging/windows/windivert/` 下另有官方 WinDivert 2.2.2 的许可文件（当前发行包未捆绑/未启用）。  
龙娘与 Claude 大小姐看板娘图片由项目作者提供并用于本项目界面；如另行商业使用请自行确认素材授权。

## 更多文档

- [使用教程（详细版）](docs/USAGE.md)
- [Android 客户端使用与构建（方案 A）](android/README.md)
- [v0.3.0 发布说明（原生 UI / Wintun / 服务器权威规则）](docs/releases/v0.3.0.md)（[v0.2.3](docs/releases/v0.2.3.md)、[v0.2.2](docs/releases/v0.2.2.md)、[v0.2.1](docs/releases/v0.2.1.md)）
- [更新日志（CHANGELOG）](CHANGELOG.md)
- [架构设计](docs/architecture.md)
- [协议 v1 规范](docs/protocol.md)
- [ADR-001：浏览器代理模式优先](docs/decisions/ADR-001-browser-proxy-first.md)
- [ADR-002：TLS 固定指纹 + 令牌，不做 MITM](docs/decisions/ADR-002-tls-pinning-token.md)
- [ADR-003：Java 25 LTS 与虚拟线程、独立 TLS 连接](docs/decisions/ADR-003-java-and-transport.md)
- [Windows 包内说明](packaging/windows/README-Windows.txt)
- [Linux 包内说明](packaging/linux/README-Linux.txt)

## 免责声明

本项目按“现状”提供，不附带任何明示或暗示担保。你必须确保仅通过它访问你有权访问的资源，并遵守所在地法律法规及目标服务条款。因使用或滥用本项目造成的任何损失、封禁或法律责任，由使用者自行承担。请勿将本项目用于非法访问、绕过付费墙、侵犯版权或商业转售。
