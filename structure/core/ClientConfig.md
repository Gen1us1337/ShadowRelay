# ClientConfig.java（客户端本地配置模型与校验：Wintun 模式）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/config/ClientConfig.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.config`）
- 本次改动：`mode` 默认值改为 `"wintun"`；`validate()` 允许 `wintun` 模式下本地规则为空（规则由服务器权威提供）；新增/保留用于连接信息、令牌文件、超时与帧长的字段；旧的 `browser-proxy` 模式继续兼容旧客户端/旧终端路径。

## 一、职责

`ClientConfig` 是 `%APPDATA%\ShadowRelay\client.json`（Linux：`~/.config/shadowrelay/client.json`）的可读 JSON 模型，负责：

- **连接信息**：服务器地址、端口、TLS 证书 SHA-256 指纹；
- **本地传输参数**：本地代理监听地址/端口、连接/空闲超时、最大并发、帧字节数、日志级别/路径、令牌文件相对路径；
- **历史兼容字段**：`rules`、`transparent` 仍保留在模型里，供旧 `browser-proxy` 路径与 `ClientApp` 使用；新入口 **不把这些字段当规则权威**（见第四节）。

对应文件由 `ConfigStore<ClientConfig>` 读写（严格 JSON、原子写盘、`.bak` 备份）；`RelayController` 不在连接/规则变化时把服务器规则写回 `client.json`，只在 `importBootstrap`/`updateConnection` 时保存连接信息与令牌路径。

## 二、字段与默认值

```jsonc
{
  "schemaVersion": 1,
  "mode": "wintun",                       // 本次修改：默认由 browser-proxy 改为 wintun
  "server": { "host": "", "port": 8443, "tlsCertSha256": "" },
  "auth": { "tokenFile": "secrets/client.token" },
  "proxy": { "listenHost": "127.0.0.1", "listenPort": 17890, "autoConfigureSystemProxy": true },
  "rules": { "domains": [ /* 默认域名清单，见下 */ ], "ports": [443, 80] },
  "transparent": { "enabled": false, "ipCidrs": [] },
  "timeouts": { "connectMs": 10000, "idleMs": 300000 },
  "limits": { "maxConnections": 256, "frameBytes": 32768 },
  "logging": { "level": "INFO", "file": "logs/client.log" }
}
```

| 嵌套类 | 字段 | 默认 | 说明 |
| --- | --- | --- | --- |
| `Server` | `host` | `""` | 服务器公网 IP 或域名（不能带协议/端口/路径）；`normalizeConnectHost` 归一化 |
| | `port` | `8443` | 1–65535 |
| | `tlsCertSha256` | `""` | 64 位十六进制 SHA-256（`Hashes.normalizeFingerprint`） |
| `Auth` | `tokenFile` | `"secrets/client.token"` | 相对 `configDir` 的令牌文件路径；实际位置由 `RelayController.tokenFile()` 解析为 `configDir.resolve(relative).normalize()` |
| `Proxy` | `listenHost` | `"127.0.0.1"` | 必须为回环地址（`InetAddress.getByName` 后 `isLoopbackAddress()`） |
| | `listenPort` | `17890` | 本地代理监听端口；`RelayController.connect()` 端口冲突时会在本次连接回退随机空闲端口，但不写回本字段 |
| | `autoConfigureSystemProxy` | `true` | **新入口不读取/不写入系统代理**；仅为旧 `ClientApp` 保留的兼容字段 |
| `Rules` | `domains` | `DEFAULT_DOMAINS` | 新配置继承历史内置域名清单；新入口 `applyConnection` 会清空本地规则，运行时用服务器快照填副本 |
| | `ports` | `[443, 80]` | 历史默认；同一说明 |
| `Transparent` | `enabled` | `false` | 旧 WinDivert 透明 IP 模式开关（当前不经新入口使用） |
| | `ipCidrs` | `[]` | 旧透明 IP/CIDR 规则，最多 256 条且互不重叠 |
| `Timeouts` | `connectMs` | `10000` | 1 000–120 000；连接/握手超时，也是 UDP 直连 DNS 的超时上限 |
| | `idleMs` | `300000` | 5 000–86 400 000；中继空闲超时 |
| `Limits` | `maxConnections` | `256` | 1–10 000 |
| | `frameBytes` | `32768` | 1 024–65 535；数据帧单帧上限 |
| `Logging` | `level` | `"INFO"` | `Log.parseLevel` 归一；`RelayController.open` 调 `Log.configure(level, configDir.resolve(logging.file).normalize())` |
| | `file` | `"logs/client.log"` | 相对 `configDir`，不能为空 |

`DEFAULT_DOMAINS` 是 `public static final List<String>`，涵盖 Pixiv、YouTube（含 `googlevideo.com`、`ytimg.com`、`gstatic.com`、`googleapis.com`、`googleusercontent.com`）、Google 账号/Gmail、Spotify、TikTok 国际版及字节跳动海外服务、Yandex 国际版、Pornhub、Instagram/Facebook、X/Twitter、Telegram Web/CDN、Discord。它用于 `new ClientConfig()` 的默认值与旧 `browser-proxy`/`Bootstrap.validate` 的缺省规则；**新架构下服务器 `server.json` 的规则集才是权威**。

## 三、`validate()` 行为（逐项）

`validate()` 是**原地规范化**（修改本对象字段）并校验，返回 `this`；任何非法输入抛 `IllegalArgumentException`。

1. `schemaVersion != 1` → `"不支持的配置版本: N"`。
2. `mode` 只允许 `"wintun"` 或 `"browser-proxy"`（区分大小写，见注意点）；`boolean wintun = "wintun".equals(mode)`。
3. `server` 不能为 null；`server.host = normalizeConnectHost(server.host)`；`checkPort(server.port, "服务器端口")`；`server.tlsCertSha256 = Hashes.normalizeFingerprint(...)`（去空格/冒号/短横线、转小写、必须 64 hex）。
4. `auth.tokenFile` 不能为空、必须是合法 `Path`；保存去空白后的值。
5. `proxy.listenHost` trim 后解析，非回环抛 `"本地代理只允许监听回环地址"`；`proxy.listenPort` 1–65535。
6. `rules` 与 `rules.domains/ports` 不能为 null；域名逐个 `HostRules.normalizeDomain` 并用 `LinkedHashSet` 去重；端口逐个 `checkPort` 并用 `TreeSet` 去重升序。
7. **本次改动的条件**：仅在 `!wintun`（即 `browser-proxy`）时要求 `ports` 非空（`"至少需要允许一个目标端口"`）以及 `domains` 或 `ipCidrs` 至少一个（`"至少需要配置一个分流域名或一条透明 IP/CIDR 规则"`）；`wintun` 允许 `rules` 为空列表。
8. `transparent` 为 null 时新建；`ipCidrs` 为 null 报错；逐个 `IpRules.normalizeCidr` 去重；超过 256 条报 `"透明 IP/CIDR 规则最多 256 条"`；两两检查 CIDR 重叠（`comparedCidrsOverlap`）并拒绝。
9. 超时/限额范围：`connectMs` 1 000–120 000；`idleMs` 5 000–86 400 000；`maxConnections` 1–10 000；`frameBytes` 1 024–65 535。
10. `logging.file` 非空；`logging.level = Log.parseLevel(logging.level).name()`；`logging.file` trim。

静态辅助：

- `normalizeConnectHost(String raw)`：trim；空 → `"请填写香港服务器的公网 IP 或域名"`；长度 > 253、含 `://`、`/`、空格、`\t`、`\r`、`\n`、`@` → `"服务器地址格式非法（只填写 IP 或域名，不要带端口和协议）"`；去掉 IPv6 方括号；转小写。**不在这里做 DNS 解析或公网校验**。
- `checkPort(int port, String label)`：1–65 535，否则 `label + "必须在 1–65535 之间"`。
- `checkRange(int value, int min, int max, String label)`。

## 四、新架构下 `client.json` 的准确语义（重要）

| 内容 | 是否写入 `client.json` | 说明 |
| --- | --- | --- |
| 服务器 host / port / 证书指纹 | 是 | `RelayController.applyConnection` 写入并 `validate()`/`ConfigStore.save` |
| 令牌 | **否** | 独立文件 `secrets/client.token`（路径由 `auth.tokenFile` 决定）；`TokenStore.save/load`；`client.json` 只有相对路径 |
| 服务器规则（域名/端口/IP-CIDR） | **否** | `applyConnection` 清空 `rules.domains/ports` 与 `transparent.ipCidrs`；连接时把服务器快照填入**内存副本** `attemptConfig` 交给 `LocalProxyServer`，不写回文件；规则增删只走控制 API，不改 `client.json` |
| 服务器配置（默认模式、并发、超时等） | **否** | `RelayController.serverConfig` 仅内存缓存，来自 `ControlClient.configGet()`；`client.json` 的 `timeouts/limits` 只是本机兜底值 |
| 本地代理监听端口 | 是（`proxy.listenPort`） | 默认 17890；端口冲突时临时回退随机端口，不写回 |
| 界面主题 | 否 | 在单独的 `relay-ui.json`（`RelayUiPreferences`） |
| 旧 `rules` / `transparent` / `proxy.autoConfigureSystemProxy` | 字段仍在模型中 | 只为兼容旧 `browser-proxy`/`ClientApp`/旧 `rules.json` 路径，新 Windows GUI 入口不使用它们作为规则来源，也不写系统代理 |

> 权威规则只在服务器 `server.json`；客户端没有规则文件，也没有本地规则副本。`RelayController.copyConfig()` 通过 JSON 往返复制当前配置；`ClientConfig.validate()` 被调用在副本上，不会把服务器规则写回磁盘。

## 五、调用关系

- **`RelayController.open(configPath)`**：`new ConfigStore<>(ClientConfig.class, absolute).load()`；有配置则 `validate()`；没有则新建 `ClientConfig` 并设 `mode="wintun"`、清空本地 `rules`；配置目录用于 `Log.configure`、令牌文件、`RelayUiPreferences`。
- **`RelayController.importBootstrap / updateConnection / applyConnection`**：校验连接字段后 `copyConfig()` → 清空本地规则/CIDR → 设 `mode="wintun"` → `validate()` → `TokenStore.save` + `saveConfig`（`store.save`）。
- **`RelayController.connect()`**：每次连接构造 `attemptConfig = copyConfig()`，填入服务器规则快照、必要时回退代理端口、`validate()`，传给 `LocalProxyServer` 与 `WindowsTunEngine`（端口）——不写回 `client.json`。
- **`LocalProxyServer`**：构造时 `validate()`；`updateRules(ClientConfig)` 也 `validate()`。
- **`TunnelClient` / `ControlClient`**：读取 `server`、`timeouts`、`limits` 字段（不修改配置）。
- **`ClientApp`（旧）**：使用 `proxy.autoConfigureSystemProxy`、`transparent`、`rules` 等旧路径；`ClientApp` 仍由 `Main --menu`/非 Windows 启动。

## 六、错误处理与常见坑

| 场景 | 结果 |
| --- | --- |
| 旧版 `client.json` 没有 `mode` 字段 | 反序列化后默认 `"wintun"`（新默认）；若旧配置没有服务器信息，`serverConfigured()` 为 false，界面进入首次启用引导 |
| `mode` 写成 `"Wintun"` / `"smart"` | `validate()` 拒绝（只认小写 `wintun` / `browser-proxy`） |
| 指纹带冒号/空格/短横线 | `Hashes.normalizeFingerprint` 自动清理并转小写；非 64 hex 拒绝 |
| `proxy.listenHost` 为 `0.0.0.0` 或局域网 IP | 拒绝：本地代理只允许回环 |
| `browser-proxy` 模式清空 `rules` | 拒绝；`wintun` 模式允许清空，因为规则来自服务器 |
| 本地 `rules.ports` 为空且智能模式 | `validate()` 通过，但 `LocalProxyServer.isAllowed` 永远 false → 所有域名直连；正常连接会由服务器快照填端口 |
| `transparent.ipCidrs` 重叠 | 拒绝并提示合并/移除重叠项；新入口不启用透明模式 |
| `limits.frameBytes` 小于服务器规则事件的 API 帧 | 不相关：`FrameIO` 对 API 帧固定 32 KiB 上限（`Protocol.MAX_API_PAYLOAD`），不受 `frameBytes` 影响 |

## 七、与其他模块的契约

- `ClientConfig` 字段名是 `client.json` 的稳定契约；改字段需同步 `RelayController`、`ClientApp`、`LocalProxyServer`、`TunnelClient`、`ControlClient`、`ConfigStore` 与本文档。
- `DEFAULT_DOMAINS`、`normalizeConnectHost`、`checkPort`、`checkRange` 被 `Bootstrap`、`RelayController`、`ClientConfig` 自身与旧 `ClientApp` 使用。
- 新入口对 `client.json` 只写连接字段、清空后的 `rules`、`transparent.ipCidrs`、`auth.tokenFile`；令牌与主题分别在独立文件（`secrets/client.token`、`relay-ui.json`）。
