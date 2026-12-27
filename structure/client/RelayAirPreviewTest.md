# RelayAirPreviewTest.java（原生 Relay Air 离屏视觉回归）

- 路径：`shadowrelay-client/src/test/java/org/shadowrelay/client/RelayAirPreviewTest.java`
- 所属模块：`shadowrelay-client`（测试源码）
- 本次新增：向 `RelayAirFrame` 注入内存 Mock（`RelayUiSource`），**不启动 Wintun、不建立网络连接、不显示真实窗口**，把浅色/暗色与主要页面离屏渲染为 PNG；用于评审原生界面与防止布局/绘制回归。

## 一、测试方法

```java
@Test
void rendersNativePagesForVisualReview() throws Exception
```

1. 输出目录：`Path.of("target", "relay-air-preview").toAbsolutePath()`（相对于 Maven 模块运行目录，即 `shadowrelay-client/target/relay-air-preview/`）；`Files.createDirectories(out)`。
2. 准备 `MockSource connected = new MockSource()`；按 `shots` 表逐张 `capture(source, theme, page, file)`；每张断言 `Files.size(file) > 20_000`（截图不应为空），最后打印 `Native UI screenshots: <out>`。

### shots 表（状态 / 主题 / 页面 / 文件名）

| 状态 | 主题 | 页面 | 输出 |
| --- | --- | --- | --- |
| `connected` | light | `connect` | `connect-light.png` |
| `connected` | dark | `connect` | `connect-dark.png` |
| `connected` | light | `rules` | `rules-light.png` |
| `connected` | dark | `config` | `config-dark.png` |
| `connected` | light | `channels` | `channels-light.png` |
| `connected` | dark | `activity` | `activity-dark.png` |
| `connected` | dark | `preferences` | `preferences-dark.png` |
| `MockSource.disconnected()` | light | `connect` | `connect-disconnected.png` |
| `MockSource.unconfigured()` | light | `connect` | `connect-setup.png` |
| `MockSource.global()` | dark | `connect` | `connect-global-dark.png` |

最新实测（`shadowrelay-client/target/relay-air-preview/`，2026-12-27 09:45，紧凑化后重跑）：10 张 PNG 均生成且尺寸为 **1220×800**（由 `RelayAirFrame` 新的首选内容尺寸决定，见 `capture` 说明）：

| 文件 | 尺寸 | 大小（约） |
| --- | --- | --- |
| `connect-light.png` | 1220×800 | 56.5 KB |
| `connect-dark.png` | 1220×800 | 56.3 KB |
| `connect-setup.png` | 1220×800 | 42.7 KB |
| `connect-disconnected.png` | 1220×800 | 54.1 KB |
| `connect-global-dark.png` | 1220×800 | 55.4 KB |
| `rules-light.png` | 1220×800 | 67.5 KB |
| `config-dark.png` | 1220×800 | 34.2 KB |
| `channels-light.png` | 1220×800 | 24.6 KB |
| `activity-dark.png` | 1220×800 | 22.5 KB |
| `preferences-dark.png` | 1220×800 | 35.9 KB |

全部大于 20 000 字节断言。目录中若另有 `crop-mode.png`（1400×480）等文件，是旧的辅助/裁剪图，**不是** `RelayAirPreviewTest` 生成的（测试只写 `shots` 表中的 10 个文件）。

## 二、`capture(source, theme, page, file)`

```java
source.setTheme(theme);
SwingUtilities.invokeAndWait(() -> {
    try {
        RelayAirTheme.install(theme);
        RelayAirFrame frame = new RelayAirFrame(source, () -> { });
        frame.showPage(page);
        frame.validate();
        Container content = frame.getContentPane();
        BufferedImage image = new BufferedImage(content.getWidth(), content.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        content.paint(g);
        g.dispose();
        ImageIO.write(image, "png", file.toFile());
        frame.disposeForPreview();
    } catch (IOException e) {
        throw new RuntimeException(e);
    }
});
```

- 整个渲染在 EDT 上完成（`SwingUtilities.invokeAndWait`）；`onExit` 传空 Runnable，避免触发退出流程。
- `new RelayAirFrame` 构造器完成 `pack()`、尺寸适配、`rebuildTopbar/rebuildContent` 并启动 1 秒 ticker；`showPage(page)` 再按指定页面重建；`validate()` 触发布局；`disposeForPreview()` **停止 ticker 并 `dispose()`**（不调用 `disconnect/close`，不触发 `onExit`）。
- **尺寸来源**：`capture` 不硬编码截图尺寸，取 `frame.getContentPane()` 的实际宽高。`RelayAirFrame` 构造器首选内容 **1220×800**（最小 1120×780，并按 `getMaximumWindowBounds()` 适配）；在可用桌面 ≥1220×800 的测试环境（本机）截图为 **1220×800**；若测试机可用桌面更小，窗口会被缩小、截图随之变小。断言只有文件大小 >20 000 字节，不做尺寸/像素级基线对比；评审截图时以 1220×800 为准。
- 用 `content.paint(g)` 把内容面板画到 `BufferedImage`（RGB）并写出 PNG。
- 若 `ImageIO.write` 抛 `IOException`，包装成 `RuntimeException` 从 EDT 抛出，使 `invokeAndWait` 失败。

## 三、`MockSource`（内存 `RelayUiSource` 实现）

| 状态预设 | 关键差异 |
| --- | --- |
| `new MockSource()`（默认 connected） | `state=CONNECTED`、`mode=smart`、`configured=true`、管理员/引擎可用；延迟 137 ms、上行 534_528 B/s（≈522 KB/s）、下行 20_027_802 B/s（≈19.1 MB/s）、`active=36 / tunneled=28 / direct=8`、`connectedSeconds=123`、`rulesVersion=12`、12 个域名（`pixiv.net`、`pximg.net`、`pixiv.org`、`nicovideo.jp`、`youtube.com`、`googlevideo.com`、`ytimg.com`、`google.com`、`x.com`、`twitter.com`、`fanbox.cc`、`patreon.com`）、端口 `[443,80]`、`ipCidrs=[]`；5 条活动事件（2 条 rules、1 条 handshake、2 条 system）；`serverConfig()` 首次按 `ConfigData(47, rulesVersion, mode, domains, ports, ipCidrs, LimitsData(128, 32768), TimeoutsData(5000, 30000), host, port)` 构造并缓存；`host=hk-edge-01.shadowrelay.example`、`port=8443` |
| `MockSource.disconnected()` | `state=DISCONNECTED`、延迟 -1、速率/连接数/连接时长为 0；活动最前插入“已断开 VPN，系统网络已恢复”（仍 configured） |
| `MockSource.unconfigured()` | `configured=false`、`state=DISCONNECTED`、清空 domains/config/events、延迟 -1、速率为 0、连接数为 0；活动仅“应用启动 · 尚未配置服务器连接，等待导入 bootstrap 或手动填写” |
| `MockSource.global()` | `mode=global`、延迟 166、上行 415_744 B/s（≈406 KB/s）、下行 23_488_102 B/s（≈22.4 MB/s）、`active=47 / tunneled=47 / direct=0`；活动 handshake 文案改为“已连接 · 全局模式 · 规则 v12” |

Mock 的其他实现行为：

- 只读 getter 返回固定值/`List.copyOf` 副本；`serverPinMasked()` 返回 `"A3A3A3A3…A3A3"`，`serverPin()` 返回 `"a3".repeat(32)`（64 位 hex）；`configPath=...\ShadowRelay\client.json`、`configDir=...\ShadowRelay`、`engineDir=C:/ShadowRelay/app/engine`；`loadToken()` 返回 `"mock-token-0123456789abcdef"`。
- 动作：`connect()` 把 state 设为 CONNECTED、latency=137；`disconnect()` 设 DISCONNECTED、latency=-1、connectedSeconds=0；`setMode()` 归一化并返回；`addRule()` 不存在则插到首位并 `rulesVersion++`；`removeRule()` 存在则移除并 `rulesVersion++`；`refreshRules()` 返回当前快照；`refreshConfig()` 返回 `serverConfig()`；`channels()` 返回一条 `ChannelView("api-1", "Windows · 主通道", "control", mode, "已连接", "client=windows · remote=127.0.0.1")`；`setTheme()` 归一化并写字段；`elevateMessage()` 返回“请关闭 ShadowRelay 后，右键以管理员身份运行 ShadowRelay.cmd。”；`importBootstrap()` 只把 configured 置 true；`updateConnection()` 写 host/port 并把 configured 置 true；`close()` 空操作。

## 四、运行方式与结果

```bash
# 只跑本类（先构建依赖模块）
mvn -B -ntp -f pom.xml -pl :shadowrelay-client -am test -Dtest=RelayAirPreviewTest
# 全量
mvn -B -ntp -f pom.xml test
```

最新 surefire 报告（`shadowrelay-client/target/surefire-reports/org.shadowrelay.client.RelayAirPreviewTest.txt`，2026-12-27 09:45 紧凑化后重跑）：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 11.65 s`。

## 五、覆盖与边界（如实）

- **覆盖**：连接页（已连接浅/暗、已断开、未配置首次启用、全局模式暗色）、分流规则页（浅色）、节点配置页（暗色）、通道页（浅色）、活动页（暗色）、偏好页（暗色）的离屏渲染；检查截图文件非空。
- **不覆盖**：按钮点击/键盘/焦点等交互断言；连接中/错误状态（`CONNECTING`/`ERROR`）的页面截图；弹窗（bootstrap 选择、手动连接、退出确认、toast）；规则增删后的页面、配置页浅色/通道页暗色等组合；像素级视觉 diff。`RelayAirFrame` 的已知边界（无 UI 自动化、无键盘全导航）见 `structure/client/RelayAirFrame.md`。
- **环境要求**：创建 `JFrame` 与 `RelayAirTheme` 静态初始化（读取系统字体）要求**非 headless** 图形环境（Windows 桌面 / 带显示服务器的 Linux）。无图形环境的 CI 上该测试会失败（不是跳过）；若要在 headless 下只做逻辑验证，可把 `capture` 改为只渲染 JPanel 并去掉 `JFrame`（当前实现未这样做）。
- **不要写真实数据**：Mock 里的主机名、指纹、令牌都是占位值，不连接网络、不读取真实配置。
- **与最新 UI 的关系**：本测试所用的 `MockSource` 数据没有变化，但截图环境已随 `RelayAirFrame` 紧凑化为 1220×800 + `RelayAirTheme` 字号可读性补偿（`font()/mono()` 不再直接 0.75×px）；新增/调整字号、内边距或布局常量后应重跑本测试并更新上表（尺寸/大小/时间）。`MockSource` 不需要为尺寸调整改动。
- 新增页面/状态时：在 `shots` 表加一行（`{MockSource 预设, 主题, 页面, 文件名}`），必要时扩展 `MockSource` 的字段/预设，并更新本文档的 shots 表与实测清单。
