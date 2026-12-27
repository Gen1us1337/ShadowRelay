# Main.java（客户端入口：Windows GUI 新入口 / 旧终端菜单）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/Main.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- jar 入口：`shadowrelay-client/pom.xml` 的 shade 插件 `mainClass = org.shadowrelay.client.Main`；`Main.VERSION = "0.3.0"`。
- 本次改动：Windows 有桌面时默认改走 **`RelayApplication.run(configPath)`（Relay Air + Wintun 新入口）**；保留 `--menu`/`--cli`、非 Windows 默认的旧 `ClientApp` + `ClientTerminal` 路径，以及 `--restore-proxy`、`--config`、`--version`、`--help` 兼容参数。`--restore-proxy` 已调整为**先于 GUI/终端分派**统一处理（见下文）。

## 一、职责

1. 解析命令行参数（`--config`、`--ui`、`--menu`/`--cli`、`--restore-proxy`、`--version`/`-V`、`--help`/`-h`）。
2. 计算默认配置路径 `AppPaths.defaultClientConfig()`（Windows：`%APPDATA%\ShadowRelay\client.json`，缺 APPDATA 时用 `user.home/AppData/Roaming/ShadowRelay/client.json`；其它系统：`$XDG_CONFIG_HOME/shadowrelay/client.json` 或 `~/.config/shadowrelay/client.json`）。
3. 决定运行模式（`gui`），分派到新入口或旧路径。
4. 统一错误显示与退出码。

## 二、`main` 与 `run`

```java
public static void main(String[] args) {
    int code = run(args);
    if (code != 0) System.exit(code);
}
static int run(String[] args) { ... }   // 包私有，便于测试/嵌入
```

`run` 返回 0 表示正常退出（包括 `--version`/`--help` 和 UI 正常关闭）；返回 2 表示参数错误、无桌面环境却强制 GUI、或启动异常。

### 参数解析

| 参数 | 行为 |
| --- | --- |
| `--config <路径>` | 覆盖默认配置文件路径；若 `--config` 后没有值 → stderr `"--config 缺少路径"`，返回 2 |
| `--ui` | `forceUi=true`：强制 GUI（即使不是 Windows）；需要桌面环境，`headless` 时返回 2 |
| `--menu` / `--cli` | `forceMenu=true`：强制旧终端菜单路径 |
| `--restore-proxy` | `restoreOnly=true`：在进入 GUI/终端分派之前统一处理——`ClientApp.open(configPath)` → `cleanupStaleProxy()` → `close()`，然后返回 0（不打开 Relay Air、不启动 VPN；见下文） |
| `--version` / `-V` | 打印 `ShadowRelay Client 0.3.0`，返回 0 |
| `--help` / `-h` | 调用 `printHelp()`，返回 0 |
| 其它 | stderr `"未知参数：" + arg`，打印帮助，返回 2 |

- 解析在 `try { ... } catch (RuntimeException e)` 内包裹：任何参数处理期异常 → stderr `"参数错误：" + e.getMessage()`，返回 2。
- `--version`/`--help` 立即返回，不再处理后续参数（例如 `--version --bad` 只输出帮助/版本并返回 0，因为按顺序遇到就返回）。

### 运行模式判定

```java
boolean headless = GraphicsEnvironment.isHeadless();
String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
boolean gui = forceUi || (!forceMenu && os.contains("win") && !headless);
if (forceUi && headless) {
    System.err.println("当前环境没有桌面图形界面，请使用 --menu 终端模式。");
    return 2;
}
```

| 条件 | 结果 |
| --- | --- |
| Windows 且非 headless 且未强制 `--menu` | `gui=true` → **新入口** `RelayApplication.run(configPath)` |
| 任意平台 `--ui` 且非 headless | `gui=true` → 新入口（注意新入口内部使用 `WindowsTunEngine`/`WindowsSystemProxy`，非 Windows 下 `isAdministrator()` 返回 false、`engineAvailable()` 找不到 exe，连接会失败但 UI 仍可打开） |
| `--menu`/`--cli` | `gui=false` → 旧 `ClientApp` + `ClientTerminal` |
| 非 Windows 且未 `--menu` | `gui=false` → 旧 `ClientApp` + `ClientTerminal`（Linux 终端菜单） |
| `--ui` 且 headless | 打印提示，返回 2 |
| Windows 且 headless 且未 `--ui` | `gui=false` → 旧终端菜单 |

### `--restore-proxy` 与 GUI / 终端分派（try 块内的顺序）

```java
if (restoreOnly) {
    // 旧版会写入系统代理/PAC；新入口不再写系统代理，但保留清理命令以兼容升级。
    ClientApp app = ClientApp.open(configPath);
    app.cleanupStaleProxy();
    app.close();
    return 0;
}
if (gui) {
    return RelayApplication.run(configPath);
}
ClientApp app = ClientApp.open(configPath);
Runtime.getRuntime().addShutdownHook(new Thread(app::close, "shadowrelay-client-shutdown"));
new ClientTerminal(app).run();
app.close();
return 0;
```

- **`--restore-proxy`（`restoreOnly`）先于 GUI/终端分派处理**：无论平台、无论是否 Windows 桌面默认 GUI，都以旧 `ClientApp.open(configPath)` 打开配置（读取 `client.json`/`rules.json`、取得 `client.lock`）→ `cleanupStaleProxy()` 清理仍属于 ShadowRelay 的旧系统代理/PAC → `close()` → 返回 0。它**不会**进入 `RelayApplication`、不会打开 Relay Air，也不启动 Wintun VPN。`forceUi && headless` 的检查在 try 之前，因此 `--ui --restore-proxy` 在无桌面环境仍会先返回 2。
- `gui == true` → `RelayApplication.run(configPath)`：在 EDT 创建**原生 Swing/Java2D `RelayAirFrame`**（无浏览器依赖、无本地 HTTP 服务），阻塞到用户关闭原生窗口或 JVM 关闭；正常返回 0。它自己负责打开 `RelayController`、安装主题、创建原生窗口与退出清理（详见 `structure/client/RelayApplication.md`）。
- 否则（非 Windows 默认、`--menu`/`--cli`、Windows headless 且未 `--ui`）→ 旧 `ClientApp.open(configPath)`（读取 `client.json`、`rules.json`、取得 `client.lock`、初始化系统代理状态）+ `ClientTerminal` 交互菜单；注册关闭钩子 `shadowrelay-client-shutdown`；结束后 `app.close()`。

### 异常处理

```java
} catch (Exception e) {
    String message = e.getMessage() == null || e.getMessage().isBlank()
            ? e.getClass().getSimpleName() : e.getMessage();
    System.err.println("ShadowRelay 启动失败：" + message);
    if (gui && !headless) {
        try {
            JOptionPane.showMessageDialog(null, "ShadowRelay 启动失败：\n" + message,
                    "ShadowRelay", JOptionPane.ERROR_MESSAGE);
        } catch (Throwable ignored) { }
    }
    return 2;
}
```

- 覆盖 `RelayApplication.run`、`ClientApp.open`、`ClientTerminal` 抛出的 `Exception`（含 `IOException`、`IllegalArgumentException` 等）。
- GUI 且非 headless 时弹 `JOptionPane` 错误框（例如单实例锁冲突、原生窗口创建失败）；原生界面本身就是 Swing，不再有 Web/浏览器相关启动阶段。
- `Error`（如 `OutOfMemoryError`）不在此捕获。

## 三、`printHelp()` 输出

```
ShadowRelay Client 0.3.0
用法：shadowrelay-client [--config <client.json>] [--ui | --menu]
  --ui             强制使用图形界面（需要桌面环境）
  --menu, --cli    使用终端交互菜单
  --restore-proxy  清除残留且仍属于 ShadowRelay 的系统代理设置
  --config <路径>  自定义配置文件路径
  --version | --help
默认配置：Windows %APPDATA%\ShadowRelay\client.json；Linux ~/.config/shadowrelay/client.json
```

## 四、启动时序（Windows 默认）

```text
Main.main(args)
  └─ Main.run
       ├─ AppPaths.defaultClientConfig() / 解析 --config
       ├─ gui = forceUi || (!forceMenu && win && !headless)
       ├─ restoreOnly == true → ClientApp.open → cleanupStaleProxy → close，返回 0（不打开 UI）
       ├─ gui == true → RelayApplication.run(configPath)
            ├─ RelayController.open(configPath)  （client.lock、Log.configure、清理旧系统代理残留）
            ├─ （EDT）RelayAirTheme.install(theme) + new RelayAirFrame(controller, exit::countDown) + setVisible(true)
            ├─ 等待 exit（用户关闭原生窗口 → RelayAirFrame.requestExit：后台 disconnect → close → dispose → onExit）
            └─ JVM 关闭钩子：controller.disconnect() → controller.close()（Wintun 停止 → 代理关闭 → 控制连接关闭）
```

## 五、注意点与常见坑

1. **`--restore-proxy` 在进入 GUI/终端前处理**：`restoreOnly` 判断位于 `gui` 分派之前，所以 Windows 桌面默认 GUI 下直接运行 `ShadowRelay.exe --restore-proxy` 会走旧 `ClientApp` 清理旧 PAC 后退出 0，不会打开 Relay Air、不会启动 VPN（不需要再配合 `--menu`）。唯一例外是 `--ui --restore-proxy` 在 headless 环境会先因 `forceUi && headless` 返回 2。新入口正常启动时也会自动执行 `cleanupLegacySystemProxy()`（`WindowsSystemProxy.restoreIfOwned()`），所以多数旧 PAC 残留无需手动 `--restore-proxy`。
2. **`--ui` 在非 Windows 上不能真正启用 Wintun**：`RelayApplication` 会打开 Relay Air UI，但 `WindowsTunEngine` 不可用/非管理员，连接失败；非 Windows 用户应使用默认终端菜单（`ClientApp`）。
3. **配置路径默认值**：`AppPaths.defaultClientConfig()` 依赖 `%APPDATA%`（缺失时使用 `user.home/AppData/Roaming`）；`--config` 传入的路径会被 `RelayController` 规范化并取其父目录作为 `configDir`（令牌、主题、日志、runtime 都在该目录下）。**`--config` 改的不只是 client.json 位置，也改变所有伴随文件的位置。**
4. **非 GUI 路径的关闭钩子**：`Runtime.addShutdownHook(new Thread(app::close, "shadowrelay-client-shutdown"))`；`ClientApp.close` 负责恢复系统代理（若由它设置）；新入口的关闭钩子在 `RelayApplication` 内部（`shadowrelay-relay-shutdown`）。
5. **GUI 启动失败弹窗**：`RelayController.open` 的单实例错误（`"ShadowRelay 已经有另一个实例在运行，请先关闭它"`）会在 `Main` 捕获并以 Swing 弹窗呈现，然后返回 2。
6. **`main` 仅在非 0 时调用 `System.exit`**：正常关闭 UI 返回 0 时，若还有非 daemon 线程未结束，JVM 会继续等到它们结束；`RelayController` 的指标定时线程与 Swing EDT/Timer 均为 daemon，关窗流程已经 `disconnect`/`close` 并释放 `client.lock`；JVM 关闭钩子（`shadowrelay-relay-shutdown`）会再兜底执行 `disconnect`/`close`（幂等）。
7. **`--menu` 在 Windows 上仍是旧浏览器代理模式**：不是新的 Wintun VPN（`README-Windows.txt` 故障排查一节也说明"仅浏览器代理兼容路径，不是新的 Wintun VPN"）。
8. **`VERSION` 字符串**：`"0.3.0"`；修改版本号时需同步 `packaging/windows/README-Windows.txt`、`THIRD-PARTY-NOTICES.txt` 与根 `README.md` 中提及的版本（如保留）。
9. **不支持的参数组合**：`--ui --menu` 同时出现时 `forceMenu` 使 `gui=false`（`!forceMenu` 为 false，除非 `forceUi` 为 true）；即 `--ui` 优先于 `--menu`（`forceUi || ...`）。不要在脚本里混用这两个开关。
10. **`--config` 后跟的值以 `--` 开头**也会被当作路径（不检查）；路径非法会在 `RelayController.open` 的 `IOException("配置文件路径非法")` 等报错。

## 六、调用关系

- **`AppPaths.defaultClientConfig()`**：默认配置路径。
- **`RelayApplication.run(configPath)`**：Windows GUI 新入口。
- **`ClientApp.open(configPath)` / `cleanupStaleProxy()` / `close()`**：旧控制器（`--restore-proxy` 清理路径，以及非 GUI 终端路径）。
- **`ClientTerminal.run()`**：旧终端菜单。
- **`javax.swing.JOptionPane`**：启动失败弹窗（仅 GUI 且非 headless）。
- **`Log`**：新入口/旧路径内部使用（`Main` 本身只通过 `RelayController.open`/`ClientApp.open` 配置日志）。
- **测试**：`Main.run` 是包私有静态方法；现有客户端测试（`ClientAppFlowTest`、`ClientAppRulesFileTest`、`RulesStoreTest`、`WinDivertTransparentIntegrationTest`）覆盖旧路径；新入口目前没有 JUnit 用例，靠真机联调。
