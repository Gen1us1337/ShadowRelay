# RelayAirIcons.java（Relay Air 原生界面的 Java2D 矢量图标）

- 路径：`shadowrelay-client/src/main/java/org/shadowrelay/client/RelayAirIcons.java`
- 所属模块：`shadowrelay-client`（`org.shadowrelay.client`，包私有 final 工具类）
- 本次新增：界面全部图标用 Java2D 在 24×24 网格内矢量绘制，**不依赖图标字体、位图文件或浏览器**；每个图标只用唯一前景色描边/填充，因而自动适配浅色与暗色主题。

## 一、接口

```java
static void paint(Graphics2D graphics, String name, int x, int y, int size, Color color)
```

流程：

1. `Graphics2D g = (Graphics2D) graphics.create()`（不污染调用方状态）；
2. `g.translate(x, y); g.scale(size / 24.0, size / 24.0);`——所有绘制都在 24×24 逻辑网格内按比例缩放；
3. `g.setColor(color)`；`g.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND))`；
4. `name` 为 null 时按空串处理；`switch` 分发到对应私有绘制方法；未知名称画一个圆环（`Arc2D(5,5,14,14,0,360,OPEN)`）；
5. `finally g.dispose()`。

## 二、图标名称与用途

| `name` | 绘制内容 | 使用位置 |
| --- | --- | --- |
| `bolt` | 闪电（填充多边形） | 品牌标识 `BrandMark`；顶栏延迟指标图标 |
| `up` / `down` | 上/下箭头线 | 顶栏“上行/下行”指标图标 |
| `gear` | 齿轮（外圈 8 个齿 + 内圆） | 顶栏偏好设置 `IconButton` |
| `globe` | 地球（圆 + 经线椭圆 + 赤道 + 两条弧） | 连接页模式卡“全局模式”；`CaptureCard` 的 DNS 行 |
| `split` | 分叉线（主干 + 两条分支 + 节点圆点） | 连接页模式卡“智能模式”；`CaptureCard` 的系统路由行 |
| `server` | 两层服务器机箱 + 指示点 | `CaptureCard` 的 Wintun 网卡行；`letterChip(ip=true)`；`RelayAirFrame` 规则页信息卡“本机客户端” |
| `channels` | 三层叠层菱形 | 通道页图标徽标；规则页信息卡“服务器”节点 |
| `rules` | 三行列表 + 圆点 | 图标库预留（导航/规则页如需图标） |
| `config` | 三行滑杆 + 圆点 | 模式卡/手动填写按钮（`config`） |
| `activity` | 心电折线 | 图标库预留（活动页/导航） |
| `power` | 电源（弧 + 竖线） | “开启 Windows VPN/重试连接/断开 VPN”按钮 |
| `check` | 对勾 | toast 成功图标 |
| `plus` | 加号 | “添加到服务器”按钮 |
| `trash` | 垃圾桶 | 规则行“移除”按钮 |
| `shield` | 盾牌 + 对勾 | 流程图的 VPN 图标；偏好页“管理员引导”按钮 |
| `lock` | 锁（圆角矩形 + 锁梁 + 锁孔） | 图标库预留 |
| `info` | 圆 + 竖线 + 点 | 图标库预留 |
| `arrow` | 右箭头 | 规则页信息卡“本机客户端 → 服务器”；配置页“前往连接页”按钮 |
| `search` | 放大镜 | 图标库预留 |
| `file` | 文件（折角 + 两行） | “导入 bootstrap…”按钮 |
| `close` | 叉号 | 图标库预留（规则行移除使用 `trash`；`close` 供关闭类按钮） |
| `minimize` / `maximize` | 横线 / 圆角方框 | 图标库预留（原生窗口由系统标题栏控制，不再有模拟窗口按钮） |
| `sun` / `moon` | 太阳 / 月亮 | 图标库预留（主题切换卡片用 `ThemePreview` 而非此图标） |
| `refresh` | 圆弧箭头 | 规则页/通道页/配置页刷新按钮；“正在连接…”按钮；偏好页“重新检测” |
| `layers` | 与 `channels` 相同 | 别名 |
| （未知名称） | 圆环 | 兜底 |

> 原生界面没有 WebUI 的 SVG `<symbol>` 精灵；上表是唯一图标清单。新增图标必须加到 `paint` 的 `switch` 并实现一个私有绘制方法（保持 24×24 网格、1.7 线宽、仅用传入前景色）。

## 三、实现细节

- 所有图标为静态方法/无状态，线程安全（每次 `paint` 创建并销毁 `Graphics2D` 副本）。
- 形状主要使用 `Line2D.Double`、`Ellipse2D.Double`、`RoundRectangle2D.Double`、`Path2D.Double`、`Arc2D.Double`；内部辅助 `line(g,x1,y1,x2,y2)`、`arrowLine(g,...,boolean headUp)`（`up`/`down` 用）、`chevron`、`bolt`（填充）。
- `trash` 内联使用双大括号初始化 `Path2D`（匿名子类）；仅绘制用，无状态。
- `moon` 用多条贝塞尔曲线（`curveTo`）近似月牙；`shield` 用 `curveTo` 画盾牌。
- 绘制在给定 `(x,y)` 处按 `size` 缩放；调用方通常传 13–24px（如指标图标 13、按钮图标 16、品牌 22、badge 内 icon `round(box*0.48)`）。
- 颜色由调用方传入（`Palette.blue/green/red/warm/violet/text/muted/faint/Color.WHITE` 等），因此浅/暗主题自动适配；禁用态由 `RelayButton`/`IconButton` 传 `faint`。

## 四、调用关系

- **`RelayAirWidgets.RelayButton`**：图标画在文字左侧（16px，前景色）；
- **`RelayAirWidgets.IconButton`**：使用 `iconSize` 绘制（齿轮 18、刷新 16）；
- **`RelayAirFrame`**：`IconCanvas` / `IconBadge` / `BrandMark` / `FlowDiagram` / `CaptureCard` / `letterChip` 等直接 `RelayAirIcons.paint(...)`。
- **`RelayAirPreviewTest`**：通过渲染页面间接覆盖全部实际使用的图标（不在测试中断言图标像素）。

## 五、注意点

1. **图标名称拼写**必须与上表一致（`switch` 的字符串大小写敏感）；写错会静默画成圆环。
2. **只使用传入颜色**：不要在私有方法里写死颜色；渐变背景（`BrandMark`、`FlowDiagram` 的渐变）由调用方绘制，图标本体保持单色。
3. **缩放**：坐标全部按 24 基准写；若要画 12px 以下小图标，1.7 的线宽会显得较粗，建议不小于 13px。
4. **旧 `ic-*` SVG 精灵**属于 Android 的 `assets/index.html`（WebView 界面），与本类无关；不要混用。
5. 图标库中部分名称（`rules`/`activity`/`lock`/`info`/`search`/`close`/`sun`/`moon`/`chevron`/`minimize`/`maximize`）目前未被页面使用但保留供扩展；修改时保持与既有图标风格一致。
