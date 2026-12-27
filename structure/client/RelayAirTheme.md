# RelayAirTheme.java（Relay Air 原生界面的调色板、字体与格式化）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayAirTheme.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`，包私有 final 工具类）
- 本次新增：为 Swing/Java2D 原生界面提供浅色/暗色调色板（`Palette`）、FlatLaf 安装、字体选择、抗锯齿设置与全部界面格式化函数（速率/延迟/时长/版本/时钟/端口/模式标签）。

## 一、常量与调色板 `Palette`

```java
static final String LIGHT = "light";
static final String DARK = "dark";
private static final long MB = 1_048_576L;
```

`static final class Palette` 共 31 个 `final Color` 字段（另含 `String name`），命名沿用批准设计稿的 token 语义（以前对应 CSS 变量，现在只有 Java 颜色值）：

`bg, topbar, card, cardSoft, cardBlue, line, lineStrong, ink, ink2, text, muted, faint, blue, blueDark, blueSoft, blueLine, green, greenSoft, greenInk, red, redSoft, redInk, warm, warmSoft, violet, violetSoft, cyan, cyanSoft, shadow, navHover, inputBg`

| token | 浅色（`LIGHT_PALETTE`） | 暗色（`DARK_PALETTE`） | 用途 |
| --- | --- | --- | --- |
| `bg` / `topbar` | `#F4F6F9` / `#FAFBFC` | `#0A0E16` / `#0C111A` | 页面背景 / 顶栏 |
| `card` / `cardSoft` / `cardBlue` | `#FFFFFF` / `#F8FAFC` / `#EDF4FF` | `#111823` / `#0D141F` / `#13213A` | 卡片底色 / 次卡片 / 选中卡片（蓝） |
| `line` / `lineStrong` | `#E5EAF1` / `#D4DCE8` | `#1C2635` / `#2A384D` | 普通/强调描边 |
| `ink` / `ink2` / `text` / `muted` / `faint` | `#0F172A` / `#1E293B` / `#475569` / `#7B8798` / `#A3ADBC` | `#F3F6FB` / `#E4EBF5` / `#B5C0D0` / `#7E8DA2` / `#58667A` | 标题/正文/次要/极淡文字 |
| `blue` / `blueDark` / `blueSoft` / `blueLine` | `#1F5FFF` / `#1748D6` / `#EAF2FF` / `#BFD4FF` | `#5C91FF` / `#3C72E8` / `#15243D` / `#2A4B7F` | 主色（智能模式、主按钮、链接、选中） |
| `green` / `greenSoft` / `greenInk` | `#16A36A` / `#E6F7EF` / `#0E7A4F` | `#3DD68C` / `#102B22` / `#5FDFA2` | 已连接/成功/正常 |
| `red` / `redSoft` / `redInk` | `#D94A4A` / `#FDECEC` / `#B83232` | `#FF7373` / `#2C171B` / `#FF9A9A` | 错误/危险/失败 |
| `warm` / `warmSoft` | `#A0661F` / `#FFF4E4` | `#E4A760` / `#2B1F12` | 警告/全局模式/连接中 |
| `violet` / `violetSoft` | `#6D61E8` / `#F0EEFF` | `#A294FF` / `#1C1A36` | 全局模式、品牌渐变 |
| `cyan` / `cyanSoft` | `#0E9FB3` / `#E6F7F9` | `#41CADB` / `#102A31` | 辅助强调色 |
| `shadow` | `rgba(15,23,42,18)` | `rgba(0,0,0,80)` | 卡片投影 |
| `navHover` / `inputBg` | `#F0F3F8` / `#FFFFFF` | `#151E2C` / `#0E1520` | 导航/图标悬停、输入框背景 |

```java
static Palette palette(String theme) {
    return DARK.equalsIgnoreCase(theme) ? DARK_PALETTE : LIGHT_PALETTE;
}
```

- 两套调色板为静态常量，**运行时不可变**（只有 `Color` 值引用）；未知/null 主题一律回退浅色。
- 颜色值通过 `c("#RRGGBB")`（`Color.decode`）创建；半透明色用 `new Color(r,g,b,a)` 或 `alpha(color, alpha)`。
- 组件不硬编码色值：`RelayAirFrame` 持有当前 `Palette p`，`RelayAirWidgets` 接收 `Palette` 参数；切换主题时整帧重建（旧组件被丢弃）。

## 二、FlatLaf 安装 `install(String theme)`

```java
static void install(String theme) {
    try {
        if (DARK.equalsIgnoreCase(theme)) FlatDarkLaf.setup();
        else FlatLightLaf.setup();
        UIManager.put("Component.arc", 12);
        UIManager.put("Button.arc", 12);
        UIManager.put("TextComponent.arc", 12);
        UIManager.put("ScrollBar.thumbArc", 12);
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("FileChooser.readOnly", Boolean.TRUE);
    } catch (RuntimeException ignored) {
        // 没有 FlatLaf 时仍能使用默认 Swing LAF；自绘组件不依赖它。
    }
}
```

- 只在原生标准控件（`JFileChooser` 文件选择器、滚动条、对话框里的文本组件等）上生效；Relay Air 的卡片/按钮/导航等全部自绘，不依赖 FlatLaf。
- `FileChooser.readOnly=true` 用于 bootstrap 选择对话框（只读选择文件）。
- 捕获 `RuntimeException`（FlatLaf 缺失/初始化失败）时静默继续。
- 调用时机：`RelayApplication.run`（`RelayAirTheme.install(controller.theme())` 在 EDT 上创建帧之前）、`RelayAirFrame` 构造器与 `applyTheme`、`RelayAirPreviewTest.capture`。

## 三、字体与抗锯齿

- 类加载时读取 `GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()` 存为 `Set<String> FAMILIES`（**无头环境下该静态初始化可能抛异常**——`RelayAirPreviewTest` 需要非 headless 桌面环境；见该测试文档）。
- `fontFamily()`：按顺序取第一个可用：`Microsoft YaHei UI`、`Segoe UI`、`Microsoft YaHei`、`Segoe UI Variable Display`、`PingFang SC`、`Noto Sans CJK SC`；都不可用则 `Font.DIALOG`；结果缓存在静态 `family`。
- `monoFamily()`：`Cascadia Mono`、`JetBrains Mono`、`Consolas`、`Font.MONOSPACED` 中第一个可用。
- `font(float px, int style)`：**先做可读性补偿，再换算为 Java 点大小**——`effective = Math.max(11f, px < 12f ? px + 2f : px * 1.05f)`；`new Font(fontFamily(), style, Math.max(9, Math.round(effective * 0.75f)))`。即 CSS px <12 的字号先 +2（且最少按 11 CSS px 计算），≥12 的字号 ×1.05，再 ×0.75 转点、最小 9pt。
- `mono(float px)`：`effective = Math.max(10.5f, px < 10f ? px + 2f : px * 1.04f)`；`new Font(monoFamily(), Font.PLAIN, Math.max(8, Math.round(effective * 0.75f)))`——等宽小字最少按 10.5 CSS px 计算（<10 先 +2，否则 ×1.04），再 ×0.75、最小 8pt。
- `label(text, px, style, color)` / `monoLabel(text, px, color)`：创建透明 `JLabel` 并设置字体/前景色；`right(label)` 设置右对齐。
- `antialias(Graphics2D g)`：设置 `KEY_ANTIALIASING=ON`、`KEY_TEXT_ANTIALIASING=ON`、`KEY_RENDERING=QUALITY`、`KEY_STROKE_CONTROL=PURE`；所有自绘组件先调用它。
- `alpha(Color color, int alpha)`：把 alpha 钳制到 0–255；`mix(Color a, Color b, float f)`：按比例线性混合（f 钳制 0–1，含 alpha）。

### 3.1 字号可读性补偿（2026-12-27 调整）

旧版直接把设计稿的 8–10 CSS px 字号按 `px × 0.75` 换成点，桌面窗口里过小难以辨认。现在 `font()`/`mono()` 先做**可读性补偿**，再 ×0.75 转 Java 点；同时 `RelayAirFrame` 窗口收紧到 1220×800（见 `RelayAirFrame.md`）。调用方仍按设计稿 CSS px 传值，不应自行 ×0.75 或生成 `new Font(..., px)`。

| 调用 | 补偿后 CSS px（`effective`） | 实际 Java 点（`Font.getSize()`） |
| --- | --- | --- |
| `font(8f, …)` / `font(9f, …)` | 11（`max(11, px+2)`） | 9pt（`max(9, round(8.25))`） |
| `font(10f, …)` | 12（10+2） | 9pt（`round(9.0)`） |
| `font(11f, …)` | 13（11+2） | 10pt（`round(9.75)`） |
| `font(12f, …)` | 12.6（12×1.05） | 9pt（`round(9.45)`） |
| `font(12.5f, …)` | 13.125 | 10pt（`round(9.84)`） |
| `font(16f, …)` | 16.8 | 13pt（`round(12.6)`） |
| `font(24f, …)` | 25.2 | 19pt（`round(18.9)`） |
| `mono(8f)` / `mono(9f)` | 10.5（`max(10.5, px+2)`） | 8pt（`max(8, round(7.875))`） |
| `mono(10f)` | 10.5（`max(10.5, 10×1.04=10.4)`） | 8pt（`round(7.875)`） |
| `mono(11f)` | 11.44（11×1.04） | 9pt（`round(8.58)`） |
| `mono(12f)` | 12.48 | 9pt（`round(9.36)`） |

注意：`font()` 的补偿公式在 12 CSS px 附近不是严格单调的（`font(11f)`→10pt，而 `font(12f)`→9pt）；这是小字“+2”、其余“×1.05”两段规则的结果。需要特定点大小时按表核对或调整调用处字号，不要假定 `<12` 的任意值都小于 `≥12` 的值。`mono()` 同理（`mono(9f)`→8pt 与 `mono(10f)`→8pt）。

## 四、格式化函数（与批准设计稿/旧前端显示规则一致）

| 函数 | 规则 | 示例 |
| --- | --- | --- |
| `fmtRate(long bytesPerSecond)` | 先 `max(0, v)`；`v < 1_048_576` → `Math.min(1023, Math.round(v / 1024.0)) + " KB/s"`；否则 `String.format(Locale.ROOT, "%.1f MB/s", v / 1048576.0)` | `512*1024` → `512 KB/s`；`1048575` → `1023 KB/s`；`1048576` → `1.0 MB/s`；`19503513` → `18.6 MB/s` |
| `fmtLatency(long ms)` | `ms < 0` → `"—"`；否则 `ms + " ms"`（不四舍五入，`RelayController` 的 `latencyMs` 已是整数毫秒） | `137` → `137 ms`；`-1` → `—` |
| `fmtDuration(long seconds)` | `max(0, s)`；`%02d:%02d:%02d`（时/分/秒，小时可超 99） | `2538` → `00:42:18` |
| `fmtVersion(long version)` | `"v" + max(0, version)` | `12` → `v12` |
| `fmtConfigVersion(long version)` | `"cfg-" + max(0, version)` | `47` → `cfg-47` |
| `fmtClock(String time)` | null/空白 → 当前本地 `HH:mm:ss`；否则原样返回（不重新格式化） | `"23:11:22"` → 原样 |
| `fmtPorts(List<Integer> ports)` | null/空 → `"未配置"`；否则以 `" / "` 连接（`443 / 80`） | `[443,80]` → `443 / 80` |
| `modeLabel(String mode, boolean shortForm)` | `"global"`（忽略大小写）→ 全局 / 全局模式；否则 → 智能 / 智能模式 | `modeLabel("global", true)` → `"全局"` |

注意：

- **速率是字节/秒**：`speedUpBps/speedDownBps` 来自 `RelayController.tick` 的 `RelayStats` 差分；`fmtRate` 不做 ×8；UI 顶栏/连接页在未连接（非 CONNECTED 且 `latencyMs < 0`）时显示 `—`（由 `RelayAirFrame.updateTopbar` 的 `hasTraffic` 判断，不在本函数内）。
- `fmtLatency` 把 `-1` 显示为 `—`；`0 ms` 是有意义的值（本地极快）。
- 旧前端的 `fmtRate`/`fmtLatency` 规则完全一致，原生版按同一规则实现，便于从设计稿对比验收。
- `fmtPorts` 原生版不截断列表（旧 WebUI 会截断到 8 个）；规则端口受服务器 64 个上限约束，正常显示完整。
- `fmtVersion`/`fmtConfigVersion` 会对负数/0 做钳制（`v0`、`cfg-0`）；界面上未取到配置时应显示 `"—"`（调用方判断 `serverConfig()==null`）。

## 五、调用关系

- **`RelayAirFrame`**：构造器 `RelayAirTheme.install(theme)`、`palette(theme)`；所有标签/字体/格式化调用本类；`applyTheme` 重新 `install`+`palette`；`ThemePreview` 直接取两套 `palette` 画预览。
- **`RelayAirWidgets`**：每个自绘组件保存传入的 `Palette`，用 `antialias`、`alpha`、`mix`、`font`、`mono`。
- **`RelayAirIcons`**：不直接依赖本类（颜色由调用方从 `Palette` 取后传入）。
- **`RelayApplication`**：在 EDT 创建 `RelayAirFrame` 前调用 `RelayAirTheme.install(controller.theme())`。
- **`RelayAirPreviewTest`**：每张截图前 `RelayAirTheme.install(theme)`；`MockSource.setTheme` 改主题。
- 旧 `structure/client-web/app.css.md`（CSS 变量说明）已删除；本文件是调色板与格式化规则的权威说明。

## 六、常见坑与维护注意点

1. **新增颜色 token 要同时改 `Palette` 构造器参数、`LIGHT_PALETTE`、`DARK_PALETTE` 与本文档**；字段顺序必须一致（构造器按位置赋值，没有 setter）。
2. **两套调色板都要对齐**：新组件在浅色/暗色下都应可读；`RelayAirPreviewTest` 覆盖 connect/rules/config/channels/activity/preferences 的浅/暗组合（见其文档的 shots 表）。
3. **字体回退**：中文界面依赖系统 CJK 字体；候选列表已含 Windows/macOS/Linux 常见字体；都缺失时退回 `Font.DIALOG`（可能缺中文字形，属环境问题）。
4. **`font(px)`/`mono(px)` 的补偿与换算**：所有界面文字按设计稿 CSS px 传入；`font()` 先把小字抬到至少 11 CSS px（<12 +2，否则 ×1.05），`mono()` 抬到至少 10.5（<10 +2，否则 ×1.04），再 ×0.75 转点并设最小 9pt/8pt。**不再是纯 `0.75 × px`**；直接 `new Font(..., px)` 会得到偏大的文字，也不要在调用处自行乘 0.75。调整公式会同时影响所有页面与 `RelayAirPreviewTest` 截图（1220×800），要一并验证。
5. **`install()` 是全局副作用**（改 `UIManager`/LAF），只在 EDT 调用；`RelayAirFrame` 构造器与 `applyTheme` 已保证。
6. **静态初始化依赖图形环境**：`FAMILIES = ...getAvailableFontFamilyNames()` 在类加载时执行；无头 CI 运行 `RelayAirPreviewTest` 前需要非 headless 环境（与创建 `JFrame` 的要求一致）。
7. **`fmtRate` 的 1023 KB/s 钳制**与 1 MB/s 阈值来自设计稿；不要改成 1000 进制。
8. **`fmtClock` 不校验格式**：`ActivityEvent.time` 来自 `RelayController.nowTime()`（`HH:mm:ss`）；Mock/外部传入的非时间字符串会原样显示。
9. 本类不再有「与前端 CSS 变量保持一致」的运行时约束——`Palette` 命名沿用设计稿 token 名，但实际消费者只有原生组件；修改 token 名时同步 `RelayAirFrame`/`RelayAirWidgets` 与本文档，而不是任何 CSS 文件。
10. **窗口尺寸与紧凑布局不属于本类**：基准 1220×800、最小 1120×780、页面竖向滚动、`ConfigPage` 双卡、`FlowDiagram` 几何在 `RelayAirFrame`（见其文档）；本类只负责调色板、字体（含补偿）、抗锯齿与格式化。改动补偿公式时要同步检查 `RelayAirFrame.md` 中引用的字号/尺寸与截图结果。
