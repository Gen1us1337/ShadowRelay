# RelayUiPreferences.java（Relay Air 本机偏好：仅主题）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayUiPreferences.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- 本次新增：Relay Air **原生 Swing/Java2D 界面**的**本机偏好**，只保存主题（`light` / `dark`），位于 `%APPDATA%\ShadowRelay\relay-ui.json`。网络、规则与节点配置**不属于**本机偏好（它们在服务器 `server.json` 或 `client.json` 的连接信息里）。WebUI/Edge 版本已删除，主题由 `RelayAirTheme` 两套 `Palette` 应用。

## 一、字段与文件格式

```json
{
  "schemaVersion": 1,
  "theme": "light"
}
```

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `schemaVersion` | int | `1` | 预留版本号；当前 `load` 不校验版本（未知字段被 `JsonSupport` 忽略/按配置） |
| `theme` | String | `"light"` | 只允许 `"light"` / `"dark"`；其它值在 `sanitized()` 中归为 `"light"` |

- 文件位置：`configDir/relay-ui.json`（`RelayUiPreferences.load(Path configDir)` 内部 `configDir.resolve("relay-ui.json")`）。
- 与旧 `UiPreferences` 的 `ui-preferences.json`（`neon | frost | noir | lilac` 四主题）**是不同文件**；旧文件不被新入口读取或删除（见 `structure/client/LegacyClient.md`）。

## 二、方法

### `static RelayUiPreferences load(Path configDir)`

1. 若 `relay-ui.json` 存在：用 `JsonSupport.mapper().readValue(file, RelayUiPreferences.class)`；
2. 非 null → `sanitized()` 后返回；
3. 不存在、读取失败、JSON 非法或运行时异常 → 返回 `new RelayUiPreferences()`（`theme="light"`）。**不抛异常**（偏好损坏不影响启动）。

### `RelayUiPreferences sanitized()`

- `"dark".equalsIgnoreCase(theme)` → `theme = "dark"`；
- 否则 → `theme = "light"`。
- 原地修改并返回 `this`。

### `void save(Path configDir)`

1. `sanitized()`；
2. `Files.createDirectories(configDir)`；
3. `ConfigStore.writeTextAtomic(configDir.resolve("relay-ui.json"), prettyJson + System.lineSeparator())`（临时文件 + fsync + `.bak` + 原子移动，见 `ConfigStore`）；
4. 任何 `IOException | RuntimeException` **静默忽略**（主题保存失败不影响连接/界面）。

## 三、调用关系

- **`RelayController` 构造器**：`uiPreferences = RelayUiPreferences.load(configDir)`；`theme = uiPreferences.theme`。
- **`RelayController.setTheme(String requested)`**：归一化（`"dark"` 忽略大小写 → dark，否则 light），写 `this.theme`、`uiPreferences.theme`，调 `uiPreferences.save(configDir)`。
- **`RelayAirTheme` / `RelayAirFrame`**：`RelayApplication` 启动时 `RelayAirTheme.install(controller.theme())`；`RelayAirFrame` 构造器用 `normalizeTheme(source.theme())` 与 `RelayAirTheme.palette(theme)` 选调色板；`RelayAirFrame.tick()` 每秒比较 `source.theme()` 与当前 `theme`，不同则 `applyTheme` 重建整帧；偏好页 `changeTheme(next)` 调 `source.setTheme(normalized)` 后立即 `applyTheme(normalized)`（见 `structure/client/RelayAirFrame.md`、`RelayAirTheme.md`）。
- **`RelayUiSource.theme()`**：暴露 `controller.theme()`；不再有 `/api/status`、`/api/preferences` 或前端 `?theme=` 参数（HTTP 服务与 web 资源已删除）。
- **`RelayController.close()`**：不额外保存主题（`setTheme` 时已保存）。

## 四、注意点

- **仅主题**：不要把网络、规则、节点配置写进本文件；规则/配置的权威在服务器，连接信息在 `client.json`。
- **主题保存是“尽力而为”**：`save` 吞掉异常；极端磁盘错误下界面本次仍会切换（内存 `theme` 已更新），重启后回到旧值。
- **大小写不敏感**：`"Dark"`/`"DARK"` 会保存为 `"dark"`；其它任意字符串（包括旧四主题名）一律回退 `"light"`，不会迁移旧主题。
- **`schemaVersion`**：当前 `load` 不校验；如果将来更改文件结构，需要在这里加版本兼容并同步本文档。
- **文件权限**：`ConfigStore.writeTextAtomic` 的原子写与权限行为沿用 `ConfigStore`（不是密钥文件，不包含敏感数据）。
- **与 `ui-preferences.json` 的隔离**：升级后旧文件可能仍留在 `%APPDATA%\ShadowRelay\`；新界面不会读取它，无需手工迁移。
- **原生界面没有 `themePending`**：`setTheme` 是同步的内存写入 + 尽力保存文件；`RelayAirFrame.changeTheme` 调用后立即以新 `Palette` 重建。`tick()` 检测 `source.theme()` 与当前帧 `theme` 不一致时也会触发 `applyTheme`（例如控制器主题被其它途径修改）。
