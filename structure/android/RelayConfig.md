# RelayConfig.java（Android 连接/规则/主题配置模型与校验）

- 路径：`android/app/src/main/java/org/shadowrelay/android/RelayConfig.java`
- 所属包：`org.shadowrelay.android`
- 角色：Android 客户端的可序列化配置（服务器地址/端口/证书指纹/令牌/规则/主题）与校验函数。**仍为旧模型**：规则（domains/ports）保存在本机，通过 `RULE_SYNC` 推给服务器；不含控制 API 的 `defaultMode`/版本/配置副本。

## 一、字段与存储

```java
static final String PREF_KEY = "shadowrelay_config_v1";
String serverHost = "";
int serverPort = 8443;
String tlsCertSha256 = "";
String token = "";
ArrayList<String> domains = new ArrayList<>();
ArrayList<Integer> ports = new ArrayList<>(Arrays.asList(443, 80));
String theme = "neon";          // neon | frost | noir | lilac
```

- 保存位置：`SharedPreferences("shadowrelay", MODE_PRIVATE)` 中的字符串键 `shadowrelay_config_v1`，值为 JSON（`serverHost/serverPort/tlsCertSha256/token/domains/ports/theme`）。
- **`token` 以明文存于应用私有 SharedPreferences**（README 也说明未用 Keystore）；不写日志；APK `allowBackup=false`。
- `load(SharedPreferences sp)`：`raw == null` 返回默认对象；否则解析 JSON，逐字段 `optString/optInt`；`domains`/`ports` 缺失为空；`ports` 为空时补 `[443, 80]`；`theme` 不是四主题之一时回退 `"neon"`；JSON 解析异常整体忽略（保留默认值）。
- `save(SharedPreferences sp)`：写上述 7 个字段（含 token）到 JSON 并 `apply()`；异常忽略。
- `copy()`：逐字段复制（`domains`/`ports` 新 `ArrayList`），用于候选配置修改。
- `isTheme(name)`：只接受 `neon`、`frost`、`noir`、`lilac`（区分大小写）。
- `isConfigured()`：`serverHost` 非空、`serverPort` 1–65535、`tlsCertSha256` 匹配 `[0-9a-fA-F]{64}`、`token` 非空、`domains` 非空、`ports` 非空——全部满足才 true。

## 二、规范化/校验函数（静态）

| 函数 | 行为 | 失败消息 |
| --- | --- | --- |
| `normalizeHost(raw)` | `raw` 为 null 报错；trim + 小写；空、含 `://`、`/`、空格、`\t`、`\n`、`@` 均拒绝 | `"服务器地址不能为空"` / `"服务器地址应是 IP 或域名，不带 http:// 与端口"` |
| `normalizeFingerprint(raw)` | 去掉所有非 hex 字符（`replaceAll("[^0-9a-fA-F]", "")`）并转小写；长度必须 64 | `"证书指纹不能为空"` / `"证书 SHA-256 指纹应为 64 位十六进制"` |
| `normalizeDomain(raw)` | trim+小写；去掉开头 `*.`；去尾点（多个）；空/长度 >253/含 `://`、`/`、`:`、空格、`\t`、`\n`、`..`/不匹配 `[a-z0-9][a-z0-9.-]*[a-z0-9]`/纯数字点（`[0-9.]+`，拒绝 IPv4 字面量）→ 拒绝 | `"域名不能为空"` / `"域名格式不正确：<raw>"` |
| `normalizeDomains(List)` | null → 拒绝；逐个 `normalizeDomain` 后放入 `LinkedHashSet`（去重、保序）；空 → 拒绝；>256 → 拒绝 | `"至少保留一个域名"` / `"域名规则最多 256 条"` |
| `parsePorts(String text)` | null → 拒绝；按 `[,\s]+` 分割；每段必须为整数且在 1–65535；放入 `TreeSet`（升序去重）；空 → 拒绝；>64 → 拒绝 | `"至少填写一个端口"` / `"端口必须是数字：<part>"` / `"端口必须在 1–65535 之间：<port>"` / `"端口最多 64 个"` |
| `normalizePorts(List<Integer>)` | 用逗号连接成字符串（给 `parsePorts` 复用/日志展示；不校验） | — |

注意：`normalizeDomain` 拒绝 IPv4 字面量（与桌面 `HostRules.normalizeDomain` 类似）；Android 只支持域名后缀 + 端口规则，不支持 IP/CIDR（`RulesFile.parse` 会忽略 `ipCidrs`）。

## 三、调用关系

- **`RelayApp`**：`RelayConfig.load(prefs)`、`save`、`copy`、`isConfigured`、`isTheme`、`normalizeHost/normalizeFingerprint/normalizeDomains/parsePorts/normalizePorts`（`importBootstrap`、规则增删/端口修改、`importRulesAsync`、`testNodeAsync`、`stateJson`）。
- **`RulesFile`**：`parse` 使用 `normalizeDomains`、`normalizePorts`+`parsePorts`；`toJson(RelayConfig)` 读取 `domains/ports`。
- **`MainActivity`**：`app.config().theme`（系统栏）；`app.config().domains/ports`（导出提示、导入 toast）；不直接调用规范化（经 `RelayApp`/`RulesFile`）。
- **`ShadowVpnService`**：`cfg.isConfigured()`、`cfg.domains.size()`（通知文案）；`RelayClient` 使用字段（host/port/fingerprint/token/domains/ports）。
- **`LocalProxy`**：读取 `cfg.ports`/`cfg.domains` 做规则匹配。
- **`Assets`（JS）**：前端也有一份 `validateDomain`/`validatePorts` 仅用于即时提示；最终校验以 Java 侧为准。

## 四、注意点与常见坑

1. **两套字段存储**：`RelayConfig`（prefs）与 `RulesFile`（`filesDir/rules.json`）都保存 domains/ports；`RelayApp` 启动时 `rules.json` 优先并回写 prefs；修改规则时两者都写。不要只改一处。
2. **`normalizeFingerprint` 较宽松**：会删除任何非 hex 字符（包括 `-`、`:`、空格以外的怪异字符也会被删掉再检查 64 位）；桌面 `Hashes.normalizeFingerprint` 只去空格/冒号/短横线。输错字符可能被“修正”而不是报错；生成 bootstrap 时以服务端指纹为准。
3. **域名大小写/通配符**：`normalizeDomain` 自动转小写、去 `*.` 与尾点；纯数字点（IPv4）被拒；域名含下划线/中文会被正则拒绝（与桌面 `HostRules` 的 IDN 处理不同）。
4. **`parsePorts` 输入来自用户文本**：前端 `validatePorts` 也做同样校验；Java 侧仍是最终防线。
5. **主题只四种**：旧 Android WebView 四主题；与桌面 `RelayAirTheme` 的 light/dark 无关；`theme` 非法时回退 `neon`。
6. **无默认域名清单**：新配置 `domains` 为空 → `isConfigured()` false（需导入 bootstrap/规则）；`ports` 默认 `[443,80]`。
7. **令牌明文**：修改 `save`/`load` 格式时注意与旧版本兼容（prefs 中 JSON；旧字段缺失时有默认值）。
8. **`serverHost` 不做 DNS/公网校验**：只做格式校验；连接时由 `RelayClient.connectTls` 解析（系统 DNS）。
