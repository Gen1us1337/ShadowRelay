# LegacyClient（旧客户端路径：Swing / 终端 / rules.json / 旧主题代码）说明

- 路径（本文件为总说明，对应以下文件）：
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/ClientApp.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/ClientTerminal.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/RulesStore.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/UiPreferences.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/UiTheme.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/ShadowRelayFrame.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/UiWidgets.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/MascotAssets.java`
  - `shadowrelay-client/src/main/java/org/shadowrelay/client/AppPaths.java`
  - `shadowrelay-platform-windows/.../WindowsSystemProxy.java`、`WindowsTransparentProxy.java`、`WinDivertNative.java`；`shadowrelay-platform-linux/.../LinuxSystemProxy.java`
- 所属模块：`shadowrelay-client` 等
- 本次未修改这些旧类（但 `Main` 改了分派逻辑：Windows GUI 默认不再走它们）。**新 Windows GUI 入口不调用它们**；它们仍被 `--menu`/`--cli`、非 Windows 默认路径或旧测试使用。不要在未确认兼容路径迁移前删除/重构它们。

## 一、新入口与旧路径的分界

| 入口 | 条件 | 调用链 |
| --- | --- | --- |
| **新入口**（Relay Air 原生 UI + Wintun） | Windows 有桌面且未指定 `--menu`/`--cli`；或任意平台 `--ui` 且非 headless | `Main.run` → `RelayApplication.run` → `RelayAirFrame`（Swing/Java2D，数据/动作经 `RelayUiSource`）+ `RelayController` → `ControlClient` / `LocalProxyServer` / `TunnelClient` / `WindowsTunEngine`；不启动 HTTP 服务、不依赖 Edge/浏览器 |
| **旧路径**（浏览器代理 + 系统 PAC 或终端） | 非 Windows 默认；`--menu`/`--cli`；Windows headless 且未 `--ui`；`--restore-proxy` 在 GUI/终端分派之前单独用旧 `ClientApp` 清理旧 PAC 后返回 0（不需要 `--menu`） | `Main.run` → `ClientApp.open` → `ClientTerminal` / `ShadowRelayFrame`（旧 Swing）→ `LocalProxyServer` + `TunnelClient` + `WindowsSystemProxy`/`LinuxSystemProxy`/`WindowsTransparentProxy` |

两者都使用 `client.json`、`client.lock`、令牌文件；**新旧入口不能同时运行**（`ClientApp.open` 与 `RelayController.open` 都用 `configDir/client.lock` 的单实例锁，后启动者会报 `"ShadowRelay 已经有另一个实例在运行，请先关闭它"`）。

`RelayController` 不调用下列任何旧类：`ClientApp`、`ClientTerminal`、`RulesStore`、`UiPreferences`、`UiTheme`、`ShadowRelayFrame`、`UiWidgets`、`MascotAssets`。唯一的新入口（`RelayApplication`/`RelayController`）→旧类调用是 `RelayController.cleanupLegacySystemProxy()` 中对 `WindowsSystemProxy.restoreIfOwned()` 的调用（**只用于清理旧版 PAC/系统代理残留**，新版自身不写系统代理）。`Main.run` 的 `--restore-proxy` 兼容分支会临时用旧 `ClientApp` 完成清理后返回 0（不走新入口，见 `structure/client/Main.md`）。

`AppPaths` 仍在用：`Main.run` 调 `AppPaths.defaultClientConfig()` 决定默认 `client.json` 路径。因此它不是"废弃代码"。

## 二、各旧文件用途

| 文件 | 用途 | 新入口是否调用 |
| --- | --- | --- |
| `ClientApp.java` | 旧客户端控制器（Swing 与 Linux 终端共用）：配置/令牌、连接生命周期、`rules.json` 读写、系统代理（PAC）安装与恢复、旧透明 IP 模式、运行统计；`ClientApp.open(configPath)` 获取 `client.lock` | **否**（仅 `--menu`/非 Windows 路径） |
| `ClientTerminal.java` | Linux（及 Windows `--menu`）终端交互客户端，编号菜单输入；调用 `ClientApp` 的方法 | **否** |
| `RulesStore.java` | 独立分流规则文件 `rules.json`（`RulesStore.FILE_NAME`）：只含域名、端口、透明 IP/CIDR，不含服务器地址/指纹/令牌；也兼容 Android 导出的规则文件与 `client-bootstrap.json`（只取规则） | **否**（新入口不读写 `rules.json`） |
| `UiPreferences.java` | 旧 Swing 界面主题偏好，保存在 `configDir/ui-preferences.json`；旧四主题 `neon` / `frost` / `noir` / `lilac` + 自定义颜色 | **否**；新主题在 `RelayUiPreferences`（`relay-ui.json`，`light`/`dark`） |
| `UiTheme.java` | 旧 Swing 主题颜色与绘制辅助（暗色/亮色/自定义） | **否** |
| `ShadowRelayFrame.java`、`UiWidgets.java`、`MascotAssets.java` | 旧 Swing FlatLaf 界面、控件与看板娘素材（`src/main/resources/.../assets/mascot-*.png`） | **否**；Relay Air 只使用 `web/assets/icon-256.png` |
| `AppPaths.java` | 默认客户端配置路径（`%APPDATA%\ShadowRelay\client.json` / `~/.config/shadowrelay/client.json`） | **是**（`Main` 使用） |
| `WindowsSystemProxy` / `LinuxSystemProxy` | 旧系统代理（PAC）设置与恢复；`WindowsSystemProxy` 的 `restoreIfOwned()` 被新入口用于清理旧残留 | **仅 `restoreIfOwned()`（Windows）** |
| `WindowsTransparentProxy` / `WinDivertNative` | 旧 WinDivert 透明 IP 重定向实验模式（`transparent.enabled`） | **否**；`THIRD-PARTY-NOTICES.txt` 明确 WinDivert 旧模式未启用/未打包进新发行包 |

## 三、旧路径数据流（供理解兼容代码）

```text
Main (非 Windows / --menu)
  └─ ClientApp.open(configPath)
       ├─ 读 client.json + rules.json（旧规则权威：rules.json 优先；不存在时从 client.json 生成）
       ├─ 取得 client.lock 单实例锁；配置日志
       └─ 连接时：
            ├─ 本地代理 LocalProxyServer（SMART 模式）+ 系统代理 PAC（WindowsSystemProxy / LinuxSystemProxy）
            ├─ 可选：旧透明 IP 模式 WindowsTransparentProxy + WinDivert（默认关闭）
            ├─ 规则修改：写入 rules.json，并通过 TunnelClient.syncRules(...) 发送 RULE_SYNC 整表同步
            └─ 探活/连接：TunnelClient.probe() / open(domain, port) → RelayServer
```

- 旧路径的规则文件是**客户端本地权威**（`rules.json`），修改后整表 `RULE_SYNC` 给服务器；这与新架构"服务器权威 + `rules.add/remove` + `rules.changed` 广播"完全不同。新架构下服务器 `RelayServer` 仍兼容 `RULE_SYNC`（见 `structure/core/RelayServer.md` 4.5），所以旧客户端仍能工作与广播。
- 旧路径的延迟/状态/统计来自 `ClientApp` + `RelayStats`；新入口改由 `RelayController` 采样。
- 旧路径会写系统代理/PAC（`WindowsSystemProxy` / `LinuxSystemProxy`），新入口**不写**，只在启动时通过 `WindowsSystemProxy(configDir/proxy-state.properties).restoreIfOwned()` 清理旧残留（`RelayController.cleanupLegacySystemProxy`，仅 Windows）。目录里的 `proxy-state.properties` 是旧版 PAC 快照文件；新入口不创建它（如存在且仍属于 ShadowRelay 会被恢复/清理）。

## 四、旧文件残留与迁移

| 文件/位置 | 新入口行为 |
| --- | --- |
| `%APPDATA%\ShadowRelay\rules.json` | 新入口**不读取、不写入、不删除**；旧版留下的文件仍在磁盘。规则以服务器 `server.json` 为准；新界面也没有导入/导出规则入口。若要清理可手动删除（不影响新入口）。 |
| `%APPDATA%\ShadowRelay\ui-preferences.json` | 新入口**不读取、不写入**；新主题在 `relay-ui.json`。旧四主题值不会迁移，新界面默认 `light`。 |
| `%APPDATA%\ShadowRelay\proxy-state.properties` | 新入口启动时 `restoreIfOwned()` 清理仍在生效的旧 PAC；之后不再维护该文件。 |
| `%APPDATA%\ShadowRelay\client.json` | 新旧入口共用；新入口读取时会把缺失字段补默认（`mode` 默认 `wintun`），`applyConnection` 会清空其中本地规则字段。旧入口仍按旧字段语义使用。 |
| `%APPDATA%\ShadowRelay\secrets\client.token` | 新旧共用同一令牌文件（路径由 `auth.tokenFile` 决定）。 |
| `%APPDATA%\ShadowRelay\client.lock` | 新旧共用同一单实例锁。 |

## 五、旧路径测试（仍保留在仓库）

| 测试 | 数量 | 覆盖 |
| --- | --- | --- |
| `ClientAppFlowTest` | 1 | 旧 `ClientApp`：导入→启动代理→停止→重载配置流程 |
| `ClientAppRulesFileTest` | 1 | 旧 `ClientApp` 与 `rules.json` 规则文件行为 |
| `RulesStoreTest` | 5 | `RulesStore` 解析/兼容/规范化 |
| `WinDivertTransparentIntegrationTest` | 1（**skipped**） | 旧 WinDivert 透明模式集成测试（当前环境按条件跳过） |

`shadowrelay-client` 模块最新实测 9 个测试、1 个 skipped：上表旧路径 8 个（含 1 个 skipped），加上 `RelayAirPreviewTest` 1 个（通过；离屏渲染原生 Relay Air 10 张截图，见 `structure/client/RelayAirPreviewTest.md`）。新入口的 Swing 交互/弹窗/键盘仍无自动化测试；`RelayController` 等业务逻辑以受控 Wintun 联调验证（见 `structure/README.md`）。

辅助/工具类（非测试断言）：`ClientAppCurlDriver`、`IconExport`、`UiSnapshotTool`。

## 六、维护注意点

1. **不要因为"旧代码"就删除**：`--menu`/`--cli` 与 Linux 默认路径仍在 `Main` 里被调用；旧测试也依赖这些类。要移除必须先调整 `Main` 的分派、帮助文本、`README-Windows.txt`（其故障排查一节仍推荐 `ShadowRelay.exe --menu`）、旧测试与文档。
2. **新旧入口不要互相引用**：新入口只允许在已说明的两处使用旧类（`AppPaths`、`WindowsSystemProxy.restoreIfOwned`）；新加功能不要通过 `ClientApp`/`RulesStore` 实现。
3. **`rules.json` 不是新架构的规则来源**：修改新入口的规则逻辑（`RelayController`/`RelayAirFrame`/`RelayUiSource`/`LocalProxyServer`）时不要读写 `rules.json`；否则会破坏"服务器唯一真源"。
4. **新旧同类概念区分**：`RelayUiPreferences`（新，`relay-ui.json`，light/dark，供 `RelayAirTheme`）vs `UiPreferences`（旧，`ui-preferences.json`，四主题，供旧 Swing）；`RelayController`/`RelayAirFrame`（新）vs `ClientApp`/`ShadowRelayFrame`（旧 Swing/终端）；`RelayAirIcons`/`RelayAirWidgets`（新原生组件）vs `UiTheme`/`UiWidgets`/`MascotAssets`（旧）。
5. **系统代理**：新入口不写 PAC/系统代理，避免与旧入口逻辑冲突；`RelayController` 的启动清理只是兜底。`WindowsSystemProxyTest` 属于平台模块旧测试（本轮实测 1 个 skipped）。
6. **旧 `WinDivert` 资源**：`packaging/windows/windivert/` 仍在仓库（`WinDivert.dll`、`WinDivert64.sys`、`LICENSE`、`VERSION`），但 `THIRD-PARTY-NOTICES.txt` 说明它不在新发行包启用/打包；新入口不引用 `WindowsTransparentProxy`/`WinDivertNative`。
7. **`--restore-proxy` 的处理顺序**：`Main.run` 在 `if (gui)` 之前处理 `restoreOnly`——用旧 `ClientApp.open(configPath)` → `cleanupStaleProxy()` → `close()` 清理旧 PAC 后返回 0，不需要 `--menu`，也不会打开 Relay Air；`--ui --restore-proxy` 在 headless 环境仍先返回 2。正常新入口启动时还会自动 `cleanupLegacySystemProxy()`（见 `structure/client/Main.md`）。
8. **日志与令牌**：旧 `ClientApp` 与新 `RelayController` 都写同一个 `logs/client.log`（由 `Log.configure` 配置）；不要同时在两个进程里运行。
9. **Linux 终端客户端已弃用**：`ClientApp`/`ClientTerminal` 仍可用于 `--menu` 兼容路径（旧浏览器代理，不是 Wintun VPN），但 Linux 发行包已改为 server-only（`scripts/package-linux.py` 不再复制 `packaging/linux/shadowrelay-client`，也不复制旧 `shadowrelay-client.jar`）。`packaging/linux/shadowrelay-client` 旧启动脚本仍留在仓库但不再随包分发，见 `structure/server/LinuxPackaging.md`。
10. **新 UI 已删除的旧文件**：`RelayWebServer.java`、`RelayEdgeLauncher.java`、`src/main/resources/org/shadowrelay/client/web/` 已删除；旧 `structure/client/RelayWebServer.md`、`RelayEdgeLauncher.md`、`structure/client-web/*` 也同步删除。参考 UI 文档请用 `structure/client/RelayAirFrame.md`、`RelayAirTheme.md`、`RelayAirWidgets.md`、`RelayAirIcons.md`、`RelayUiSource.java.md`、`RelayAirPreviewTest.md`。
