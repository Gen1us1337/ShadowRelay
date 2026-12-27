# DirectBypassRoutingTest.java（直连白名单在智能/全局模式下的路由验证）

- 路径：`shadowrelay-core/src/test/java/org/shadowrelay/core/proxy/DirectBypassRoutingTest.java`
- 所属模块：`shadowrelay-core`（测试；包 `org.shadowrelay.core.proxy`）
- 本次新增（2026-12-27）：用反射直接调用 `LocalProxyServer.shouldTunnel(Authority)`，验证新增的直连白名单（`DirectBypassDomains`）**只在智能模式覆盖服务器规则**、**全局模式不生效**、**私网 IPv4 直连保持不变**。不启动本地代理/服务器、不联网。

## 一、唯一测试方法

```java
@Test
void whitelistOnlyOverridesSmartMode() throws Exception
```

### 1. 夹具与配置

```java
ClientConfig config = new ClientConfig();
config.server.host = "127.0.0.1";
config.server.port = 8443;
config.server.tlsCertSha256 = "a3".repeat(32);
config.proxy.listenPort = 17891;              // 仅用于通过校验；本测试不 start()，不绑定端口
config.proxy.autoConfigureSystemProxy = false;
config.rules.domains = new ArrayList<>(List.of("api.deepseek.com", "other.example"));
config.rules.ports = new ArrayList<>(List.of(443));
config.validate();

LocalProxyServer server = new LocalProxyServer(config, "test-token-0123456789");
```

- **故意把白名单域名 `api.deepseek.com` 写进服务器规则**（`rules.domains` + 端口 443）：用于验证智能模式下白名单**优先于**服务器规则。
- 构造 `LocalProxyServer` 会调用 `DirectBypassDomains.loadDefault()`（读取真实 `~/.dsh`/`-Dshadowrelay.dsh.home` 与属性/环境变量 extras）并打构造日志；测试依赖内置 `deepseek.com` 命中 `api.deepseek.com`，不依赖真实 DSH 文件（临时目录/无 `~/.dsh` 时仍成立）。`DirectBypassRoutingTest` 没有 `@AfterEach` 清属性（它不设 `shadowrelay.direct.whitelist`；进程环境如带额外白名单也不影响本测试的断言目标）。
- 不在本测试 `start()`：只构造对象并读取 `shouldTunnel`；`try/finally` 中 `server.close()`（未启动实例的关闭是安全的，测试已通过）。

### 2. 反射访问

```java
Class<?> authorityClass = Class.forName("org.shadowrelay.core.proxy.LocalProxyServer$Authority");
Constructor<?> authority = authorityClass.getDeclaredConstructor(String.class, int.class, boolean.class);
authority.setAccessible(true);
Method shouldTunnel = LocalProxyServer.class.getDeclaredMethod("shouldTunnel", authorityClass);
shouldTunnel.setAccessible(true);
```

- `Authority` 是 `LocalProxyServer` 的私有 record（`host, port, ipv4`）；`shouldTunnel` 是私有方法。测试不改变生产代码可见性，仅用反射；本模块在 classpath（unnamed module）中运行，`setAccessible(true)` 可访问私有构造器/方法（测试已通过）。
- 构造 4 个目标：
  - `dsh = Authority("api.deepseek.com", 443, false)`——白名单命中且在服务器规则中；
  - `other = Authority("other.example", 443, false)`——仅服务器规则命中；
  - `unmatched = Authority("unmatched.example", 443, false)`——白名单与规则均不命中；
  - `privateIpv4 = Authority("10.0.0.8", 443, true)`——私网 IPv4 字面量。

### 3. 断言（智能模式，默认 `Mode.SMART`）

| 目标 | `shouldTunnel` 结果 | 含义 |
| --- | --- | --- |
| `api.deepseek.com:443` | **false** | 直连白名单命中 → 本机直连（**优先于服务器规则**；即使该域名在 `rules.domains` 且端口 443 在 `rules.ports` 中） |
| `other.example:443` | true | 白名单未命中、服务器规则命中 → 走 `OPEN` 隧道 |
| `unmatched.example:443` | false | 白名单与规则均未命中 → 智能模式直连 |
| `10.0.0.8:443`（ipv4） | false | 私网 IPv4 在智能模式直连（与白名单无关；`shouldTunnel` 的 `!target.ipv4()` 分支与 `matches` 的 IP 防护） |

### 4. 切换全局模式后

```java
server.updateMode(LocalProxyServer.Mode.GLOBAL);
```

| 目标 | `shouldTunnel` 结果 | 含义 |
| --- | --- | --- |
| `api.deepseek.com:443` | **true** | 全局模式不应用直连白名单；公网域名仍走 `OPEN_GLOBAL` |
| `unmatched.example:443` | true | 全局模式所有域名走服务器 |
| `10.0.0.8:443`（ipv4） | false | 私网 IPv4 在全局模式仍直连 |

- `finally` 中 `server.close()`。

## 二、覆盖与不覆盖

- **覆盖**：`LocalProxyServer.shouldTunnel` 的新优先级——全局分支 → 智能直连白名单（`!ipv4 && matches`）→ 服务器规则（`isAllowed`）；`updateMode(GLOBAL)` 后白名单不再生效；纯函数式路由判定，无网络/无端口。
- **不覆盖**：实际 `LocalProxyServer` 监听/accept/CONNECT 200/直连连接/`DirectDnsResolver`；`connectDirect` 与 `RelayClient`；`openTunnel`（`OPEN`/`OPEN_GLOBAL`）的网络行为；规则热更新 `updateRules`；日志输出；白名单的 DSH 发现/TTL（由 `DirectBypassDomainsTest` 覆盖）。隧道/直连的真实端到端由 `ProxyIntegrationTest` 与真机联调覆盖。
- 全局模式的服务端 `OPEN_GLOBAL` 行为由 `structure/server/ControlApiIntegrationTest.md` 覆盖；本测试只验证客户端 `shouldTunnel` 判定。

## 三、运行方式与实测

```bash
mvn -B -ntp -f pom.xml -pl :shadowrelay-core -am test -Dtest=DirectBypassRoutingTest
# 或全量：mvn -B -ntp -f pom.xml test
```

最新 surefire 报告（`shadowrelay-core/target/surefire-reports/org.shadowrelay.core.proxy.DirectBypassRoutingTest.txt`，2026-12-27 11:00）：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.180 s`。

## 四、注意点

1. **依赖反射**：`LocalProxyServer$Authority`（私有 record 的 `(String, int, boolean)` 构造器）与私有 `shouldTunnel` 方法名/签名若重构，本测试会失败；改动时同步测试或增加包级可见的测试入口（不要降低生产代码可见性来迁就测试）。
2. **依赖内置白名单**：`api.deepseek.com` 命中内置 `deepseek.com`（`HostRules.matchesAny` 后缀匹配）；若从 `BUILT_IN` 删除 `deepseek.com` 或改变匹配语义，本测试需同步更新。
3. **正则/端口无关**：`shouldTunnel` 只看 host（和 IPv4 标志），不检查端口/URL 路径；所以白名单命中在智能模式下任意端口都直连（本测试只测 443 一种端口示例）。
4. **`LocalProxyServer` 构造会读本机 DSH 配置/环境变量**：测试断言只针对上述 4 个目标；外部环境（`SHADOWRELAY_DIRECT_WHITELIST` 等）若额外包含 `other.example`/`unmatched.example`/`10.0.0.8` 可能影响断言（正常测试环境不会设置；避免在带这些值的 shell 中跑测试）。`DirectBypassRoutingTest` 未清理这些环境变量（只能清理系统属性）。
5. `server.close()` 在未 `start()` 时安全；`listenPort=17891` 未实际绑定（测试不占端口）。
6. 相关文档：`structure/core/DirectBypassDomains.md`、`structure/core/LocalProxyServer.md`（字段/`shouldTunnel` 顺序/边界）、`structure/core/DirectBypassDomainsTest.md`、`structure/README.md`。
