# TlsSupport.java（TLS 1.3 工具：服务端证书加载与客户端指纹固定）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/tls/TlsSupport.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.tls`）
- 本次改动：`dial()` 在服务器地址是域名时先调用 `DirectDnsResolver.resolve`，失败才回退系统解析——避免 Wintun 的 FakeIP DNS 把服务器域名解析成 `198.18.x` 导致控制连接/隧道连不上。其余 TLS 1.3 与指纹固定逻辑保持。

## 一、职责

- 服务器端：从 `server.crt` / `server.key` 构建仅启用 TLS 1.3 的 `SSLServerSocket`（不自建 CA，不验证客户端证书）。
- 客户端：用配置的服务器证书 SHA-256 指纹固定服务器身份（`PinnedTrustManager`），不依赖系统信任库；`dial(host, port, pin, connectMs)` 完成解析、TCP 连接与 TLS 握手。
- 不对证书链、主机名（SAN/CN）做校验——身份完全由 64 位十六进制指纹保证。

## 二、常量

```java
public static final String TLS13 = "TLSv1.3";
private static final String[] PROTOCOLS = {TLS13};
```

## 三、服务端方法

### 3.1 `createServerContext(Path certFile, Path keyFile)`

1. `CertTools.load(certFile, keyFile)` 读取 `CertTools.KeyMaterial`（私钥 + 证书）。
2. 随机生成 24 字节并 Base64URL（无填充）编码为临时口令；在内存中创建 `PKCS12` KeyStore，放入条目 `"shadowrelay-server"`（私钥 + 证书）；**口令与 KeyStore 都不写盘**。
3. `KeyManagerFactory.getDefaultAlgorithm()` 初始化 → `SSLContext.getInstance("TLS")` 并 `init(keyManagers, null, new SecureRandom())`。
4. 返回 `SSLContext`。

### 3.2 `createServerSocket(SSLContext context, String host, int port)`

- 从 `context.getServerSocketFactory()` 创建 `SSLServerSocket`（未绑定）；
- `setReuseAddress(true)`；`bind(new InetSocketAddress(host, port), 128)`；
- `setEnabledProtocols(PROTOCOLS)`（只允许 TLSv1.3）；
- `setNeedClientAuth(false)`（不要求客户端证书；客户端身份由应用层令牌认证）。
- 返回已绑定、未 accept 的 server socket；`RelayServer` 持有多线程 accept。

## 四、客户端方法

### 4.1 `createPinnedClientContext(String expectedFingerprint)`

- `Hashes.normalizeFingerprint(expectedFingerprint)`：去空格/冒号/短横线、转小写、必须是 64 hex，否则 `IllegalArgumentException`。
- `SSLContext.getInstance("TLS")`，TrustManager 只有一个 `PinnedTrustManager(expected)`，不加载系统 CA。
- 失败抛 `GeneralSecurityException`（或指纹规范化的 `IllegalArgumentException`）。

### 4.2 `PinnedTrustManager`（私有静态内部类）

| 方法 | 行为 |
| --- | --- |
| `checkServerTrusted(chain, authType)` | `chain` 为空 → `"服务器未提供证书"`；`chain[0].checkValidity()` 检查有效期；`Hashes.sha256Hex(chain[0].getEncoded())` 与期望指纹做 `Hashes.constantTimeEquals` 常量时间比较；不等抛 `"服务器证书指纹不匹配：请确认服务器证书未被更换，或连接是否被劫持"` |
| `checkClientTrusted(...)` | 直接抛 `"客户端模式不会校验客户端证书"`（客户端不会作为服务端） |
| `getAcceptedIssuers()` | 返回空数组 |

### 4.3 `dial(String host, int port, String pin, int connectMs)`

```java
public static SSLSocket dial(String host, int port, String pin, int connectMs) throws IOException
```

流程：

1. `createPinnedClientContext(pin)`；`GeneralSecurityException | IllegalArgumentException` → `IOException("TLS 配置无效: " + message)`。
2. 创建未连接 `SSLSocket`（`context.getSocketFactory().createSocket()`）。
3. `setSoTimeout(connectMs)`（连接与握手阶段超时）。
4. **目标地址解析（本次改动点）**：
   - `host.trim()` 后本身是 IPv4 字面量（正则 `\d{1,3}(\.\d{1,3}){3}`）或 `localhost` → `new InetSocketAddress(normalized, port)`（`localhost` 仍由系统解析，通常为回环）；
   - 否则：先 `DirectDnsResolver.resolve(normalized, connectMs)`；若因任何 `IOException` 失败 → 回退 `InetAddress.getByName(normalized)`；然后 `new InetSocketAddress(resolved, port)`。
5. `socket.connect(target, connectMs)`。
6. 取 `SSLParameters` → `setProtocols(PROTOCOLS)`（只用 TLSv1.3）→ `setSSLParameters`；`setTcpNoDelay(true)`；`startHandshake()`。
7. 任何 `IOException | RuntimeException`：关闭 socket 后原样抛出。

返回的 socket 已完成 TLS 握手，调用方（`TunnelClient` / `ControlClient`）负责设置后续 `SoTimeout` 与关闭。

## 五、调用关系

- **`RelayServer`**：`start()` 中 `createServerContext(new File(configDir, config.tls.certFile), new File(configDir, config.tls.keyFile))` 与 `createServerSocket(context, config.listen.host, config.listen.port)`。
- **`TunnelClient.dial()`**：`TlsSupport.dial(host, port, pin, connectMs)`（每条隧道连接一次）。
- **`ControlClient.connect()`**：`TlsSupport.dial(host, port, pin, connectMs)`（每条控制连接一次）。
- **测试**：`ProxyIntegrationTest.probeSucceedsAndRejectsBadTokenOrPin` 使用错误指纹（`"00".repeat(32)`）验证握手被拒；`ControlApiIntegrationTest` 用 `CertTools.generateAndSave` 生成证书并计算指纹后配置到客户端。

## 六、安全边界与注意点

- **只校验指纹与证书有效期**：不校验 CN/SAN、不校验证书链、不接受系统 CA；这是自签证书模型，服务器证书轮换后客户端必须重新获得新指纹（导入新 `client-bootstrap.json` 或 `POST /api/connection`），否则会一直握手失败。
- **指纹比较使用 `Hashes.constantTimeEquals`**（`MessageDigest.isEqual`）；不要改回 `String.equals`。
- **`dial` 的 FakeIP 规避**：Wintun 的 FakeIP DNS 生效时，Java 对服务器域名调用 `InetAddress.getByName` 可能得到 `198.18.x.x`。所以域名先走 `DirectDnsResolver`；其失败后的回退 `InetAddress.getByName` **没有** FakeIP 检测（与 `LocalProxyServer.connectDirect` 不同）。若现场发现服务器域名被解析到 `198.18.0.0/15`，应检查 `DirectDnsResolver` 的公共 DNS 可达性（223.5.5.5/119.29.29.29/1.1.1.1/8.8.8.8 或 `-Dshadowrelay.direct.dns=...`）。
- **`localhost` 不进 DirectDnsResolver**：直接由 `InetSocketAddress` 解析；`DirectDnsResolver.resolve` 自身对 localhost 返回 `127.0.0.1`，但 `dial` 走的是另一分支。
- **超时**：`connectMs` 同时用于 `setSoTimeout`、`socket.connect` 和 `DirectDnsResolver.resolve` 的参数；`TunnelClient`/`ControlClient` 握手后重新设置自己的读超时（`idleMs` 或 `0`）。
- **客户端不启用双向 TLS**：`setNeedClientAuth(false)`；服务端身份由指纹保证、客户端身份由令牌（服务端只存 SHA-256）保证。
- **端口与地址**：`host` 不接受带协议的字符串（`ClientConfig.normalizeConnectHost` 已在更上游校验）。
