# Android 客户端（方案 A）结构总览

- 目录：`android/`（独立 Gradle 工程，不在根 Maven 多模块内）
- 版本：`0.2.1-android`（`versionCode 2`）；`applicationId org.shadowrelay.android`（debug 为 `.debug`）；`minSdk 29`（Android 10）、`targetSdk 35`、`compileSdk 35`
- 构建：JDK 17、Android SDK Platform 35 / Build-Tools 35.0.0、Gradle 8.9 Wrapper（AGP 8.7.3）
- 本次交付状态：**只编译/打包 APK，不迁移到控制 API**；Android 仍是旧 `RULE_SYNC` + 本地 `rules.json` 实现，服务端保留兼容，因此仍可连接 0.3.0 服务端。

> 注意：Android 界面是 **WebView + 本地 assets（四主题 Web 前端）**，与 `shadowrelay-client` 的 **Swing/Java2D 原生 Relay Air（两主题）** 是两套完全不同的 UI/代码；不要互相套用文档或样式。

## 一、它是什么（方案 A）

Android 没有桌面那种全局 PAC，普通应用也不能替其它 App 设置 HTTP 代理。本客户端使用 Android 官方 `VpnService`：

1. 用户确认系统 VPN 授权后，`ShadowVpnService` 启动前台服务；
2. 用 `VpnService.Builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", 17890))` 把本机 HTTP 代理宣告为 VPN 网络的系统 HTTP 代理（`setMtu(1500)`、`addAddress("10.111.222.1", 32)`、`addRoute("0.0.0.0", 0)`、`addDisallowedApplication(自身包名)`）；
3. **遵守系统代理的应用/浏览器**把 HTTPS `CONNECT host:port` 和普通 `http://` 请求交给 `LocalProxy`（`127.0.0.1:17890`）；
4. 规则命中的域名 → `RelayClient.openTunnel` 用 TLS 1.3 + 服务器证书 SHA-256 固定 + 令牌连接服务器，发 `OPEN`，随后 `DATA/FIN/RST` 帧转发；
5. 规则未命中的域名 → `LocalProxy` 直接连目标（手机自身网络出口），不经服务器；
6. 规则增删/修改 → 未连接时只保存本机；已连接时先发 `RULE_SYNC` 整表给服务器，成功后才更新本机与 `rules.json`，失败不改本机。

- 不安装 CA、不做 MITM；HTTPS 由浏览器与目标端到端加密。
- 不处理原始 IP 包：`tun` 的读取线程只排空 fd，不解析 IP 数据报（方案 A 不实现 TUN → 用户态 TCP/IP 栈）。
- 不迁移到 Control API：**不使用** `TYPE_API_REQUEST/RESPONSE/EVENT(10/11/12)`、`TYPE_OPEN_GLOBAL(13)`、`hello/ping/rules.*/config.get/channels.list`、`rules.changed` 广播。延迟只来自 `RelayClient.ping()`（`PING/PONG`），不是 `ControlClient.ping`。

### 与服务端权威规则的关系（重要风险）

0.3.0 服务端把规则权威放在 `server.json`，同时保留 `RULE_SYNC` 兼容。Android 每次启动 VPN（`bootstrap`）与每次已连接时的规则修改都会把**本机完整白名单（域名 + 端口，IPv4/CIDR 为空）**通过 `RULE_SYNC` 整表提交：

- 服务端会校验、热替换 `policy`、原子写回 `server.json`、递增版本并广播 `rules.changed`；
- **因此 Android 的 `RULE_SYNC` 会覆盖服务器当前规则**（包括 Windows/控制台通过控制 API 添加的规则），之后所有控制会话（含 Windows）收到 `rules.changed` 并按 Android 的整表热更新；
- 反之，Windows 通过控制 API 添加的规则，Android 下次连接/改规则时会被其本机规则整表覆盖；
- 这是旧客户端的兼容行为，不是 Android 端的 bug；若要“服务器唯一真源”，需要把 Android 迁移到控制 API（本次未做）。

## 二、组件与数据流

```text
MainActivity（WebView 容器 + ShadowBridge JS 接口 + VPN 授权/文件选择/通知权限/返回键）
  │  file:///android_asset/index.html + app.js + style.css（WebView 本地页面）
  │  JS → ShadowBridge.getState()/toggleVpn()/pickBootstrap()/pickRules()/exportRules()/
  │       addDomain()/removeDomain()/setPorts()/testNode()/setTheme()
  ▼
RelayApp（进程级状态中心：配置/日志/规则文件/统计/串行 worker/JSON 状态）
  ├─ RelayConfig（SharedPreferences "shadowrelay" 中 key shadowrelay_config_v1 的 JSON：服务器、指纹、令牌、规则、主题）
  ├─ RulesFile（filesDir/rules.json：仅 domains + ports，独立规则文件；支持导入/导出）
  ├─ RelayClient（TLS 1.3 + PinnedTrust；PING/PONG、RULE_SYNC/RULE_SYNC_RESULT、OPEN/OPEN_RESULT、DATA/FIN/RST）
  ├─ LocalProxy（127.0.0.1:17890；CONNECT/明文 HTTP；命中走隧道、未命中直连；Remote 抽象）
  └─ ShadowVpnService（前台 VPN 服务；bootstrap：ping → syncRules → startProxy → establishVpn(setHttpProxy)）
```

### 数据存储（应用私有）

| 位置 | 内容 |
| --- | --- |
| `SharedPreferences("shadowrelay")` → `shadowrelay_config_v1` | JSON：`serverHost`、`serverPort`、`tlsCertSha256`、`token`（**明文**，应用私有）、`domains[]`、`ports[]`、`theme` |
| `filesDir/rules.json` | 独立规则文件（`schemaVersion`、`kind:"shadowrelay-rules"`、`domains`、`ports`；**不含**服务器地址/指纹/令牌）；启动时优先加载并回写 prefs；导入/导出用它 |
| `filesDir/client.log` | 追加日志（最多内存保留 300 行；启动载入最近 100 行）；`stateJson().logs` 返回最近 120 行 |
| 导出文件 | `ACTION_CREATE_DOCUMENT` 让用户选择位置，默认名 `shadowrelay-rules.json`（不含令牌） |

## 三、文件索引

| 文档 | 对应源码/资源 |
| --- | --- |
| [RelayApp.md](RelayApp.md) | `android/app/src/main/java/org/shadowrelay/android/RelayApp.java`（进程状态中心） |
| [RelayConfig.md](RelayConfig.md) | `.../android/RelayConfig.java`（配置模型/校验） |
| [RulesFile.md](RulesFile.md) | `.../android/RulesFile.java`（独立 rules.json 解析/写入） |
| [RelayClient.md](RelayClient.md) | `.../android/RelayClient.java`（TLS/协议 v1 帧/PING/RULE_SYNC/OPEN/Tunnel） |
| [LocalProxy.md](LocalProxy.md) | `.../android/LocalProxy.java`（本地 HTTP 代理 + 直连） |
| [Remote.md](Remote.md) | `.../android/Remote.java`（上游抽象） |
| [ShadowVpnService.md](ShadowVpnService.md) | `.../android/ShadowVpnService.java`（方案 A VPN 前台服务） |
| [MainActivity.md](MainActivity.md) | `.../android/MainActivity.java`（WebView 容器 + JS 桥 + 系统交互） |
| [ThemeColors.md](ThemeColors.md) | `.../android/ThemeColors.java`（四主题系统栏色） |
| [Assets.md](Assets.md) | `android/app/src/main/assets/{index.html,app.js,style.css,*.png}`、`res/` |
| [Build.md](Build.md) | `android/{build.gradle,settings.gradle,gradle.properties,gradlew*}`、`app/build.gradle`、`AndroidManifest.xml`、`gradle/wrapper/`、`rules.example.json`、`android/README.md` |

## 四、构建与发布（Android）

```bash
# 环境：JDK 17（本机 .tools/jdk17）；Android SDK 35（本机 .tools/android-sdk 或 ANDROID_HOME）；Gradle 8.9 Wrapper
cd android
./gradlew assembleDebug      # Windows: gradlew.bat assembleDebug
./gradlew assembleRelease    # 自签名测试版（signingConfig signingConfigs.debug）
```

- 产物：`android/app/build/outputs/apk/debug/app-debug.apk`（包名 `org.shadowrelay.android.debug`，versionName `0.2.1-android-debug`）与 `android/app/build/outputs/apk/release/app-release.apk`（包名 `org.shadowrelay.android`，**使用 Android Debug 证书自签名**，仅测试侧载，不用于正式商店分发）。
- Wrapper：`gradle/wrapper/gradle-wrapper.properties` 指向 `https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip`，带 `distributionSha256Sum`（可改回 `services.gradle.org`）；需要网络或已有 Gradle 缓存；不能联网时可用本地 Gradle 8.9（`.tools/gradle-8.9`）替代 `./gradlew`。
- `android/local.properties`（不提交）可写 `sdk.dir=...`；Windows 下设置 `JAVA_HOME`、`ANDROID_HOME`。
- `android/README.md` 的“构建”“本机已验证项”记录：`assembleDebug`/`assembleRelease` 曾 `BUILD SUCCESSFUL`、APK badging/apksigner 检查通过、与 `ControlPayloads`/`Protocol` 逐字段核对；**开发者尚未在实体 Android 手机上完成端到端验收**（需真机测试清单见 README）。
- 发布资产：把最终构建的 debug/release APK 与其它平台产物一起上传 Release（资产命名以 lead 实际发布为准；旧发布资产名为 `ShadowRelay-0.2.1-android-debug.apk`、`ShadowRelay-0.2.1-android-release-selfsigned.apk`）。`SHA256SUMS` 由发布流程统一生成。
- 本次交付只编译/打包，不改 Android 协议与 UI。

## 五、已知边界（如实）

1. **方案 A 依赖应用遵守 Android 系统 HTTP 代理**：`VpnService.Builder.setHttpProxy` 只是“推荐”（官方文档明确说明），Chrome/Edge/系统 WebView 等通常遵守，个别 App/浏览器可能忽略；忽略代理的 App 在 VPN 开启时可能无法联网（0.0.0.0/0 被 VPN 接管但没有 TUN 协议栈转发）。
2. **不处理 UDP/QUIC/WebRTC/非 HTTP 流量**；建议在浏览器中关闭 QUIC/安全 DNS 再试。
3. **Android 10+**（API 29 才新增 `setHttpProxy`）；`minSdk 29`。
4. **旧规则模型**：本地 `rules.json` + `RULE_SYNC` 整表；无服务器权威控制 API、无全局模式/`OPEN_GLOBAL`、无热更新事件监听、无通道/配置查看；与服务端权威规则混用会互相覆盖（见上文）。
5. **不处理 IPv4/CIDR 规则**（`RULE_SYNC` 中 ipv4Cidrs 固定 0；`RulesFile` 导入忽略 `ipCidrs`）；只支持域名后缀 + 端口。
6. **直连目标不做公网/SSRF 校验**（手机本机直连由用户设备发起；规则未命中的任意域名/端口本地直连）。
7. **令牌明文保存在应用私有 `SharedPreferences`**（未用 Keystore）；release 使用 debug key 自签名；`allowBackup=false`；请勿在已 root/被调试设备上存放敏感配置。
8. **WebView 界面**（四主题：neon/frost/noir/lilac；`theme` 改变只换样式与系统栏，不断 VPN）；与桌面原生 Relay Air 无关；WebView 调试已启用（`setWebContentsDebuggingEnabled(true)`），页面只加载本地 `file:///android_asset/`；非本地资产 URL 的导航被 `WebViewClient.shouldOverrideUrlLoading` 拦截（返回 true，不由 WebView 加载，当前实现不另启动外部浏览器）。
9. **真机未验收**：README 明示未在实体 Android 设备验证 VPN 授权弹窗、系统 HTTP 代理是否被特定浏览器采纳、真机 TLS/热同步端到端；仅完成编译、签名/权限/资源检查、协议逐字段核对与 Chromium 视口截图。
10. **无自动化测试**：Android 目录没有 JUnit/仪器测试；依赖手工真机清单与编译检查。
11. **`android/README.md` 中部分历史发布说明**（如“已发布侧载 APK 请查看 v0.2.3”“服务端无需修改”）保留为旧背景；当前服务端 0.3.0 仍兼容 `RULE_SYNC`，所以旧描述对新服务端仍基本成立，但 Android 的规则模型并未升级。
