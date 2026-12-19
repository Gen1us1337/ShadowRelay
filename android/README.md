# ShadowRelay Android 客户端（方案 A）

**Android 10+ 的手机 VPN + 系统 HTTP 代理版 ShadowRelay。**  
四套主题、看板娘、龙娘应用图标、启动/页面/加载动画已全部移植到手机比例；服务器、协议与 `server.json` **保持现有版本不变**。

> 版本：`0.2.1-android` · 最低 **Android 10（API 29）** · 目标 SDK 35 · 仅限非商业使用（PolyForm Noncommercial 1.0.0）。

![Android 霓虹玻璃主题](../docs/images/android-neon.png)
![Android 晴空霜光主题](../docs/images/android-frost.png)
![Android 绯月典藏主题](../docs/images/android-noir.png)
![Android 紫罗兰星轨主题](../docs/images/android-lilac.png)

## 它是怎么工作的（方案 A）

Android 没有桌面系统那种全局 PAC，也不允许普通应用直接给所有浏览器设置 HTTP 代理。本客户端使用 Android 官方 `VpnService`：

1. 用户在系统 VPN 授权弹窗里点“确定”后，App 启动前台 VPN 服务；
2. App 通过 `VpnService.Builder.setHttpProxy(...)` 把 `127.0.0.1:17890` 宣告为 VPN 网络的系统 HTTP 代理；
3. 遵守 Android 系统代理的浏览器把 HTTPS `CONNECT host:port` / 普通 HTTP 请求交给本机代理；
4. **规则命中的域名** → Android 原生客户端用 **TLS 1.3 + 服务器证书 SHA‑256 固定 + 令牌** 连到现有 Linux 服务端，发送协议 v1 的 `OPEN`，后续用 `DATA / FIN / RST` 帧转发；
5. **规则外的域名** → 本地代理直接在手机上连接目标（手机自己的网络出口），**不经过服务器**；
6. 连接中增删域名/端口 → 先向现有服务端发送 `RULE_SYNC`（type 8），收到成功结果后才更新本机并生效；失败则本机规则不变。

整个过程**不安装 CA 根证书、不做 MITM**，HTTPS 仍由浏览器与目标网站端到端加密；客户端只看到域名、端口等元数据。

### 为什么最低是 Android 10

`VpnService.Builder.setHttpProxy` 是 **API 29（Android 10）新增**的系统 API，Android 8.0–9 没有等价能力。经确认后本项目将最低系统要求提高为 Android 10；Android 10 到最新版本（目标 SDK 35）都使用同一条方案 A 路径。

## 功能

- **四套主题**：霓虹玻璃、晴空霜光、绯月典藏、紫罗兰星轨；切换即时生效，**不断开 VPN、不清空规则**。
- **看板娘与图标**：龙娘与 Claude 大小姐看板娘素材（透明底头像，手机比例裁切）；应用图标为龙娘头像（各密度 mipmap）。
- **动画**：启动时渐显的连笔字 `ShadowRelay` 与流光进度条、页面切换过渡、侧栏抽屉滑入、状态加载动画、实时连接统计。
- **手机化适配**：竖屏单列卡片、2×2（宽屏 4 列）统计网格、自动收起的侧栏抽屉、触控大按钮、横竖屏即时响应、四主题配套状态栏/导航栏配色（`ThemeColors`）。
- **四页**：概览（连接/节点/规则预览/看板娘助手）、分流规则（增删域名、修改端口）、连接设置（导入 bootstrap、测试节点、主题）、运行日志。
- **独立规则文件与导入/导出**：规则单独保存为 `filesDir/rules.json`（不含服务器地址、指纹或令牌），可在“分流规则”页**导入规则 JSON**、**导出当前规则**；也兼容直接选择 `client-bootstrap.json`（只提取 `domains`/`ports`）。导入连接中会先 `RULE_SYNC` 成功再应用，失败不应用。
- **真实客户端协议**：Android 原生 Java 实现（不是把 Windows JAR 塞进 APK）：TLS 1.3 指纹固定、`OPEN / OPEN_RESULT / DATA / FIN / RST / PING / PONG / RULE_SYNC / RULE_SYNC_RESULT`，与现有服务端逐字段核对兼容。
- **安全存储与隐私**：令牌只保存在应用私有 `SharedPreferences`（随卸载清除），不写日志；日志只有连接元数据与统计。
- **前台服务通知**：VPN 运行时有常驻通知；Android 13+ 会请求通知权限（拒绝也不影响 VPN，只是通知可能不显示）。

## 安装（侧载）

APK 本地构建产物：

```text
android/app/build/outputs/apk/debug/app-debug.apk
android/app/build/outputs/apk/release/app-release.apk
```

已发布的侧载 APK（Android 10+）：请查看 GitHub Releases 的 [v0.2.3](https://github.com/Gen1us1337/ShadowRelay/releases/tag/v0.2.3)（`ShadowRelay-0.2.1-android-debug.apk` / `ShadowRelay-0.2.1-android-release-selfsigned.apk`，Android APK 与 v0.2.1 相同），或使用上述本地构建输出。

- `debug` 版包名 `org.shadowrelay.android.debug`，用于真机测试；
- `release` 版包名 `org.shadowrelay.android`，同样使用 **Android debug key 自签名**（见下文“构建说明”），仅用于侧载测试，**不要用于正式分发**。

侧载方式（任选其一）：

1. 把 APK 传到手机，用文件管理器点击安装，允许“安装未知应用”；
2. 或电脑连接手机后：`adb install -r android/app/build/outputs/apk/debug/app-debug.apk`。

> 需要 Android 10 及以上；首次安装可同时存在 debug 与 release 两个图标（包名不同）。

## 第一次使用

1. **准备导入文件**：在现有 Linux 服务端控制台导出/查看已有的 `data/client-bootstrap.json`（文件包含 `serverHost`、`serverPort`、`tlsCertSha256`、`token`、`domains`、`ports` 等；**服务端无需升级或修改**）。
2. 把文件传到 Android 手机（数据线、网盘、聊天工具均可；文件本身含令牌，请只传给自己）。
3. 打开 **ShadowRelay** → 左上角 ☰ → **连接设置** → **导入 client-bootstrap.json** → 在系统文件选择器里选中该文件。
4. 打开后应显示服务器地址、证书指纹前 12 位 + 后 8 位、允许端口、域名规则数量；可点 **测试节点** 验证 TLS 指纹与令牌。
5. 回到 **概览** → **启动安全通道** → Android 弹出“是否允许 ShadowRelay 创建 VPN 连接” → **确定**。
6. 等待状态变成“已连接”（通知栏会有 ShadowRelay 前台通知）。之后用 Chrome / Edge / 系统浏览器 / Firefox 等打开规则内域名和非规则域名做对比。
7. 测试完成：概览点 **断开连接**（或系统设置里断开 VPN）。

> 导入新 bootstrap 前请先断开 VPN。Android 10+ 的 VPN 授权弹窗必须由用户手动确认，App 无法静默开启 VPN。

## 在线修改规则（RULE_SYNC 热同步）

- **未连接 VPN 时**：在“分流规则”里添加/移除域名、修改端口只会保存到本机；**下次启动 VPN 时会先向现有服务端做一次完整 `RULE_SYNC`**。
- **已连接时**：每次修改都会先在后台向现有服务器发送完整期望白名单（域名 + 端口，IPv4/CIDR 为空）；服务器返回成功后更新本机；**失败则本机不更新并弹回错误**，不会出现“本机以为改了、服务器没改”。
- **不用重启服务端**；新连接立即按新白名单生效，已有连接不受影响。完整协议字段见 [`docs/protocol.md`](../docs/protocol.md)。
- 支持规则：域名后缀（`pixiv.net` 同时匹配 `www.pixiv.net` 等子域，`*.example.com` 输入会自动去掉 `*.`）；端口白名单对全部域名生效；最多 256 个域名、64 个端口。

### 独立规则 JSON（`rules.json`）与导入/导出

规则与连接配置现已**分开存储**：服务器地址、端口、证书指纹、令牌与主题仍由“连接设置/导入 bootstrap”管理；**域名与端口只保存在独立的 `rules.json`**（应用私有目录 `filesDir/rules.json`），每次增删域名/改端口/导入规则都会同步重写该文件。旧版本升级时，首次启动会自动用原配置中的规则生成 `rules.json`。

在 **分流规则** 页：

- **导入规则 JSON**：调用系统文件选择器，选择独立规则文件（或 `client-bootstrap.json`，只取规则）：
  - 未连接 VPN：解析校验成功后立即保存本机并写入 `rules.json`；连接时自动热同步服务器；
  - 已连接 VPN：先向服务器发 `RULE_SYNC`，**成功后才更新本机与 `rules.json`**；失败则本机规则不变、页面提示错误；
  - 不会修改服务器地址、证书指纹、令牌，也不会自行连接新服务器。
- **导出当前规则**：调用系统“保存文件”，默认文件名 `shadowrelay-rules.json`，内容为独立规则 JSON（**不含令牌**），可用于备份、分享或其它设备导入。

格式（示例文件：[`rules.example.json`](rules.example.json)）：

```json
{
  "schemaVersion": 1,
  "kind": "shadowrelay-rules",
  "domains": ["pixiv.net", "pximg.net", "youtube.com", "googlevideo.com"],
  "ports": [443, 80]
}
```

- `domains`：必填、至少 1 个；域名后缀规则，最多 256 个；也可写 `*.example.com`（会自动去掉 `*.`）。
- `ports`：必填、至少 1 个，1–65535，最多 64 个。
- `kind`：独立规则文件应为 `shadowrelay-rules`（若选择了带 `serverHost`/`token` 的 bootstrap 文件则会按 bootstrap 识别并只取规则）。
- Android 端只支持域名 + 端口；即使文件里带有 `ipCidrs` 也不会导入/同步（当前方案 A 只用域名规则）。
- 导入文件大小限制 512 KiB。

## 手机特色化与主题

| 主题 | 手机端风格 |
|---|---|
| 01 霓虹玻璃 | 深空蓝黑、电光青、紫罗兰极光光斑、玻璃卡片 |
| 02 晴空霜光 | 霜白浅蓝、柔和留白、清透白卡片 |
| 03 绯月典藏 | 象牙暖纸、酒红与玫瑰金、暖色玻璃 |
| 04 紫罗兰星轨 | 暮紫星云、粉蓝极光、双看板娘同框 |

手机适配细节：

- 竖屏默认单列；≥ 720px（平板/横屏）自动 4 列统计与双列卡片；
- 侧栏改为**滑入式抽屉**，选中页面或点击遮罩自动收起，也支持 Android 返回键先关抽屉/回概览；
- 启动时连笔字 `ShadowRelay` 以青→蓝→紫→粉→金渐变逐步显出，带流光进度条；页面切换、抽屉、连接/热同步有轻量动画（遵循系统“减弱动画”设置）；
- 看板娘头像按手机比例圆形裁切：概览英雄区的龙娘/Claude、Claude 助手卡片、抽屉看板娘；龙娘头像同时作为应用图标；
- 状态栏/导航栏颜色随四主题同步（浅色主题自动切深色图标）；支持横竖屏而不重建 WebView（`configChanges`）。

## 已知限制（重要，真机测试前请读）

1. **方案 A 依赖“应用遵守 Android 系统 HTTP 代理”**。`VpnService.Builder.setHttpProxy` 官方文档明确说明：“This proxy is only a recommendation and it is possible that some apps will ignore it.”  
   - 常见 Chromium 系浏览器（Chrome、Edge、系统 WebView 内核浏览器等）通常会遵守；**个别浏览器/App 可能完全忽略**。如果某浏览器不生效，方案 A 无法强制它，需要后续升级到方案 B（TUN + 用户态 TCP/IP 的完整 VPN 引擎）。
   - `setHttpProxy` 不支持 PAC，也不处理 **UDP / QUIC / WebRTC 语音**等非 HTTP 流量。浏览器走 HTTP 代理时通常自动用 TCP；若某站点仍走 QUIC 并绕过代理，可尝试在浏览器设置里关闭 QUIC（如 `chrome://flags/#enable-quic`）。
2. **VPN 开启时默认路由 0.0.0.0/0 由 ShadowRelay 接管**；本机 HTTP 代理是唯一出口。**不遵守系统代理的 App 在 VPN 期间可能无法联网**，这是方案 A 的预期限制；断开 VPN 即恢复。规则外普通 HTTP/HTTPS 由手机本地代理直连，不经过服务器。
3. **Android 10 以下不支持**（API 29 限制）；Android 10 到最新版本为目标范围。
4. 令牌以应用私有 `SharedPreferences` 保存（未额外使用硬件加密 Keystore）；请勿在已 root/被调试的设备上存放敏感配置。APK 未上架应用商店，Release 使用 debug key 自签名，仅用于测试侧载。
5. **开发者尚未在实体 Android 手机上完成端到端验收**（当前环境没有真机/模拟器）：已完成的是编译通过、APK 签名/权限/资源检查、协议逐字段核对、Chromium 390×844 四主题 UI 截图与 JS 异常检查。浏览器是否遵守 VPN HTTP 代理、各厂商系统差异需要你在真机测试确认。若失败请把“运行日志”页内容反馈给我。
6. 不保证所有浏览器/网站可用；例如某些浏览器自带“安全 DNS/DoH”与私有代理策略、或使用 QUIC/UDP 的流量不在本方案保证范围。访问哪些网站请遵守当地法律和目标服务条款。

## 构建

环境：

- **JDK 17**（已用 Microsoft OpenJDK `17.0.21.1` 验证；AGP 8.7.3 最低 JDK 17）
- **Android SDK Platform 35**、**Build-Tools 35.0.0**（`compileSdk 35 / targetSdk 35 / minSdk 29`）
- **Gradle 8.9**（`gradlew` Wrapper 已提交；默认下载源为腾讯云镜像 + SHA-256 校验，可改回 `services.gradle.org`）

```bash
cd android
./gradlew assembleDebug      # Windows 用 gradlew.bat
./gradlew assembleRelease
```

Windows（若未配置环境变量）：

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-17'
$env:ANDROID_HOME = 'C:\path\to\android-sdk'
.\gradlew.bat assembleDebug
```

也可以创建 `android/local.properties`（不提交）：

```properties
sdk.dir=C\:\\path\\to\\android-sdk
```

构建输出：

```text
android/app/build/outputs/apk/debug/app-debug.apk
android/app/build/outputs/apk/release/app-release.apk
```

说明：`app/build.gradle` 的 `release` 类型为了侧载测试使用了 `signingConfigs.debug`（自签名 Android Debug 证书），因此 Release 也是自签名测试包，**不应当作正式商店签名使用**。如需正式分发，请生成自己的 release keystore 并替换 `signingConfig`。

### 目录结构

```text
android/
├─ settings.gradle / build.gradle / gradle.properties
├─ gradlew, gradlew.bat, gradle/wrapper/     Gradle Wrapper 8.9（带 SHA-256）
└─ app/
   ├─ build.gradle                           AGP 8.7.3, compileSdk/targetSdk 35, minSdk 29
   └─ src/main/
      ├─ AndroidManifest.xml                 INTERNET / FOREGROUND_SERVICE_SPECIAL_USE / VPN 服务声明
      ├─ java/org/shadowrelay/android/
      │  ├─ RelayConfig.java                 配置校验/持久化（server、指纹、令牌、规则、主题）
      │  ├─ RelayClient.java                 TLS 1.3 指纹固定 + 协议 v1 帧/控制负载实现
      │  ├─ Remote.java                      上游抽象（隧道 / 直连）
      │  ├─ LocalProxy.java                  127.0.0.1:17890 本地 HTTP 代理（CONNECT/普通 HTTP、直连回退）
      │  ├─ RelayApp.java                    进程状态、日志/统计、规则热同步串行队列、JSON 状态、规则文件迁移
      │  ├─ RulesFile.java                   独立 rules.json 的解析/校验/原子写入（可兼容 bootstrap 提取）
      │  ├─ ShadowVpnService.java            前台 VPN 服务、setHttpProxy、启动校验/断开清理
      │  ├─ MainActivity.java                WebView 容器、ShadowBridge JS 接口、VPN 授权/文件选择
      │  └─ ThemeColors.java                 四主题系统栏颜色
      ├─ assets/
      │  ├─ index.html / style.css / app.js  四主题、动画、抽屉、四页 UI（本地资源，无远程依赖）
      │  ├─ mascot-dragon.png / mascot-claude.png
      │  └─ icon-128.png / icon-256.png
      └─ res/                               mipmap 龙娘图标各密度、通知图标、主题样式
```

仓库根目录另有 `android/rules.example.json` 作为可导入的示例规则文件。

### 改服务端了吗？

**没有。** 本 Android 客户端直接兼容现有服务端协议（帧版本 1、TLS 1.3、证书 SHA‑256 固定、令牌校验、`RULE_SYNC` type 8/9、`OPEN` type 1/2、`DATA/FIN/RST`）。不需要修改 Linux 服务端代码，也不需要升级 `server.json`；bootstrap 仍用服务端生成的 `client-bootstrap.json`。

### 本机已验证项

- `:app:assembleDebug` / `:app:assembleRelease` 均 `BUILD SUCCESSFUL`；
- APK `aapt2 dump badging`：`package org.shadowrelay.android.debug`、`targetSdkVersion 35`、权限与服务声明完整；`apksigner verify` 通过（v2 签名，Android Debug 自签名）；
- 与现有 `ControlPayloads.java` / `Protocol.java` 逐字段核对：帧头、OPEN、OPEN_RESULT、PING/PONG、RULE_SYNC、RULE_SYNC_RESULT 一致；
- Edge/Chromium 390×844 手机视口模拟四主题/规则页/设置页/日志页：`innerWidth=390`、`scrollWidth=390` 无横向溢出、`JS_ERRORS []`；截图见 `docs/images/android-*.png`。
- **未做**：实体 Android 设备安装、VPN 授权弹窗、系统 HTTP 代理是否被特定浏览器采纳、真机 TLS 连接/热同步端到端 —— 这些需要你拿到 APK 后实测；如发现浏览器不生效或日志报错，把日志页内容发我。

## 真机测试清单（建议按顺序）

- [ ] 安装 `app-debug.apk`（Android 10+）并打开；启动动画、四主题切换正常；
- [ ] 连接设置 → 导入 `client-bootstrap.json`，能看到服务器/指纹/规则；点“测试节点”返回延迟；
- [ ] 概览 → 启动安全通道 → 系统 VPN 授权弹窗“确定”；状态变“已连接”，通知栏出现 ShadowRelay；
- [ ] Chrome / Edge / 系统浏览器访问规则内域名（如 `pixiv.net`）：能打开；日志出现“已放行（隧道）”；服务端日志有对应连接；
- [ ] 访问规则外域名（如 `example.com`）：能打开；日志出现“直连：…”；服务端无该连接；
- [ ] 连接中 → 分流规则 → 添加一个测试域名/移除一个域名：状态“处理中…”，成功后日志“服务器白名单已热同步”；失败时提示错误且域名未变；
- [ ] 分流规则 → **导出当前规则** 保存 `shadowrelay-rules.json`；修改本机规则后再 **导入规则 JSON**，确认域名与端口恢复且日志/服务端白名单同步；
- [ ] 连接中导入规则：先热同步服务器，成功后才生效；失败时本机规则不变；
- [ ] 连接中切换四主题：VPN 不断、状态仍“已连接”；
- [ ] 横屏/分屏/返回键：侧栏自动收起、回概览；
- [ ] 概览 → 断开连接：通知消失、系统 VPN 标志消失、网络恢复；
- [ ] 把测试结果/日志页反馈（尤其哪个浏览器不遵守系统代理）。

## 故障排查

| 现象 | 排查 |
|---|---|
| 点启动后没有 VPN 弹窗/没反应 | 确认导入过 bootstrap；若曾拒绝授权，去系统设置 → 应用 → ShadowRelay → 权限，或重启 App 再点启动；查看日志页是否有“启动失败”。 |
| 状态已连接但浏览器不走代理 | 先看日志页有没有对应“已放行（隧道）/直连”记录：没有就是该浏览器忽略了 Android VPN 系统 HTTP 代理（方案 A 的已知限制，需方案 B）。可先用 Chrome/Edge 对比；在浏览器关闭 QUIC/安全 DNS 再试。 |
| 规则内域名打不开，日志显示隧道错误/502 | 检查“测试节点”是否通过；核对 bootstrap 的 `tlsCertSha256`、`token`、`serverHost`/`serverPort`；确认手机能访问服务器端口；服务端日志/白名单是否包含该域名与端口。 |
| 规则外网站打不开而规则内正常 | 规则外是手机端直连；检查手机网络本身，或该站点 UDP/QUIC 限制；断开 VPN 对比。 |
| 连接中不能导入 bootstrap | 这是设计限制：先在概览断开 VPN，再导入新配置。 |
| Android 13+ 没有通知 | 通知权限被拒绝；到系统设置开启 ShadowRelay 通知即可，VPN 功能不依赖它。 |
| 想确认是否真的只用隧道 | 看服务端日志/连接数：规则外域名应只出现在手机日志的“直连”且服务端无记录。 |

## 许可

Android 客户端与同仓库其余代码/文档一样采用 **PolyForm Noncommercial License 1.0.0**：允许个人非商业使用、修改、再发布；禁止售卖、收费分发或商业获利。详见 [`../LICENSE`](../LICENSE)。看板娘素材授权说明见根 README。
