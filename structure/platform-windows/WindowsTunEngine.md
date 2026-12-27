# WindowsTunEngine.java（Windows Wintun 数据面控制器）

- 路径：`shadowrelay-platform-windows/src/main/java/org/shadowrelay/platform/windows/WindowsTunEngine.java`
- 所属模块：`shadowrelay-platform-windows`（`org.shadowrelay.platform.windows`）
- 本次新增（核心）：Windows 系统 VPN 的数据面封装。**不自带 TCP/IP 协议栈**：它把随包分发的 **sing-box 1.14.11** 作为子进程运行（`app/engine/sing-box.exe` + `wintun.dll`），由 sing-box 创建/配置 Wintun 虚拟网卡、接管系统默认路由与 DNS，并把全部 TCP 通过本机 HTTP 代理交出；Java 侧负责生成数据面配置、生命周期、权限/可用性检查、就绪等待与错误处理。

> 结论先行：ShadowRelay 是 **自研控制面（Java）+ 成熟数据面（sing-box 子进程）**，不是自写 TCP/IP 栈。规则与智能/全局分流不在数据面配置里，而在 `LocalProxyServer`。

## 一、职责

1. 定位并校验引擎目录（`sing-box.exe`、`wintun.dll`）。
2. 生成 sing-box TUN 配置（`buildConfigJson`）并写入 `runtime/wintun-engine.json`。
3. 以 `sing-box.exe run -c <config>` 启动子进程，管理 stdout/stderr 重定向与日志文件。
4. 等待日志出现 `inbound/tun[tun-in]: started` 判定 TUN 就绪（18 秒超时），失败时读取日志末尾并清理进程。
5. 停止/重启数据面（`stop` / `restart`），供模式切换使用。
6. 生成唯一 Wintun 网卡名 `ShadowRelayVpn<后缀>`，避免进程被强杀后残留同名设备导致打开卡死。
7. 用 Win32 `Shell32.IsUserAnAdmin` 检测管理员权限（`java.lang.foreign` Linker 调用，无 JNA 依赖）。

## 二、常量、枚举与字段

```java
public enum Mode {
    SMART("smart"), GLOBAL("global");
    public String wire();
    public static Mode parse(String value); // "global"（忽略大小写）→ GLOBAL，其余 → SMART
}
private static final String INTERFACE_PREFIX = "ShadowRelayVpn";
private static final String SING_BOX = "sing-box.exe";
private static final String WINTUN = "wintun.dll";
```

| 字段 | 说明 |
| --- | --- |
| `engineDir` / `runtimeDir` | 构造时 `toAbsolutePath().normalize()`；引擎目录由 `RelayController` 传入 `locateEngineDir()` 结果，运行时目录为 `configDir/runtime` |
| `localProxyPort` | `LocalProxyServer.start()` 返回的实际端口；写入 sing-box HTTP 出站的 `server_port` |
| `lock` | 保护 `process`/`mode`/`configFile`/`logFile`/`outFile`/`interfaceName` |
| `process` | 当前 sing-box 子进程（`Process`） |
| `mode` | 当前数据面模式，默认 `SMART` |
| `configFile` / `logFile` / `outFile` | `runtime/wintun-engine.json` / `runtime/wintun-engine.log` / `runtime/wintun-engine.out` |
| `interfaceName` | 当前网卡名；每次 `start()` 重新生成 |

构造器：`public WindowsTunEngine(Path engineDir, Path runtimeDir, int localProxyPort)`。`RelayController.engineAvailable()` 也会用 `new WindowsTunEngine(engineDir, runtimeDir, 0).isAvailable()` 做纯检查。

访问器：`engineDir()`、`configFile()`、`logFile()`、`interfaceName()`、`mode()`、`isRunning()`（`process != null && process.isAlive()`）。

## 三、引擎目录定位 `locateEngineDir()`

`public static Path locateEngineDir()` 的查找顺序：

1. 系统属性 `shadowrelay.engine.dir`；若空则环境变量 `SHADOWRELAY_ENGINE_DIR`；若非空直接返回该目录（**不校验文件是否存在**）。
2. 代码来源位置：`WindowsTunEngine.class.getProtectionDomain().getCodeSource().getLocation()` → `code`；`base = Files.isDirectory(code) ? code : code.getParent()`（即 classes 目录或 jar 所在目录）；候选：
   - `base/engine`
   - `base/app/engine`
   - `base.getParent()/engine`（若父目录非空）
3. 当前工作目录（`user.dir`）：
   - `<cwd>/engine`
   - `<cwd>/app/engine`
   - `<cwd>/packaging/windows/engine`
4. 返回**第一个存在 `sing-box.exe` 的候选目录**；都不存在则 `engineDirFallback(candidates)`：返回第一个候选（为空则 `Path.of("engine")` 的绝对路径）——此时 `isAvailable()` 为 false，`start()` 会报组件缺失。

`isAvailable()`：`Files.isRegularFile(engineDir/sing-box.exe) && Files.isRegularFile(engineDir/wintun.dll)`。注意 **`libcronet.dll` 不在检查条件里**，但发行包应同时携带（`README-Windows.txt` 与 `THIRD-PARTY-NOTICES.txt` 均列出三个文件）。

## 四、启动 `start(Mode requestedMode)`

`public void start(Mode requestedMode) throws IOException`（`synchronized (lock)`）：

1. 若 `isRunning()` 直接返回（幂等）。
2. `!isAdministrator()` → `IOException("启用 Windows VPN 接管需要管理员权限；请以管理员身份重新运行 ShadowRelay")`。
3. `!isAvailable()` → `IOException("Wintun 引擎组件缺失：需要 <engine>/sing-box.exe 与 <engine>/wintun.dll。请重新安装或执行引擎下载脚本")`。
4. `Files.createDirectories(runtimeDir)`；`mode = requestedMode == null ? SMART : requestedMode`。
5. 固定路径：`configFile = runtimeDir/wintun-engine.json`、`logFile = runtimeDir/wintun-engine.log`、`outFile = runtimeDir/wintun-engine.out`。
6. **唯一网卡名**：

```java
interfaceName = INTERFACE_PREFIX + Math.floorMod(
        System.nanoTime() ^ (ProcessHandle.current().pid() * 0x9E3779B97F4A7C15L), 100000);
```

   → `ShadowRelayVpn` + `0..99999` 的十进制数（不补零），例如 `ShadowRelayVpn48213`；每次 `start()`（包括 `restart()`）都会换名。

7. 写 `buildConfigJson(mode, localProxyPort, interfaceName, logFile.toString())` 到 `configFile`（UTF-8）；清空 `logFile` 与 `outFile`。
8. 启动进程：

```java
ProcessBuilder builder = new ProcessBuilder(
        engineDir.resolve("sing-box.exe").toString(), "run", "-c", configFile.toString());
builder.directory(engineDir.toFile());
builder.redirectErrorStream(true);
builder.redirectOutput(outFile.toFile());
builder.environment().put("ENABLE_DEPRECATED_MISSING_DOMAIN_RESOLVER", "false");
Process started = builder.start();
```

   **关键**：stdout/stderr（合并）重定向到 `wintun-engine.out`，而 sing-box 配置的 `log.output` 是 `wintun-engine.log`，两者**必须是不同文件**；若相同，Windows 上 sing-box 无法以追加方式打开日志文件会静默退出（源码注释与实测均确认）。
9. `awaitTunStarted(started, Duration.ofSeconds(18))`：轮询进程存活并读取 `logFile`，其中包含 `"inbound/tun[tun-in]: started"` 时再等 250 ms 并返回 `proc.isAlive()`；超时返回 false。
10. 启动失败：先取 `tail(logFile, 12)`，为空则取 `tail(outFile, 12)`（此时进程仍存活，先抓日志末尾），再调用 `stopLocked()` 终止进程，随后抛 `IOException("Wintun 引擎启动失败（不会接管系统网络）。日志末尾：" + (tail.isBlank() ? "无输出" : tail))`。
11. 成功：`Log.info("Wintun 引擎已启动：interface=..., mode=..., 本地代理端口=..., 日志=...")`。

启动失败不会接管系统网络（按日志判断未启动就停止进程；`stopLocked` 最多等 5 秒 + 强制终止 3 秒）。

## 五、停止与重启

```java
public void stop();                              // synchronized(lock) → stopLocked()
public void restart(Mode requestedMode) throws IOException; // stopLocked(); start(requestedMode);
```

`stopLocked()`：把 `process` 置 null；若原进程非 null：

1. `current.destroy()`；
2. `waitFor(5, SECONDS)`；超时则 `destroyForcibly()` + `waitFor(3, SECONDS)`；
3. 记录日志"Wintun 引擎已停止；系统路由与虚拟网卡应由 Wintun/引擎自动清理"；
4. `InterruptedException` → 恢复中断标志并 `destroyForcibly()`；`RuntimeException` 记 warn。

`restart` 用于智能/全局切换（UDP 策略不同，必须重启数据面）：新进程会重新生成网卡名、重新写配置并启动；旧网卡由 sing-box/Wintun 在进程退出时清理。`RelayController.setMode` 在 restart 失败时会尝试 `restart(previous)` 回滚。

`close()` = `stop()`（实现 `AutoCloseable`）。

## 六、`buildConfigJson`（sing-box 1.14 数据面配置，核心）

```java
public static String buildConfigJson(Mode mode, int proxyPort, String interfaceName) throws IOException
public static String buildConfigJson(Mode mode, int proxyPort, String interfaceName, String logOutput) throws IOException
```

用 `new ObjectMapper().writerWithDefaultPrettyPrinter()` 生成 JSON；结构如下（字段顺序即代码顺序）：

```jsonc
{
  "log": { "level": "info", "timestamp": true, "output": "<logOutput 可空省略>" },
  "dns": {
    "servers": [
      { "type": "fakeip", "tag": "fakeip", "inet4_range": "198.18.0.0/15" },
      { "type": "local",  "tag": "local" }
    ],
    "rules": [
      { "query_type": ["A"],    "server": "fakeip" },
      { "query_type": ["AAAA"], "action": "reject" }
    ],
    "final": "local",
    "strategy": "ipv4_only"
  },
  "inbounds": [
    {
      "type": "tun",
      "tag": "tun-in",
      "interface_name": "<ShadowRelayVpn 后缀>",
      "address": ["172.19.0.1/30"],
      "mtu": 9000,
      "auto_route": true,          // 受测试属性 shadowrelay.engine.noRoute 影响
      "strict_route": true,        // 同上
      "stack": "mixed",
      "dns_mode": "hijack"         // noRoute=true 时为 "disabled"
    }
  ],
  "outbounds": [
    { "type": "http",   "tag": "proxy",  "server": "127.0.0.1", "server_port": <proxyPort> },
    { "type": "direct", "tag": "direct" }
  ],
  "route": {
    "find_process": true,
    "auto_detect_interface": true,
    "default_domain_resolver": "local",
    "rules": [
      { "action": "sniff" },
      { "process_name": ["java.exe", "javaw.exe", "ShadowRelay.exe"], "action": "route", "outbound": "direct" },
      { "protocol": "dns", "action": "hijack-dns" },
      /* 可选：额外旁路进程（shadowrelay.engine.bypassProcesses） */
      { "network": "udp", "port": 443, "action": "reject" },   // 仅智能模式
      { "network": "udp", "action": "route", "outbound": "direct" }, // 仅智能模式
      /* 全局模式则只有这一条 UDP 规则： { "network": "udp", "action": "reject" } */
      { "action": "route", "outbound": "proxy" }
    ],
    "final": "proxy"
  }
}
```

要点与原因：

- **FakeIP DNS**：`198.18.0.0/15` 给应用的 A 查询返回假地址；sing-box 记住域名映射，TCP 连接经 `sniff` 与 FakeIP 还原为域名后，由 HTTP 出站发 `CONNECT 域名:端口` 给本地代理（`127.0.0.1:<proxyPort>`），这样 `LocalProxyServer` 才能按域名做规则分流。AAAA 查询被拒绝（`strategy: ipv4_only`），客户端只走 IPv4。
- **Java 进程直连在 `hijack-dns` 之前**：`process_name: java.exe / javaw.exe / ShadowRelay.exe → direct`。Java 需要自己直连服务器与直连目标，且它用 `DirectDnsResolver` 发 DNS（不能被 FakeIP 劫持，否则直连目标得到 `198.18.x` 假地址）。`ShadowRelay.exe` 是发行版启动器名；开发/测试时 Java 进程名可能是 `java.exe`/`javaw.exe`。
- **额外旁路进程在 `hijack-dns` 之后**：`-Dshadowrelay.engine.bypassProcesses=a.exe,b.exe`（逗号分隔、去重、忽略空白），规则为 `process_name → route direct`。注释说明此顺序"保留其域名还原能力，但 TCP 直连绕过本地 HTTP 代理"；该属性**仅用于测试/排障**（例如保护 DSH 自身连通），正常发行不设置。
- **UDP 策略**：
  - 智能模式：拒绝 UDP 443（QUIC 强制回落 TCP，回落后的 TCP 再经 `LocalProxyServer` 分流——直连白名单 `DirectBypassDomains` 命中优先直连，其余按服务器规则走隧道或直连；白名单仅智能模式生效）；其它 UDP `direct`（不经过服务器，可能走物理网卡）。
  - 全局模式：拒绝**除 DNS 之外的全部 UDP**（DNS 由前面的 `hijack-dns` 规则优先处理），避免 UDP 绕过服务器泄漏；QUIC 同样回落 TCP。
- **最终规则** `{action: route, outbound: proxy}` + `route.final = "proxy"`：所有未被前面规则处理的 TCP 交给 HTTP 出站，即交给 `LocalProxyServer`；之后由它决定 `OPEN`/`OPEN_GLOBAL` 还是直连——所以**规则热更新不需要重启数据面**，只有模式切换（UDP 策略变化）才 `restart`。
- **测试/排障属性**（正常不设置）：
  - `shadowrelay.engine.noRoute=true`：`auto_route=false`、`strict_route=false`、`dns_mode="disabled"`——只创建 Wintun 网卡，不改系统默认路由/DNS，用于无扰动启动冒烟。
  - `shadowrelay.engine.bypassProcesses`：见上。
  - `shadowrelay.engine.dir` / `SHADOWRELAY_ENGINE_DIR`：指定引擎目录（见第三节）。

## 七、就绪检测与日志文件

- `awaitTunStarted(Process, Duration)`：循环直到 deadline：
  - 进程已死 → false；
  - `logFile` 存在且内容包含 `"inbound/tun[tun-in]: started"` → 睡 250 ms 后返回 `proc.isAlive()`；
  - 每轮睡 150 ms；`InterruptedException` 恢复中断标志并返回 false。
- `tail(Path, int)`：读取全部行取最后 `lines` 行用`\n`连接；读失败返回 `""`。
- 三个运行时文件（`runtimeDir`）：
  - `wintun-engine.json`：本次启动的 sing-box 配置（由 `buildConfigJson` 生成）；
  - `wintun-engine.log`：sing-box 自身日志经 `log.output` 写入（可能含目标域名）；
  - `wintun-engine.out`：进程 stdout+stderr 重定向（正常很少内容；启动失败时的兜底诊断）。
- 注意：`start()` 每次都会清空 log 与 out，然后重新写 config；`stop()` 不会删除文件；异常退出后残留的 `ShadowRelayVpn*` 网卡可在设备管理器卸载或重启系统（`README-Windows.txt` 第五节）。

## 八、管理员权限检测 `isAdministrator()`

- 非 Windows（`os.name` 不含 `win`）→ 返回 false。
- `Arena.ofConfined()` + `Linker.nativeLinker()` + `SymbolLookup.libraryLookup("shell32", arena)` 查 `IsUserAnAdmin`；`downcallHandle(symbol, FunctionDescriptor.of(ValueLayout.JAVA_INT))` 调用，非 0 即管理员；`finally arena.close()`。
- 任何 `Throwable` → `Log.warn("检测管理员权限失败：...")` 并返回 false（保守）。
- 发行启动命令带 `--enable-native-access=ALL-UNNAMED`（见根 README 与 `packaging/windows/ShadowRelay.cmd` 的 UAC 启动方式）。

## 九、调用关系

| 调用方 | 调用 | 说明 |
| --- | --- | --- |
| `RelayController` 构造器 | `WindowsTunEngine.locateEngineDir()` | 确定 `engineDir` |
| `RelayController.engineAvailable()` | `new WindowsTunEngine(engineDir, runtimeDir, 0).isAvailable()` | `RelayUiSource.engineAvailable()`（`RelayAirFrame` 的连接页/偏好页据此显示“未找到引擎组件”与引导；连接前置检查） |
| `RelayController.isAdministrator()` | `WindowsTunEngine.isAdministrator()` | `RelayUiSource.isAdministrator()`（`RelayAirFrame` 据此显示管理员引导/提示；连接前置检查，失败提示用管理员启动器） |
| `RelayController.connect()` | `new WindowsTunEngine(engineDir, runtimeDir, proxyPort)` → `start(Mode.parse(mode()))` | 在 `LocalProxyServer` 启动后启动数据面；失败时 `stop()` 并清理代理/控制连接 |
| `RelayController.setMode()` | `engine.restart(Mode.parse(next))` | 先重启数据面，再 `localProxy.updateMode(next)`；失败回滚 `restart(previous)` |
| `RelayController.disconnect()/close()` | `engine.stop()` | 先停 Wintun 数据面，再关本地代理与控制连接，恢复系统网络 |
| `RelayApplication` / `RelayController.elevateMessage()` | 无直接调用 | `RelayController.elevateMessage()` 返回管理员启动提示，由 `RelayAirFrame.showElevateInfo()` 弹窗显示（不自动提权） |

## 十、常见坑与边界

1. **Wintun 同名残留**：进程被强杀后 Windows 可能残留同名 Wintun 设备，下次 `open interface take too much time`。必须保持"每次 `start()` 生成唯一网卡名"；`restart` 也会换名。不要改成固定名。发现残留网卡在设备管理器卸载或重启。
2. **stdout 与 `log.output` 不能同文件**：`redirectOutput(outFile)` 与 `log.output=logFile` 已分开；修改日志文件名时保持两者不同。
3. **就绪判定依赖日志文案** `inbound/tun[tun-in]: started`（sing-box 1.14.11 实际输出）；升级 sing-box 版本时要重新核对并更新 `awaitTunStarted`。
4. **`start()` 幂等**：`isRunning()` 时直接返回，不会重新读 `requestedMode`；切换模式必须用 `restart()`。
5. **管理员权限**：非管理员无法启动 TUN；`RelayController.connect()` 已在启动前检查并给出中文提示，`WindowsTunEngine.start()` 也会再检查一次。
6. **`isAvailable()` 不检查 `libcronet.dll`**：若只缺 `libcronet.dll`，`start()` 会在 sing-box 启动阶段失败，错误通过 `wintun-engine.log`/`out` 的末尾给出；发行时三个文件都要带。
7. **全局模式 UDP 全拒**：游戏/VoIP 等 UDP 应用在全局模式下不可用；智能模式仅拒绝 QUIC 443、其它 UDP 直连（不走服务器、可能被本地网络策略影响）。
8. **IPv6 不启用**：TUN 地址只有 IPv4（`172.19.0.1/30`），AAAA 被拒，`strategy: ipv4_only`；服务器端也不支持 IPv6 目标。
9. **Java 进程直连规则放在 `hijack-dns` 之前是硬约束**：若顺序颠倒，Java 的 DNS 查询会被 FakeIP 劫持，`LocalProxyServer` 直连目标与 `TlsSupport` 解析服务器域名都可能得到 `198.18.x`；`TlsSupport`/`LocalProxyServer` 的 `DirectDnsResolver` 是第二道保险，但规则顺序仍不可改。
10. **`noRoute` 与 `bypassProcesses` 是测试/排障属性**：发行版/正常用户不要设置；`noRoute=true` 时数据面只建网卡不改路由/DNS，此时 Wintun 不会真正接管流量。
11. **日志可能含域名**：`wintun-engine.log` 由 sing-box 写入，可能包含目标域名；它位于本机 `%APPDATA%\ShadowRelay\runtime\`，不是上传数据。
12. **`restart` 期间短暂断网**：`README-Windows.txt` 说明切换模式会重启数据面约 1–3 秒。
13. **进程崩溃不自动重启**：`WindowsTunEngine` 不监控子进程存活并自动重启；子进程异常退出后 `isRunning()` 为 false，用户需断开/重连（`RelayController` 不会自动恢复数据面）。
