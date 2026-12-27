# Remote.java（Android 本地代理的上游抽象）

- 路径：`android/app/src/main/java/org/shadowrelay/android/Remote.java`
- 所属包：`org.shadowrelay.android`
- 角色：`LocalProxy.relay(...)` 的统一上游接口——要么是 ShadowRelay TLS 隧道（`RelayClient.Tunnel`），要么是手机本机直连 `Socket`（`LocalProxy.SocketRemote`）。让上行/下行中继逻辑不关心底层是帧流还是原始 TCP。

## 一、接口

```java
interface Remote extends Closeable {
    int read(byte[] buffer, int offset, int max) throws IOException;
    void write(byte[] buffer, int offset, int length) throws IOException;
    void shutdownOutput() throws IOException;
}
```

| 方法 | 语义 |
| --- | --- |
| `read(buffer, offset, max)` | 读取最多 `max` 字节到 `buffer[offset..]`；返回字节数；**-1 表示上游已关闭/收到 FIN**；抛 `IOException` 表示隧道 RST/协议错误/网络错误 |
| `write(buffer, offset, length)` | 把 `buffer` 中 `length` 字节写到上游（TCP 语义：正常应一次写完；但 `RelayClient.Tunnel.write` 当前只发送前 `min(length, 32*1024)` 字节——见其文档与注意点） |
| `shutdownOutput()` | 半关闭上游输出（TCP `shutdownOutput()` 或发送 `TYPE_FIN`）；对端可读到 EOF，但读取方向仍可继续 |
| `close()`（继承 `Closeable`） | 关闭底层 socket（TLS 或直连）并释放资源；关闭后 read/write 抛 IOException |

## 二、两个实现

### 1. `RelayClient.Tunnel`（`structure/android/RelayClient.md`）

- 持有已 `OPEN` 成功的 `SSLSocket` 与输入/输出流；内部 `pending`（`ByteArrayOutputStream`）缓存多帧 DATA 的剩余数据。
- `read`：`pending` 为空时循环 `readFrame(in)`：返回 null → `-1`；`TYPE_DATA` 且负载非空 → 写入 `pending`；`TYPE_FIN` → 返回 `-1`；`TYPE_RST` → 抛 `IOException`（负载为空“服务器重置了隧道”，否则负载 UTF-8 文本）；其它帧类型 → `IOException("数据阶段收到意外帧类型 N")`。然后从 `pending` 最多取 `max` 字节（剩余留待下次）。
- `write`：`length <= 0` 返回；一次发送 `min(length, 32 KiB)` 字节的 `TYPE_DATA` 帧（**不循环发送超出部分**）。当前唯一调用方 `LocalProxy.relay` 用 16 KiB 缓冲区，所以不会触发截断；新增调用方必须按 ≤32 KiB 分块调用（或改进本方法循环分帧）。
- `shutdownOutput`：发送空负载 `TYPE_FIN`。
- `close`：关闭 SSLSocket（IOException 忽略）。

### 2. `LocalProxy.SocketRemote`（`structure/android/LocalProxy.md`）

- 包装已连接的直连 `Socket`，构造时取输入/输出流。
- `read` → `in.read(buffer, offset, max)`；`write` → `out.write(...)` + `out.flush()`；`shutdownOutput` → `socket.shutdownOutput()`；`close` → `socket.close()`。

## 三、调用关系

- **`LocalProxy.relay(Socket client, InputStream clientIn, OutputStream clientOut, Remote remote)`**：
  - 上行线程（`sr-relay-up`）：从 `client` 读 16 KiB → `remote.write(...)`（隧道：DATA 帧；直连：TCP 写）→ `addUp(n)`；客户端 EOF → `remote.shutdownOutput()`（发 FIN 或 TCP half-close）；异常 → 关闭 `remote` 与 `client`。
  - 下行（当前线程）：`remote.read(buffer, 0, 16384)`（隧道：重组 DATA 帧/FIN/RST；直连：TCP 读）→ `clientOut.write(n)` + `flush` → `addDown(n)`；上游 `-1` → `client.shutdownOutput()`；finally 关闭 `remote` 并 `up.join(2500)`。
- 两个实现都通过 `Remote` 暴露给 `LocalProxy`；新增上游类型（例如未来的 UDP 或其它隧道）实现此接口即可。
- `RelayClient.Tunnel` 实现 `Remote`；`LocalProxy.SocketRemote` 为 `LocalProxy` 内部私有静态类。

## 四、注意点

1. **`Remote.write` 的 TCP 语义与隧道实现不完全一致**：直连实现一次写完全部 `length`；隧道实现只写前 32 KiB 的一帧。`LocalProxy` 的调用（16 KiB 缓冲）不会出问题，但复用时必须注意；若要支持任意长度，应在 `Tunnel.write` 内部循环分帧，或在接口文档中约定“调用方保证 ≤32 KiB”。
2. **`read` 的 `max` 可小于一帧负载**：`Tunnel.read` 会把剩余数据留在 `pending`，下次继续；不要假设一次 read 等于一帧。
3. **`shutdownOutput` 与 `close` 不同**：半关闭后仍应能继续 `read`（隧道 FIN 后服务器可能还有数据？——`Tunnel.read` 收到 FIN 即返回 -1，不再读取；这是当前协议语义）；`close` 立即关闭 socket，两个方向都结束。
4. **RST 与失败**：隧道收到 `TYPE_RST` 抛 `IOException`；`relay` 上行/下行都会关闭 `remote` 与 `client`，不会向浏览器写 HTTP 错误（响应头已经发出或连接已建立时只能断开）。
5. **线程安全**：`Remote` 的 `read` 只在下行线程调用、`write` 只在上行线程调用；`close` 可能从任意线程调用（异常时），关闭后两端 socket 阻塞读会退出。`Tunnel` 的 `pending` 只在 `read` 线程访问。
6. 与桌面 `FrameRelay` 的区别：Android 没有共用 core 的 `FrameRelay`，用 `Remote` + `relay` 两个线程重新实现了类似的中继；桌面实现支持更细的帧长控制与统计，Android 固定 16 KiB 缓冲、帧长 32 KiB 上限。
