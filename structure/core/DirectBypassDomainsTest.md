# DirectBypassDomainsTest.java（直连白名单：内置域名、DSH 发现与显式追加）

- 路径：`shadowrelay-core/src/test/java/org/shadowrelay/core/proxy/DirectBypassDomainsTest.java`
- 所属模块：`shadowrelay-core`（测试；包 `org.shadowrelay.core.proxy`，与 `DirectBypassDomains` 同包，因此可调用包级 `forHome`）
- 本次新增（2026-12-27）：覆盖智能模式直连白名单 `DirectBypassDomains` 的三条行为——内置域名/后缀匹配、DSH 配置文件的 `/v1` URL 发现、`-Dshadowrelay.direct.whitelist` 显式追加。**不启动 `LocalProxyServer`、不联网**。

## 一、夹具

```java
@TempDir Path home;                 // 每个测试独立的临时 DSH 根目录

@AfterEach
void clearProperty() {
    System.clearProperty("shadowrelay.direct.whitelist");
    System.clearProperty("shadowrelay.dsh.home");
}
```

- 不修改/不依赖真实 `~/.dsh`：用 `DirectBypassDomains.forHome(...)` 显式传目录；`loadDefault()` 路径未在本测试覆盖（由 `DirectBypassRoutingTest` 构造 `LocalProxyServer` 时间接走 `loadDefault()`）。
- 每个测试结束清理 `shadowrelay.direct.whitelist` 与 `shadowrelay.dsh.home` 两个系统属性；**未清理/隔离进程环境变量**（`SHADOWRELAY_DIRECT_WHITELIST` 与 `BASE_URL`/`API_URL` 类环境变量若在测试进程外部设置，会被 `extraDomains()` 读入，但本测试的断言只针对特定域名，不依赖全集数量）。

## 二、3 个测试方法

### 1. `matchesBuiltInDshAndModelApiHosts`

- 构造：`DirectBypassDomains.forHome(home.resolve("missing"), true)`——DSH 目录不存在也不报错，仍保留内置白名单。
- 正向（true）：
  - `api.deepseek.com`、`harness.deepseek.com`、`platform.deepseek.com`（内置 `deepseek.com` 的后缀覆盖，包含 `api.`/`harness.`/`platform.` 等子域）；
  - `4sapi.ai`、`ai.rainyun.com`（当前 DSH profile 兜底）；
  - `api.openai.com`；
  - `API.OPENAI.COM.`（大小写 + 尾点归一化后匹配）；
  - `sub.api.openai.com`（子域后缀匹配）。
- 反向（false）：`example.com`、`api.openai.com.evil.example`（不是合法子域后缀）、`127.0.0.1`（IPv4 字面量，即使规则/白名单中出现 IP 也不匹配）、空串、`null`。
- 验证的是 `matches(String)` 的匹配语义；不涉及匹配后实际直连（由 `DirectBypassRoutingTest`/代理集成测试覆盖）。

### 2. `discoversDshProviderBaseUrlsWithV1Path`

在 `@TempDir home` 下建立：

```text
home/
  .credentials.yaml                     -> "console: https://cred.example/v1"
  profiles/desktop/cordis.patch.yml     -> 4 个 provider：foo.example/v1、bar.example/openai/v1/、
                                           not-v1.example/api、http://localhost:11434
  profiles/desktop/cordis.yml           -> "baseURL: https://ignored.example/api"
```

- 构造：`DirectBypassDomains.forHome(home, true)`（自动发现开启）。
- 断言：
  - `foo.example`（来自 `https://foo.example/v1`）命中；`foo.example.`（尾点）也命中；
  - `bar.example`（来自 `https://bar.example/openai/v1/`，带引号与尾部 `/`）命中；
  - `cred.example`（`.credentials.yaml` 中带 `/v1` 的 URL）命中；
  - `not-v1.example`（`/api` 路径，URL 不含 `/v1` 段）不命中；
  - `localhost`（`http://localhost:11434` 无 `/v1`，且 `localhost` 本身会被拒绝）不命中；`ignored.example`（`cordis.yml` 的 `/api` 路径）不命中；
  - `domains().contains("foo.example")`（诊断快照包含该域名）。
- 验证：DSH 配置是纯文本正则提取 + `/v1` 段校验（`(^|/)v1(/|$)`）；只读 `.credentials.yaml` 与 `profiles/*/cordis*.yml|yaml`；不读取 YAML 键结构、不读取/记录密钥。

### 3. `appendsExplicitWhitelistFromSystemProperty`

- 先 `System.setProperty("shadowrelay.direct.whitelist", "extra.example,https://url.example/v1,ANOTHER.EXAMPLE")`。
- 构造：`DirectBypassDomains.forHome(home, false)`——关闭 DSH 自动发现、不带 `@TempDir` 文件；仍读取系统属性追加项。
- 断言：
  - `extra.example` 及其子域 `sub.extra.example` 命中；
  - URL 项 `https://url.example/v1` 取主机 `url.example` 命中（显式列表中的 URL **不要求** `/v1`，见 `addUrlHost`）；
  - `ANOTHER.EXAMPLE` 归一化后命中（大小写不敏感）；
  - `unrelated.example` 不命中；
  - `192.0.2.10` 不命中（**即使显式指定 IP 也不会被当作域名放行**；`addDomain` 拒绝 IPv4）。

## 三、它们覆盖 / 不覆盖什么

- **覆盖**：内置域名的后缀/子域匹配、大小写/尾点归一化、IP/空值拒绝；DSH 配置的 URL 提取与 `/v1` 段校验、`cordis.patch.yml`/`cordis.yml`/`.credentials.yaml` 三类文件、`localhost` 与无 `/v1` 的排除；系统属性追加（域名/URL/大小写/子域/IP 拒绝）。
- **不覆盖**：`LocalProxyServer.shouldTunnel` 的模式优先级（由 `DirectBypassRoutingTest` 覆盖）；真实 `~/.dsh` 目录/`-Dshadowrelay.dsh.home`；`SHADOWRELAY_DIRECT_WHITELIST` 与 `*BASE_URL*`/`*API_URL*`/`*_ENDPOINT` 环境变量来源；30 秒 TTL 刷新与文件热变更；超大文件（>2 MiB）/IO 异常/非法 URI；网络/真实直连。
- 测试未对 `Domains` 做清空环境变量隔离；若在带 `SHADOWRELAY_DIRECT_WHITELIST` 或 `*_API_URL` 的 shell 中运行，集合可能更大，但本测试断言的正向/反向域名结果不变。

## 四、运行方式与实测

```bash
mvn -B -ntp -f pom.xml -pl :shadowrelay-core -am test -Dtest=DirectBypassDomainsTest
# 或全量：mvn -B -ntp -f pom.xml test
```

最新 surefire 报告（`shadowrelay-core/target/surefire-reports/org.shadowrelay.core.proxy.DirectBypassDomainsTest.txt`，2026-12-27 11:00）：`Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.293 s`。

## 五、注意点

1. **系统属性要在构造前设置**：`forHome()`/`loadDefault()` 在构造时调用 `extraDomains()` 并固定 `extras`；测试用 `@AfterEach` 清理，避免影响同一 JVM 中其它测试/后续构造。
2. **`forHome(home, false)` 关闭 DSH 发现**：避免 `@TempDir` 之外的真实/残留文件干扰；`DirectBypassDomainsTest` 的测试 3 用 `false`，测试 2 用 `true`。
3. **断言依赖内置 `deepseek.com` / `api.openai.com` 等**：修改 `BUILT_IN` 需同步本测试（正向/反向断言）与 `structure/core/DirectBypassDomains.md`。
4. **路径/URL 语义变化**：若将来改为解析 YAML 结构、或显式列表中的 URL 也要求 `/v1`，要更新测试 2/3 与文档（当前显式 URL 项走 `addUrlHost`，不要求 `/v1`；DSH/环境变量 URL 走 `addUrlIfV1`，要求 `/v1`）。
5. **没有 `mvn` 外的依赖**：纯 JUnit 5 + `@TempDir`；不启动代理、不占端口；耗时 < 1 秒。
6. 相关文档：`structure/core/DirectBypassDomains.md`（实现）、`structure/core/DirectBypassRoutingTest.md`（模式优先级）、`structure/README.md`（测试计数）。
