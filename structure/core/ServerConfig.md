# ServerConfig.java（服务端配置模型，新增默认模式与版本号）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/config/ServerConfig.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.config`）

## 职责

服务端 `server.json` 的 Java 模型与校验入口。字段用 public 字段直接映射 JSON（`JsonSupport` 的 ObjectMapper，UTF-8、两空格缩进、拒绝未知字段）；`validate()` 做规范化并返回 `this`，在加载、初始化、控制 API 每次写盘前都会被调用。本文件是"规则与配置保存在服务器"的数据基础：域名 / IP-CIDR / 端口白名单，以及默认工作模式与两个修订号都持久化在 `server.json` 中。

## 本次新增的字段

| 字段 | 类型 | 默认值 | 含义 |
| --- | --- | --- | --- |
| `defaultMode` | `String` | `"smart"`（`ServerConfig.MODE_SMART`） | 服务器建议的客户端默认工作模式：`smart` = 按服务器规则；`global` = 客户端默认用 `OPEN_GLOBAL` 走全局转发。随 `ping`/`hello`/`config.get` 返回 |
| `rulesVersion` | `long` | `1` | 规则修订号。域名 / IP-CIDR / 端口规则集每成功变化一次 +1（控制 API `rules.add/remove`、兼容 `RULE_SYNC`、`ServerSetup` 离线白名单编辑/重新初始化）。客户端据此判断本地缓存规则是否过期 |
| `configVersion` | `long` | `1` | 配置文件修订号。每次成功持久化 `server.json` 变更 +1（规则变化、默认模式、公网地址、重新初始化等） |
| `Policy.allowGlobal` | `boolean` | `true` | 是否允许客户端通过 `OPEN_GLOBAL` 跳过域名/端口/CIDR 白名单。关闭后 `OPEN_GLOBAL` 一律 `FORBIDDEN_TARGET`；普通 `OPEN` 始终仍按白名单校验（`RuleState` 与 `RelayServer.isGlobalAllowed()` 读取它） |

另新增两个 public 常量：`MODE_SMART = "smart"`、`MODE_GLOBAL = "global"`，供 `ServerSetup`、`ServerConsole`、`Main`、`RelayServer` 引用，避免散落字符串字面量。

`Policy` 的原有字段保持不变：`allowedDomainSuffixes`（默认 `ClientConfig.DEFAULT_DOMAINS`）、`allowedIpCidrs`（默认空）、`allowedPorts`（默认 `[443, 80]`）。

## validate() 的新增逻辑

在原有 `schemaVersion`、`listen`、`publicHost/publicPort` 检查之后、TLS/认证/策略检查之前加入：

```java
if (defaultMode == null || defaultMode.isBlank()) {
    defaultMode = MODE_SMART;                    // 缺省或空白回退为 smart
}
defaultMode = defaultMode.trim().toLowerCase(Locale.ROOT);
if (!defaultMode.equals(MODE_SMART) && !defaultMode.equals(MODE_GLOBAL)) {
    throw new IllegalArgumentException("defaultMode 只能是 smart 或 global: " + defaultMode);
}
if (rulesVersion < 1) {
    throw new IllegalArgumentException("rulesVersion 必须大于等于 1");
}
if (configVersion < 1) {
    throw new IllegalArgumentException("configVersion 必须大于等于 1");
}
```

- 传入 `"  GLOBAL "` 之类的值会被规范化为 `"global"`；非法值抛 `IllegalArgumentException`，调用方（`RelayServer.start`、`ServerSetup`、控制 API `validateAndSaveRules`）据此拒绝加载或回滚。
- 版本号必须是 ≥1 的整数；`0` 或负数视为配置错误。

原有的策略校验全部保留：域名用 `HostRules.normalizeDomain` 规范化去重；CIDR 用 `IpRules.normalizeCidr` 规范化去重且最多 256 条；端口用 `ClientConfig.checkPort` 校验、去重升序、至少一个；域名与 IP/CIDR 不能同时为空（错误消息"至少需要允许一个目标域名或 IP/CIDR"——`rules.remove` 删除最后一个域名时依赖此校验拒绝并回滚）。因此 `defaultMode=global` 时白名单仍必须合法（smart 模式随时可切回）。

`allowGlobal` 不参与交叉校验：允许 `defaultMode="global"` 且 `allowGlobal=false` 的配置存在（此时客户端发 `OPEN_GLOBAL` 会收到 `FORBIDDEN_TARGET`，管理员可通过控制台或 `--default-mode` 调整）。

## 旧 server.json 兼容性

- 配置由 Jackson 直接绑定 public 字段：**旧文件缺少新字段时，字段初始值生效**（`defaultMode="smart"`、`rulesVersion=1`、`configVersion=1`、`allowGlobal=true`），无需迁移脚本；读入并保存一次后新字段自动写入 JSON。
- `ServerConfig` 仍保留 `schemaVersion = 1`，没有因为新增字段升级版本号；`validate()` 只接受 `schemaVersion == 1`。
- 已有字段的顺序与默认值未改动，`Bootstrap`（客户端导入文件，lead 维护）不包含这些新字段，保持旧客户端可导入。

## 调用关系

- **加载**：`ServerSetup.load` / `ServerSetup.initialize` / `RelayServer` 构造器（`config.validate()`）读入并校验。
- **修改与持久化**：
  - `RelayServer` 在 `policyLock` 内改 `config.policy.*`、`config.rulesVersion`、`config.configVersion`，调用 `config.validate()` 后用 `ConfigStore.save(config)` 原子写回 `configFile`（默认 `baseDir/server.json`），失败时由 `restoreRulesLocked` 恢复旧值。
  - `ServerSetup` 离线操作：`initialize`（新配置版本=1，已存在配置的两个版本各 +1）、`updateWhitelist` / `updateDomains`（两个版本各 +1）、`updateDefaultMode` / `updatePublicHost`（仅 `configVersion` +1）。
- **只读消费**：`RelayServer.pingData/helloData/configData/snapshotLocked` 把 `defaultMode`、`rulesVersion`、`configVersion`、白名单读给控制 API；`isGlobalAllowed()` 读 `policy.allowGlobal`。

## 错误处理

- 非法输入一律 `IllegalArgumentException`，错误消息为中文、可直接展示给管理员/客户端（如 `defaultMode 只能是 smart 或 global: turbo`、`rulesVersion 必须大于等于 1`）。
- `RelayServer` 控制 API 把校验失败映射为 `BAD_REQUEST` 并回滚内存与磁盘；`ServerSetup` 校验失败时不写盘；`validate()` 不吞异常。

## 与其他模块的契约

- **版本号语义**（客户端与服务端共同依赖）：
  - `rulesVersion` 只在规则集（domains / ipCidrs / ports）实际变化时递增；
  - `configVersion` 在每次成功持久化的配置变更时递增，包含规则变化；
  - 两者都单调不减、初始为 1，随 `server.json` 持久化，重启后保留。
- **`Policy.allowGlobal`** 只影响 `OPEN_GLOBAL`（13 号帧）；`OPEN` 的白名单判定不变。
- 修改字段名/类型会破坏客户端 `ControlClient` 对 `PingData`/`ConfigData` 的消费，需同步 `ApiMessages.md` 与 lead。
