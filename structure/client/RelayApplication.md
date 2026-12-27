# RelayApplication.java（Relay Air 原生桌面应用入口与退出编排）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayApplication.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`，包私有 final 类）
- 本次改动：**移除 `RelayWebServer` 与 `RelayEdgeLauncher`**，改为在 EDT 上创建原生 `RelayAirFrame`（Swing/Java2D，无 Edge/WebView/浏览器依赖），等待窗口关闭后按“停止 Wintun 引擎 → 关闭本地代理 → 关闭控制连接”的顺序恢复系统网络。由 `Main.run` 的 `gui` 分支调用（Windows 桌面默认 / `--ui`）。

## 一、职责

1. `RelayController.open(configPath)`：加载配置、取得 `client.lock` 单实例锁、配置日志、清理旧系统代理残留。
2. 安装与当前主题匹配的 FlatLaf（`RelayAirTheme.install`），在 **EDT** 上创建并显示 `RelayAirFrame`（传入 `RelayController` 作为 `RelayUiSource` 与退出回调 `onExit`）。
3. 注册 JVM 关闭钩子；等待 `exit` Latch；退出后移除钩子并返回 0。
4. `shadowrelay.noUi=true` 时不创建任何界面，保持控制面存活直到进程被终止（无界面/无头调试）。

## 二、`run(Path configPath)` 逻辑（最新源码）

```java
static int run(Path configPath) throws Exception {
    RelayController controller = RelayController.open(configPath);
    if (Boolean.getBoolean("shadowrelay.noUi")) {
        // 测试/无头模式：不创建窗口，保持控制面存活直到进程被终止。
        Log.info("shadowrelay.noUi=true：原生界面未启动，后台保持运行");
        Thread hook = new Thread(controller::close, "shadowrelay-relay-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        new CountDownLatch(1).await();
        return 0;
    }
    CountDownLatch exit = new CountDownLatch(1);
    Runnable onExit = exit::countDown;
    try {
        SwingUtilities.invokeAndWait(() -> {
            RelayAirTheme.install(controller.theme());
            RelayAirFrame frame = new RelayAirFrame(controller, onExit);
            frame.setVisible(true);
        });
    } catch (Exception e) {
        controller.close();
        throw e;
    }
    Log.info("Relay Air 原生界面已启动（Swing/Java2D，无浏览器依赖）");
    Thread hook = new Thread(() -> {
        try {
            controller.disconnect();
            controller.close();
        } catch (RuntimeException e) {
            Log.warn("关闭控制器失败：" + e.getMessage());
        }
    }, "shadowrelay-relay-shutdown");
    Runtime.getRuntime().addShutdownHook(hook);
    try {
        exit.await();
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
    } finally {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
        }
    }
    return 0;
}
```

要点：

- **没有 HTTP 服务、没有随机 token/URL、没有 Edge 进程、没有 `edge-ui-profile`**；`RelayApplication` 不打印界面地址，也不需要浏览器。界面直接调用 `RelayController`（`RelayUiSource`）的 Java 方法。
- **EDT 创建**：`SwingUtilities.invokeAndWait` 中依次 `RelayAirTheme.install(controller.theme())` → `new RelayAirFrame(controller, onExit)` → `frame.setVisible(true)`；`RelayAirFrame` 的构造器会 pack、按屏幕可用区域适配尺寸、启动每秒 ticker、绑定窗口关闭事件。
- **退出信号**：
  1. 用户关闭原生窗口：`RelayAirFrame.requestExit()`（连接中/已连接先弹确认）→ 后台 `source.disconnect()` + `source.close()` → `dispose()` → `onExit.run()` → `exit.countDown()` → 主线程 `exit.await()` 返回；
  2. JVM 关闭钩子（Ctrl+C、系统注销/关机、外部终止进程）：执行 `controller.disconnect()` + `controller.close()`（捕获 `RuntimeException` 记 warn）；
  3. `InterruptedException`：恢复中断标志，进入 finally（移除钩子）后返回 0。
- `finally` 只移除关闭钩子（`IllegalStateException`：JVM 正在关闭时忽略）。
- **`run` 返回 0**；正常关闭窗口后不再额外调用 `controller.close()`（帧的 `requestExit` 已完成）。

### 界面创建失败

`invokeAndWait` 内的任何异常（`HeadlessException`、`RelayAirFrame` 构造/布局异常、`setVisible` 异常等）会被 `catch (Exception e)` 捕获：`controller.close()` 后重新抛出；`Main.run` 捕获并返回 2（GUI 且非 headless 时弹 `JOptionPane`“ShadowRelay 启动失败：…”）。注意：`RelayController.open` 本身抛出的异常发生在 try 之前，此时控制器尚未建立，直接冒泡到 `Main`。

### `shadowrelay.noUi=true` 模式

- 只执行 `RelayController.open` + 日志 `shadowrelay.noUi=true：原生界面未启动，后台保持运行`；注册关闭钩子 `new Thread(controller::close, ...)`；`new CountDownLatch(1).await()` 永久等待（无 countDown 来源）。
- 不创建窗口、不安装 FlatLaf、不需要显示设备；适合无头/自动化环境（但 `RelayController` 的 Wintun/管理员检查仍在 `connect` 时才发生，UI 本身不会触发连接）。
- 退出方式：外部终止进程（触发关闭钩子 `controller.close()`，内部 `disconnect`）或 JVM 关闭；**没有 `/api/quit` 之类的退出接口**（旧 WebUI 的退出端点已删除）。该分支不打印 UI 地址（没有 UI 服务）。
- 若等待被中断，`await()` 抛 `InterruptedException` 由 `run` 向 `Main` 抛出（`Main` 作为启动失败处理）；正常用法不会中断。

## 三、启动与退出时序（Windows 默认）

```text
Main.main → Main.run（gui=true）
  └─ RelayApplication.run(configPath)
       ├─ RelayController.open(configPath)            // client.lock / client.json / Log.configure / 清理旧系统代理残留
       ├─ (noUi=true) 日志 + 关闭钩子 controller::close + 永久等待
       ├─ SwingUtilities.invokeAndWait:
       │     RelayAirTheme.install(controller.theme())
       │     RelayAirFrame frame = new RelayAirFrame(controller, exit::countDown)
       │     frame.setVisible(true)                   // 1220×800 适配屏幕可用区域、最小 1120×780、居中
       ├─ Log.info("Relay Air 原生界面已启动（Swing/Java2D，无浏览器依赖）")
       ├─ 注册关闭钩子：controller.disconnect() + controller.close()
       └─ exit.await()  ←── 用户关窗 → RelayAirFrame.requestExit()
                              ├─ （已连接/连接中）确认对话框
                              ├─ 后台 source.disconnect() → source.close()（RelayController）
                              └─ done（EDT）：dispose() → onExit.run() → exit.countDown()
```

关闭顺序（系统网络恢复）：`RelayController.disconnect()` 内部先 `engine.stop()`（Wintun/sing-box 退出、默认路由/DNS 恢复）→ `localProxy.close()` → `control.close()`；`controller.close()` 再停止指标定时器、释放 `client.lock` 与文件通道。`RelayApplication` 的关闭钩子与 `RelayAirFrame.requestExit` 都走这套顺序（`disconnect`/`close` 幂等）。

## 四、与旧入口（`ClientApp`）的区别

| 项目 | 新入口 `RelayApplication` | 旧路径 `ClientApp` + `ClientTerminal` |
| --- | --- | --- |
| UI | 原生 Swing/Java2D `RelayAirFrame`（本机窗口，无浏览器依赖） | 旧 Swing（`ShadowRelayFrame`）/ 终端菜单 |
| 进程/端口 | 不启动 HTTP 服务、不监听本机端口、不启动 Edge | 旧路径会配置系统代理/PAC；Linux 终端菜单 |
| 网络 | Wintun 虚拟网卡系统 VPN（sing-box 数据面） | 浏览器 PAC + 本地 HTTP 代理；Linux 终端 |
| 规则 | 服务器权威 + 控制 API 热更新 | 本地 `rules.json` / `RULE_SYNC` |
| 入口判断 | `Main.run` 中 `gui == true`（Windows 默认或 `--ui`） | `gui == false`（非 Windows 默认、`--menu`/`--cli`） |
| Linux | 不属于 Linux 入口；Linux 终端客户端已弃用（不再随 Linux 发行包分发，见 `structure/server/LinuxPackaging.md`） | 旧代码仍在仓库（`--menu` 兼容），不迁移 |

## 五、调用关系

- **`Main.run`**：`if (gui) return RelayApplication.run(configPath);`
- **`RelayController.open / theme / close`**（`RelayController` 是 `RelayUiSource` 生产实现）。
- **`SwingUtilities.invokeAndWait`**、**`RelayAirTheme.install`**、**`RelayAirFrame(RelayUiSource, Runnable)`**、**`frame.setVisible(true)`**。
- **`CountDownLatch exit`**：`onExit = exit::countDown` 注入 `RelayAirFrame`；`RelayAirFrame.requestExit` 在 `dispose()` 后调用；关闭钩子不调用 `onExit`（JVM 正在退出）。
- **`Runtime.addShutdownHook / removeShutdownHook`**：线程名 `shadowrelay-relay-shutdown`。
- **`Log`**：`Log.info("Relay Air 原生界面已启动（Swing/Java2D，无浏览器依赖）")`、`Log.info("shadowrelay.noUi=true：原生界面未启动，后台保持运行")`、`Log.warn("关闭控制器失败：…")`。
- **`RelayAirPreviewTest`**：不经过 `RelayApplication`，直接构造 `RelayAirFrame` 并注入 `MockSource`（不打开真实窗口、不启动 Wintun）。

## 六、错误处理与注意点

| 场景 | 行为 |
| --- | --- |
| 已有实例在运行（`client.lock` 被占） | `RelayController.open` 抛 `IOException("ShadowRelay 已经有另一个实例在运行，请先关闭它")` → 冒泡 `Main`（打印 + GUI 弹窗）返回 2；不创建窗口 |
| 原生窗口创建失败（无显示设备/Headless 等；FlatLaf 初始化失败会被 `RelayAirTheme.install` 内部吞掉，不会导致此分支） | `invokeAndWait` 异常 → `controller.close()` 后 rethrow → `Main` 返回 2；不会留下 `client.lock`（controller 已关闭） |
| 用户关窗 | `requestExit`：若 `CONNECTED`/`CONNECTING` 先确认；确认后后台 `disconnect`+`close` → 窗口 `dispose` → `onExit` → 主线程返回 0 |
| 用户取消退出确认 | `requestExit` 直接返回；窗口保持，连接不受影响 |
| JVM 关闭钩子（Ctrl+C/注销/强杀前的正常关闭） | 执行 `controller.disconnect()` + `controller.close()`；`RuntimeException` 记 warn；不调用 `onExit` |
| 进程被强杀（kill -9 / 任务管理器结束） | 关闭钩子不运行；Wintun 网卡/路由由 sing-box 退出清理/系统回收（可能残留 `ShadowRelayVpn*`）；`client.lock` 由操作系统释放 |
| `shadowrelay.noUi=true` | 不创建 UI、不占用显示；等待进程被终止；关闭钩子 `controller::close`（内部 `disconnect`）；无退出接口 |
| `exit.await()` 被中断 | 恢复中断标志 → finally 移除钩子 → 返回 0（此时 controller 仍在运行，直到 JVM 退出钩子/进程结束；主线程已返回，非守护线程若仍存在 JVM 不退出——`RelayController` 的定时线程是 daemon，`RelayAirFrame` 的 Swing Timer/EDT 是 daemon 类线程；实际主线程返回后 JVM 会退出并触发关闭钩子） |
| `RelayApplication.run` 抛异常到 `Main` | `Main` 打印“ShadowRelay 启动失败：…”，GUI 且非 headless 时 `JOptionPane` 弹窗，返回 2 |

- **不再有 `POST /api/quit`、`X-SR-Token`、`appUrl()`、`Desktop.browse` 回退、`edge-ui-profile`**：相关源码与文档已删除；退出只来自原生窗口关闭或 JVM 关闭钩子。
- **`RelayAirFrame` 的 pending 动作**：用户关窗时若规则操作/连接动作仍在后台 `SwingWorker`，`requestExit` 会先 `disconnect`+`close`；后台动作随后失败/成功，但 `RelayController` 已关闭（`closed=true` 后 `ensureControl/connect` 抛“应用已关闭”）；`RelayAirFrame` 的 `closing` 阻止 ticker 继续刷新。无专门取消机制（动作短时、异常被吞）。
- **退出顺序不可交换**：`RelayController.disconnect()` 内部固定“引擎 → 代理 → 控制连接”；`close()` 再释放锁；不要改成先关代理（Wintun 路由尚在时会中断连接）。
- **`shadowrelay.noUi` 不打印界面 URL（没有 Web 服务）**；调试原生 UI 请用 `RelayAirPreviewTest` 的离屏截图或直接运行桌面应用。
- **Linux 客户端已弃用**：`RelayApplication` 在非 Windows 平台也能打开 UI（`--ui`），但 `WindowsTunEngine`/`WindowsSystemProxy` 不可用，连接会失败；Linux 发布包只含服务端（见 `structure/server/LinuxPackaging.md`）。
- **`RelayApplication` 不处理 `--restore-proxy`**：`Main.run` 在进入 `gui` 分派之前已统一处理 `restoreOnly`（`ClientApp.open` → `cleanupStaleProxy()` → `close()`，返回 0），因此该参数不会进入 `RelayApplication`。
- **`RelayApplication` 不再依赖 FlatLaf API**（FlatLaf 仅在 `RelayAirTheme.install` 中使用）；`RelayAirFrame` 的窗口图标来自 `/org/shadowrelay/client/assets/icon-256.png`（不再是 `web/assets/`）。
