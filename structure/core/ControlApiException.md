# ControlApiException.java（控制 API 业务错误异常）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/api/ControlApiException.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.api`）
- 本次新增（随控制 API 一起加入）：表示服务器控制 API 以 `ok=false` 拒绝请求的业务错误，保留错误码，区别于网络/协议/超时这类 `IOException`。

## 一、定义

```java
public final class ControlApiException extends IOException {
    private final String code;

    public ControlApiException(String code, String message) {
        super(message == null || message.isBlank() ? code : message);
        this.code = code == null ? "INTERNAL_ERROR" : code;
    }

    public String code() { return code; }
}
```

- 继承 `IOException`，因此调用方既能精确 `catch (ControlApiException e)` 取 `code()`，也能被 `catch (IOException e)` 统一按"请求失败"处理（例如 `RelayAirFrame.runAsync` 的失败回调把 `message(error)` 显示为弹窗/页内错误；`RelayController.connect/ensureControl` 把它当 `IOException` 处理）。
- `code` 只会是服务端 `ApiMessages` 定义的三种：`UNAUTHORIZED`、`BAD_REQUEST`、`INTERNAL_ERROR`。
- `message` 为空白时回退为 `code`；`code` 为 null 时回退 `INTERNAL_ERROR`。
- `getMessage()` 是服务器给的面向用户的中文消息（例如 `"缺少参数 domain"`、`"规则新增失败，已回滚：…"`）；`RelayController` 把它写入 `lastError`（`connect` 失败时）或原样上抛，`RelayAirFrame` 用 `message(error)` 作为失败提示展示给界面（原生 Swing 弹窗/规则页 `flash`）。

## 二、产生位置

唯一构造点在 `ControlClient.request(...)`：

```java
if (!response.ok()) {
    ApiMessages.ApiError error = response.error();
    throw new ControlApiException(error == null ? "INTERNAL_ERROR" : error.code(),
            error == null ? "服务器拒绝了请求" : error.message());
}
```

即：TLS 连接成功、请求被服务端正常处理并返回 `ok=false` 时抛出。网络断开、超时、写失败、解码失败则是普通 `IOException`（不是本异常）。

## 三、各错误码的常见触发场景

| code | 服务端来源（`RelayServer.dispatchApi` / `handleApi`） | 示例消息 | 客户端表现 |
| --- | --- | --- | --- |
| `UNAUTHORIZED` | 首帧 token 缺失/无效（此后服务端关闭连接） | `"令牌无效"`（具体文案以 `RelayServer` 为准） | `ensureControl()`/`connect()` 的调用抛 `ControlApiException`；`RelayAirFrame` 的失败回调显示消息（连接页错误弹窗/规则页 `flash`/配置页错误块），界面显示“连接失败”或操作失败 |
| `BAD_REQUEST` | 未知 op、缺少必填参数、参数类型错误、域名格式非法、规则数量超限、删除后规则为空等 | `"缺少参数 domain"`、`"允许域名最多 256 个"` | 操作不生效；连接保持；`RelayController` 不修改本地规则状态（因为 `rulesAdd` 先抛异常） |
| `INTERNAL_ERROR` | 服务端写 `server.json` 失败并已回滚、内部异常、响应超限降级 | `"写入服务端配置失败，已回滚：…"` | 操作不生效，服务器与客户端状态保持一致 |

> 具体消息文本随服务端实现变化；客户端 UI 直接展示 `message`，文档只保证 `code` 的语义。

## 四、调用关系

- **抛出**：`ControlClient.request`（见上）；`ControlClient.ping/hello/rulesList/rulesAdd/rulesRemove/configGet/channelsList` 都经由它，因此都可能抛本异常。
- **捕获/传播**：
  - `RelayController.connect()`：由 `catch (Exception e)` 统一处理，`state=ERROR`、`lastError=message(e)`、清理新建资源；
  - `RelayController.ensureControl()`：`catch (IOException e)` 关闭新建的控制客户端并重新抛出——`ControlApiException` 是 `IOException`，会被重新抛出；
  - `RelayController.onControlEvent` 不涉及（事件没有错误码）；
  - `RelayAirFrame`：`runAsync(...)` 的 `SwingWorker.done()` 捕获 `ExecutionException` 的 cause，把 `message(error)` 交给 `showError(title, …)` 或页面的 `flash`/`error` 标签（`MessageDialog` 或页内红字）；
  - `RelayController.pingOnce()`：`catch (Exception e)` 把 `latencyMs=-1` 并 debug 记录，不影响连接状态（若控制连接被服务端因 `UNAUTHORIZED` 关闭，下一次 `ensureControl` 会重连并再次得到该错误）；
  - `ProxyIntegrationTest`/`CoreBasicsTest` 不使用本类（那条链路是 `TunnelOpenException`）；
  - `ControlApiIntegrationTest` 主要在服务端侧用原始帧断言 `error.code`；`RelayController` 层没有专门单测。

## 五、与相近异常的区别

| 异常 | 含义 | 来源 |
| --- | --- | --- |
| `ControlApiException`（`code` + 服务端消息） | 服务端明确 `ok=false` 的业务拒绝 | `ControlClient.request` |
| `IOException`（"无法建立服务器控制连接…"） | TLS 连接失败、指纹不匹配、服务器不可达 | `ControlClient.connect` / `TlsSupport.dial` |
| `IOException`（"服务器控制请求超时：op"） | 等待响应超时（服务端可能已执行） | `ControlClient.request` |
| `IOException`（"服务器控制连接已断开" / 发送失败） | 读线程断开或写帧失败 | `ControlClient.readLoop` / `request` |
| `ProtocolException`（`IOException` 的受检子类） | 帧类型/格式错误 | `FrameIO.read` / 解码 |
| `TunnelOpenException` | 数据隧道 `OPEN`/`OPEN_GLOBAL` 的拒绝 | `TunnelClient`（另一条协议路径） |

## 六、注意点

- 修改服务端错误码时要同步 `ApiMessages` 常量（`CODE_UNAUTHORIZED` / `CODE_BAD_REQUEST` / `CODE_INTERNAL_ERROR`）、`RelayServer`、本类使用方与 `structure/core/ApiMessages.md`。
- `code` 是机器可判断的值，`message` 是展示文案；不要基于 `message` 文本做业务分支。
- 因为继承 `IOException`，任何把"业务拒绝"和"网络失败"分开处理的调用方必须先 `catch (ControlApiException)` 再 `catch (IOException)`；当前 `RelayController` 二者大多统一显示为失败消息，不做分流。
- 本类不携带 HTTP 状态码、不携带服务端请求 id；排查某次请求可结合 `ControlClient` 日志/服务端日志中的 id 与时间。
