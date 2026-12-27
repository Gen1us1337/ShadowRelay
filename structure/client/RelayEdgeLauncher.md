# RelayEdgeLauncher.java（用本机 Microsoft Edge app 模式显示 Relay Air）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayEdgeLauncher.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`）
- 本次新增：替代旧 Swing 窗口的 UI 宿主启动器。把 `http://127.0.0.1:<port>/?token=…` 以 Edge 的 **app 窗口**（类似独立桌面应用，无地址栏）打开，并使用独立 `user-data-dir`，不读写用户日常 Edge 配置/登录态。

## 一、职责

1. `findEdge()`：在常见安装位置查找 `msedge.exe`。
2. `launch(String url, Path profileDir)`：以 `--app=<url>` + 独立 `--user-data-dir` 启动 Edge 子进程；返回 `Process`（供 `RelayApplication` 监听退出/销毁），失败或找不到 Edge 返回 `null`（由调用方回退默认浏览器）。
3. 不等待窗口关闭（调用方用 `Process.onExit()`）；不向 Edge 传入任何用户数据/凭据。

## 二、`findEdge()` 查找顺序

```java
String pf86 = System.getenv("ProgramFiles(x86)");
String pf = System.getenv("ProgramFiles");
candidates:
  1. %ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe   （若环境变量非 null）
  2. %ProgramFiles%\Microsoft\Edge\Application\msedge.exe        （若环境变量非 null）
  3. C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe
  4. C:\Program Files\Microsoft\Edge\Application\msedge.exe
返回第一个 Files.isRegularFile(candidate) 的路径；否则 null。
```

- 不读取注册表、不查找 `%LOCALAPPDATA%` 的 Edge 安装（如仅安装到用户目录则返回 null，回退系统默认浏览器）。
- 不检查 `msedge.exe` 是否可执行，只检查是否为常规文件。

## 三、`launch(String url, Path profileDir)`

```java
static Process launch(String url, Path profileDir) {
    Path edge = findEdge();
    if (edge == null) return null;
    try {
        Files.createDirectories(profileDir);
        List<String> command = new ArrayList<>();
        command.add(edge.toString());
        command.add("--app=" + url);
        command.add("--user-data-dir=" + profileDir.toAbsolutePath());
        command.add("--no-first-run");
        command.add("--no-default-browser-check");
        command.add("--disable-features=msEdgeSidebarV2,msEdgeDiscover,msEdgeCopilot");
        command.add("--window-size=1440,920");
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        return builder.start();
    } catch (IOException | RuntimeException e) {
        return null;
    }
}
```

| 参数 | 作用 |
| --- | --- |
| `--app=<url>` | 以 app 窗口打开 URL（无标签栏/地址栏；页面内没有模拟器的假窗口按钮，由真实 Edge 窗口提供窗口控制） |
| `--user-data-dir=<绝对路径>` | 独立配置目录，默认 `configDir/edge-ui-profile`（`%APPDATA%\ShadowRelay\edge-ui-profile`）；不读写用户日常 Edge 的配置、Cookie、扩展 |
| `--no-first-run` / `--no-default-browser-check` | 首次启动不弹引导/默认浏览器提示 |
| `--disable-features=msEdgeSidebarV2,msEdgeDiscover,msEdgeCopilot` | 禁用侧边栏/发现/Copilot 等界面元素，尽量让窗口只显示 Relay Air |
| `--window-size=1440,920` | 初始窗口大小（与前端 1440×900 优先设计匹配） |
| `redirectOutput(DISCARD)` / `redirectError(DISCARD)` | Edge 的 stdout/stderr 丢弃，不阻塞、不污染本应用日志（排障时看不到 Edge 自身输出） |

- 任意 `IOException | RuntimeException` → 返回 null（包括 `createDirectories` 失败、`start` 失败），由 `RelayApplication` 回退 `Desktop.browse` 或只记警告。
- 返回 `Process`；`RelayApplication` 将其包装为 `edgeProcess`，`dispose` 时 `destroy()`，并 `onExit().thenRun(exit::countDown)`。
- 若已有 Edge 实例与此 `--user-data-dir`：Edge 会把新 app 窗口交给已有进程（`builder.start()` 的进程可能立即退出，真实窗口仍在旧进程）——此时 `edgeProcess.onExit()` 会提前触发退出；独立 profile 目录在正常运行下只有一个 app 窗口，一般不会出现。此边界不是常见路径，但排障时知道“Edge 进程树与 `Process` 对象不一定一一对应”。

## 四、`RelayApplication` 中的调用上下文

```java
Path profileDir = controller.configDir().resolve("edge-ui-profile");
Process edge = null;
if (!Boolean.getBoolean("shadowrelay.noUi")) {
    edge = RelayEdgeLauncher.launch(url, profileDir);
    if (edge == null) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception e) {
            Log.warn("无法自动打开浏览器，请手动访问：" + url);
        }
    }
}
```

- `url` 来自 `RelayWebServer.appUrl()`，含本次运行的随机 token；不要在外部重复使用旧 URL。
- 找不到 Edge 时用默认浏览器打开同一个 URL（页面功能相同，只是不是 app 窗口）；若 `Desktop` 不可用/失败，只记录警告并继续运行。

## 五、常见问题与注意点

1. **系统未安装 Edge**：Windows 10/11 通常自带；若被精简或使用其他浏览器，`findEdge()` 返回 null，回退默认浏览器。`--app` 模式与 `window-size` 等特性仅 Edge/Chromium 支持。
2. **独立 profile 的清理**：`edge-ui-profile` 会随使用增长（缓存等）；删掉该目录是安全的（下次启动重建），不影响连接配置/令牌/主题。不要在应用运行时删除正在使用的 profile 目录。
3. **不要使用用户日常 Edge profile**：会混入扩展、登录态，并可能因已有 Edge 进程导致 app 窗口/进程退出语义异常；保持独立 `--user-data-dir` 是设计约束。
4. **Edge 自动更新/策略**：企业策略可能禁用 `--app` 或强制打开某些页面；此时窗口行为不可控，排障先确认能否手动用该 URL 打开页面。
5. **安全**：URL 中的 token 是本机 API 访问凭据；`RelayApplication` 会把它打印到 stdout 与日志（用于手动打开），截图/共享日志时注意不要泄露。
6. **窗口关闭即退出应用**：`RelayApplication` 监听 `edgeProcess.onExit()` → `exit.countDown()` → 关闭 Web 服务与 `RelayController`（断开 VPN、恢复网络）；这是预期行为（用户关闭 UI 窗口等于退出 ShadowRelay）。若希望后台保持 VPN，不要关闭 Edge app 窗口；当前版本没有“关闭窗口最小化到托盘”的功能。
7. **`RelayEdgeLauncher` 不设置工作目录**：`ProcessBuilder` 未指定 `directory`，继承 Java 进程的当前目录；`--user-data-dir` 是绝对路径，因此与 cwd 无关。
