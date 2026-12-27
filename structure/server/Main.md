# Main.java（服务端命令行入口）

- 路径：`shadowrelay-server/src/main/java/org/shadowrelay/server/Main.java`
- 所属模块：`shadowrelay-server`

## 职责

服务端可执行入口：解析命令行参数，分发到交互菜单（默认/`--menu`）、前台运行（`--run`）、非交互初始化/轮换凭据（`--init --host ...`）、重新导出客户端导入文件（`--print-bootstrap`）以及版本/帮助输出。所有异常统一打印中文错误并返回非零退出码。

## 本次修改点

1. 新增参数 `--default-mode <smart|global>`：
   - 与 `--init` 同用时作为新配置的默认工作模式传给 `ServerSetup.initialize(..., defaultMode)`（缺省/不传时沿用已有配置或默认 `smart`）；
   - 不与 `--init` 同用时（`--default-mode` 单独出现）：加载已有 `server.json`，调用 `ServerSetup.updateDefaultMode(configPath, defaultMode)` 仅修改默认模式（`configVersion +1`），打印 `默认工作模式已更新：xxx（configVersion=N）` 后返回 0；
   - 该分支位于 `--print-bootstrap` 之后、`--run` 之前，可与 `--config <路径>` 搭配。
2. `--init` 输出新增 `默认工作模式：xxx（允许全局模式：true/false）`。
3. `--help` 帮助文本更新：
   - `--init` 选项列表新增 `[--default-mode smart|global]（客户端默认工作模式，默认 smart）`；
   - 新增一行 `--default-mode <模式>  仅修改已有 server.json 的默认工作模式（smart / global）`；
   - 原有 `--host/--port/--domains/--ip-cidrs/--ports/--force/--print-bootstrap/--config/--version/--help` 说明保持不变。

## 参数与行为

| 参数 | 行为 |
| --- | --- |
| 无参数 / `--menu` | `new ServerConsole(configPath).runMenu()` |
| `--run` | `ServerConsole.runForeground(configPath)`（阻塞直到进程退出） |
| `--init --host <地址> [--port N] [--domains a,b] [--ip-cidrs ...] [--ports ...] [--default-mode smart 或 global] [--force]` | 初始化或（已有文件且 `--force` 时）轮换凭据；已有配置但未加 `--force` 返回 2 |
| `--print-bootstrap` | 加载配置并重新生成 `client-bootstrap.json`，打印路径 |
| `--default-mode <模式>`（非 `--init`） | 只更新已有配置的默认工作模式 |
| `--config <路径>` | 覆盖默认 `data/server.json` |
| `--version` / `-V` | 打印 `ShadowRelay Server <VERSION>` |
| `--help` / `-h` | 打印帮助 |
| 未知参数 / 缺值 | 打印错误与帮助，返回 2 |

## 调用关系

- `ServerSetup`：`initialize`（带 defaultMode 的 7 参重载）、`updateDefaultMode`、`load`、`writeBootstrap`、`fingerprint`、`baseDir`、`parseDomains/parseCidrs/parsePorts`。
- `ServerConsole`：菜单与前台运行。
- `ServerConfig`：读取 `defaultMode`、`policy.allowGlobal`、白名单用于初始化输出与默认值。

## 错误处理与注意点

- `main` 把 `run` 的非零返回码交给 `System.exit`；`run` 内部 `catch (Exception e)` 打印 `启动失败：<消息>` 并返回 2。
- `--default-mode` 不带 `--init` 但配置文件不存在时：`ServerSetup.updateDefaultMode → load` 抛 `IOException("尚未初始化服务端配置：...")`，打印"启动失败：..."并返回 2。
- 非法模式（非 smart/global）在 `ServerConfig.validate` 中抛 `IllegalArgumentException`，不会写盘。
- 非交互初始化仍要求 `--host`；交互初始化请走 `--menu` 的 [1]。
- 未改变 `VERSION` 字符串与任何原有参数语义（新增分支不会影响旧启动脚本）。
