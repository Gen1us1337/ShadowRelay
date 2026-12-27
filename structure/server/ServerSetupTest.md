# ServerSetupTest.java（ServerConfig 新字段默认值/校验与离线管理版本语义测试）

- 路径：`shadowrelay-server/src/test/java/org/shadowrelay/server/ServerSetupTest.java`
- 所属模块：`shadowrelay-server`（测试代码，JUnit 5）
- 被测对象：`org.shadowrelay.core.config.ServerConfig`（新字段与校验）、`org.shadowrelay.server.ServerSetup`（初始化与离线编辑的版本递增）
- 性质：文件级测试，使用 `@TempDir`，不启动网络服务。

## 测试方法

### 1. `legacyServerJsonWithoutNewFieldsGetsSafeDefaults`
- 手写一份**旧版** `server.json`（没有任何 `defaultMode` / `rulesVersion` / `configVersion` / `allowGlobal` 字段），经 `ConfigStore.load().validate()` 加载；
- 断言默认值：`defaultMode="smart"`、`rulesVersion=1`、`configVersion=1`、`policy.allowGlobal=true`、原有白名单保持 `[pixiv.net]`；
- `save` 后检查文件包含 `"defaultMode" : "smart"`、`"rulesVersion" : 1`、`"configVersion" : 1`、`"allowGlobal" : true`，再次加载值一致——证明旧配置无需迁移即可升级读写。

### 2. `validateRejectsInvalidModeAndVersions`
- `defaultMode="turbo"` → `IllegalArgumentException` 且消息含 `defaultMode`；
- `rulesVersion=0` / `configVersion=0` → `IllegalArgumentException` 且消息分别含 `rulesVersion` / `configVersion`；
- `"  GLOBAL "` 规范化为 `"global"`；空白回退为 `"smart"`；
- `policy.allowGlobal=false` 校验通过且保持 false；默认配置为 true。
- 通过辅助方法 `baseConfig()` 提供除被测字段外的合法基准（含一个客户端凭据，否则会先在 `auth.clients` 校验处失败）。

### 3. `initializeBumpsVersionsOnReinitializeAndHonorsDefaultMode`
- 首次 `ServerSetup.initialize(configFile, "hk.example", 8443, [pixiv.net], [], [443,80], "smart")`：`defaultMode=smart`、两个版本均为 1、`allowGlobal=true`；重新 `load` 一致；
- 再次 `initialize(..., [pixiv.net, pximg.net], [1.1.1.1/32], [443], "global")`：`defaultMode=global`、`rulesVersion=2`、`configVersion=2`，白名单为新的域名列表（重新初始化视为规则变化，版本各 +1）；
- 再次以非法模式 `"bogus"` 初始化：抛 `IllegalArgumentException`，文件保持原样（`rulesVersion=2, configVersion=2, defaultMode=global`）——不会在写盘前破坏现有配置。

### 4. `offlineEditsBumpVersionsConsistently`
- `updateWhitelist(configFile, "pixiv.net,pximg.net", "1.1.1.1/32", "443", "global")`：两个版本各 +1（→2），`defaultMode=global`，域名/CIDR/端口均更新；
- 以非法模式再次 `updateWhitelist`：抛异常，不写盘、版本与模式保持（2/2/global）；
- `updateDomains(configFile, "only.example")`：两个版本各 +1（→3），`defaultMode` 保留 `global`；
- `updateDefaultMode(configFile, "smart")`：`rulesVersion` 不变（3），`configVersion` +1（→4）；非法模式抛异常；
- `updatePublicHost(configFile, "edge.example")`：仅 `configVersion` +1（→5），公网地址更新；
- 最终 `ServerSetup.load` 结果与上述一致。

## 运行方式

```bash
MAVEN_HOME="C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9" \
  /c/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9/bin/mvn \
  -B -ntp -f pom.xml -pl :shadowrelay-server -am test \
  -Dtest='ControlApiIntegrationTest,ApiMessagesTest,ServerSetupTest' -Dsurefire.failIfNoSpecifiedTests=false
```

结果：4 个测试全部通过。

## 注意点

- `ServerSetup.initialize` 会生成新证书与客户端令牌，测试在 `@TempDir` 中进行，不触碰真实 `data/` 目录。
- 旧版 JSON 夹具用文本块硬编码了 `schemaVersion=1` 时的全部原有字段（Jackson 在 `JsonSupport` 中开启了 `FAIL_ON_UNKNOWN_PROPERTIES`，多字段会报错；缺字段则用字段初始值），因此能真实模拟旧版本 `server.json`。
- 与 `ControlApiIntegrationTest` 中在线路径的版本断言互补：本测试覆盖离线 `ServerSetup` 路径，集成测试覆盖在线 `RelayServer` 路径，两者使用同一版本语义。
