# Windows Wintun 引擎、下载脚本与打包文件说明

- 覆盖文件：
  - `scripts/fetch-windows-engine.py`（引擎下载与校验脚本）
  - `packaging/windows/engine/README.md`、`LICENSE-sing-box.txt`、`LICENSE-wintun.txt`（引擎目录说明与许可证）
  - `packaging/windows/engine/sing-box.exe`、`libcronet.dll`、`wintun.dll`（二进制，**不入 Git**）
  - `packaging/windows/ShadowRelay.cmd`（管理员启动器）
  - `packaging/windows/README-Windows.txt`（Windows 用户手册）
  - `packaging/windows/THIRD-PARTY-NOTICES.txt`（第三方声明）
  - `.gitignore` 第 29–31 行（引擎二进制忽略规则）
- 相关实现：`shadowrelay-platform-windows/.../WindowsTunEngine.java`（生成配置、启动/停止子进程、定位引擎目录）。

## 一、数据面真相（先读）

ShadowRelay Windows 端是 **自研控制面（Java）+ 成熟数据面（sing-box 子进程）**，**不是自写 TCP/IP 协议栈**：

| 层 | 组件 | 说明 |
| --- | --- | --- |
| 控制面（自研） | `RelayController` / `RelayUiSource` / `RelayAirFrame` / `RelayAirTheme` / `RelayAirWidgets` / `RelayAirIcons` / `ControlClient` / `LocalProxyServer` / `TunnelClient` / `RelayServer` 等 | 连接生命周期、服务器权威规则/配置、控制 API、TLS 1.3 隧道、智能/全局分流、本机 HTTP 代理、延迟与速率、Relay Air UI（Swing/Java2D 原生）、Wintun 封装与打包 |
| 数据面（第三方二进制） | `sing-box.exe` v1.14.11（GPLv3）+ `wintun.dll` 0.14.1（WireGuard LLC） | 创建 Wintun 虚拟网卡、FakeIP DNS、capture TCP 并把全部 TCP 经 HTTP 出站交给 `127.0.0.1:<本地代理端口>`，以及 `process_name` 直连规则 |
| UI（JVM 内原生） | `RelayAirFrame`（Swing/Java2D） | 由 `RelayApplication` 在 EDT 创建；**不启动本地 HTTP 服务、不依赖 Edge/WebView2/浏览器、无随机 token**；窗口图标来自 `assets/icon-256.png` |

- 数据面配置由 `WindowsTunEngine.buildConfigJson(...)` 生成，写入 `%APPDATA%\ShadowRelay\runtime\wintun-engine.json`；完整字段与规则顺序见 `structure/platform-windows/WindowsTunEngine.md`。
- **规则不写进 sing-box 配置**：Wintun 只把 TCP 交给本地 HTTP 代理；`LocalProxyServer` 再按服务器规则/模式决定走隧道还是直连（智能模式先应用本机直连白名单 `DirectBypassDomains`，命中域名优先直连；全局模式不生效；详见 `structure/core/DirectBypassDomains.md`）。因此服务器规则增删**不需要重启引擎**；只有智能/全局切换（UDP 策略不同）才重启数据面。
- `WindowsTunEngine` 通过 `sing-box.exe run -c <config>` 启动子进程，并等待日志 `inbound/tun[tun-in]: started` 就绪。

## 二、二进制文件与 `.gitignore`

| 文件 | 大小（本机） | 文件 SHA-256（与 engine/README 表一致） | 来源 |
| --- | --- | --- | --- |
| `packaging/windows/engine/sing-box.exe` | 73,859,584 B | `221a7ecb4e3caa723f77976ed4e085d625f54d776d1425492aeef4a90cb814d6` | [SagerNet/sing-box v1.14.11](https://github.com/SagerNet/sing-box/releases/tag/v1.14.11) `sing-box-1.14.11-windows-amd64.zip` |
| `packaging/windows/engine/libcronet.dll` | 9,901,056 B | `605af9efeb8daeab3926f6c3f34e0f075edf31645e2952be2e2a5dca13a97fc2` | 同一发行包 |
| `packaging/windows/engine/wintun.dll` | 427,552 B | `e5da8447dc2c320edc0fc52fa01885c103de8c118481f683643cacc3220dafce` | [wintun.net 0.14.1](https://www.wintun.net/builds/wintun-0.14.1.zip) `wintun/bin/amd64/wintun.dll` |
| `LICENSE-sing-box.txt` | 808 B | —（文本） | sing-box zip 中的 `LICENSE` |
| `LICENSE-wintun.txt` | 5,431 B | —（文本） | wintun zip 中的 `LICENSE.txt`（Wintun Prebuilt Binaries License） |
| `README.md` | 2,383 B | —（文本） | 手写说明（本目录说明） |

`.gitignore` 相关行：

```gitignore
# Windows Wintun 数据面二进制：由 scripts/fetch-windows-engine.py 下载，不直接进 Git
packaging/windows/engine/*.exe
packaging/windows/engine/*.dll
```

结论：

- 三个二进制文件 **被 `.gitignore` 忽略，不会进入 Git**；`git check-ignore -v` 可验证。新克隆的仓库中 `packaging/windows/engine/` 只有 `README.md` 与两个 `LICENSE-*.txt`（这两个文本与 README 应随仓库提交；当前是未跟踪的新增文件）。
- 本地开发/构建前需执行 `python scripts/fetch-windows-engine.py`（或从发行包/其他本机拷贝）；**发行包必须携带二进制**，不能只复制源码/README。
- `THIRD-PARTY-NOTICES.txt` 与 `README-Windows.txt` 描述的发行布局是 `ShadowRelay/app/engine/`（含 `sing-box.exe`、`libcronet.dll`、`wintun.dll` 及许可证文本）；`engine/README.md` 说放在 `ShadowRelay/engine/` 或 `ShadowRelay/app/engine/`。`WindowsTunEngine.locateEngineDir()` 两者都能找到（查找顺序见下）。

## 三、`scripts/fetch-windows-engine.py`

### 用途与用法

```bash
python scripts/fetch-windows-engine.py [--mirror-prefix URL]
```

- 仅用 Python 3 标准库（`urllib`、`zipfile`、`hashlib`、`concurrent.futures` 等），无第三方依赖。
- 默认从 GitHub 官方 release 与 wintun.net 下载；网络慢时可用 `--mirror-prefix https://ghproxy.net/`（或环境变量 `SHADOWRELAY_ENGINE_MIRROR`）为 URL 加前缀走镜像。
- 输出目录固定为 `<repo>/packaging/windows/engine`（`ROOT = Path(__file__).resolve().parent.parent`；`OUT = ROOT/packaging/windows/engine`）。

### 常量（下载源与整包校验）

| 常量 | 值 |
| --- | --- |
| `SING_URL` | `https://github.com/SagerNet/sing-box/releases/download/v1.14.11/sing-box-1.14.11-windows-amd64.zip` |
| `WINTUN_URL` | `https://www.wintun.net/builds/wintun-0.14.1.zip` |
| `SING_SHA` | `8cccfc8e6c8f1fe5c52095f62140b86c0b507a94b94010db4281b7dec7c27405`（**zip 整包** SHA-256） |
| `WINTUN_SHA` | `07c256185d6ee3652e09fa55c0b673e2624b565e02c4b9091c79ca7d2f24ef51`（**zip 整包** SHA-256） |
| `UA` | `Mozilla/5.0 (ShadowRelay engine fetch)` |

> 注意区分两种哈希：脚本校验的是**下载的 zip 整包**的 SHA-256；`engine/README.md` 表里列的是**解压后的单个文件**的 SHA-256。二者不同、都正确。

### 下载流程

1. `get_zip(url, expected_sha, label, mirror_prefix)`：
   - 候选 URL 列表 = `[url]`；若有 `mirror_prefix` 则把 `mirror_prefix.rstrip("/") + "/" + url` 插到最前面；
   - 对每个候选：若只有原 URL（无镜像）走 `fetch_parallel`（并行分段）；带镜像时 `data = None` 强制走 `fetch_bytes` 整包下载（注释：镜像端点对 Range 支持不稳定）；
   - 失败记录错误并尝试下一个候选；全部失败 `SystemExit("下载失败：…")`；
   - 计算整包 `sha256`，与 `expected_sha` 不符 → `SystemExit("<label> SHA-256 不匹配：…，期望 …")`；通过则打印 `"<label> 校验通过：<sha>"` 并返回 `zipfile.ZipFile(io.BytesIO(data))`。
2. `fetch_parallel(url, label)`：
   - 先普通请求拿 `final` URL 与 `Content-Length`；`total <= 0` 直接 `fetch_bytes`；
   - 按 1 MiB 分块 `[(lo, hi)]`；`ThreadPoolExecutor(max_workers=12)`，每块用 `Range: bytes=lo-hi` 请求，每块最多 6 次重试（`sleep(1 + attempt*2)`）；
   - 校验每块长度等于 `hi-lo+1`，按偏移写入 `bytearray`，打印进度与速度（KB/s）；
   - 超时参数：元数据 45 s、Range 请求 90 s、整包 60 s。
3. 解压（只取需要的文件，不落盘 zip）：
   - sing-box zip：`Path(info.filename).name` 为 `sing-box.exe` 或 `libcronet.dll` → 写 `OUT/<name>`；`name == "LICENSE"` → 写 `OUT/LICENSE-sing-box.txt`；
   - wintun zip：`info.filename == "wintun/bin/amd64/wintun.dll"` → 写 `OUT/wintun.dll`；`name == "LICENSE.txt"` → 写 `OUT/LICENSE-wintun.txt`。
4. 结束：打印 `"完成：<OUT>"` 及目录内每个文件的大小。

### 注意点

- **不要只复制单个 exe**：`sing-box.exe` 依赖 `libcronet.dll`，`WindowsTunEngine` 需要 `wintun.dll` 校验；`isAvailable()` 只检查 exe 与 wintun.dll，缺 `libcronet.dll` 会在启动阶段失败。
- 脚本**不写入 Git**；下载后的文件仍受 `.gitignore` 忽略。`README.md`/许可证文本由人手工维护/提交。
- 升级 sing-box 版本时要同时更新：`SING_URL`、`SING_SHA`、`engine/README.md` 的文件哈希表、`THIRD-PARTY-NOTICES.txt`、`WindowsTunEngine.awaitTunStarted` 的就绪日志文案（若新版输出变化）、`docs`/README；wintun 同理。
- `fetch_parallel` 假定镜像或服务器支持 Range 且返回精确字节数；对不支持 Range 的服务器会自动回退整包（`total<=0` 或异常重试后失败→候选下一个）。
- 脚本无“跳过已存在且哈希正确”的增量逻辑：每次都重新下载并覆盖。
- 运行脚本需要能访问 GitHub/镜像与 wintun.net；失败时按提示换镜像或手动放置文件并核对哈希。

## 四、`packaging/windows/engine/README.md`

内容要点（原文见文件）：

1. 这些文件在发行打包时放在 `ShadowRelay/engine/` 或 `ShadowRelay/app/engine/`，由 `WindowsTunEngine` 通过 `sing-box.exe` 打开 Wintun 虚拟网卡，实现 Windows 系统 VPN。
2. 二进制体积较大，**不直接提交到 Git**；用 `python scripts/fetch-windows-engine.py` 重新拉取（明确说明这是仓库规则）。
3. 文件来源/版本/SHA-256 表（上表）。
4. "为什么是 sing-box 数据面？"：Wintun 只提供三层 IP 包收发、不带 TCP/IP 栈；Java 生态没有成熟可嵌入的用户态 TCP/IP 栈；在保持自研控制面前提下用 sing-box 子进程。列出自研部分与数据面职责、`buildConfigJson` 生成配置、规则不写入数据面配置、只有模式切换才重启。
5. 许可证：`LICENSE-sing-box.txt`（GPLv3）、`LICENSE-wintun.txt`（Wintun Prebuilt Binaries License）；发行包还必须在 `THIRD-PARTY-NOTICES.txt` 保留声明。
6. 离线构建/安装：`python scripts/fetch-windows-engine.py` 校验后解压到本目录；Windows 发行脚本随后复制到 `ShadowRelay/engine/` 并保留全部许可证文件。

> 仓库中**没有** Windows 发行打包脚本（`scripts/` 只有 `fetch-windows-engine.py` 与 `package-linux.py`；`dist/` 被 `.gitignore` 忽略）。Windows 预编译包由 GitHub Releases 发布，或按 `docs/USAGE.md` 的 jpackage 说明自行构建；本文档只描述引擎目录与打包产物的布局要求。

## 五、`packaging/windows/ShadowRelay.cmd`（管理员启动器）

```bat
@echo off
rem ShadowRelay launcher: requests administrator elevation for Wintun system VPN.
setlocal
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command "Start-Process -FilePath '%~dp0ShadowRelay.exe' -WorkingDirectory '%~dp0' -Verb RunAs"
endlocal
```

- 作用：以 **管理员权限**（`-Verb RunAs` 弹 UAC）启动同目录的 `ShadowRelay.exe`；`-WindowStyle Hidden` 隐藏 PowerShell 窗口；`-NoProfile -ExecutionPolicy Bypass` 避免用户配置/执行策略干扰。
- `cd /d "%~dp0"` 与 `-WorkingDirectory '%~dp0'` 把工作目录设为脚本所在目录（ShadowRelay.exe 所在目录），帮助 `locateEngineDir()` 通过工作目录找到 `engine/`/`app/engine/`（发行包内 exe 同级或 `app/` 下），并保证 `ShadowRelay.exe` 相对路径正确。
- **前提**：同目录存在 `ShadowRelay.exe`（由发行构建/打包产生，不在源码仓库内，也不是 `ShadowRelay.cmd` 本身）。直接双击 `ShadowRelay.cmd` 会弹 UAC；也可以右键"以管理员身份运行"。
- `ShadowRelay.exe` 以非管理员启动时 UI 可打开但无法启用 Wintun VPN（`RelayUiSource.isAdministrator()` 为 false → `RelayAirFrame` 显示管理员提示与“查看处理办法”，`elevateMessage()` 只给出提示）。`README-Windows.txt` 建议使用 `ShadowRelay.cmd`（或管理员运行 exe）。
- 旧终端模式可通过 `ShadowRelay.exe --menu`（见 `README-Windows.txt` 第七节；它是旧浏览器代理兼容路径，不是 Wintun VPN）。
- **不要把 `ShadowRelay.cmd` 当成打包脚本**：它不复制引擎、不构建；打包/发布由外部流程（GitHub Releases 或 jpackage）完成。

## 六、`packaging/windows/README-Windows.txt`（用户手册）

版本 0.3.0 · Windows x64（Wintun 系统 VPN + Relay Air UI），共八节：

1. **快速开始**：整个文件夹放固定位置（不要在压缩包里运行）；右键 `ShadowRelay.cmd` 以管理员运行（或直接双击，脚本弹 UAC）；也可运行 `ShadowRelay.exe`（非管理员能看界面但不能启用 VPN）；首次未配置时点"首次启用"，导入 `client-bootstrap.json` 或手动填服务器地址/端口/指纹/令牌；点击"连接"后客户端依次做：固定指纹 TLS 1.3 + 令牌连接服务器 → 读取服务器权威规则/配置 → 启动本地代理与 Wintun 数据面 → 接管所有应用的 TCP；说明智能/全局语义与模式切换约 1–3 秒；断开/退出时停止引擎、关闭代理、恢复路由与 DNS。
2. **界面与主题**：顶部导航（连接、分流规则、节点配置、通道、活动）+ 右上齿轮偏好；浅色/暗色主题保存在本机（`relay-ui.json`）；顶栏延迟（ms）、上下行速率（<1 MB/s 用 KB/s、≥1 MB/s 用 MB/s、断开显示 `—`）；**界面是 Swing/Java2D 原生桌面窗口，全部视觉由本机 Java 代码绘制；不启动本地 Web 服务，不依赖 Edge、WebView2、Chrome 或任何浏览器，也不需要网络访问本机端口**（2026-12-27 版 `README-Windows.txt` 已更新）。
3. **规则与配置都在服务器**：规则只保存在 `server.json`，客户端不生成 `rules.json`、无本地导入/导出；规则页添加/移除 → 服务器保存 → 先更新服务端策略再向所有已连接控制会话广播 `rules.changed` → 各客户端热更新本地代理，无需重启 Wintun，已有连接不中断、新连接生效；失败保留旧规则；配置页只读展示服务器配置；修改配置在服务器控制台操作；客户端只保存连接地址、证书指纹、独立令牌文件与界面主题；服务端控制台与 `--default-mode` 可设默认模式，客户端首次连接读取默认模式，之后可在界面切换。
   - 注：智能模式直连白名单 `DirectBypassDomains` 是**本机例外**（内置 DSH/模型 API 域名 + 只读 DSH `/v1` 配置 + `-Dshadowrelay.direct.whitelist`/环境变量追加），只在 `LocalProxyServer` 智能模式优先于服务器规则直连；不写入 `server.json`/`client.json`/UI/PAC/`sing-box` 配置，全局模式不生效；详见 `structure/core/DirectBypassDomains.md`。
4. **UDP / QUIC 与 IPv6 策略（当前边界）**：服务器隧道只承载 TCP；智能模式 UDP 443（QUIC）被拒绝、其它 UDP 直连；全局模式除 DNS 外 UDP 全部拒绝（防 UDP 泄漏），QUIC 回落 TCP；IPv6：Wintun 只分配 IPv4，AAAA 被拒，回落 IPv4；不支持 UDP 游戏/VoIP；HTTP/3 自动回落 HTTP/2/1.1；DNS 用 FakeIP（`198.18.0.0/15`），本地代理直连使用独立公共 DNS（`223.5.5.5 / 119.29.29.29 / 1.1.1.1 / 8.8.8.8`，`-Dshadowrelay.direct.dns=...` 覆盖）绕开 FakeIP。
5. **数据面与实现边界（必读）**：控制面完全自研（列出）；数据面采用随包分发的 sing-box 1.14.11（Wintun 驱动、FakeIP DNS、把全部 TCP 经 HTTP 出站交给本地代理），"自研控制面 + 成熟数据面"，不是从零实现的 TCP/IP 协议栈；sing-box 是独立可执行文件（GPLv3），源码与许可证见 `engine/`；Wintun 网卡每次启动用唯一名字 `ShadowRelayVpn<随机后缀>`，进程异常退出后残留网卡可在设备管理器卸载或重启；正常断开/退出自动清理。
6. **数据位置**：

| 文件 | 位置/内容 |
| --- | --- |
| 连接信息 | `%APPDATA%\ShadowRelay\client.json`（服务器地址/端口/证书指纹/超时等；不含规则、不含原始令牌） |
| 客户端令牌 | `%APPDATA%\ShadowRelay\secrets\client.token`（独立文件，不写入 client.json） |
| 界面主题 | `%APPDATA%\ShadowRelay\relay-ui.json` |
| 运行日志 | `%APPDATA%\ShadowRelay\logs\client.log`（连接元数据与规则版本；不含载荷/令牌） |
| 引擎日志 | `%APPDATA%\ShadowRelay\runtime\wintun-engine.log`（sing-box 日志；可能含目标域名） |
| 旧版残留 | `proxy-state.properties`（旧版 PAC 快照）会在启动时恢复清理 |

   并明确：ShadowRelay 不再写入系统代理/PAC，也不安装 CA 根证书、不做 HTTPS 中间人解密。

7. **故障排查**：管理员权限提示；未找到引擎组件（检查 `ShadowRelay\app\engine` 下 `sing-box.exe`、`libcronet.dll`、`wintun.dll`，不要只复制 exe）；证书指纹不匹配/令牌无效（重新导入最新 bootstrap）；连接后无法上网（查看活动/log/client.log/runtime 引擎日志、服务器可达/防火墙、杀软拦截）；旧 Wintun 网卡导致启动慢（重启/设备管理器卸载 `ShadowRelayVpn*`）；**首次使用窗口未出现**（查看 `%APPDATA%\ShadowRelay\logs\client.log`；确认显示器分辨率足够——默认窗口 1220×800、最小 1120×780，会自动适配可用桌面区域；也可 `ShadowRelay.exe --menu` 使用旧终端代理模式，仅浏览器代理兼容路径，不是新的 Wintun VPN）；UDP/游戏/VoIP 边界。
8. **从源码构建/测试（开发者）**：

```
Maven（JDK 25+，本机用 JDK 27 编译）：
  mvn -B -ntp -f pom.xml test
  mvn -B -ntp -f pom.xml -pl :shadowrelay-client,:shadowrelay-server -am package -DskipTests
引擎下载：
  python scripts/fetch-windows-engine.py
详细逐文件说明、调用关系与架构见仓库根目录 structure/README.md。
```

> 备注：实际运行时还有 `runtime/wintun-engine.json`、`runtime/wintun-engine.out`，`README-Windows.txt` 的数据位置一节未逐一列出，本文档与 `WindowsTunEngine.md`/`RelayApplication.md` 有完整说明。旧 WebUI 版的 `edge-ui-profile/` 不再创建（`RelayEdgeLauncher` 已删除）；升级目录里残留的 `edge-ui-profile/` 可手动删除。

## 七、`packaging/windows/THIRD-PARTY-NOTICES.txt`（第三方声明，发布合规）

列出的组件与许可以原文为准：

| 组件 | 版本/角色 | 许可与说明 |
| --- | --- | --- |
| Eclipse Temurin JRE 25 | 发行包内置 Windows 运行时 | GPLv2 with Classpath Exception；附加许可在 `runtime/legal/`；来源 https://adoptium.net/ |
| FlatLaf 3.5.4 | Swing Look and Feel（原生文件选择器/滚动条等标准控件；Relay Air 自绘组件不依赖） | Apache License 2.0；`RelayAirTheme.install` 使用 `FlatLightLaf`/`FlatDarkLaf` |
| Jackson Databind/Core/Annotations 2.17.2 | JSON 配置与控制 API | Apache License 2.0 |
| Bouncy Castle bcpkix/bcprov 1.78.1 | 自签证书生成、TLS provider 工具 | Bouncy Castle Licence（MIT-style） |
| JUnit Jupiter 5.10.3 | 仅测试，不进入运行时发行包 | — |
| WinDivert | 旧实验透明 IP 模式 | 声明"不在本包中启用或打包"（仓库 `packaging/windows/windivert/` 仍有旧文件） |
| Mascot artwork（dragon girl / ojousama） | 早期 UI 迭代素材用户提供 | "当前 Relay Air UI 仅嵌入应用图标；不加载外部角色素材" |
| **sing-box 1.14.11** | Wintun 用户态数据面，作为 `app/engine/sing-box.exe` 与 `libcronet.dll` 分发 | **GNU GPLv3**；版权 nekohasekai；完整文本 `app/engine/LICENSE-sing-box.txt`；源码 https://github.com/SagerNet/sing-box/tree/v1.14.11 |
| **Wintun 0.14.1** | Windows 虚拟网络适配器驱动，`app/engine/wintun.dll` | Copyright (C) 2018-2024 WireGuard LLC；Wintun Prebuilt Binaries License，全文 `app/engine/LICENSE-wintun.txt`；来源 https://www.wintun.net/ |
| （无浏览器 UI 组件） | 当前 `THIRD-PARTY-NOTICES.txt` 不再列 Edge 为 UI 组件 | notice 原文：Relay Air 由 Java Swing/Java2D 原生绘制；Microsoft Edge、WebView2 及其他浏览器不需要也不随 UI 捆绑；不使用本地 HTTP UI 服务或远程 Web 内容 |
| ShadowRelay 自身源码 | — | 本 notice 不额外授予许可（见仓库根 `LICENSE`） |

发布/打包时的合规要求：

1. 发行包必须保留 `app/engine/LICENSE-sing-box.txt`、`app/engine/LICENSE-wintun.txt` 与 `THIRD-PARTY-NOTICES.txt`（仓库 `engine/README.md` 与 notice 文本均要求）。
2. 分发 sing-box（GPLv3）二进制时需向接收者提供其对应版本源码（notice 给出 `v1.14.11` 源码链接）；若修改 sing-box 则需按 GPLv3 发布修改后的源码。当前项目**不修改** sing-box，仅以子进程运行并传递配置。
3. 不能把 WinDivert 的旧二进制/驱动作为新发行包的一部分（notice 声明未启用/未打包）；`packaging/windows/windivert/` 下文件仍属历史兼容来源。
4. 发行版本号变更时同步 `README-Windows.txt`、`THIRD-PARTY-NOTICES.txt` 中的 `0.3.0`。

## 八、`WindowsTunEngine.locateEngineDir()` 与发行布局

`locateEngineDir()`（详见 `structure/platform-windows/WindowsTunEngine.md`）按以下顺序查找：

1. `-Dshadowrelay.engine.dir=<dir>` 或环境变量 `SHADOWRELAY_ENGINE_DIR`（直接返回，不校验）；
2. 代码来源位置（jar 目录或 classes 目录）的 `engine/`、`app/engine/`、父目录的 `engine/`；
3. 工作目录的 `engine/`、`app/engine/`、`packaging/windows/engine/`；
4. 返回第一个存在 `sing-box.exe` 的目录。

发行包布局建议（与 `README-Windows.txt`/`THIRD-PARTY-NOTICES.txt` 一致）：

```text
ShadowRelay/
  ShadowRelay.exe          # 发行 launcher（不是仓库内文件）
  ShadowRelay.cmd          # UAC 管理员启动器（本仓库 packaging/windows/ShadowRelay.cmd）
  README-Windows.txt
  THIRD-PARTY-NOTICES.txt
  app/
    shadowrelay-client.jar（或等价应用产物）
    engine/
      sing-box.exe
      libcronet.dll
      wintun.dll
      LICENSE-sing-box.txt
      LICENSE-wintun.txt
      README.md（可选）
  runtime/                 # 发行自带 JRE 等（Temurin JRE 25）
  ...
```

- 若直接把引擎放 `ShadowRelay/engine/`，`locateEngineDir()` 同样能找到（jar 位于 `ShadowRelay/app/` 时 `base=app`，`base.getParent()/engine = ShadowRelay/engine`）。
- 开发/源码运行时（无发行包）：默认会找仓库 `packaging/windows/engine/`（工作目录为仓库根时）或 classes 目录邻近的 `engine/`；也可用 `-Dshadowrelay.engine.dir` / `SHADOWRELAY_ENGINE_DIR` 显式指定。
- 运行时目录 `%APPDATA%\ShadowRelay\runtime\`：`wintun-engine.json`、`wintun-engine.log`、`wintun-engine.out`；原生 UI 不在该目录产生浏览器 profile（旧版 `edge-ui-profile/` 可删）。客户端源码资源：`shadowrelay-client/src/main/resources/org/shadowrelay/client/assets/icon-256.png`（窗口图标），不再有 `client/web/` 目录。

## 九、构建、下载、测试与验证命令

```bash
# 1. 下载并校验引擎（在仓库根执行；需要 Python 3 与网络）
python scripts/fetch-windows-engine.py
# 可选：镜像或显式覆盖
python scripts/fetch-windows-engine.py --mirror-prefix https://ghproxy.net/
SHADOWRELAY_ENGINE_MIRROR=https://ghproxy.net/ python scripts/fetch-windows-engine.py

# 2. 校验本地文件哈希（应与 engine/README.md 表一致）
sha256sum packaging/windows/engine/sing-box.exe packaging/windows/engine/libcronet.dll packaging/windows/engine/wintun.dll

# 3. 全量构建测试（JDK 25+；本机实测用 JDK 27 编译、Maven 3.9.9）
mvn -B -ntp -f pom.xml test

# 4. 只打包客户端与服务端（跳过测试）
mvn -B -ntp -f pom.xml -pl :shadowrelay-client,:shadowrelay-server -am package -DskipTests
#    产物：shadowrelay-client/target/shadowrelay-client.jar（含依赖）、shadowrelay-server/target/shadowrelay-server.jar

# 5. 运行（需 --enable-native-access=ALL-UNNAMED 用于 java.lang.foreign 调用 shell32）
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-client/target/shadowrelay-client.jar
java --enable-native-access=ALL-UNNAMED -jar shadowrelay-server/target/shadowrelay-server.jar
```

- 引擎二进制不会出现在 `git status`（被忽略）；检查 `git check-ignore -v packaging/windows/engine/*.exe`。
- 本次全量测试实测结果（2026-12-27 09:23–09:25 的 surefire 报告）：**全部通过**——`shadowrelay-core` 14、`shadowrelay-platform-windows` 1（skipped）、`shadowrelay-client` 9（1 skipped，含新增的 `RelayAirPreviewTest` 1 个通过）、`shadowrelay-server` 16。详见 `structure/README.md` 的“构建、测试与实测记录”。
- 受控 Wintun 真机联调（由 lead 执行）验证了：智能模式 `example.com`/`www.iana.org` 走隧道 200、`example.org` 直连 200；全局模式 `example.org` 200 且 tunneled 2/direct 0；规则增删热更新；latency 与 speedUpBps/speedDownBps 有值；断开后默认路由恢复。

## 十、常见坑

1. **stdout 重定向与 `log.output` 同文件冲突**：`WindowsTunEngine.start()` 把子进程 stdout/stderr 重定向到 `wintun-engine.out`，sing-box 配置的 `log.output` 是 `wintun-engine.log`；两个文件必须不同，否则 Windows 上 sing-box 无法以追加方式打开日志文件而静默退出（启动等待超时，错误提示只有日志末尾）。改文件名或启动参数时务必保持分离。
2. **engine 二进制不在 Git**：直接 `git clone` 后没有 `sing-box.exe`/`wintun.dll`/`libcronet.dll`；要跑真机或发行打包必须先运行下载脚本/携带发行包里的引擎目录。`engine/README.md` 与 `.gitignore` 都明确这一点。
3. **`isAvailable()` 只查 `sing-box.exe` 与 `wintun.dll`**：缺 `libcronet.dll` 时 UI 显示 `engineAvailable=true`，但启动 sing-box 会失败；排查看 `wintun-engine.log`/`wintun-engine.out` 末尾（`WindowsTunEngine` 抛出的错误包含日志末尾 12 行）。
4. **就绪日志关键字**：等待 `inbound/tun[tun-in]: started`；升级 sing-box 后若不匹配，`start()` 18 秒超时失败。
5. **镜像/哈希**：脚本只做整包 SHA-256 校验；镜像返回的字节必须与原包完全一致；升级版本要同时改 URL 与 SHA，并同步 `engine/README.md` 的文件哈希。
6. **旧 Wintun 同名残留**：`ShadowRelayVpn<后缀>` 每次启动唯一；异常退出残留可在设备管理器卸载或重启；`noRoute`/`bypassProcesses` 仅测试/排障属性。
7. **Wintun 驱动与杀软**：部分安全软件会拦截 Wintun 驱动加载/虚拟网卡；故障排查时先看 `wintun-engine.log`，必要时临时停用安全软件验证（仅测试机）。
8. **需要管理员**：`ShadowRelay.cmd` 通过 PowerShell `Start-Process -Verb RunAs` 弹 UAC；无管理员权限时 `ShadowRelay.exe` 可开 UI 但无法连接 VPN。
9. **发布合规**：保留所有许可证；不要漏掉 `THIRD-PARTY-NOTICES.txt` 与 `app/engine/LICENSE-*.txt`；不要分发旧 WinDivert 驱动作为新包一部分。
10. **`fetch-windows-engine.py` 没有校验“已存在则跳过”**：每次全量下载；若网络不可用，可手动放置文件并用 `sha256sum` 对照 `engine/README.md` 表。
11. **`ShadowRelay.cmd` 依赖同目录 `ShadowRelay.exe`**：源码仓库没有这个 exe；从源码运行时请用 Maven 产物 + `java -jar`（或发行包）。
12. **运行时数据清理**：`runtime/wintun-engine.log` 可能含访问域名，分享日志时注意脱敏；原生 UI 不再创建 `edge-ui-profile`（旧版残留可删除）；`runtime/wintun-engine.json/out` 由引擎每次启动重写。
