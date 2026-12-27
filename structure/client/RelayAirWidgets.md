# RelayAirWidgets.java（Relay Air 原生 Swing 自绘组件库）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayAirWidgets.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`，包私有 final 工具/组件类）
- 本次新增：原生界面的圆角卡片、按钮、导航项、胶囊标签、输入框、密码框与滚动容器。所有组件按传入的 `RelayAirTheme.Palette` 自绘（Java2D），**不依赖系统主题、FlatLaf 或浏览器**；主题切换时整页重建，组件不需要运行时换色。

## 一、总览

| 组件 | 类型 | 用途（主要使用位置） |
| --- | --- | --- |
| `RoundPanel` | `JPanel` | 圆角面板基类：可选阴影、圆角填充、1px 描边；`Card`、`MetricChip`、`StatusChip`、`ModeCard`、`StagePanel`、`ThemeChoice`、Rule 行等继承 |
| `Card` | `RoundPanel` | 默认卡片（`palette.card` 填充、`palette.line` 描边、`arc=20`） |
| `ButtonStyle` | 枚举 | `PRIMARY`、`SECONDARY`、`GHOST`、`SOFT`、`DANGER`、`WARM` |
| `RelayButton` | `JButton` | 主/次/幽灵/柔色/危险/暖色按钮，支持小尺寸与左侧图标；自绘悬停/按下/禁用 |
| `IconButton` | `JButton` | 纯图标按钮（齿轮设置、规则页刷新、通道页刷新）；悬停背景 `navHover` |
| `NavButton` | `JButton` | 顶部导航项（连接/分流规则/节点配置/通道/活动）；选中项加粗 + 底部蓝色短横线 |
| `Pill` | `JLabel` | 胶囊标签（状态、版本、服务器保存、IP 规则等），可带状态圆点 |
| `RelayTextField` | `JTextField` | 圆角输入框，带占位符与聚焦/悬停描边 |
| `RelayPasswordField` | `JPasswordField` | 令牌输入框（回显 `•`，等宽字体，占位符） |
| `scroll(JComponent, Color)` | `JScrollPane` | 无边框透明滚动容器（禁横向滚动、垂直滚动条透明、unitIncrement=16）；`RelayAirFrame.rebuildContent()` 用它包装每个 `Page`（页面本身实现 `Scrollable`，见 `RelayAirFrame.md`） |
| `VerticalStack` | `JPanel implements Scrollable` | 纵向堆叠列表；`tracksViewportWidth=true` 横向铺满，`tracksViewportHeight=false` 可滚动 |

## 二、`RoundPanel` / `Card`

```java
static class RoundPanel extends JPanel {
    final RelayAirTheme.Palette palette;
    final int arc;
    Color fill; Color border; Color shadow;
    boolean drawShadow; boolean drawBorder = true;
    RoundPanel(Palette palette, int arc, Color fill, Color border);
    RoundPanel withShadow(Color shadow);
    void setCardColors(Color fill, Color border);
}
```

- `setOpaque(false)`；`paintComponent` 先 `RelayAirTheme.antialias`，`w<=0||h<=0` 直接返回。
- 阴影（`drawShadow && shadow != null`）：从 `i=2` 到 `1` 画两层向下偏移的圆角矩形，透明度 `max(4, shadow.alpha/(i+2))`；随后画填充（`RoundRectangle2D.Double(0,0,w,h,arc,arc)`）；最后画 1px 描边（`0.5,0.5,w-1,h-1`）。
- `withShadow(shadow)` 返回 `this` 便于链式；`setCardColors(fill,border)` 供 `StatusChip` 等动态换色并 `repaint`。
- `Card`：`Card(Palette, int arc)` 用 `palette.card`/`palette.line`；单参构造器 `arc=20`。
- 由于主题切换整体重建，组件不做监听式换肤；但 `setCardColors` 允许**同一主题下**的状态变色（`StatusChip.update`：已连接绿、连接中暖、失败红、未连接灰；`ModeCard` 悬停；`RelayTextField` 聚焦描边）。

## 三、按钮

### 3.1 `RelayButton`

```java
enum ButtonStyle { PRIMARY, SECONDARY, GHOST, SOFT, DANGER, WARM }
RelayButton(Palette, String text, ButtonStyle style, String icon, boolean small)
RelayButton(Palette, String text, ButtonStyle style, String icon)
RelayButton(Palette, String text, ButtonStyle style)   // 无图标、大尺寸
```

- 继承 `JButton`，`setBorderPainted(false)`、`setContentAreaFilled(false)`、`setFocusPainted(false)`、`setOpaque(false)`、`setRolloverEnabled(true)`、手型光标；`paintComponent` 完全自绘（不调用 super 的背景绘制）。
- 尺寸：小尺寸（`small=true`）`arc=10`、字号 11.5 BOLD、内边距 8/12；大尺寸 `arc=12`、字号 12.5 BOLD、内边距 11/17。`getPreferredSize()` 按文字宽度 + 内边距计算，高度至少 34；有图标时宽度 +20、高度至少 36（图标以 16px 画在文字左侧，间隔 7）。
- 颜色（`background()`/`foreground()`/`outline()`）：
  - `PRIMARY`：背景 `blue`（hover 与白混 10%、pressed `blueDark`、禁用混 55% 到 card），前景白，无描边；
  - `SECONDARY`：背景 `card`（hover 与 ink 混 3.5%、pressed `cardSoft`、禁用 `cardSoft`），前景 `ink`，描边 `lineStrong`；
  - `GHOST`：无背景（hover `navHover`），前景 `text`，无描边；
  - `SOFT`：背景 `blueSoft`（hover 与 blue 混 8%、禁用 `cardSoft`），前景 `blue`，描边 `blueLine`；
  - `DANGER`：无背景（hover `redSoft`），前景 `red`，无描边；
  - `WARM`：背景 `warmSoft`（hover 与 warm 混 6%、禁用 `cardSoft`），前景 `warm`，描边 `warm` alpha 55；
  - 禁用前景统一 `faint`。
- 悬停/按下状态通过 `MouseAdapter` 维护并 `repaint`；键盘焦点不绘制焦点环（`setFocusPainted(false)`）。
- 用途：`PRIMARY`“开启 Windows VPN/重试连接/断开 VPN/导入 bootstrap/添加到服务器/保存并应用”；`SECONDARY`“查看处理办法/手动填写/从服务器刷新/取消”；`GHOST`“全部活动 →/重新检测”；`DANGER`规则行“移除”；`SOFT`/`WARM` 当前未大量使用（组件库保留）。

### 3.2 `IconButton`

```java
IconButton(Palette, String icon, String tooltip, int boxSize, int iconSize)
```

- 固定 `boxSize×boxSize`（最小/最大/首选同值）；无边框/无背景；tooltip 通过 `setToolTipText`；手型光标。
- 悬停时画 `navHover` 圆角矩形（圆角 11）；`RelayAirIcons.paint` 画图标，颜色 `palette.text`（禁用 `palette.faint`）。
- 使用：顶栏齿轮（`gear`，34/18，tooltip“偏好设置”）；规则页刷新（`refresh`，30/16）；通道页刷新（`refresh`，30/16）。

### 3.3 `NavButton`

```java
NavButton(Palette, String text, boolean active)
```

- 内边距 **18,10,16,10**（2026-12-27 紧凑化，原 18/14/16/14）；首选高度 64、首选宽度 = 文字宽 + 左右内边距；字号 13（active 时 BOLD）；`active` 时在底部（`y=getHeight()-3`）画 3px 高蓝色短横线（左右各缩进 22px，即 `14+8`）；文字颜色 active=`ink`、悬停=`ink2`、否则 `muted`。
- 悬停只改变文字色；点击事件由 `RelayAirFrame` 绑定到 `showPage(key)`。

## 四、`Pill`

```java
Pill(Palette, Color bg, Color fg, Color border, boolean dot, Color dotColor)
void setPillText(String text)
```

- `JLabel` 自绘：按 `getHeight()` 作为圆角半径画胶囊（`RoundRectangle2D` 宽=高、`getHeight()` 为弧）；可选 6px 状态圆点画在左侧 x=9；文字居中（无点时）或从 x=20 开始（有点时）；字号 10.5 BOLD、内边距 6/10（有点时左 22）。
- `getPreferredSize()`：文字宽 + 内边距；高度 `max(28, fm.getHeight()+上+下-2)`。
- 用途：顶栏 `StatusChip`（内部自绘而非 Pill）；`serverMetaPill`（服务器地址 + 状态点）；规则页版本/规则数/徽标；配置页“服务器保存”；连接页模式卡“推荐/全流量”；通道状态；活动“实时刷新”。很多调用方会覆盖字号/内边距（`setFont`/`setBorder`）后使用。

## 五、输入框

### 5.1 `RelayTextField`

- `JTextField` 子类；`setOpaque(false)`，自绘 `inputBg` 圆角（12）与边框（普通 `line`、悬停 `lineStrong`、聚焦 `blue` 1.4px）；`Foreground=ink`、`Caret=blue`、选中背景 `alpha(blue,80)`；字号 12、左右内边距 14、首选 280×40、最小 120×40；悬停通过鼠标监听维护。
- 占位符：`getText()` 为空时在 `paintComponent` 的 `super.paintComponent` 之后用 `faint` 画占位符（考虑内边距左对齐、垂直居中）。
- `super.paintComponent(graphics)` 在自绘背景之后调用（文本/光标由 Swing 绘制）；绘制在 `Graphics` 副本上操作。
- 用途：规则页域名输入框（占位“添加域名或后缀，例如 fanbox.cc”）、手动连接对话框的服务器地址/端口/指纹输入框。

### 5.2 `RelayPasswordField`

- `JPasswordField` 子类；`setOpaque(false)`；自绘 `inputBg` 圆角与聚焦描边；等宽字体 12、回显字符 `'•'`；占位符在 `getPassword().length == 0` 时绘制。
- 用途：手动连接对话框的“客户端令牌”输入框；`RelayAirFrame.showManualDialog` 会用 `source.loadToken()` 回填（`setText`），用户可留空使用现有令牌。

## 六、滚动容器

```java
static JScrollPane scroll(JComponent view, Color background)
```

- 空边框、`setOpaque(false)`、viewport 透明并设背景色；`HORIZONTAL_SCROLLBAR_NEVER`；垂直滚动条 `unitIncrement=16`、透明；`setAlignmentX(LEFT_ALIGNMENT)`、最大尺寸无限（填满父布局）。
- **页面级滚动（2026-12-27）**：`RelayAirFrame.rebuildContent()` 把每个 `Page`（`ConnectPage`/`RulesPage`/`ConfigPage`/`ChannelsPage`/`ActivityPage`/`PreferencesPage`）用 `scroll(next, p.bg)` 包装后加入 `contentHost`；`Page` 自身实现 `Scrollable`：`getPreferredScrollableViewportSize()`=首选尺寸、`getScrollableUnitIncrement`=24、`getScrollableBlockIncrement`=120、`getScrollableTracksViewportWidth()`=true、`getScrollableTracksViewportHeight()` 在首选高度不超过视口高度时为 true。因此内容不足时页面铺满视口，内容超出（如更小窗口/更长配置列表）时出现**竖向滚动条**；横向由页面布局铺满、不出现横向滚动。滚轮/块滚动增量由页面的 `Scrollable` 实现（24/120）提供；`scroll()` 仍把滚动条自身的 `unitIncrement` 设为 16。
- `VerticalStack`：`BoxLayout(Y_AXIS)` 透明面板（页内列表）；`Scrollable`：`getPreferredScrollableViewportSize()` 返回首选尺寸，`getScrollableUnitIncrement`=16、`BlockIncrement`=64，`getScrollableTracksViewportWidth()`=true（横向铺满），`getScrollableTracksViewportHeight()`=false。
- 用途：规则列表（`RulesPage.list`）、热更新记录、配置页 `kvRow` 列表、通道列表、活动列表；以及页面整体滚动（`RelayAirFrame.rebuildContent` 包装 `Page`）。

## 七、与页面的配合（BoxLayout 对齐问题）

`RelayAirFrame` 负责处理 `BoxLayout` 的对齐/高度陷阱（不在本类中）：

- `leftAlign(JPanel)`：把所有子组件 `alignmentX` 设为 `LEFT_ALIGNMENT`；
- `lockHeights(JPanel)`：把子组件最大高度锁定为首选高度，避免固定高度卡片里文字/步骤被拉开；
- `addClickListener(Component, MouseAdapter)`：递归给复合卡片（含标签/图标）安装点击监听，避免点到文字时丢事件。

新增自定义组件时：构造器里 `setOpaque(false)`、使用 `RelayAirTheme.antialias`、颜色只能来自传入的 `Palette`、通过 `setPreferredSize/setMaximumSize/setMinimumSize` 明确约束；主题切换无需监听——整页重建会自动用新 `Palette` 构造新组件。

## 八、注意点与维护约定

1. **不要硬编码颜色/字号**：颜色从 `Palette` 取；字号用 `RelayAirTheme.font(px, style)`（px 为设计稿像素）。
2. **`RelayButton` 没有焦点环**：纯鼠标交互；原生界面的已知边界包括“无完整键盘导航”（见总览），新增键盘支持需在此类与 `RelayAirFrame` 增加 `InputMap/ActionMap`/焦点遍历策略。
3. **`Pill` 的 `setPillText`** 会 `revalidate/repaint`；静态文本可直接 `setText`（调用方常再调 `setFont`/`setBorder`，需在 `setText` 后设置以免被默认样式覆盖）。
4. **`RoundPanel.paintComponent` 先画后调 `super.paintComponent`**（透明 JPanel，无额外背景绘制）；如子类需要子组件绘制，保留该顺序。
5. **阴影循环**用两个偏移层模拟，开销很小；只在少数大卡片启用（`StagePanel`、`toast`）。
6. **按钮禁用视觉**仅改变背景/前景，不会自动改变 `Cursor`；`setEnabled(false)` 后 Swing 不派发点击事件。
7. **`JTextField` 占位符**只在文本为空时显示，不参与输入值；用 `setText("")` 清空后自动出现。
8. **`IconButton` 的图标尺寸**应不大于 `boxSize`；`IconCanvas`/`IconBadge` 位于 `RelayAirFrame` 内部（不是本类），按需复用。
9. 旧 WebUI 的 CSS 组件（按钮/卡片/输入框）已不存在；设计验收对照以 `RelayAirPreviewTest` 产出的原生截图为参考（`shadowrelay-client/target/relay-air-preview/`）。
