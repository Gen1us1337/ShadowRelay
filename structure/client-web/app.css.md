# web/app.css —— Relay Air 生产版样式与双主题说明

> 文件位置：`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/app.css`
> 配套文件：`index.html`（DOM 骨架与 id）、`app.js`（状态类与动态 class 切换）。
> 设计基准：1440×900；最小可用 1200×760；全部颜色都来自 CSS 变量，`html[data-theme="dark"]` 覆盖为暗色主题。

---

## 1. 文件结构（自上而下）

| 段落 | 内容 |
|---|---|
| 1 | `:root` —— 浅色主题全部变量（约 200 个） |
| 2 | `html[data-theme="dark"]` —— 暗色主题对同名变量逐一覆盖，并设 `color-scheme: dark` |
| 3 | 基础与重置、滚动条、关键帧动画、`.app` |
| 4 | 顶部栏：`.topbar / .brand / .topnav / .top-metrics / .top-status / .icon-btn` |
| 5 | 主画布：`.main / .paper-glow / .banner-layer / .page / .page-head / .kicker / .meta-pill` |
| 6 | 共享控件：`.btn / .link-btn / .tiny-link / .soft-tag / .search / .text-input / .white-card / .card-* / .soft-note / .state-block / .spinner / .sk / .skeleton-row` |
| 7 | 连接页：`.connect-body / .mode-grid / .stage / .telemetry / .spark / .flow / .lanes / .bottom-grid / .event-row / .offline-state` |
| 8 | 分流规则页：`.truth-banner / .rules-layout / .rules-flash / .rule-list / .domain-chip / .origin / .remove-btn / .hot-card / .timeline / .origin-card` |
| 9 | 节点配置页：`.config-layout / .node-* / .online-pill / .config-grid / .config-cell / .local-path / .readonly-note / .stale-note / .truth-card / .local-card / .how-card` |
| 10 | 通道页：`.channel-layout / .channel-head-row / .channel-row / .ch-* / .state / .hs-log / .api-* / .code-block / .shared-*` |
| 11 | 活动页：`.activity-layout / .tabs / .tab / .act-row / .act-tag / .today-* / .ratio / .server-live` |
| 12 | 偏好页：`.pref-layout / .theme-options / .theme-option / .theme-preview / .tp-* / .pref-note / .pref-row / .about-* / .shortcut-* / .link-chip` |
| 13 | 首次启用页：`.setup-page / .setup-wrap / .setup-card / .setup-check* / .setup-grid / .setup-panel / .conn-form / .field / .setup-admin / .setup-result / .setup-side / .setup-art*` |
| 14 | Toast 与确认弹层：`.toast-stack / .toast / .modal-root / .modal` |
| 15 | 响应式与降级：`@media (max-width: 1340px)`、`@media (max-width: 1120px)`、`prefers-reduced-motion` |

---

## 2. 主题系统

### 2.1 切换机制

- 主题写在 `<html>` 上：浅色为默认 `:root`；暗色为 `html[data-theme="dark"]`。
- `app.js` 的 `applyTheme(theme)` 只做两件事：设置 `documentElement.dataset.theme`（即 `data-theme` 属性）和 `documentElement.style.colorScheme`。
- 初始值 `data-theme="light"` 写在 `index.html` 里；`app.js` 启动时按 `?theme=` 立即调用 `applyTheme`（首帧不闪），之后以 `/api/status.theme` 为准；用户在偏好页点击主题时先乐观应用再 `POST /api/preferences {theme}`，失败回滚。
- `:root { color-scheme: light }` 与暗色块 `color-scheme: dark` 让原生控件（number 步进器、密码框、搜索框清除按钮、滚动条）跟随主题；页面仍用 `::-webkit-scrollbar` 与 `scrollbar-color` 做了统一的自定义滚动条。
- `body` 对 `background-color / color` 设了 0.18s 过渡，切换主题时整体柔和过渡；其余组件的颜色过渡只加在按钮、标签、卡片等小范围元素上，避免整页重绘拖慢。

### 2.2 变量分组

| 分组 | 代表变量 | 浅色示例 → 暗色示例 |
|---|---|---|
| 画布与表面 | `--bg`、`--topbar-bg`、`--surface`、`--surface-2`、`--surface-3`、`--surface-glass`、`--surface-glass-2`、`--surface-translucent` | `#F4F1EB` → `#0D1520`；`#FFFFFF` → `#141F2E`；`#FAFBFD` → `#192636` |
| 描边与阴影 | `--line`、`--line-soft`、`--line-strong`、`--line-input`、`--line-chip`、`--card-shadow`、`--setup-shadow`、`--modal-shadow`、`--toast-shadow`、`--banner-shadow` | `#E1E7EF` → `#24344A`；卡片阴影在暗色下更深 |
| 文字 | `--ink`、`--ink-2`、`--text`、`--text-2`、`--text-3`、`--muted`、`--faint`、`--kicker`、`--kicker-dim` | `#10233A` → `#EAF1FA`；`#76879B` → `#8597AF` |
| 蓝（智能/主操作） | `--blue`、`--blue-hover`、`--blue-ink`、`--blue-soft`、`--blue-soft-2`、`--blue-border`、`--blue-icon-bg`、`--blue-icon`、`--blue-shadow`、`--on-blue` | `--blue #1C5CFF` → `#5B8DFF`；`--on-blue #FFFFFF` → `#081326`（亮蓝底配深字保证对比度） |
| 暖（全局） | `--warm`、`--warm-ink`、`--warm-ink-strong`、`--warm-soft`、`--warm-border`、`--warm-icon-bg`、`--warm-icon`、`--warm-halo`、`--warm-dot` | `#C66A1C` → `#F0A35B`；柔底从实色 `#FFF3E5` 改为半透明 `rgba(240,163,91,.13)` 以叠在暗色卡片上 |
| 绿（正常/成功） | `--green`、`--green-ink`、`--green-soft`、`--green-soft-2`、`--green-border` | `#0A886C` → `#5ED9BD` |
| 红（错误/危险） | `--red`、`--red-ink`、`--red-soft`、`--red-border`、`--danger`、`--on-danger`、`--danger-ghost-*` | `--danger` 浅色深红白字 `#B8453E/#FFF`，暗色浅红深字 `#F08A82/#2A0E0C` |
| 紫（接口/空闲） | `--violet`、`--violet-ink`、`--violet-soft`、`--violet-border` | `#5642C1` → `#B9AAFF` |
| 状态胶囊与中性 | `--status-ok-*`、`--status-warm-*`、`--status-off-*`、`--neutral-*` | 用 `-bg / -text / -border` 三件套表达 |
| 导航与按钮 | `--nav-text`、`--icon-btn-*`、`--link-color`、`--tiny-link`、`--link-chip-*`、`--btn-dark-*`、`--btn-outline-*` | 暗色下「断开 VPN」的 `btn.dark` 反转为浅底深字（`--btn-dark-bg #E7EEF8` / `--btn-dark-fg #0F1A29`），保持主操作对比度 |
| 连接页模式与舞台 | `--mode-*`、`--select-dot-*`、`--stage-smart-*`、`--stage-global-*`、`--stage-glow-*`、`--vpn-smart-*`、`--vpn-global-*`、`--flow-arrow`、`--dot-on`、`--dot-on-halo`、`--dot-direct`、`--lane-*`、`--app-dot-*`、`--chart-area-blue`、`--chart-area-warm` | 暗色用深蓝/深棕渐变表达同一套语义 |
| 规则页 | `--truth-*`、`--chip-p/yt/g/x/d/t/o-bg/fg`（7 套域名色块） | 色块在暗色改用低亮度底 + 亮字 |
| 代码/内联 code | `--code-bg`、`--code-border`、`--code-text`、`--code-accent`、`--code-dim`、`--code-inline-bg` | `#F8FAFD` → `#101A28` |
| 横幅 | `--banner-error-*`、`--banner-warn-*` | 暗色使用不透明的深红/深棕底，避免透明叠加在内容上不可读 |
| 比例条 | `--ratio-track`、`--ratio-bar` | 暗色下换成更亮的蓝紫渐变 |
| 主题预览固定色 | `--pv-light-*`、`--pv-dark-*`、`--pv-shadow` | **只定义在 `:root`，暗色块故意不覆盖**：浅色选项的预览永远画浅色界面，暗色选项永远画暗色界面 |
| 首次启用 | `--setup-side-*`、`--art-*`、`--fact-*`、`--step-num-*` | 插画圆环、核心渐变、外框均有独立暗色值 |
| 其他 | `--overlay`、`--hover-bg`、`--row-hover`、`--skeleton`、`--skeleton-2`、`--scroll-thumb`、`--scroll-thumb-hover`、`--focus-ring`、`--focus-ring-soft`、`--font-ui`、`--font-mono` | 字体栈只用系统字体（Segoe UI Variable / Microsoft YaHei UI / Cascadia Code 等），不加载 Web 字体 |

### 2.3 派生变量与局部变量

- `--page-min`：不是主题色，由 `.page-xxx` 各自设置，供 `.page { min-height: var(--page-min, 640px) }` 使用。
- `--chart-line`、`--chart-area`：定义在 `.telemetry` 上，默认取 `var(--blue)` 与 `var(--chart-area-blue)`；`.warm-stage .telemetry` 覆盖为 `var(--warm)` 与 `var(--chart-area-warm)`。这样折线图在智能/全局、浅色/暗色四种组合下自动正确，无需在 JS 里判断颜色。
- 暗色块相对 `:root` 少了 13 个变量：`--font-ui`、`--font-mono` 与 11 个 `--pv-*`（均为有意继承，不是遗漏）。

### 2.4 新增样式时的双主题规则

1. 组件内**禁止写死颜色**（`#xxx`、`rgb()/rgba()`）；一律 `var(--token)`。需要新颜色时，在 `:root` 与 `html[data-theme="dark"]` **两处**同时定义同名 token。
2. 文字色永远用语义变量（`--ink / --text / --muted / --faint` 或语义色的 `-ink`），不要用 `--surface` 之类的背景色当字色。
3. 半透明柔底（如 `--red-soft`、`--blue-soft`）在暗色里是带 alpha 的色值，叠在 `--surface / --surface-2` 上都应清晰；如果是整块浮层（横幅、Toast、弹层），用不透明底色 token。
4. 图标统一继承 `currentColor`；不要在 SVG 内写 `fill="#..."`。
5. 验证方法：用 `?mock=1&theme=dark` 打开每个页面（连接、规则、配置、通道、活动、偏好、首次启用）并触发错误态、空态、弹层，确认没有残留浅色块或低对比文字。

---

## 3. 布局系统与滚动策略

```text
html, body  100% 高，overflow hidden
.app        100vw × 100vh，纵向 flex，overflow hidden
├─ .topbar  高 64px，flex: none，z-index 10
└─ .main    flex: 1；overflow-x: hidden；overflow-y: auto（唯一纵向滚动容器），position: relative
   ├─ .paper-glow   absolute inset 0，z-index 0，pointer-events none
   ├─ #bannerLayer  absolute top 12px 居中，z-index 40，pointer-events none（子项 auto）
   └─ section.page  z-index 1；display: none；height: 100%；min-height: var(--page-min)；max-width 1376px；margin 0 auto；padding 23px 44px 25px
      └─ .page.active  display: flex；纵向 flex
```

- **为什么页面是 `height: 100% + min-height` 而不是 `height: auto`**：1440×900 时页面撑满主画布，内部列表（规则列表、活动列表、时间线、通道列表）通过 `flex: 1; min-height: 0; overflow-y: auto` 在卡片内部滚动，底部卡片用 `margin-top: auto` 贴底；当窗口变矮（如 1200×760）时页面盒保持最小高度，`.main` 出现整页滚动条，内容不会被裁切。
- 各页最小高度：`.page-connect 836`、`.page-rules 640`、`.page-config 820`、`.page-channels 640`、`.page-activity 620`、`.page-preferences 620`、`.setup-page 690`。
  - 1200×760 时 `.main` 可用高度约 696px：规则 / 通道 / 活动 / 偏好 在 696px 内完整显示；连接（836）、配置（820）、首次启用（内容驱动，约 700+）在 `.main` 内纵向滚动。
- **z-index 层级**：页面内容 `1`；`.topbar 10`；`.banner-layer 40`；`.toast-stack 80`；`.modal-root 90`。
- **横向溢出防护**：所有可能变长的文本容器都设了 `min-width: 0` + `overflow: hidden; text-overflow: ellipsis; white-space: nowrap`（如 `.meta-pill b`、`.rule-row b`、`.channel-name b`、`.act-row p`、`.lane strong > span`）；长主机名在 `.headPill`、`#laneServerDest`、`#syncServer`、`#aboutSource` 处带 `title` 提示全文。
- **按钮与交互**：`button { cursor: pointer }`、`:disabled { cursor: not-allowed / progress }`；全局 `:focus-visible` 用 `--focus-ring` 画 2px 外轮廓，输入框聚焦用 `--blue` 边框 + 3px `--focus-ring-soft` 光晕。
- **文本选择**：`body` 默认 `user-select: none`（桌面应用手感），输入框、`.config-cell`、`.banner`、`.toast`、`.modal`、`.setup-result`、`.setup-msg`、`.act-row p`、`.tl-item b`、`.offline-state p` 等允许选中复制。

---

## 4. 顶部栏样式

| 选择器 | 说明 |
|---|---|
| `.brand img` | 31×31 圆角 9px 的龙娘图标 |
| `.nav-item` | 高度撑满 64px，底部 2px 透明边框；`.active` 变 `--ink` 粗体并把底边染成 `--blue`；hover 变深 |
| `.top-metrics` | 三个 `.top-metric` 的容器；`.is-global` 让指标图标变 `--warm`，`.is-off` 让图标与数值变 `--faint`（未连接 / 状态未知） |
| `.top-metric` | 29px 高、9px 圆角、`--surface-translucent` 底 + `--line-chip` 边框；`em` 为小标签（延迟 / 上行 / 下行），`b` 为等宽数值 |
| `.top-status` | 默认绿色（已连接 · 智能）；`.warm` 暖色（全局）；`.busy` 蓝色 + 圆点 `pulse` 动画（连接 / 断开中）；`.off` 中性灰；`.err` 红色 |
| `.icon-btn` | 31px 圆形齿轮按钮；`.active` 时用 `--icon-btn-active-*` 高亮（位于偏好页） |

宽度分配：`.top-right { margin-left: auto }`，`.topnav` 可压缩、`.brand` 与右侧不收缩。1200 宽实测品牌 + 导航 + 三指标 + 状态 + 齿轮全部单行显示，右边界离窗口边缘 16px。

---

## 5. 共享控件

- **按钮 `.btn`**：基础高 34px、圆角 10px、`.ic` 13px；变体
  - `.btn.dark`（高 37px，`--btn-dark-bg/fg`，暗色下自动反转为浅底深字）——连接页的「断开 VPN」；
  - `.btn.blue`（高 36px，`--blue` 底 + `--on-blue` 字 + `--blue-shadow`，hover `--blue-hover`）——连接、添加到服务器、导入、保存、确认弹层的确认；
  - `.btn.outline`（`--btn-outline-bg/text/border`，hover 蓝边蓝字）——重试、重新检测、选择文件；
  - `.btn.big` 42px；`.btn.small` 30px；`.btn.danger`（`--danger/--on-danger`）；`.btn.danger-ghost`（浅红描边危险弱按钮，用于「退出 ShadowRelay」）。
  - `:disabled { opacity: .55; cursor: progress }`，`:active` 有 0.5px 下沉。
- **文字链接**：`.link-btn`（卡片脚注里的蓝色按钮）、`.tiny-link`（灰蓝小链接）、`.link-chip`（偏好页快捷入口胶囊）。三者都是 `<button>`，hover 变色/下划线。
- **标签 `.soft-tag`**：默认蓝、`.ok` 绿、`.warm` 暖、`.violet` 紫、`.off` 中性、`.err` 红；内部可含 `i` 圆点或 `.ic` 图标。
- **输入类**：`.text-input`（规则页添加输入框，35px 高）、`.search`（`label` 包裹 `.ic` + `input`，`:focus-within` 高亮）、`.field input`（首次启用表单，32px 高）。占位符统一 `--faint`。
- **卡片 `.white-card`**：`--surface` 底、1px `--line`、20px 圆角、`--card-shadow`，纵向 flex；`.card-head`、`.card-lead`、`.card-foot`、`.soft-note` 组合出统一的信息层级。
- **状态块 `.state-block`**：加载（`.spinner` 旋转圈）、空态（图标 + 标题 + 说明）、错误态（`.error` 变红 + 可选重试按钮）；`.empty-inline` 用于单行空提示。
- **骨架屏**：`.sk`（渐变 shimmer，1.4s 循环）+ `.skeleton-row` 组合；`ruleSkeletonHtml()` 与 `activitySkeletonHtml()` 通过内联宽度生成占位行，容器颜色全部走 `--skeleton / --skeleton-2`。
- **滚动条**：全局 `* { scrollbar-width: thin; scrollbar-color: var(--scroll-thumb) transparent }`，WebKit 下 8px 宽、圆角滑块；列表容器（`.rule-list`、`.activity-list`、`.channel-rows`、`.tl-scroll`、`.hs-log`、`.node-card`、`.config-side .white-card`、`.pref-card`、`.api-card`）在需要时自动显示。

---

## 6. 连接页

| 组件 | 关键类 / 样式 |
|---|---|
| 模式卡 | `.mode-card`（`button`，min-height 128px，`--mode-card-border`、`--surface-glass`）；`.selected` 时智能卡用 `--mode-smart-bg/border/shadow`，全局卡叠加 `.global` 用 `--mode-global-bg/border/shadow`；`.mode-icon` 宽 38px、圆角 12px，选中后变 `--blue-icon-bg/--blue-icon` 或 `--warm-icon-bg/--warm-icon`；`.select-dot.on` 为实心蓝点（内嵌 3px `--select-dot-inner` 形成圆环），全局卡选中时为暖色点；未选中卡 hover 时 `--surface-glass-2` + `--line-strong` |
| 舞台 `.stage` | 高 288px、圆角 22px；智能用 `--stage-smart-*`，`.warm-stage` 用 `--stage-global-*`；`::before` 的右上柔光用 `--stage-glow-smart / --stage-glow-global`；左侧 `.stage-copy` 宽 340px（≤1340 时 318px） |
| 连接状态行 `.conn-line` | 默认绿色；`.is-off` 灰、`.is-busy` 蓝（点呼吸动画，隐藏计时）、`.is-err` 红；`.warm-stage .conn-line:not(.is-off):not(.is-busy):not(.is-err)` 覆盖为暖色 |
| 实时遥测 `.telemetry` | `--surface-glass` 底 + 1px 边框（智能 `--blue-border-2`，全局 `--warm-border`）；`.tele-grid` 三等分（延迟 / 上行 / 下行，等宽 12px 加粗数值）；`.tele-spark` 用虚线顶边分隔，含 `.tele-spark-label` 与高 20px 的 `.spark` SVG。`.spark-line` 描边用派生变量 `--chart-line`（1.8px，`vector-effect: non-scaling-stroke` 保证 viewBox 拉伸时线宽不变），`.spark-area` 填充 `--chart-area` |
| 流量路径 `.flow` | `.flow-block.source` 154×140；`.flow-block.vpn` 172×140，智能 `--vpn-smart-*`、全局（`.flow.warm`）`--vpn-global-*`；`.flow-ok` 默认绿，`.is-off` 灰、`.is-busy` 蓝（点呼吸）、`.is-err` 红；`.lane` 默认直连样式，`.lane.server` 蓝色（全局时叠加 `.warm` 变暖）；`.lane > span` 不收缩，`.lane strong` 可省略（配 `title`）；`.lanes.global` 行距略大，`.ignored-rules` 在全局模式出现 |
| 底部三卡 | `.bottom-grid` 三列 `1.07fr 1fr 1.18fr`，`flex: 1 1 auto; min-height: 236px`；`.capture-row > i` 的状态类：默认 `ok` 绿、`.off` 灰、`.busy` 蓝、`.err` 红；`.event-row` 的 `.event-dot` 有默认蓝、`.warm`、`.green` 三种 |
| 整页错误态 `.offline-state` | `flex: 1` 居中；56px 圆角 16px 的红色图标块 `.offline-ic`、20px 标题、居中说明、按钮与 `.offline-hint`；显示时 `#connectBody` 被 `[hidden]` 隐藏 |

响应式：`@media (max-width: 1340px)` 把舞台、模式卡、流程块（source 134px / vpn 148px）、遥测字号略微收紧，并缩小页面左右内边距到 28px。

---

## 7. 分流规则页

- `.truth-banner`：`min-height: 58px`，`--truth-banner-bg` 渐变 + 边框、左侧 31px 图标块、右侧 `.truth-tag`（默认绿、`.warm` 暖、`.off` 中性）。
- `.rules-layout`：`minmax(0, 1fr) 358px`（≤1340 时 322px）；`.rules-main` 内列表 `.rule-list` 是页面唯一滚动区，`padding-right: 4px` 给滚动条留位置。
- `.rule-row`：min-height 47px，hover 用 `--row-hover`；`.pending` 降低透明度表示请求进行中。
- `.domain-chip`：25×25 圆角 8px，默认 `--chip-x-*`；`.c0`～`.c6` 七套色板分别对应 `--chip-p / yt / g / x / d / t / o`（JS 用域名哈希取模选定，同一域名颜色稳定）。
- `.origin`：灰边灰字「服务器保存」；`.origin.local` 用蓝底蓝字「本次添加」。
- `.remove-btn`：红色文字按钮，hover 出现 `--red-soft` 底与 `--red-border` 边，`:disabled` 半透明。
- `.rules-flash`：默认成功态（`--green-border` 边、`--green-soft-2` 底，`.flash-check` 绿圆图标，`.flash-live` 的 LIVE 标记）；`.error` 时换成 `--red-border / --red-soft / --red-ink`，隐藏 LIVE；`[hidden]` 时完全不占位。
- 侧栏：`.hot-card`（`flex: 1.12`）内 `.timeline` 可滚动，`.tl-dot` 蓝 / `.warm` / `.green`；`.origin-card`（`flex: 1`）里的 `.origin-diagram` 用两列 + 箭头组成「本机客户端 ↔ 服务器」示意。

---

## 8. 节点配置页

- `.config-layout`：`minmax(0, 1fr) 360px`（≤1340 时 318px）。
- `.node-card`：`overflow-y: auto` 仅作兜底；在 1440×900 与 1200×760（页面最小高度 820px 让 `.main` 滚动）下内容自然铺开，不出现内部滚动。
- 节点头：`.node-icon` 38px 蓝色图标块、`.node-title h2` 单行省略、`.online-pill`（绿 / `.off` 灰）。
- `.node-meta span`：灰底小标签（主通道 01 / 已连接时长 / 配置版本 / 规则版本）。
- `.section-label`：上边框分隔的段标题，右侧 `em` 为带锁图标的只读提示。
- `.config-grid` 两列网格；`.config-cell` 为浅底（`--surface-2`）圆角 11px 小格，`span` 字段名 8.5px、`b` 字段值 11px（等宽值加 `.mono`）、`em` 说明 8px 淡色；值超长省略并带 `title`。
- `.local-path`：虚线顶边 + 文件图标 + `code` 路径（来自 `local.configPath`）。
- `.stale-note`：复用横幅暖色 token，出现在旧数据上方。
- 右侧三卡：`.truth-card`（`flex: 0.9`）、`.local-card`（`flex: 1.14`）、`.how-card`（`flex: 1.04`），并统一 `overflow-y: auto` 作为兜底；1440×900 三个卡片按比例撑满 767px，高度不足时内部可滚动而不裁切。`.config-side .white-card` 内容曾被裁切的问题即通过「比例 + 紧凑内边距 + overflow-y: auto」三重措施解决。

---

## 9. 通道页

- `.channel-layout`：`minmax(0, 1fr) 350px`（≤1340 时 308px）。
- 表头与行共用同一套列定义：`.channel-head-row, .channel-row { grid-template-columns: 1.6fr 0.66fr 0.52fr 1fr 1.25fr; gap: 10px }`（≤1340 时 `1.5fr 0.64fr 0.5fr 0.95fr 1.1fr`）。5 列依次为：通道名（图标 + 名称 + 等宽 id）、类型、模式、状态、说明。
- `.ch-ic.blue / .amber / .violet` 三种图标底色；`.ch-name-text b/em` 均单行省略。
- `.state` 状态文字：`.on` 绿、`.idle` 紫、`.off` 灰、`.err` 红（带 5px 圆点）；`.ch-detail` 为说明列。
- `.channel-rows`（`flex: 1; overflow-y: auto`）滚动区；`.channels-card` 中的 `.soft-note` 固定在底部。
- `.api-card`（`flex: 1.15`）内部 `.api-row` 两端对齐、`.code-block` 为等宽协议示意；`.shared-card` 里 `.shared-flow > span` 是蓝底服务器条，下面 `.shared-chips span` 是通道名小胶囊（超出省略）。

---

## 10. 活动页

- `.activity-layout`：`minmax(0, 1fr) 320px`（≤1340 时 286px）。
- `.activity-toolbar`：左侧 `.tabs`（5 个 `button.tab`，`.active` 为蓝底蓝字，每个带 `em` 计数），右侧 `.search`（172px 宽、29px 高）。
- `.act-row`：时间（等宽 8.4px，固定 52px 宽）+ `.act-tag`（`.rule` 蓝 / `.route` 紫 / `.handshake` 绿 / `.system` 灰）+ `p`（可换行，长文本不截断，便于阅读完整事件）。列表 `.activity-list` 内部滚动。
- `.today-card`：`.today-stats` 两列大号等宽数字（`--ink` 与 `--muted`）；`.ratio` 轨道 `--ratio-track`，`.ratio i` 用 `--ratio-bar` 渐变，宽度由 JS 内联 `style.width` 控制并带 0.4s 过渡；下方 `p` 为比例文案。
- `.server-live`：`.api-row` 四行；`.activity-side .soft-note.light` 为隐私说明。

---

## 11. 偏好页

- `.pref-layout`：`1.1fr 0.9fr`（≤1340 时 `1.06fr 0.94fr`）。左侧两张卡：外观卡 `flex: 1`（内容可随高度伸展），本机偏好说明卡 `flex: none`。
- `.theme-options`：两列网格，`flex: 1; min-height: 0` 使其占满外观卡剩余高度；`.theme-option` 为 `button`，默认 `--surface-2` 底 + `--line` 边，hover 加深描边，`.selected` 用 `--blue` 边 + `--blue-soft-2` 底 + 3px `--focus-ring-soft` 光圈；`:disabled` 半透明。
- `.theme-preview`：`flex: 1 1 auto; min-height: 96px`（高度随卡片伸展，1440×900 下约 200px，1200×760 下约 110px），内部 `.tp-bar`（22px 顶栏 + 三个小条，第一个是蓝色高亮）+ `.tp-body` 两张 `.tp-card`（各自有 2–3 条骨架条）。所有颜色来自 `--pv-light-*` / `--pv-dark-*` 固定色板——**浅色预览与暗色预览在任何当前主题下都显示各自主题的样子**。
- `.theme-check`：21px 圆环，选中后填充 `--blue` 并显示 `--on-blue` 勾。
- `.pref-note`：默认中性说明条；`.is-ok` 绿（保存成功）；`.is-err` 红（保存失败）。旧版设计里的开关 `.toggle`、分段 `.seg`、色点 `.color-dots` 已随假偏好一起删除，不再有对应样式。
- `.about-card`：`flex: 1` 纵向 flex，`.about-actions` 用 `margin-top: auto` 贴底并带顶部分隔线；`.shortcut-card` 内 `.link-chip` 与 `.shortcut-steps`。

---

## 12. 首次启用页

- `.setup-page`：`--page-min: 690px`，左右内边距 36px；`.setup-wrap { display: flex; flex: 1 0 auto; gap: 14px; align-items: stretch }`，左卡占 `1.5fr`、右插画侧栏占 `1fr`。
- `.setup-card`：白底、圆角 24px、`--setup-shadow`、内边距 24px 28px 20px；标题 28px。
- `.setup-checks`：三列等宽检查项 `.setup-check`；默认中性，`.ok` 为绿图标 + 常规底色，`.bad` 为 `--red-border` 边 + `--red-soft` 底 + 红叉 + 红字说明。
- `.setup-grid`：两列面板（≤1340 时仍为两列，只是内边距和字号略减）；`.setup-panel` 为 `--surface-2` 底、圆角 14px；`.file-row` 放选择按钮与文件名（`.file-name.has-file` 加粗）；`.setup-panel-actions` 用 `margin-top: auto` 贴底，保证两块面板的提交按钮底边对齐。
- 表单 `.conn-form`：两列网格（`0.72fr 1.28fr`），`.field.span-2` 横跨两列（host、证书指纹、提交行）；`.field > span` 为小标签，`input` 高 32px、`--surface` 底、聚焦蓝边 + 光圈。
- `.setup-admin`：中性 `--surface-2` 圆角块，内含 `.setup-admin-copy` 说明、`.setup-actions`（主按钮 `.btn.blue.big` 高 38px + 描边「重新检测」）、`.setup-result` 结果条（`.ok` 绿、`.error` 红）。
- `.setup-side`：`--setup-side-bg` 渐变 + 圆角 24px，居中摆放 `.setup-art`（240px 方框：外环 `.r1` 230px 实线、内环 `.r2` 190px 虚线、`.art-core` 108px 渐变蓝色盾牌 44px、`.art-app-icon` 38px 龙娘图标压在右上）；下方 `.setup-facts` 三枚小胶囊与说明文字。≤1340 时插画各尺寸等比缩小（210 / 200 / 166 / 96 / 38px）。

---

## 13. Toast 与确认弹层

- `.toast-stack`：`position: fixed; right: 20px; bottom: 20px; z-index: 80`，纵向堆叠、最多 4 条；`pointer-events: none`，单条 `.toast` 恢复 `auto`。
- `.toast`：`--surface` 底 + `--line` 边 + `--toast-shadow`（暗色更深），圆角 13px；`.toast-ic` 是 20px 圆形图标底：`.success` 绿、`.error` 红（卡片描边变 `--red-border`）、`.info` 蓝；`.toast-x` 为关闭按钮；入场 `toast-in` 动画（上移 8px + 淡入）。
- `.modal-root`：`position: fixed; inset: 0; z-index: 90` 居中；`.modal-backdrop` 使用 `--overlay` + `backdrop-filter: blur(3px)`（暗色 `--overlay` 更深）；`.modal` 宽 `min(430px, 100%)`、`--surface` 底、圆角 20px、`--modal-shadow`；`.modal-ic` 40px 圆角 12px 红底警示图标（或 `.info` 蓝）；`.modal-actions` 右对齐放置描边取消按钮与实色确认按钮（`.btn.danger`）。暗色下弹层、遮罩、按钮、标题、正文全部随 token 切换。

---

## 14. 响应式、动效与降级

- `@media (max-width: 1340px)`：顶栏内边距 16/22、品牌右距 14、导航项 11px、指标内边距与标签缩小；页面左右内边距 28、上下 18/20；舞台左栏 318px，流程块与车道收紧；规则 / 配置 / 通道 / 活动侧栏分别收窄到 322 / 318 / 308 / 286px；首次启用页内边距、插画尺寸、标题字号下调；遥测数字 11px。
- `@media (max-width: 1120px)`：隐藏顶栏指标的文字标签（只留图标与数值，`title` 仍有完整说明），`.app` 设 `min-width: 1040px` 并允许 `body` 横向滚动（低于约 1120px 时不再保证完整排版，仅作兜底）。
- `@media (prefers-reduced-motion: reduce)`：所有动画与过渡缩短到 0.01ms（旋转圈、呼吸点、骨架 shimmer、Toast 入场、主题过渡）。
- 关键帧：`spin`（旋转圈 0.8s）、`shimmer`（骨架 1.4s）、`pulse`（状态点 1s 呼吸）、`toast-in`（Toast/弹层入场 0.16–0.18s）、`banner-in`（横幅入场）。
- `[hidden] { display: none !important; }` 放在基础段，保证任何组件被 JS 设为 `hidden` 时都不会被自身的 `display: flex/grid` 覆盖。

---

## 15. 自测清单（改样式后建议逐项过一遍）

1. `?mock=1` 与 `?mock=1&theme=dark` 下依次查看连接（智能 / 全局 / 未连接 / 异常）、规则、配置、通道、活动、偏好、首次启用（`mockState=setup-unconfigured` / `setup-admin` / `setup-all`）页面。
2. 1440×900：所有页面 `#main` 的 `scrollHeight === clientHeight`（无整页滚动），`hOverflow` 为 0，卡片无被 `overflow: hidden` 裁切的内容。
3. 1200×760：顶栏右边界不超过窗口；连接 / 配置 / 首次启用允许出现 `.main` 纵向滚动条；规则 / 通道 / 活动 / 偏好无裁剪。
4. 交互态：按钮 hover / active / disabled、输入框聚焦光圈、弹层打开（偏好 → 退出 ShadowRelay）、Toast 三种颜色、错误横幅与关闭、规则成功/失败 flash。
5. 搜索 `app.css` 确认 `:root` 与 `html[data-theme="dark"]` 之外没有新增裸色值（`--pv-*` 预览色板除外）。
