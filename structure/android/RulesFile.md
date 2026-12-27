# RulesFile.java（Android 独立规则文件 rules.json 的解析/写入）

- 路径：`android/app/src/main/java/org/shadowrelay/android/RulesFile.java`
- 所属包：`org.shadowrelay.android`
- 角色：Android 本机独立规则文件（`filesDir/rules.json`）的解析、序列化、原子写与读取；只包含域名与端口，不含服务器地址/证书指纹/令牌。可在“分流规则”页导入/导出，也兼容现有 `client-bootstrap.json`（只提取 `domains`/`ports`）。

## 一、常量与数据结构

```java
static final String FILE_NAME = "rules.json";
static final String KIND = "shadowrelay-rules";
static final int SCHEMA = 1;
private static final int MAX_FILE_BYTES = 512 * 1024;

static final class Rules {
    final ArrayList<String> domains;
    final ArrayList<Integer> ports;
}
```

文件格式（`rules.example.json` 示例）：

```json
{
  "schemaVersion": 1,
  "kind": "shadowrelay-rules",
  "domains": ["pixiv.net", "pixiv.org", "pximg.net", "youtube.com", "googlevideo.com", "example.com"],
  "ports": [443, 80]
}
```

## 二、`parse(String text)`（`throws IllegalArgumentException`）

1. `text` 为 null/空白 → `"规则文件为空"`；UTF-8 字节数 > 512 KiB → `"规则文件过大（超过 512 KiB）"`。
2. `new JSONObject(text)` 失败 → `"规则文件不是有效的 JSON 对象"`。
3. `schemaVersion = optInt("schemaVersion", 1)`；必须为 1，否则 `"不支持的规则文件版本：N"`。
4. `kind = optString("kind", "")`；`bootstrap = o.has("serverHost") && o.has("token")`；若 `kind` 非空且不是 `"shadowrelay-rules"` 且不是 bootstrap 形状 → `"不是 ShadowRelay 分流规则文件（kind=…）"`。
5. `domains` 数组必须存在（否则 `"规则文件缺少 domains 数组"`）；逐项 `optString(i, "")` → `RelayConfig.normalizeDomains(rawDomains)`（去重、至少 1、最多 256、规范化域名）。
6. `ports` 数组必须存在（否则 `"规则文件缺少 ports 数组（例如 [443, 80]）"`）；逐项 `optInt(i, 0)` → `RelayConfig.parsePorts(RelayConfig.normalizePorts(rawPorts))`（1–65535、至少 1、最多 64、升序去重）。
7. 返回 `new Rules(domains, ports)`。
8. **忽略** JSON 中的 `ipCidrs`、`token`、`serverHost` 等其它字段：作为 bootstrap 导入时只取规则，不改连接配置/令牌。

> 注意：`ports` 字段是必需的；`domains` 必须至少一个（`normalizeDomains`）。

## 三、`toJson(RelayConfig cfg)` / `write` / `read`

- `toJson(cfg)`：`JSONObject` 依次放 `schemaVersion=1`、`kind="shadowrelay-rules"`、`domains=JSONArray(cfg.domains)`、`ports=JSONArray(cfg.ports)`；`toString(2)`（缩进 2）；序列化异常包成 `IllegalStateException("规则文件序列化失败：…")`。**不输出** serverHost/token/ipCidrs。
- `write(File file, RelayConfig cfg)`：
  1. 父目录不存在则 `mkdirs()`（失败 → `IOException("无法创建规则文件目录")`）；
  2. 数据 = `toJson(cfg) + "\n"`（UTF-8）；
  3. 写临时文件 `<name>.tmp`（`FileOutputStream(tmp,false)`，`getFD().sync()`）；
  4. 若旧文件存在则 `file.delete()`（失败忽略）；
  5. `tmp.renameTo(file)`；失败则退化为直接 `FileOutputStream(file, false)` 写数据，并在 finally 删除残留 tmp。
  6. 当前实现**不是完全原子**（删除旧文件后 rename 失败会直接覆盖写）；在 Android 应用私有目录内使用。
- `read(File file)`：流式读取（8 KiB 缓冲），累计超过 512 KiB 抛 `IOException("规则文件过大（超过 512 KiB）")`；返回 UTF-8 文本。

## 四、调用关系

- **`RelayApp`**：`loadStandaloneRules()`（启动优先读 `rules.json` 并回写 prefs；不存在且 prefs 有规则则写初始化）、`saveStandaloneRules(cfg)`（规则变更后写）、`importBootstrap`（写 rulesFile）、`importRulesAsync`（`RulesFile.parse`）、`exportRulesJson`（`toJson`）。
- **`MainActivity`**：`writeRulesExport(uri)` 调 `app.exportRulesJson()` 把文本写入用户选择的 URI；`REQ_RULES_IMPORT` 读取用户选择的文件文本后交 `RelayApp.importRulesAsync`（由后者 `RulesFile.parse`）；bootstrap 文件由 `readUri` 读文本后交 `RelayApp.importBootstrap`（不是 `RulesFile.parse`）。
- **`Assets`（JS）**：只负责触发导入/导出按钮与显示；不解析规则文件（文件读写在原生侧）。
- 与桌面 `shadowrelay-client` 的旧 `RulesStore` 同名概念但**不同实现**：Android 的 `RulesFile` 只支持 domains+ports，不导入 `ipCidrs`、不兼容旧 `rules.json` 的 Java 版字段差异（仅 `schemaVersion/kind/domains/ports`）。

## 五、注意点

1. **导入/导出仅域 + 端口**：Android 方案 A 不支持 IP/CIDR；即使文件含 `ipCidrs` 也不导入/同步。
2. **已连接时导入规则**：`RelayApp.importRulesAsync` 的 `applyRules` 会先 `RULE_SYNC` 整表提交成功后才写本机与 `rules.json`；规则文件解析失败不会改本机。
3. **导入 bootstrap 规则（新建连接配置）**：`RelayApp.importBootstrap` 用 `RulesFile.write` 写规则文件，并在 `normalizeDomains` 失败（无 domains/空）时报错；bootstrap 的 `domains` 若为空会被拒绝（不像服务端 `Bootstrap.validate` 会补默认清单）。
4. **大小限制 512 KiB**：`parse` 与 `read` 均检查；`MainActivity.readUri` 也限制 512 KiB。
5. **`MAX_FILE_BYTES` 与字符串长度**：`parse` 用 UTF-8 字节数判断；`read` 用累计读取字节数；二者一致。
6. **`rules.json` 与 prefs 双写**：`RelayApp` 在启动时以 `rules.json` 为准覆盖 prefs 的 domains/ports；如果手工编辑 `rules.json` 损坏，启动会回退 prefs 并记日志。
7. **示例文件**：`android/rules.example.json` 可作为“导入规则 JSON”的样例；`kind` 必须为 `shadowrelay-rules`（或 bootstrap 形状）。
