# FrameIO.java（帧读写与边界校验）

- 路径：`shadowrelay-protocol/src/main/java/org/shadowrelay/protocol/FrameIO.java`
- 所属模块：`shadowrelay-protocol`

## 职责

负责协议帧在输入/输出流上的读写：读 `version(1) + type(1) + length(u16) + payload` 并做类型、版本、长度与边界校验；写帧时校验类型与负载上限，并在输出流上加锁保证多线程写帧不会交错。另提供若干便捷写帧方法（`writeData`/`writeFin`/`writeRst`）与消息截断编解码。

## 本次修改

只改了 `read(InputStream, int dataFrameMaxBytes)` 中选择负载上限的分支，并新增对控制 API 帧的处理：

```java
if (type == Protocol.TYPE_DATA) {
    limit = Math.max(1, Math.min(dataFrameMaxBytes, Protocol.MAX_WIRE_PAYLOAD));
} else if (type == Protocol.TYPE_RULE_SYNC) {
    limit = Protocol.MAX_RULE_PAYLOAD;
} else if (Protocol.isApiType(type)) {
    // 控制 API 的 JSON 帧与 RULE_SYNC 同档：固定 32 KiB，不受数据帧 frameBytes 影响。
    limit = Protocol.MAX_API_PAYLOAD;
} else {
    limit = Protocol.MAX_CONTROL_PAYLOAD;
}
```

即：

| 帧类型 | 读取上限 | 说明 |
| --- | --- | --- |
| `TYPE_DATA`（3） | `clamp(dataFrameMaxBytes, 1, 65535)` | 数据帧由调用方（服务端 `limits.frameBytes` / 客户端 `limits.frameBytes`）决定 |
| `TYPE_RULE_SYNC`（8） | 32_768 | 旧逻辑，保持不变 |
| `TYPE_API_REQUEST/RESPONSE/EVENT`（10/11/12） | 32_768（`MAX_API_PAYLOAD`） | 新增；与传入的 `dataFrameMaxBytes` 无关 |
| 其余控制帧（OPEN/OPEN_GLOBAL/OPEN_RESULT/PING/PONG/RULE_SYNC_RESULT/FIN/RST） | 2_048（`MAX_CONTROL_PAYLOAD`） | 旧逻辑，保持不变 |

## 主要方法

- `Frame read(InputStream input, int dataFrameMaxBytes)`：读取并校验一帧。首字节 EOF 抛 `EOFException("对端已关闭连接")`；版本不符、未知类型、负载超限都抛 `ProtocolException`；负载不足抛 `EOFException`。
- `Frame write(OutputStream output, int type, byte[] payload)`：类型未知或 payload 超过 `MAX_WIRE_PAYLOAD` 抛 `IllegalArgumentException`；`synchronized (output)` 内整帧写出并 flush，保证同一输出流上的帧不会交错。
- `writeData` / `writeFin` / `writeRst`：数据帧、FIN 帧、RST 帧的便捷写法。
- `encodeMessage` / `decodeMessage`：UTF-8 消息编码，超过 `MAX_MESSAGE_BYTES(512)` 截断。

## 调用关系

- 服务端 `RelayServer`：
  - `handleConnection` 读首帧（`FrameIO.read(in, config.limits.frameBytes)`），控制 API 持久连接 `handleApi` 的后续读帧与所有写帧（响应 `TYPE_API_RESPONSE`、广播 `TYPE_API_EVENT`）也经过 `FrameIO`。
  - `handleOpen` 中 `sendResult` 写 `TYPE_OPEN_RESULT`；`handlePing` 写 `TYPE_PONG`；`handleRuleSync` 写 `TYPE_RULE_SYNC_RESULT`；`FrameRelay` 中继数据帧。
- 客户端 `ControlClient`（lead 维护）：`FrameIO.read(in, frameBytes)` 读取 `API_RESPONSE`/`API_EVENT`；`FrameIO.write(out, TYPE_API_REQUEST, ...)` 发送请求。
- 客户端 `TunnelClient`：数据隧道（`OPEN`/`OPEN_GLOBAL` + `DATA/FIN/RST`）与旧 `PING`/`RULE_SYNC` 路径都经过 `FrameIO`，本次改动不改变其帧读写语义。

## 关键实现细节

1. **类型化上限**：上限选择先于读负载；超过上限的帧在读取负载前就被拒绝（不会因为声明长度过大而分配大数组）。
2. **写帧线程安全**：`FrameIO.write` 在 `output` 对象上同步。服务端控制会话另外用每会话 `writeLock` 把"检查会话是否已关闭 + 写帧"包在一起，确保响应与异步广播事件共享同一把锁、不会出现帧交错或向已关闭会话写入（见 `structure/core/RelayServer.md`）。
3. **写帧的物理上限**：`FrameIO.write` 只校验 `MAX_WIRE_PAYLOAD(65535)`，u16 长度字段才不会被截断。控制 API 的业务上限（32 KiB）由服务端在编码响应/事件时显式保证：`boundedResponse` 把超限响应降级为 `INTERNAL_ERROR`，`broadcastRulesChanged` 对超限事件跳过广播，规则写盘前 `validateAndSaveRules` 先校验快照编码长度不超过 `MAX_API_PAYLOAD`。
4. **`dataFrameMaxBytes` 对 API 帧无效**：这样客户端无论传入多小的 `frameBytes` 都不会在第一帧就把合法的规则快照拒绝掉；文档与 `ControlClient` 的读循环都依赖这一点。

## 错误处理

- `ProtocolException` 继承 `IOException`，由服务端 `serve`/`handleApi` 捕获：读取阶段出现协议错误会记录告警并关闭连接；`handleApi` 对客户端正常关闭（`EOFException`/`SocketException`）返回正常结束，不打印失败告警。
- 写帧时对端已关闭会抛 `IOException`：`handleApi` 记为发送失败，但规则若已持久化仍会照常广播给其它会话；`broadcastRulesChanged` 对单个会话写失败只关闭该会话的 socket，不影响其它会话。

## 与其他模块的契约

- 任何新增/修改帧类型的上限规则都必须在这里显式实现并同步 `Protocol` 常量与 `structure/protocol/Protocol.md`。
- 控制 API 的 JSON 单帧不超过 32 KiB；该上限是服务端（`RelayServer`）与客户端（`ControlClient`）的共同约定。
