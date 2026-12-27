# ApiMessagesTest.java（控制 API 信封与 DTO 编解码单元测试）

- 路径：`shadowrelay-server/src/test/java/org/shadowrelay/server/ApiMessagesTest.java`
- 所属模块：`shadowrelay-server`（测试代码，JUnit 5）
- 被测对象：`org.shadowrelay.core.api.ApiMessages`（见 `structure/core/ApiMessages.md`）
- 性质：纯内存单元测试，不涉及网络、TLS 或文件。

## 测试方法

### 1. `requestEnvelopeEncodesAndDecodesRoundTrip`
构造 `ApiRequest(42, "rules.add", "tok", {"domain":"pixiv.net"}, "desktop")` → `encodeRequest` → `decodeRequest`，断言 `id/op/token/args.domain/clientId` 全部还原。

### 2. `requestDecodingIsLenientForUnknownFieldsAndMissingOptionalParts`
- 带未知字段 `extra`、`op`/`token` 含首尾空白：解析成功，未知字段被忽略，`op`/`token` 被 trim；
- 最小请求 `{}`：`id=0`、`op/token/clientId=null`、`args` 是空 JSON 对象；
- `"args":null`：归一为空对象。

### 3. `malformedRequestEnvelopesAreRejected`
逐一断言以下输入抛 `ProtocolException`：空负载、`not-json`、JSON 数组 `[1,2,3]`、`id` 为字符串、`id` 为小数 `1.5`、`op` 为数字、`args` 为数组。

### 4. `responseEnvelopeKeepsStableShape`
- 成功响应：JSON 包含 `"error":null`、`"data":{`，以 `{"id":5,"ok":true,"data":{` 开头；解码后 `ok=true, id=5, error=null`，`data.rulesVersion=3`、`domains=["a.example"]`；
- 失败响应：JSON 含 `"data":null`，以 `{"id":6,"ok":false,"data":null,"error":{` 开头；解码后 `ok=false`、`error.code=BAD_REQUEST`、`error.message` 保留；
- 空白 message 的失败响应回退为 code（`INTERNAL_ERROR`）。

### 5. `rulesChangedEventMatchesRulesListShape`
- `rulesChangedEvent(RulesSnapshot(7, [a.example,b.example], [80,443], [1.1.1.1/32]))` 编码后以 `{"event":"rules.changed","data":{` 开头；
- 解码得到 `event="rules.changed"`，`data` 含 `rulesVersion=7`、2 个域名、2 个端口、`ipCidrs[0]="1.1.1.1/32"`，且**不含** `configVersion` 等额外字段；
- `data` 与 `valueToTree(snapshot).toString()` 完全一致（与 `rules.list` 的 data 同构）；
- 解码数组 `[]`、空负载抛 `ProtocolException`。
- 备注：比较用字符串而非 `JsonNode.equals`，因为反序列化得到的数字节点是 `IntNode`，而 `valueToTree` 产出 `LongNode`，二者 `equals` 为 false 但 JSON 语义相同。

### 6. `argsHelpersValidateTypesAndRequiredFields`
- `optionalText` 缺失返回 null、非字符串抛 `IllegalArgumentException`、字符串 trim 后返回；`requireText` 缺失/空白抛 `IllegalArgumentException`；
- `hasArg` 对缺失与显式 null 返回 false，对非 null 字段返回 true。

## 运行方式

```bash
MAVEN_HOME="C:/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9" \
  /c/Users/Administrator/Documents/deepseek-harness/default-workspace/.tools/apache-maven-3.9.9/bin/mvn \
  -B -ntp -f pom.xml -pl :shadowrelay-server -am test \
  -Dtest='ControlApiIntegrationTest,ApiMessagesTest,ServerSetupTest' -Dsurefire.failIfNoSpecifiedTests=false
```

结果：6 个测试全部通过。

## 注意点

- 这些断言锁定了线协议信封的字段顺序、null 字段的存在方式与错误码文案，是服务端与客户端 `ControlClient` 的共同契约；修改 `ApiMessages` 的字段/顺序需同步更新本测试与 `structure/core/ApiMessages.md`。
- 测试文件放在 `shadowrelay-server/src/test/java/org/shadowrelay/server/`（与新增的服务端集成测试同目录），被测类来自 `shadowrelay-core` 的 `org.shadowrelay.core.api` 包。
