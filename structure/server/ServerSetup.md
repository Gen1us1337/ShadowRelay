# ServerSetup.java（服务端初始化与离线配置管理）

- 路径：`shadowrelay-server/src/main/java/org/shadowrelay/server/ServerSetup.java`
- 所属模块：`shadowrelay-server`

## 职责

服务端离线管理工具类（静态方法集合）：加载/初始化 `server.json`、生成与轮换证书和客户端令牌、生成客户端导入文件 `client-bootstrap.json`、离线修改白名单 / 默认工作模式 / 公网地址。所有操作最终都通过 `ConfigStore` 以"临时文件 + fsync + `.bak` + 原子移动"方式写入配置；失败不留下半成品。

本次改动让它与在线控制 API 共用同一套版本与默认模式语义：**规则与配置的权威在服务器端**，离线编辑 `server.json` 同样维护 `rulesVersion` / `configVersion` / `defaultMode`。

## 本次修改的方法

### 1. `initialize(...)`：新增带 `defaultMode` 的重载

```java
public static ServerConfig initialize(Path configPath, String publicHost, int listenPort,
                                      List<String> domains, List<String> ipCidrs,
                                      List<Integer> allowedPorts) throws Exception   // 委托给下面的重载，defaultMode=null
public static ServerConfig initialize(Path configPath, String publicHost, int listenPort,
                                      List<String> domains, List<String> ipCidrs,
                                      List<Integer> allowedPorts, String defaultMode) throws Exception
```

- 保留旧签名（`Main`、`ServerConsole` 的旧调用方式仍可用），新重载多一个可选 `defaultMode`（null/空白表示沿用已有配置；新配置默认 `smart`）。
- 版本号处理：
  - 配置不存在或旧文件无法解析（按全新初始化处理）：`rulesVersion = 1`、`configVersion = 1`；
  - 成功加载已有配置后重新初始化（会轮换证书 + 令牌并整体替换白名单，视为规则已变化）：`rulesVersion = max(1, 旧值) + 1`、`configVersion = max(1, 旧值) + 1`。
- 保留原有行为：保留超时/限额/策略等已有字段；校验公网地址、监听端口、至少一个域名或 IP/CIDR；校验通过后才生成证书、保存令牌、写 `server.json` 与 `client-bootstrap.json`。若 `defaultMode` 非法，`config.validate()` 在生成证书之前抛 `IllegalArgumentException`，不轮换凭据、不改文件。

### 2. `updateWhitelist(...)`：新增 `defaultMode` 重载

```java
public static ServerConfig updateWhitelist(Path configPath, String domainText, String ipCidrText,
                                           String portText) throws IOException              // 委托给下面的重载，defaultMode=null
public static ServerConfig updateWhitelist(Path configPath, String domainText, String ipCidrText,
                                           String portText, String defaultMode) throws IOException
```

- 替换完整白名单（域名/CIDR/端口），可选同时修改默认工作模式；
- 成功后 `rulesVersion` 与 `configVersion` 各 +1 再写盘；`config.validate()` 失败（例如非法模式、清空所有规则、非法端口）时不写盘、文件保持原样、内存对象被丢弃；
- 旧签名保持行为兼容（只递增版本，不涉及模式）。

### 3. `updateDomains(...)`

- 只替换域名列表，但属于规则集变化：`rulesVersion` 与 `configVersion` 各 +1 后校验并写盘。

### 4. `updateDefaultMode(Path, String)`（新增）

- 只修改默认工作模式（`smart` / `global`，由 `ServerConfig.validate` 规范化与校验）；成功时仅 `configVersion +1`、`rulesVersion` 不变；空白或非法值抛 `IllegalArgumentException` 且不写盘。

### 5. `updatePublicHost(...)`

- 只改公网地址，仅 `configVersion +1`。

### 未改动的方法

`load`、`baseDir`、`writeBootstrap`、`fingerprint`、`parseDomains`、`parseCidrs`、`normalizeDomains`、`normalizeCidrs`、`parsePorts`、`normalizePorts` 保持原有实现。`writeBootstrap` 生成的 `client-bootstrap.json` 结构未改（`Bootstrap` 不在本次修改范围），旧客户端仍可导入。

## 版本递增语义一览

| 操作 | 是否改规则集 | `rulesVersion` | `configVersion` |
| --- | --- | --- | --- |
| `initialize`（全新） | 初始化 | 1 | 1 |
| `initialize`（重新初始化） | 是 | +1 | +1 |
| `updateWhitelist`（含带 defaultMode 重载） | 是 | +1 | +1 |
| `updateDomains` | 是 | +1 | +1 |
| `updateDefaultMode` | 否 | 不变 | +1 |
| `updatePublicHost` | 否 | 不变 | +1 |

（在线路径中，控制 API `rules.add/remove` 与 `RULE_SYNC` 的版本语义与此一致：规则变化两个版本各 +1，见 `structure/core/RelayServer.md`。）

## 调用关系

- `Main`：`--init` 调用 7 参 `initialize`（`--default-mode` 可传入）；只带 `--default-mode`（不带 `--init`）时调用 `updateDefaultMode`；`--print-bootstrap` 调用 `writeBootstrap`。
- `ServerConsole`：菜单 [1] 初始化交互调用 7 参 `initialize`；菜单 [4] 离线编辑调用 5 参 `updateWhitelist`；菜单 [3] 导出调用 `writeBootstrap`；`--run` / 菜单 [2] 的 `runForeground` 调用 `load`。
- `ConfigStore`：所有读写都经它完成，`load()` 返回空时 `load(Path)` 抛 `IOException("尚未初始化服务端配置：...")`。
- `ServerConfig.validate()`：每次写盘前调用，负责新字段的规范化与校验。

## 错误处理

- 所有参数/配置错误都是 `IllegalArgumentException`，消息为中文可直接打印（如"至少需要允许一个域名或一条 IP/CIDR 规则"、"defaultMode 只能是 smart 或 global"）；
- 文件系统错误以 `IOException` 抛出，由 `Main`/`ServerConsole` 捕获并显示"启动失败/操作失败：..."；
- 注意：离线编辑写的是磁盘上的 `server.json`。如果服务端进程正在运行，其内存中的 `RelayServer.config` 不会自动重新加载——需要重启服务端后生效；运行期间通过客户端控制 API 提交的规则变更则由服务端实时持久化并热更新（并可能覆盖离线写入）。这一语义已写入 `ServerConsole` 的提示文案。

## 与其他模块的契约

- `server.json` 字段与 `structure/core/ServerConfig.md` 一致，新字段（`defaultMode` / `rulesVersion` / `configVersion` / `policy.allowGlobal`）缺失时按默认值加载，旧配置无需迁移。
- 初始化仍会生成/覆盖 `client-token.txt`、`client-bootstrap.json`、证书与私钥，并保留原有文件权限设置（`FilePermissions.ownerReadWrite`）。
