# RelayApplication.java（Relay Air 桌面应用入口与退出编排）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayApplication.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- 本次新增：Windows GUI 新入口（由 `Main.run` 的 `gui` 分支调用）。负责打开 `RelayController`、启动本机 `RelayWebServer`、用 Edge app 窗口展示 Relay Air，并等待"用户关闭 Edge 窗口 / `POST /api/quit` / 进程关闭钩子"，最后按顺序恢复系统网络。

## 一、职责

1. 调用 `RelayController.open(configPath)` 获取单实例控制器（加载配置、取得 `client.lock`、清理旧系统代理残留）。
2. 创建 `RelayWebServer(controller, exit::countDown)`，取得带随机 token 的 `appUrl()`。
3. 以 `shadowrelay.noUi` 系统属性决定是否自动打开 UI：
   - 默认（`false`）：`RelayEdgeLauncher.launch(url, profileDir)` 启动 Edge app 窗口；找不到 Edge 时尝试 `Desktop.getDesktop().browse`（系统默认浏览器），再失败只记警告并提示手动访问 URL；
   - `true`：不启动任何 UI，打印提示并保持运行，直到 `/api/quit` 或进程被终止（无头/远程调试/自动化测试用）。
4. 注册 JVM 关闭钩子，并用 `AtomicBoolean disposed` 保证终止流程只执行一次。
5. 阻塞等待退出信号（`CountDownLatch exit`），最后执行 `dispose` 并移除关闭钩子。

## 二、`run(Path configPath)` 逐行逻辑

```java
static int run(Path configPath) throws Exception {
    RelayController controller = RelayController.open(configPath);
    CountDownLatch exit = new CountDownLatch(1);
    RelayWebServer web = new RelayWebServer(controller, exit::countDown);
    String url = web.appUrl();
    Log.info("Relay Air UI: " + url);
    System.out.println("ShadowRelay Relay Air UI: " + url);
    Path profileDir = controller.configDir().resolve("edge-ui-profile");
    Process edge = null;
    if (!Boolean.getBoolean("shadowrelay.noUi")) {
        edge = RelayEdgeLauncher.launch(url, profileDir);
        if (edge == null) {
            try {
                if (Desktop.isDesktopSupported()
                        && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI.create(url));
                }
            } catch (Exception e) {
                Log.warn("无法自动打开浏览器，请手动访问：" + url);
            }
        }
    }
    final Process edgeProcess = edge;
    AtomicBoolean disposed = new AtomicBoolean();
    Runnable dispose = () -> { ... };          // 见下
    Thread hook = new Thread(dispose, "shadowrelay-relay-shutdown");
    Runtime.getRuntime().addShutdownHook(hook);
    if (edgeProcess != null) {
        edgeProcess.onExit().thenRun(exit::countDown);
    }
    if (Boolean.getBoolean("shadowrelay.noUi")) {
        System.out.println("shadowrelay.noUi=true：界面服务保持运行，直到 /api/quit 或进程被终止");
    }
    try {
        exit.await();
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
    } finally {
        dispose.run();
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
        }
    }
    return 0;
}
```

关键点：

- **`appUrl()` 含 token**：`http://127.0.0.1:<随机端口>/?token=<32位hex>`；同时写到日志（`Log.info`）与 stdout（`ShadowRelay Relay Air UI: …`），方便 Edge 未自动弹出时手动复制（注意这是本机访问凭据，不要公开）。
- **Edge 用户数据目录**：`configDir/edge-ui-profile`（`%APPDATA%\ShadowRelay\edge-ui-profile`），独立于用户日常 Edge；由 `RelayEdgeLauncher.launch` 创建目录。
- **找不到 Edge 的回退**：`RelayEdgeLauncher.launch` 返回 null → 若系统支持 `Desktop.browse` 则用默认浏览器打开同一 URL；若 `Desktop.browse` 抛异常，仅 `Log.warn` 提示手动访问，然后**继续等待 exit**（此时不会有 `edgeProcess`，只能靠 `/api/quit`、JVM 关闭钩子或进程终止退出）。
- **退出信号来源**（任一先到即 `exit.countDown()`）：
  1. Edge 进程退出：`edgeProcess.onExit().thenRun(exit::countDown)`（用户关闭 Edge app 窗口）；
  2. `POST /api/quit`：`RelayWebServer` 在返回响应后 150 ms 调用 `onQuit`（即 `exit::countDown`）；
  3. `InterruptedException`：恢复中断标志并进入 finally 执行 dispose；
  4. JVM 关闭钩子（如 Ctrl+C、系统关机）：直接执行 `dispose`（它内部也 `exit.countDown()`），使主线程的 `exit.await()` 返回。
- **`dispose` 的实现**（防重入，顺序固定）：

```java
if (!disposed.compareAndSet(false, true)) return;
if (edgeProcess != null && edgeProcess.isAlive()) edgeProcess.destroy();
try { web.close(); } catch (RuntimeException e) { Log.warn("关闭本机 UI 服务失败：" + e.getMessage()); }
try { controller.close(); } catch (RuntimeException e) { Log.warn("关闭控制器失败：" + e.getMessage()); }
exit.countDown();
```

  1. 销毁 Edge 子进程（若还活着）；
  2. `web.close()`（`HttpServer.stop(0)`）；
  3. `controller.close()`（停指标定时器 → `disconnect()`：停 Wintun 引擎（恢复系统路由/DNS）→ 关本地代理 → 关控制连接 → 释放实例锁）；
  4. `exit.countDown()`（若 dispose 由关闭钩子触发，让主线程的 `await` 醒来）。
- `finally` 中 `dispose.run()`（幂等）+ `removeShutdownHook(hook)`（JVM 正在关闭时抛 `IllegalStateException` 忽略）。
- 返回 `0`。`run` 声明 `throws Exception`；`RelayController.open`、`new RelayWebServer` 的 `IOException` 冒泡到 `Main.run` 的 catch（打印"ShadowRelay 启动失败：…"，GUI 模式下弹 `JOptionPane`，返回 2）。

## 三、`shadowrelay.noUi=true` 模式

- 不启动 Edge，不调用 `Desktop.browse`；`edge == null`，不会注册 `edgeProcess.onExit`。
- 打印 `shadowrelay.noUi=true：界面服务保持运行，直到 /api/quit 或进程被终止`。
- 用途：自动化/受控联调与无桌面环境。端口由系统随机分配，需从 stdout 的 `ShadowRelay Relay Air UI: http://127.0.0.1:<port>/?token=...` 或日志读取 URL。
- 退出依赖 `POST /api/quit`（带 token）或外部终止进程（触发关闭钩子 `dispose`）。

## 四、与旧入口的区别

| 项目 | 新入口 `RelayApplication` | 旧路径 `ClientApp` + `ClientTerminal` |
| --- | --- | --- |
| UI | 本机 Web + Edge app 窗口 | Swing（旧 `ShadowRelayFrame`）/ 终端菜单 |
| 网络 | Wintun 虚拟网卡系统 VPN（sing-box 数据面） | 浏览器 PAC + 本地 HTTP 代理；Linux 终端 |
| 系统代理 | 不设置；启动时清理旧 PAC 残留 | 安装/恢复 PAC |
| 规则 | 服务器权威 + 控制 API 热更新 | 本地 `rules.json` / `RULE_SYNC` |
| 入口判断 | `Main.run` 中 `gui == true`（Windows 默认或 `--ui`） | `gui == false`（非 Windows 默认、`--menu`/`--cli`） |

`RelayApplication` 的 `run` 是**启动并阻塞**直到 UI 关闭；它不返回中间状态。`RelayController` 的 `close()` 与 `dispose` 的调用顺序见上。

## 五、调用关系

- **`Main.run`**：`if (gui) return RelayApplication.run(configPath);`
- **`RelayController.open / configDir / close`**。
- **`RelayWebServer(controller, exit::countDown)`、`appUrl()`、`close()`**。
- **`RelayEdgeLauncher.launch(url, profileDir)`**（见其文档）。
- **`java.awt.Desktop`**：找不到 Edge 时的默认浏览器回退。
- **`Log`**：`Log.info("Relay Air UI: " + url)`、`Log.warn(...)`、`Log.error`。
- **`Runtime.addShutdownHook`**：关闭钩子线程 `shadowrelay-relay-shutdown`。

## 六、错误处理与注意点

| 场景 | 行为 |
| --- | --- |
| 已有实例在运行（`client.lock` 被占） | `RelayController.open` 抛 `IOException("ShadowRelay 已经有另一个实例在运行，请先关闭它")` → `Main` 打印启动失败并弹窗（GUI）返回 2 |
| `RelayWebServer` 创建失败（端口分配失败等） | 异常冒泡到 `Main`，控制器尚未注册关闭钩子——**此时已打开的 `RelayController` 不会被 close**（因为 `RelayWebServer` 构造在 `open` 之后且没有 try/finally）；这是当前实现的资源泄漏边界（极端情况：本机回环端口无法分配） |
| 找不到 Edge 且 `Desktop.browse` 不可用/失败 | 只 `Log.warn`，不退出；需手动访问日志中的 URL 或 `/api/quit` |
| Edge 启动后立即崩溃 | `edgeProcess.onExit()` 触发 `exit.countDown()` → `dispose` 关闭 web/controller 并退出进程（返回 0） |
| 用户点窗口关闭 | Edge app 进程退出 → 同上 |
| `POST /api/quit` | 响应返回后 150 ms 触发 `exit.countDown()` → `dispose` |
| 进程被强杀（kill -9 / 任务管理器结束） | 关闭钩子不运行；Wintun 网卡/路由由 sing-box 退出清理/ Windows 回收，可能残留 `ShadowRelayVpn*` 网卡（文档多处提醒）；`client.lock` 由操作系统释放 |
| `shadowrelay.noUi=true` | 不启动任何 UI；等 `/api/quit` 或进程终止；注意仍会占用 `client.lock` 与随机 Web 端口 |
| 重复退出信号 | `AtomicBoolean disposed` 保证 `dispose` 只执行一次（Edge 退出、`/api/quit`、关闭钩子可能同时触发） |

- **不要交换 `dispose` 的顺序**：必须是 Edge → Web → Controller（`controller.close` 内部再按 Wintun 引擎 → 本地代理 → 控制连接）；若先关 Web 再关 Edge，不影响恢复网络，但若先关 controller 再关 Edge，窗口会短暂显示无法连接的页面。
- **`RelayApplication` 不处理 `--restore-proxy`**：`Main.run` 在进入 `gui` 分派之前已统一处理 `restoreOnly`（`ClientApp.open` → `cleanupStaleProxy()` → `close()`，返回 0）；因此 `--restore-proxy` 是单独的清理命令，不会进入 `RelayApplication`、不会打开 Relay Air 或启动 VPN。若同时带 `--ui` 且环境为 headless，`Main` 会先返回 2。
- **`exit.await()` 被中断**：恢复中断标志然后 `finally dispose`；不会重新中断传播给调用者（`run` 返回 0）。
- **日志与 stdout 都会出现带 token 的 URL**：`logs/client.log` 中 `Relay Air UI: …token=…`；这是为了排障时能手动打开，注意日志文件的安全保管（本机 token 每次运行重新生成）。
