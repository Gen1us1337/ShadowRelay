# ApiMessages.java（控制 API JSON 信封与 DTO 编解码）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/api/ApiMessages.java`
- 所属模块：`shadowrelay-core`
- 包：`org.shadowrelay.core.api`（同包的 `ControlClient` / `ControlApiException` 由 lead 维护，客户端长连接实现见其各自文档）

## 职责

定义控制 API 的线协议 JSON 信封（请求 / 响应 / 事件）与全部业务 DTO，并提供基于 Jackson 的紧凑 UTF-8 编码与宽松解码。它不依赖服务端运行状态：服务端 `RelayServer` 用它生成响应与 `rules.changed` 广播；客户端 `ControlClient` 用它构造请求、解码响应/事件并复用同一套 DTO；测试也直接用它断言线格式。

对应帧类型：`TYPE_API_REQUEST=10`、`TYPE_API_RESPONSE=11`、`TYPE_API_EVENT=12`（见 `structure/protocol/Protocol.md`）。每帧负载就是一个 JSON 对象，无外层包装。

## 线协议信封

```jsonc
// 请求（客户端 → 服务端，TYPE_API_REQUEST）
{"id":1,"op":"rules.add","token":"<令牌>","args":{"domain":"pixiv.net"}}
// 可选顶层 "clientId" 字段；args 可省略或为 null（归一为空对象 {}）；token 在首帧必填，后续可省

// 成功响应（服务端 → 客户端，TYPE_API_RESPONSE）
{"id":1,"ok":true,"data":{"rulesVersion":2,"domains":["initial.example","pixiv.net"],"ports":[80,443],"ipCidrs":[],"added":true},"error":null}

// 失败响应
{"id":1,"ok":false,"data":null,"error":{"code":"BAD_REQUEST","message":"缺少参数 domain"}}

// 事件（服务端 → 客户端，TYPE_API_EVENT）
{"event":"rules.changed","data":{"rulesVersion":2,"domains":["initial.example","pixiv.net"],"ports":[80,443],"ipCidrs":[]}}
```

- 成功时 `error` 显式为 `null`；失败时 `data` 显式为 `null`；字段顺序固定为 `id, ok, data, error`，便于排错与测试断言（`ApiMessagesTest` 校验）。
- 错误码只有三种：`UNAUTHORIZED`（令牌缺失/无效）、`BAD_REQUEST`（信封非法、未知 op、参数缺失或校验失败）、`INTERNAL_ERROR`（服务端内部错误，含写盘失败并已回滚）。
- `rules.changed` 的 `data` 与 `rules.list` 的 `data` 结构完全相同（都是 `RulesSnapshot` 的序列化结果）。

## 常量

| 常量 | 值 | 说明 |
| --- | --- | --- |
| `DEFAULT_CLIENT_ID` | `"windows"` | 控制会话未指定 `clientId` 时的默认客户端标识 |
| `EVENT_RULES_CHANGED` | `"rules.changed"` | 规则集变化事件名 |
| `CODE_UNAUTHORIZED` / `CODE_BAD_REQUEST` / `CODE_INTERNAL_ERROR` | `"UNAUTHORIZED"` / `"BAD_REQUEST"` / `"INTERNAL_ERROR"` | 结构化错误码 |

## 信封 DTO（嵌套 public record）

| 类型 | 字段 | 说明 |
| --- | --- | --- |
| `ApiRequest` | `long id, String op, String token, JsonNode args, String clientId` | 请求信封；`id` 缺省 0、`op/token/clientId` 缺省 null、`args` 永远是非 null 的 JSON 对象 |
| `ApiError` | `String code, String message` | 结构化错误；`ApiResponse.failure` 会把空白 message 回退为 code |
| `ApiEvent` | `String event, JsonNode data` | 事件信封 |
| `ApiResponse` | `long id, boolean ok, JsonNode data, ApiError error` | 响应信封；静态工厂 `success(id, data)`、`failure(id, code, message)` |

## 业务数据 DTO

| 类型 | 字段（JSON 字段顺序） | 用于 |
| --- | --- | --- |
| `RulesSnapshot` | `rulesVersion, domains, ports, ipCidrs` | `rules.list` 的 data；`rules.changed` 事件的 data |
| `RulesAddResult` | `rulesVersion, domains, ports, ipCidrs, added` | `rules.add` 的 data（`added` 表示是否真的新增） |
| `RulesRemoveResult` | `rulesVersion, domains, ports, ipCidrs, removed` | `rules.remove` 的 data（`removed` 表示是否真的移除） |
| `PingData` | `serverTime, rulesVersion, configVersion, defaultMode, credentialId` | `ping` 的 data（固定 5 个字段） |
| `HelloData` | `serverTime, rulesVersion, configVersion, defaultMode, credentialId, clientId` | `hello` 的 data（ping 的 5 个字段 + 当前会话 clientId） |
| `LimitsData` | `maxConnections, frameBytes` | `config.get` 的 `limits` 子对象 |
| `TimeoutsData` | `connectMs, idleMs` | `config.get` 的 `timeouts` 子对象 |
| `ConfigData` | `configVersion, rulesVersion, defaultMode, domains, ports, ipCidrs, limits, timeouts, publicHost, publicPort` | `config.get` 的 data；`publicPort` 为生效端口（配置为 0 时等于实际监听端口） |
| `ChannelInfo` | `channelId, clientId, credentialId, connected, lastSeenMs, remote` | `channels.list` 的 channels 元素 |
| `ChannelsData` | `channels` | `channels.list` 的 data |

列表字段的 record 紧凑构造器都会做 null→空列表与 `List.copyOf` 防御性拷贝，保证序列化结果稳定且调用方无法通过共享列表改到 DTO 内部。`ports` 在 `RulesSnapshot`/`RulesAddResult`/`RulesRemoveResult`/`ConfigData` 中是整数数组，服务端按升序输出（`TreeSet` 排序）；`RulesAddResult` 的 `ports` 与 `RulesSnapshot.ports` 一样是 `List<Integer>`。

### 各 op 的最终 JSON 示例（与 `RelayServer.dispatchApi` 对应）

```jsonc
// ping（args 省略）——data
{"serverTime":1766750000000,"rulesVersion":1,"configVersion":1,"defaultMode":"smart","credentialId":"default"}

// hello args {"clientId":"pc-alpha"} ——data
{"serverTime":1766750000000,"rulesVersion":1,"configVersion":1,"defaultMode":"smart","credentialId":"default","clientId":"pc-alpha"}

// rules.add args {"domain":"Pixiv.Net."} ——data（域名先规范化为 pixiv.net）
{"rulesVersion":2,"domains":["initial.example","pixiv.net"],"ports":[80,443],"ipCidrs":[],"added":true}

// rules.remove args {"domain":"pixiv.net"} ——data
{"rulesVersion":3,"domains":["initial.example"],"ports":[80,443],"ipCidrs":[],"removed":true}

// config.get ——data（publicHost 为空串、publicPort 为生效端口）
{"configVersion":3,"rulesVersion":3,"defaultMode":"smart","domains":["initial.example"],"ports":[80,443],"ipCidrs":[],"limits":{"maxConnections":1024,"frameBytes":32768},"timeouts":{"connectMs":10000,"idleMs":300000},"publicHost":"","publicPort":8443}

// channels.list ——data
{"channels":[{"channelId":"api-1","clientId":"pc-alpha","credentialId":"default","connected":true,"lastSeenMs":1766750000000,"remote":"203.0.113.10"}]}

// rules.changed 事件
{"event":"rules.changed","data":{"rulesVersion":2,"domains":["initial.example","pixiv.net"],"ports":[80,443],"ipCidrs":[]}}
```

## 主要方法与编解码细节

- **专用 ObjectMapper**：`MAPPER = new ObjectMapper().configure(FAIL_ON_UNKNOWN_PROPERTIES, false)`，紧凑输出（不缩进）、反序列化忽略未知字段（向前兼容）。不复用 `JsonSupport.mapper()`，因为后者开启缩进且拒绝未知字段——适合磁盘配置而不适合线协议。公开访问器 `mapper()` 供调用方构造 `ObjectNode` 参数、做 `treeToValue` 解码。
- `encode(Object)`：任意 DTO → 紧凑 UTF-8 JSON 字节；失败属程序错误，抛 `IllegalArgumentException`。
- `encodeRequest(ApiRequest)` / `encodeResponse(ApiResponse)` / `encodeEvent(ApiEvent)`：类型化编码入口。
- `event(String event, Object data)` / `rulesChangedEvent(RulesSnapshot)`：用 `valueToTree` 构造事件信封。
- `decodeRequest(byte[])`：**宽松**解析请求信封（手写 JsonNode 解析而非直接绑定，便于给缺省值与精确报错）：
  - 非 JSON、非 JSON 对象、字段类型不符（`id` 不是整数/超出 long、`op`/`token`/`clientId` 不是字符串、`args` 不是对象）→ `ProtocolException`；
  - 缺省：`id=0`、`op/token/clientId=null`、`args={}`；`op`、`token`、`clientId` 做 trim；未知字段忽略。
- `decodeResponse(byte[])` / `decodeEvent(byte[])`：解析信封为 `ApiResponse` / `ApiEvent`；空负载、非 JSON、字段类型错误抛 `ProtocolException`。
- `decode(byte[], Class<T>, String label)`：通用解码入口（如把 `response.data()` 之外再解一层时可用）。
- `emptyArgs()`：返回 `ObjectNode`（空 `{}`）。**`ControlClient.call(String op, ObjectNode args)` 直接把该返回值当 ObjectNode 使用，因此返回类型必须是 `ObjectNode`。**
- args 读取辅助：
  - `optionalText(JsonNode args, String field)`：缺失/null 返回 null；非字符串（数字、布尔、对象等）抛 `IllegalArgumentException("参数 x 必须是字符串")`；返回值已 trim。
  - `requireText(args, field)`：缺失或 trim 后为空抛 `IllegalArgumentException("缺少参数 x")`。
  - `hasArg(args, field)`：字段存在且非 null。

## 错误处理

| 场景 | 行为 |
| --- | --- |
| 请求不是合法 JSON / 不是对象 / 字段类型错误 | `decodeRequest` 抛 `ProtocolException`；服务端 `handleApi` 回一条 `id=0` 的 `BAD_REQUEST` 响应后关闭连接 |
| 请求 JSON 合法但参数缺失/类型错误 | `optionalText`/`requireText` 抛 `IllegalArgumentException`；服务端 `dispatchApi` 捕获为 `BAD_REQUEST`，连接保持 |
| 编码 DTO 失败（理论上不会发生） | `IllegalArgumentException`；服务端在广播路径捕获并跳过广播 |
| 响应过大的保护 | 服务端 `boundedResponse` 把超过 `MAX_API_PAYLOAD` 的响应降级为 `INTERNAL_ERROR` 响应，不写出超过 32 KiB 的帧 |

## 与其他模块的契约

- **服务端 `RelayServer`**：用 `ApiResponse.success/failure`、`rulesChangedEvent`、`encodeResponse`、`encodeEvent`、`decodeRequest`、`requireText` 等；`ping`/`hello`/`config.get`/`rules.*`/`channels.list` 的 data 类型全部来自本文件。
- **客户端 `ControlClient`**（lead 维护，同包）：用 `ApiRequest`、`encodeRequest`、`decodeResponse`、`decodeEvent`、`emptyArgs`、`mapper().treeToValue` 以及全部数据 DTO；`ControlClient` 的读循环假设 `FrameIO.read(in, frameBytes)` 能读到最长 32 KiB 的 API 帧。
- **字段稳定性**：`ControlClient` 已按上述字段名编译；新增字段需评估客户端反序列化（本文件的 mapper 忽略未知字段，但 `ControlClient` 的 `decode` 也用同一 mapper）。
- **测试**：`structure/server/ApiMessagesTest.md`（编解码与信封形状单元测试）、`structure/server/ControlApiIntegrationTest.md`（真实 TLS 端到端断言这些 JSON 形状）。
