# ServerConsole.java（服务端终端交互界面）

- 路径：`shadowrelay-server/src/main/java/org/shadowrelay/server/ServerConsole.java`
- 所属模块：`shadowrelay-server`

## 职责

Linux 服务端的中文交互式终端菜单：初始化/重新配置、前台启动服务、导出客户端导入配置、离线编辑白名单、查看配置摘要；同时提供无头运行入口 `runForeground(Path)`（`Main --run` 也用它）。它不直接操作网络协议，而是组合 `ServerSetup`、`ConfigStore`、`RelayServer`。

本次按"规则与配置的权威在服务器端"做了**最小文案与交互更新**，没有改菜单结构、没有引入新依赖。

## 本次修改点

1. **菜单项 [4] 文案**：由"修改默认白名单（…仅服务端离线管理）"改为"修改默认白名单与默认模式（域名 / IP-CIDR / 端口；离线管理，在线增删由客户端控制 API 提交）"。
2. **横幅副标题**：改为 `TLS 1.3 · 证书指纹固定 · 令牌认证 · 服务端规则`，体现服务器权威规则。
3. **初始化流程 `initializeInteractive()`**：
   - 在询问域名/CIDR/端口之后新增一问：`客户端默认工作模式（smart=按服务器规则 / global=全局模式）`，默认沿用已有配置的 `defaultMode`（新配置为 `smart`）；
   - 调用 `ServerSetup.initialize(..., defaultMode)`（带默认模式的重载）；
   - 完成信息新增一行：`默认工作模式：xxx（允许全局模式：true/false）`。
4. **导出导入配置 `exportBootstrapInteractive()`**：
   - 新增一行输出：`默认工作模式 / 允许全局模式 / rulesVersion / configVersion`；
   - 新增说明：`规则保存在服务器：客户端连接后用控制 API 读取并提交增/删，服务端保存后热更新并广播。`
5. **离线编辑白名单 `editWhitelistInteractive()`**：
   - 显示当前默认模式，并新增一问：`客户端默认工作模式（smart / global；直接回车保持不变）`；
   - 调用 5 参 `ServerSetup.updateWhitelist(configPath, domainText, cidrText, portText, modeText)`；
   - 保存结果新增输出：默认模式、`rulesVersion`、`configVersion`；
   - 文案由旧的"客户端连接时会自动 RULE_SYNC 热同步白名单；正在运行的服务端无需手动重启"改为：`规则权威在服务端：客户端通过控制 API 提交增/删，服务端保存到 server.json 后热更新并广播；旧客户端 RULE_SYNC 仍兼容。此处离线修改需重启正在运行的服务端后才会载入内存。`
6. **配置摘要 `showSummary()`**：新增输出 `默认工作模式 / 允许全局模式（OPEN_GLOBAL）` 与 `rulesVersion / configVersion`。

## 未改动的部分

- 菜单编号与选项（1–5、0）保持不变；`startInteractive()`、`runForeground()`、`ask()`、密码/令牌输入方式不变。
- `runForeground(configPath)` 仍按 `ServerSetup.load → Log.configure → new RelayServer(dir, config, absolute) → start → await → close` 启动服务端，并注册 JVM 关闭钩子；控制 API 与 `OPEN_GLOBAL` 的启用不需要额外开关（由 `server.json` 的 `defaultMode` / `policy.allowGlobal` 决定，后者默认 `true`）。

## 调用关系

- `Main`：默认与 `--menu` 进入 `new ServerConsole(configPath).runMenu()`；`--run` 调用 `ServerConsole.runForeground(configPath)`。
- `ServerSetup`：`load`、`initialize(7 参)`、`updateWhitelist(5 参)`、`writeBootstrap`、`fingerprint`、`parseDomains/parseCidrs/parsePorts`、`baseDir`。
- `RelayServer`：`runForeground` 中创建并启动。
- `Log`：配置日志级别与文件。

## 错误处理

- `runMenu` 对每个菜单操作捕获 `Exception`，打印 `操作失败：<message>` 后回到菜单，不退出进程。
- 交互输入非法（端口格式错误、空公网地址、非法域名/端口/模式）由 `ServerSetup`/`ServerConfig.validate` 抛 `IllegalArgumentException`，由菜单统一打印；初始化校验失败发生在证书/令牌轮换之前，不会破坏现有凭据（`ServerSetup.initialize` 在 `validate` 通过后才生成新证书与令牌）。
- `ask(prompt, defaultValue)` 遇到 EOF 或读异常时返回默认值，避免非交互管道调用卡死。

## 与其他模块的契约

- 菜单 [4] 写入的 `defaultMode` / 白名单与在线控制 API 写的是同一个 `server.json` 与同一套版本号，因此重启后 `ping` / `config.get` / `rules.list` 返回的版本与模式与离线编辑结果一致。
- `ServerConsole` 不感知 `RelayServer` 运行中的内存状态：离线编辑不触发热更新，也不广播事件（见 `structure/server/ServerSetup.md`）。
- 交互输出为中文 UTF-8，测试或脚本解析菜单时依赖方括号编号（`[0]`–`[5]`）与 `ask` 的 `[默认值]` 格式，本次未改这些格式。
