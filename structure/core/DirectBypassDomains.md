# DirectBypassDomains.java（智能模式直连白名单：DSH 与模型 `/v1` API 域名）

- 路径：`shadowrelay-core/src/main/java/org/shadowrelay/core/proxy/DirectBypassDomains.java`
- 所属模块：`shadowrelay-core`（`org.shadowrelay.core.proxy`）
- 本次新增（2026-12-27）：智能模式的**直连白名单**。Wintun 的 HTTPS 请求在本地代理处只暴露 `CONNECT host:port`（路径被 TLS 加密），无法按 URL 路径判断 `/v1`；因此以**域名**为粒度：内置常见 DSH / 模型 API 域名，并只读扫描本机 DSH 配置中带 `/v1` 路径的 baseURL，命中后智能模式绕过服务器规则直接本机连接。**全局模式不调用本白名单**，保持全部公网流量走服务器（`OPEN_GLOBAL`）。

## 一、为什么需要（背景）

- 新架构智能模式：命中服务器规则走隧道，其余本机直连；但 DSH（DeepSeek Harness）与模型 API 的 `/v1` 请求如果进入隧道，可能因上游对这类 API 的处理/网络路径而失败并重试。需要通过“直连白名单”让这些域名**始终本机直连**，即使服务器规则里也写了它们。
- 本地代理看不到 HTTPS 的 URL 路径，也无法只对 `/v1` 生效；因此白名单以域名后缀为单位：命中的是整个域名（含子域）与任意端口，而非只看 `/v1` 路径或 443。
- 白名单只影响 **`LocalProxyServer` 的智能模式**；不进入服务器规则、协议、PAC、`sing-box` 数据面配置或 UI 设置。不修改/不保存 DSH 配置文件。

## 二、类与字段/常量

```java
public final class DirectBypassDomains {
    private static final long REFRESH_INTERVAL_MS = 30_000L;
    private static final long MAX_CONFIG_BYTES = 2L * 1024 * 1024;
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern V1_SEGMENT = Pattern.compile("(^|/)v1(/|$)");
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final List<String> BUILT_IN = List.of(...);   // 见第三节
}
```

| 字段 | 说明 |
| --- | --- |
| `dshHome`（Path） | DSH 配置目录；`loadDefault()` 取 `-Dshadowrelay.dsh.home`（trim 后非空）否则 `Path.of(user.home, ".dsh")`；`forHome(Path, boolean)` 显式传入 |
| `discoverDsh`（boolean） | 是否自动扫描 DSH 配置；`loadDefault()` 为 `true`；测试可用 `false` |
| `extras`（`List<String>`，构造时 `List.copyOf`） | 在**构造时**由 `extraDomains()` 读取的系统属性/环境变量追加域名；之后 TTL 刷新不重新读取属性/环境变量（只重新扫描 DSH 文件） |
| `scanLock`（Object） | 串行刷新 `domains` |
| `domains`（volatile `List<String>`） | 当前生效的完整域名快照（内置 + extras + DSH 发现）；不可变 `List.copyOf`（`scan()` 时也由 `LinkedHashSet` 拷贝） |
| `lastScanAt`（volatile long） | 上次扫描时间（毫秒）；构造时设为当前时间；`refreshIfStale()` 按 `REFRESH_INTERVAL_MS=30_000` 判断 |

- 类为 `public final`；构造器 `private`。只有两个静态工厂与两个实例方法（见第四节）。
- 没有后台定时线程：刷新是**惰性**的，发生在 `matches()`/`domains()` 被调用且距上次扫描 ≥ 30 秒时。

## 三、域名来源与合并顺序

`scan()` 使用 `LinkedHashSet`（保序、去重），依次加入：

```java
Set<String> result = new LinkedHashSet<>(BUILT_IN);
result.addAll(extras);
if (discoverDsh && dshHome != null) {
    discoverDsh(dshHome, result);
}
return List.copyOf(result);
```

### 3.1 内置 `BUILT_IN`（全部为 `HostRules.normalizeDomain` 可接受的域名；后缀匹配覆盖子域）

- DSH 官方账号/平台/静态资源：`deepseek.com`（`api.`、`harness.`、`platform.`、`fe-static.` 等子域都被后缀匹配覆盖）。
- 当前 DSH profile 的 `/v1` 提供商兜底：`4sapi.ai`、`ai.rainyun.com`。
- OpenAI / Anthropic / Gemini：`api.openai.com`、`api.anthropic.com`、`platform.claude.com`、`generativelanguage.googleapis.com`。
- DSH 内置 provider 目录中的 `/v1` 域名：`ai-gateway.vercel.sh`、`api.ant-ling.com`、`api.cerebras.ai`、`api.fireworks.ai`、`api.groq.com`、`api.kimi.com`、`api.meta.ai`、`api.moonshot.ai`、`api.moonshot.cn`、`api.pixels.test`、`api.together.ai`、`api.typesafe.ai`、`api.x.ai`、`api.xiaomimimo.com`、`gateway.ai.cloudflare.com`、`inference.baseten.co`、`integrate.api.nvidia.com`、`opencode.ai`、`openrouter.ai`、`router.huggingface.co`、`token-plan.maas.qianwenaiapi.com`、`token-plan.maas.qwencloudapi.com`。
- 常见兼容 `/v1` 的国内模型 API：`api.siliconflow.cn`、`api.minimax.chat`、`api.minimaxi.com`、`api.mistral.ai`、`api.together.xyz`、`api.deepinfra.com`、`api.perplexity.ai`、`api.cohere.ai`、`dashscope.aliyuncs.com`、`open.bigmodel.cn`。

修改内置清单时直接改 `BUILT_IN`（须为合法域名；IP/`localhost` 会被 `addDomain` 拒绝），并同步本文档与 `DirectBypassDomainsTest`（测试断言 `api.deepseek.com` 等；若删除 `deepseek.com`，`DirectBypassRoutingTest` 也会失败）。

### 3.2 显式追加 `extras`（构造时读取一次）

`extraDomains()` 按顺序合并三类来源（同一 `LinkedHashSet` 去重）：

1. 系统属性 `-Dshadowrelay.direct.whitelist=...`；
2. 环境变量 `SHADOWRELAY_DIRECT_WHITELIST`；
3. 遍历**全部环境变量**：键名（大写）包含 `BASE_URL`、`BASEURL`、`API_BASE`、`API_URL` 或以 `_ENDPOINT` 结尾的值；对其中的 URL 只收录**路径含 `/v1` 段**的 URL 主机（例如 `OPENAI_BASE_URL=https://api.openai.com/v1`、`SOME_API_URL=https://proxy.example/openai/v1/`）。

`-Dshadowrelay.direct.whitelist` 与 `SHADOWRELAY_DIRECT_WHITELIST` 的解析（`addConfiguredDomains`）：

- 以 `[,;\s]+` 分割；每项 `trim` 并去掉尾部 `,`、`;`、`)`、`]`、`}`、`.`；
- 若以 `http://` 或 `https://` 开头：按 `URI` 取 `host`（**不要求** `/v1` 路径）；
- 否则按域名 `HostRules.normalizeDomain` 处理；
- 最终 `addDomain` 会拒绝 `localhost` 与 IPv4 字面量，非法域名忽略。

注意：`extras` 在 `DirectBypassDomains` **构造时**读取一次（`loadDefault()`/`forHome()` 内调用 `extraDomains()`）。之后修改系统属性或环境变量需要重启客户端（或重新创建 `LocalProxyServer`）才生效；TTL 刷新只重扫 DSH 文件，不重读属性/环境变量。测试在构造前 `System.setProperty("shadowrelay.direct.whitelist", ...)` 后调用 `forHome(home, false)` 即可验证。

### 3.3 自动发现 DSH 本机配置（只读）

`discoverDsh(dshHome, result)`：

1. `dshHome` 不是目录 → 直接返回（只保留内置 + extras）。
2. 读取 `dshHome/.credentials.yaml`（存在才读；文件 > `MAX_CONFIG_BYTES` 2 MiB 跳过）。
3. 若 `dshHome/profiles` 是目录：遍历每个 profile 子目录；对每个目录内的常规文件，文件名小写以 `cordis` 开头且以 `.yml`/`.yaml` 结尾（`cordis*.yml|yaml`）才读取；文件 > 2 MiB 跳过；IO 异常忽略。
4. 对每个文件用 `Files.readString(UTF_8)` + 正则 `https?://[^\s"'<>]+`（大小写不敏感）提取 URL；`trimTrailing` 去掉尾部 `,;)]}.`；`new URI(raw)`：
   - `host` 或 `path` 为空 → 忽略；
   - `path`（小写）必须匹配 `(^|/)v1(/|$)`（`/v1`、`/v1/`、`/openai/v1`、`/openai/v1/` 都匹配；`/api`、`/v1beta` 不匹配）；
   - 通过则 `addDomain(host)`（`HostRules.normalizeDomain`，拒绝 `localhost` 与 IPv4）。
5. **不解析 YAML 结构、不读取或记录密钥值**；仅从文件文本中提取带 `/v1` 路径的 URL 主机。读取失败（文件不可读/超大/非法 URI/非法域名）一律忽略，不影响内置白名单与 VPN 主流程。

`addUrlIfV1` 用于 DSH 文件与环境变量 URL（都要求 `/v1` 段）；`addUrlHost` 仅用于显式 `-D...whitelist`/`SHADOWRELAY_DIRECT_WHITELIST` 的 URL 项（不要求 `/v1`）。`addDomain` 对每个加入的域名做 `HostRules.normalizeDomain` 并跳过 `localhost`/IPv4；异常忽略。

## 四、公开/包级方法

```java
public static DirectBypassDomains loadDefault();
static DirectBypassDomains forHome(Path dshHome, boolean discoverDsh);
public boolean matches(String host);
public List<String> domains();
```

### 4.1 `loadDefault()`

- 生产入口；`-Dshadowrelay.dsh.home` 非空则为其值，否则 `user.home/.dsh`；`discoverDsh=true`；`extras=extraDomains()`。
- 在 `LocalProxyServer` 构造器中调用（见 `structure/core/LocalProxyServer.md`）。

### 4.2 `forHome(Path dshHome, boolean discoverDsh)`

- **包级**测试入口；显式指定 DSH 目录与是否自动发现；`extras` 仍从当前系统属性/环境变量读取。`DirectBypassDomainsTest` 用它隔离 DSH 目录（`home.resolve("missing")` 或 `@TempDir home`）并控制 `discoverDsh`。

### 4.3 `matches(String host)`

```java
if (host == null || host.isBlank() || IPV4.matcher(host.trim()).matches()) return false;
refreshIfStale();
String normalized = host.trim().toLowerCase(Locale.ROOT);
while (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
return HostRules.matchesAny(domains, normalized);
```

- `null`/空白/IPv4 字面量直接 `false`（即使显式配置了 IP，也不会放行）。
- 每次调用先用 `refreshIfStale()` 检查 30 秒 TTL；然后 `trim`、小写、去掉全部尾部 `.`；用 `HostRules.matchesAny(domains, normalized)` 做**域名后缀匹配**（等于某条或为其子域；`api.openai.com.evil.example` 不匹配 `api.openai.com`）。
- 不检查端口，也不接收/检查 URL 路径（HTTPS 路径不可见，见第一节）。

### 4.4 `domains()`

- 先 `refreshIfStale()`；返回当前不可变 `List<String>` 快照（诊断/日志用）。
- `LocalProxyServer` 构造时用 `domains().size()` 打一条 info 日志（见 `LocalProxyServer.md`）。

### 4.5 刷新与线程安全 `refreshIfStale()`

```java
long now = System.currentTimeMillis();
if (now - lastScanAt < REFRESH_INTERVAL_MS) return;
synchronized (scanLock) {
    now = System.currentTimeMillis();
    if (now - lastScanAt < REFRESH_INTERVAL_MS) return;
    domains = scan();
    lastScanAt = now;
}
```

- 先无锁快速判断，再双重检查进入 `synchronized (scanLock)`；`domains`/`lastScanAt` 为 `volatile`；`scan()` 每次返回新 `List.copyOf`，读到的快照不可变。
- 构造时已 `scan()` 一次并设置 `lastScanAt`；所以初始加载后最迟 30 秒会再次读 DSH 文件（在后续 `matches()`/`domains()` 调用时触发，不是后台线程）。
- `LocalProxyServer` 每个实例持有自己的 `DirectBypassDomains`（每次 `connect()` 新建 `LocalProxyServer` 就新建白名单实例并重新读取 DSH）；客户端长时间运行时白名单随 TTL 刷新 DSH 变化。

## 五、与 `LocalProxyServer` 的集成

`LocalProxyServer` 新增 `private final DirectBypassDomains directBypass;`：

- 构造器：`this.directBypass = DirectBypassDomains.loadDefault();` 随后 `Log.info("智能模式直连白名单：" + directBypass.domains().size() + " 个域名（DSH 与模型 /v1 API；仅智能模式生效，全局模式不受影响）");`（在 `mode` 初始化之后、生成 PAC 之前）。
- `shouldTunnel(Authority target)` 的判断顺序（关键）：

```java
if (mode == Mode.GLOBAL) {
    // 全局模式：公网目标一律经服务器（OPEN_GLOBAL）；私网/回环 IPv4 直连。
    if (target.ipv4()) { ... IpRules.isPublicIpv4(...) ... }
    return true;
}
// 智能模式：直连白名单优先于服务器规则；命中后本机直连。
if (!target.ipv4() && directBypass.matches(target.host())) {
    return false;
}
return !target.ipv4() && isAllowed(target.host(), target.port());
```

- **全局模式**：在进入白名单判断之前已 `return`，白名单完全不生效——公网域名仍 `OPEN_GLOBAL`，私网/回环 IPv4 仍直连；`updateMode(GLOBAL)` 后立即按全局语义，无需重建白名单。
- **智能模式**：先判断 `!target.ipv4() && directBypass.matches(host) → false`（本机直连），**优先于服务器规则**（即使 `config.rules.domains` 含该域名、端口在 `config.rules.ports` 内也直连）；未命中白名单再走原规则（规则命中 → 隧道；否则直连）。
- 白名单匹配**不看端口**（`matches` 只接收 host）；故白名单域名在智能模式下**任意端口**都是直连；白名单也不对 IPv4 字面量生效（`!target.ipv4()` 且 `matches` 对 IP 返回 false）。
- 同一条 `shouldTunnel` 同时服务 CONNECT 与明文 `http://` 请求（`LocalProxyServer` 两个入口都调它）；因此白名单对两种协议一致生效。
- `LocalProxyServer.updateRules`（服务器规则热更新）**不改变** `directBypass`；服务器规则增删不能把白名单域名改成隧道，也不会给白名单加/删项。白名单刷新只依赖 TTL 重扫 DSH 文件（以及重新构造实例时重读全部来源）。
- 白名单命中后走 `handleDirectConnect` / `connectDirect`：直连 DNS 仍由 `DirectDnsResolver` 解析真实 IPv4（绕开 FakeIP），与普通直连相同；不经过 `TunnelClient`/服务器。
- 构造日志在主日志（`logs/client.log` 或控制台）中记录命中数量，不打印域名列表/配置内容或密钥。

## 六、配置方式与示例

| 方式 | 示例 | 生效时机 | 说明 |
| --- | --- | --- | --- |
| 内置域名 | `deepseek.com`、`api.openai.com` 等（见 3.1） | 始终 | 子域也命中 |
| DSH 配置自动发现 | `~/.dsh/.credentials.yaml`、`~/.dsh/profiles/<profile>/cordis*.yml / .yaml` 中带 `/v1` 的 URL 主机 | 初始 & 每 30 秒（下次 `matches()`/`domains()` 触发） | 只读；不解析 YAML、不记录密钥 |
| 系统属性追加 | `java -Dshadowrelay.direct.whitelist="extra.example,https://url.example/v1" ...` | 构造白名单时（即 `LocalProxyServer` 构造/客户端连接时） | 逗号/分号/空白分隔；域或 URL 均可；URL 不要求 `/v1` |
| 环境变量追加 | `SHADOWRELAY_DIRECT_WHITELIST="extra.example"` | 同上（构造时） | 与系统属性同解析规则 |
| API 基础 URL 环境变量 | `OPENAI_BASE_URL=https://api.openai.com/v1`、`*_API_URL`/`*_ENDPOINT` 等 | 同上 | 只收路径带 `/v1` 段的 URL 主机（避免把任意无关 URL 加入） |
| 覆盖 DSH 目录 | `-Dshadowrelay.dsh.home=D:/my-dsh` | 构造时读取 | 默认 `user.home/.dsh` |

- 修改 `~/.dsh` 下文件后：已创建的实例最多 30 秒后（下次 `matches()`/`domains()` 调用）生效；修改系统属性/环境变量后需重启客户端或重新连接（重建 `LocalProxyServer`）。
- 所有来源都经过 `HostRules.normalizeDomain` 与 `localhost`/IPv4 过滤；显式配置 IP 不会放行 IP。

## 七、调用关系

- **`LocalProxyServer`**：字段 `directBypass`（`DirectBypassDomains.loadDefault()`）；构造日志；`shouldTunnel` 智能分支 `directBypass.matches(target.host())`；`DirectBypassRoutingTest` 通过反射验证优先级。
- **`HostRules.normalizeDomain` / `HostRules.matchesAny`**：域名规范化与后缀匹配（白名单匹配复用了规则匹配语义）。
- **`DirectBypassDomainsTest`**（3 个测试）：内置/子域/IP/空值匹配、DSH 配置发现（`/v1`、`/openai/v1/`、排除 `/api`、`localhost`、`.credentials.yaml`）、系统属性追加（域/URL/大小写/子域/IP 拒绝）。
- **`DirectBypassRoutingTest`**（1 个测试）：构造 `LocalProxyServer` 后反射调用 `shouldTunnel`，验证智能模式白名单覆盖服务器规则、全局模式不生效、私网 IPv4 仍直连。
- **`structure/core/LocalProxyServer.md`**、**`structure/core/DirectBypassDomainsTest.md`**、**`structure/core/DirectBypassRoutingTest.md`**、**`structure/README.md`**（索引/边界/测试计数）。
- 不依赖/不修改：`RelayServer`（服务器规则/协议不变）、`DirectDnsResolver`（直连 DNS 路径不变）、`WindowsTunEngine`（数据面配置不写白名单）、`RelayAirFrame`/`RelayController`（UI 与连接流程不感知白名单；状态/规则 UI 不展示白名单）。

## 八、已知边界与常见坑（必读）

1. **HTTPS 路径不可见 → 域名粒度**：本地代理只能看到 `CONNECT host:port`，无法按 URL 路径判断 `/v1`。白名单命中后该域名（及子域）的**所有路径、所有端口**在智能模式下都直连；并不只限 `/v1` 请求。不要把它描述为“`/v1` 路径白名单”。
2. **仅智能模式生效，且优先于服务器规则**：`shouldTunnel` 的全局分支在判断白名单之前已 `return`；`GLOBAL` 下公网域名仍 `OPEN_GLOBAL`，私网 IPv4 仍直连。智能模式下白名单命中优先于 `isAllowed`（即使服务器规则包含该域名/端口也直连）。这是有意行为（防止模型 API 进隧道）；修改 `LocalProxyServer` 判断顺序时要保持或同步测试。
3. **不匹配 IP/localhost**：`matches` 对空白/null/IPv4 返回 false；`addDomain` 也拒绝 IP 与 `localhost`；显式 `-D...whitelist=1.2.3.4` 不会放行任何 IP。IPv4 字面量在智能模式本来直连（不经白名单），全局模式公网 IPv4 走 `OPEN_GLOBAL`。
4. **属性/环境变量只在构造时读一次**：`extras` 构造时固定（`List.copyOf(extraDomains())`）；TTL 刷新只重扫 DSH 文件。要 Dynamic 改属性/环境变量需重启/重建实例。
5. **DSH 文件发现是正则提取而非 YAML 解析**：URL 需以 `http(s)://` 开头且路径含 `/v1` 段（`(^|/)v1(/|$)`）；变量占位符（如 `${BASE}/v1`）或非 URL 形式不会被识别；`.credentials.yaml` 与 `profiles/*/cordis*.yml|yaml` 中大于 2 MiB 的文件跳过；IO/非法 URI/非法域名忽略。不读取/记录密钥。
6. **内置 `deepseek.com` 覆盖所有子域**（`api.`、`harness.`、`platform.`、`fe-static.` 等）及任意端口；如果只想对单个子域直连，需要调整 `BUILT_IN` 并评估影响（当前按 DSH 官方域名整域兜底）。
7. **诊断/日志**：`LocalProxyServer` 只打白名单域名数量（不打印域名列表/配置值）；`domains()` 返回快照供诊断，不要把它写入日志/外发。修改内置列表或发现逻辑时同步测试与文档。
8. **白名单不是服务器规则/不是全局例外**：它不通过协议下发、不保存到 `server.json`/`client.json`、不进入 `rules.changed`/`config.get`、不写入 PAC/`sing-box` 配置/UI；`LocalProxyServer.updateRules` 与白名单互不影响。
9. **测试依赖**：`DirectBypassRoutingTest` 依赖内置 `deepseek.com` 命中 `api.deepseek.com` 与反射访问 `LocalProxyServer$Authority`/`shouldTunnel`；`DirectBypassDomainsTest` 依赖 `forHome` 与 `-Dshadowrelay.direct.whitelist` 构造前设置（`@AfterEach` 清理）。新增/修改白名单实现时同步这两个测试与本文档。
10. **平台/运行环境**：DSH 目录默认 `~/.dsh`（Windows 为 `%USERPROFILE%\.dsh`）；可用 `-Dshadowrelay.dsh.home` 覆盖。不读取 hosts 文件、不访问网络、不做 DNS 查询（只对比字符串/域名后缀）。
