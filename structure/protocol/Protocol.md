# Protocol.java（协议常量与帧类型）

- 路径：`shadowrelay-protocol/src/main/java/org/shadowrelay/protocol/Protocol.java`
- 所属模块：`shadowrelay-protocol`

## 职责

定义 ShadowRelay 应用层协议 v1 的全部常量：版本、负载上限、帧类型（`TYPE_*`）、地址类型（`ADDRESS_*`），并提供"帧类型是否合法 / 是否是控制 API 帧"的判定。协议运行在 TLS 1.3 之上，帧格式固定为 `version(1 字节) + type(1 字节) + payloadLength(u16) + payload`（由 `Frame` 与 `FrameIO` 实现），多字节整数为大端。

本文件是协议层的"唯一常量来源"：`Frame`、`FrameIO`、服务端 `RelayServer`、客户端 `TunnelClient` / `ControlClient` 都从这里引用帧类型与上限。

## 本次新增的常量

| 常量 | 值 | 含义 |
| --- | --- | --- |
| `TYPE_API_REQUEST` | 10 | 控制 API 请求（客户端 → 服务端），JSON 信封 `{"id","op","token","args"}` |
| `TYPE_API_RESPONSE` | 11 | 控制 API 响应（服务端 → 客户端），JSON 信封 `{"id","ok","data","error"}` |
| `TYPE_API_EVENT` | 12 | 控制 API 服务端推送事件，JSON 信封 `{"event","data"}`；当前只有 `rules.changed` |
| `TYPE_OPEN_GLOBAL` | 13 | 全局模式 OPEN：负载与 `TYPE_OPEN` 完全相同（`ControlPayloads.OpenRequest`），但服务端跳过域名/端口/CIDR 白名单，仍做认证与公网/SSRF 校验 |
| `MAX_API_PAYLOAD` | 32_768 | 控制 API 帧（10/11/12）的 JSON 负载上限，与 `MAX_RULE_PAYLOAD` 同档，不受数据帧 `limits.frameBytes` 影响 |

原有常量保持不变：`TYPE_OPEN=1`、`TYPE_OPEN_RESULT=2`、`TYPE_DATA=3`、`TYPE_FIN=4`、`TYPE_RST=5`、`TYPE_PING=6`、`TYPE_PONG=7`、`TYPE_RULE_SYNC=8`、`TYPE_RULE_SYNC_RESULT=9`；`MAX_WIRE_PAYLOAD=65_535`、`MAX_CONTROL_PAYLOAD=2_048`、`MAX_RULE_PAYLOAD=32_768`。

## 主要方法

- `isKnownType(int type)`：类型范围判定从 `TYPE_OPEN..TYPE_RULE_SYNC_RESULT` 扩展为 `TYPE_OPEN..TYPE_OPEN_GLOBAL`（1–13）。`Frame` 构造器、`FrameIO.read`、`FrameIO.write` 都用它拒绝未知类型帧。
- `isApiType(int type)`（新增）：`type == TYPE_API_REQUEST || type == TYPE_API_RESPONSE || type == TYPE_API_EVENT`。`FrameIO.read` 用它为控制 API 帧套用 `MAX_API_PAYLOAD` 上限。

## 调用关系

- `FrameIO.read`：先用 `isKnownType` 拒绝未知类型，再按类型选择负载上限：`DATA` → `clamp(dataFrameMaxBytes, 1, MAX_WIRE_PAYLOAD)`；`RULE_SYNC` → `MAX_RULE_PAYLOAD`；`isApiType` → `MAX_API_PAYLOAD`；其余控制帧 → `MAX_CONTROL_PAYLOAD`。
- `FrameIO.write` / `Frame`：用 `isKnownType` 校验类型。
- `RelayServer.handleConnection`：按首帧类型把同一条 TLS 连接分流到 `handlePing`（6）、`handleOpen(false)`（1）、`handleOpen(true)`（13）、`handleRuleSync`（8）、`handleApi`（10）。
- `TunnelClient`（lead 维护）：数据隧道的 `open`/`openGlobal`/`openGlobalIpv4` 使用 `OPEN(1)`/`OPEN_GLOBAL(13)` + `OPEN_RESULT(2)`；旧路径的 `probe`/`syncRules` 仍使用 6/7 与 8/9。

## 关键实现细节与兼容性

1. **旧客户端兼容**：原有帧类型编号与负载格式一个字节都没有改；新增类型编号 10–13 只扩展了上界。旧客户端不认识的 13 号帧不会由旧客户端发出；旧客户端发出的 1/6/8 仍按原逻辑处理。
2. **控制 API 帧上限独立于 frameBytes**：`MAX_API_PAYLOAD` 固定 32 KiB，原因有二：规则快照（最多 256 个域名 + 256 条 CIDR + 64 个端口）在 `frameBytes` 被配置得较小时仍要能装进 `API_RESPONSE` / `API_EVENT`；服务端据此上限保证"成功写入的规则集一定能被广播"。客户端与服务端都通过 `FrameIO.read` 读取，因此 `ControlClient` 传 `config.limits.frameBytes` 也不会误拒 10/11/12 号帧（见 `FrameIO.md`）。
3. **协议版本号 `VERSION=1` 未变**：首字节仍是版本号，第二个字节是帧类型；新增类型不升级版本号。

## 错误处理

- 未知类型：`Frame` 构造器与 `FrameIO.write` 抛 `IllegalArgumentException`；`FrameIO.read` 抛 `ProtocolException("未知的帧类型: ...")`。
- 负载超限：`FrameIO.read` 抛 `ProtocolException("帧长度 ... 超过允许值 ...")`。控制 API 帧超过 32 KiB 会在这里被拒，服务端随后断开该控制连接。

## 与其他模块的契约

- 协议层常量是服务端（`RelayServer`）、客户端（`ControlClient`/`TunnelClient`）与测试的共同契约；任何编号或上限调整必须同步 `FrameIO`、`ApiMessages` 文档以及客户端读循环。
- `TYPE_OPEN_GLOBAL` 只约定"帧类型 + 与 OPEN 相同的负载/结果帧（`TYPE_OPEN_RESULT`）"；是否跳过白名单由服务端策略 `ServerConfig.Policy.allowGlobal` 决定。
