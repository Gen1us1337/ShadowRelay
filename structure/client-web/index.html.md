# web/index.html —— Relay Air 生产版页面骨架说明

> 文件位置：`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/index.html`
> 同目录资源：`app.css`（全部样式与双主题变量）、`app.js`（状态机、API 客户端、离线 mock、渲染与交互）、`assets/icon-256.png`（龙娘应用图标，从 `packaging/windows/icons/icon-256.png` 复制）。
> 本文件是**纯静态骨架**：所有会变化的数据都带 `id`，由 `app.js` 写入；页面内不出现任何假数据接口地址，也不引用任何 CDN、外部字体、远程图片或第三方脚本。

---

## 1. 这份 HTML 在整体方案里的位置

| 关注点 | 所在文件 |
|---|---|
| DOM 骨架、图标、全部 `id` 与静态文案 | `index.html`（本文件） |
| 浅色 / 暗色主题变量、布局与组件样式 | `app.css` |
| 轮询 `/api/status`、调用 `/api/*`、mock 演示数据、页面切换、渲染 | `app.js` |

- 页面由客户端内置的本机 HTTP 服务同源托管；`app.js` 里的 `API_BASE` 为空字符串，请求直接走 `/api/...`。
- 运行形态是 Edge app 窗口（Chromium 内核），因此**没有模拟器的假窗口控制按钮**（原设计稿里的「— □ ×」已删除）。
- 页面只用一个 `index.html`，不依赖路由库；7 个视图都是 `<main>` 里的 `<section class="page" data-page="…">`，同一时刻只有带 `.active` 的一个显示。
- 右上角齿轮 `#prefBtn` 也是 `data-nav="preferences"`，与顶部 5 个导航项共用同一套点击委托。

---

## 2. 顶层结构

```text
<!doctype html>
<html lang="zh-CN" data-theme="light">        ← 主题写在 <html data-theme>，app.js applyTheme() 切换
<head>
  meta charset / viewport / color-scheme
  <title>ShadowRelay · Relay Air</title>
  <link rel="icon" href="assets/icon-256.png">
  <link rel="stylesheet" href="app.css">
<body>
  <svg width="0" height="0">…图标 <symbol> 精灵…</svg>
  <div class="app">
    <header class="topbar"> …品牌 / 导航 / 实时指标 / 状态 / 齿轮… </header>
    <main class="main" id="main">
      <div class="paper-glow"></div>
      <div class="banner-layer" id="bannerLayer"></div>
      <section class="page page-connect"     data-page="connect">…</section>
      <section class="page page-rules"       data-page="rules">…</section>
      <section class="page page-config"      data-page="config">…</section>
      <section class="page page-channels"    data-page="channels">…</section>
      <section class="page page-activity"    data-page="activity">…</section>
      <section class="page page-preferences" data-page="preferences">…</section>
      <section class="page page-setup setup-page" data-page="setup">…</section>
    </main>
  </div>
  <div class="toast-stack" id="toastStack"></div>   ← 右下角轻提示（JS 追加）
  <div class="modal-root" id="modalRoot" hidden></div> ← 确认弹层（JS 填充）
  <script src="app.js"></script>
</body>
```

- **为什么 `<html data-theme="light">` 写死初始值**：CSS 在首帧就需要 `html[data-theme="dark"]` 命中；`app.js` 启动时立即调用 `applyTheme()`（优先使用 URL `?theme=dark`），随后由 `/api/status.theme` 校正。
- **`.app`**：`height: 100vh`、纵向 flex；顶部栏固定 64px，`main` 占满其余空间。
- **`.main`**：唯一的纵向滚动容器（`overflow-y: auto`）。每个 `.page` 是 `height: 100%` + `min-height: var(--page-min)` 的纵向 flex，内容在页面内用 `flex: 1` 撑开；当窗口高度不足时页面盒保持最小高度，由 `.main` 出现整页滚动条，而不是裁掉底部卡片。
  - 各页 `--page-min`（在 `app.css` 中按 `.page-xxx` 覆盖）：连接 836、规则 640、配置 820、通道 640、活动 620、偏好 620、首次启用 690（单位 px）。1200×760 时连接页、配置页、首次启用页允许在 `.main` 内纵向滚动。

---

## 3. 图标精灵（内联 SVG）

`<svg width="0" height="0">` 里每个 `<symbol id="i-xxx" viewBox="0 0 24 24">` 用 `<svg class="ic"><use href="#i-xxx"/></svg>` 引用，颜色全部继承 `currentColor`。生产版用到的图标：

| symbol | 用途 |
|---|---|
| `i-split` | 智能模式、系统路由、分流 |
| `i-globe` | 全局模式、DNS |
| `i-server` | 服务器 / 规则库真源 / 节点 |
| `i-channels` | 应用会话通道图标 |
| `i-activity` | 活动 / 空态 |
| `i-gear` | 偏好（齿轮按钮） |
| `i-power` | 连接 / 断开 / 退出 / 弹层 |
| `i-shield` | 管理员权限、首次启用插画 |
| `i-check` `i-close` `i-plus` `i-trash` | 成功、失败、添加、移除 |
| `i-search` | 搜索框、空态 |
| `i-arrow` `i-chevron` | 箭头 / 链接装饰 |
| `i-monitor` `i-lock` `i-info` | 虚拟网卡、只读、提示 |
| `i-link` | 通道握手 |
| `i-bolt` | 顶栏「延迟」指标 |
| `i-up` `i-down` | 顶栏上行 / 下行速率 |
| `i-alert` | 错误横幅、错误态 |
| `i-refresh` | 重试 / 重新检测 |
| `i-file` `i-upload` | bootstrap 文件、本机连接信息路径 |

没有外部图标字体或图片请求。

---

## 4. 顶部栏 `<header class="topbar">`

```text
.brand（图标 + ShadowRelay / WINDOWS VPN 两行字）
nav.topnav（5 个 button.nav-item，data-nav = connect / rules / config / channels / activity）
.top-right
  ├─ #topMetrics.top-metrics
  │    ├─ #topLatencyWrap.top-metric  → #topLatency（如 “128 ms”）
  │    ├─ #topUpWrap.top-metric       → #topUp（如 “512 KB/s”）
  │    └─ #topDownWrap.top-metric     → #topDown（如 “18.6 MB/s”）
  ├─ #topStatus.top-status → #topStatusText（状态胶囊）
  └─ #prefBtn.icon-btn（data-nav="preferences"，齿轮）
```

- 导航项是 `<button type="button">` 而非 `<a href>`：切换页面不刷新文档，轮询不中断。`app.js` 根据当前页给对应项加 `.active` 与 `aria-current="page"`；处于首次启用页（`setup`）时高亮「连接」。
- 实时指标三件套每 1 秒随 `/api/status` 更新：**延迟 = `latencyMs`，上行 = `speedUpBps`，下行 = `speedDownBps`**；未连接（或状态未知）一律显示 `—`，容器加 `.is-off` 变灰；全局模式时容器加 `.is-global`，指标图标变暖色。
- 状态胶囊（`#topStatus`）可能出现的类：默认绿色（已连接 · 智能）、`.warm`（已连接 · 全局）、`.busy`（正在连接 / 正在断开，蓝点呼吸）、`.off`（未连接 / 首次启用待办 / 令牌问题）、`.err`（连接异常 / 服务不可用 / 服务断线）；文案由 `renderTopbar()` 决定。
- 与设计稿相比：删除了 `.win-sep` / `.win-controls` 这组假窗口按钮，其余品牌与导航布局不变，右侧新增实时指标组。

---

## 5. 主画布与全局横幅

- `.paper-glow`：纯 CSS 装饰（点阵 + 两团柔光），`pointer-events: none`，不参与点击与布局测量。
- `#bannerLayer.banner-layer`：绝对定位在主画布顶部居中（`z-index: 40`），由 `renderBanners()` 按状态写入 `.banner` / `.banner.warn`：
  - 令牌缺失 / 失效（仅在非连接页显示，连接页由整页错误态说明）；
  - 无法连接服务（`!status` 且轮询失败，仅在非连接页）；
  - 已有旧状态但最新轮询失败（「连接中断，正在自动重试」，所有页面都显示，保留旧数据）；
  - `status.error` 非空（可点 `×` 关闭，`data-action="dismiss-error"`；错误文案变化后会重新出现）。
- 横幅上的「重试 / 立即重试」按钮带 `data-action="retry-poll"`，由 `app.js` 的点击委托统一处理。

---

## 6. 连接页 `<section class="page page-connect" data-page="connect">`

```text
.page-head
  ├─ kicker / h1 连接 / #connectSub（按模式切换副标题）
  └─ .head-meta
        ├─ #headPill > #headSrvDot + #headSrvHost + #headVer（服务器主机 + 配置版本）
        └─ #headNote（两行提示：同步 / 全局 / 离线 / 未配置，innerHTML 写入 <br>）
#offlineState.offline-state（默认 hidden；令牌缺失/失效或服务不可达且无状态时显示）
  ├─ .offline-ic + #offlineTitle + #offlineMsg
  └─ .offline-actions > #offlineRetry（data-action="retry-poll"）+ #offlineHint
#connectBody.connect-body（离线错误态时整体 hidden）
  ├─ .mode-grid（role=group）
  │    ├─ button#modeSmart.mode-card.smart[data-mode=smart]
  │    └─ button#modeGlobal.mode-card.global[data-mode=global]
  ├─ section#stage.stage（全局模式加 .warm-stage）
  │    ├─ .stage-copy
  │    │    ├─ #connLine.conn-line（状态点 + #connStateLabel + #connTime + #connPort「主通道 01」）
  │    │    ├─ h2#stageTitle + p#stageDesc
  │    │    ├─ .telemetry
  │    │    │    ├─ .tele-grid > 3 个 .tele-item（#stageLatency / #stageUp / #stageDown）
  │    │    │    └─ .tele-spark > .tele-spark-label + svg#latencySpark（path#sparkArea + polyline#sparkLine）
  │    │    └─ .stage-actions > button#connectBtn（use#connectBtnIcon + #connectBtnText）+ #stageNote
  │    └─ #flow.flow（全局模式加 .warm）
  │         ├─ .flow-block.source（THIS PC / 所有应用 / 应用标签 / 先进入虚拟网卡）
  │         ├─ .flow-block.vpn（CAPTURE / Windows VPN / Wintun · 全部流量 / #flowOk>#flowOkText）
  │         └─ #lanes.lanes
  │              ├─ #laneServer.lane.server（#laneServerLabel 内含 b#laneServerNum + #laneServerDest）
  │              ├─ #laneDirect.lane.direct（b#laneDirectNum + 「本机直连」）
  │              └─ #ignoredRules.ignored-rules（全局模式显示：规则已忽略）
  └─ .bottom-grid（三张白卡）
       ├─ .server-store： #storeTitle / #storeTag>#storeTagText / #storeLead /
       │                 #storeRulesVer / #storePorts / #storeCfgVer / #storeFoot / 查看规则按钮
       ├─ .capture： #captureTag>#captureTagText；三行 #capNicSub/#capNicState、
       │             #capRouteSub/#capRouteState、 #capDnsSub/#capDnsState
       └─ .recent： #recentUpdates（事件行由 JS 生成）+ #recentFoot + 管理规则按钮
```

要点：

1. **模式卡**是真正的 `<button>`（内部用 `span` 排版，符合按钮的内容模型），点击触发 `POST /api/mode {mode}`。选中态由 `.selected` + `.select-dot.on` 表示；`aria-pressed` 同步。请求进行中、连接过渡中或尚未取得状态时按钮 `disabled`。
2. **舞台**：`.warm-stage` / `.flow.warm` 切换整块暖色皮肤与图表颜色；不重建 DOM，所以过渡不闪。
3. **转向箭头 / 直连出口**：
   - 智能模式：`#laneServerLabel` 写成「命中规则 <b>28</b>」，`#laneServerDest` 为「服务器 · host」；直连行显示「未命中规则 <b>8</b>」；`#ignoredRules` 隐藏。
   - 全局模式：`#laneServerLabel` 写成「全部连接 <b>47</b>」，服务器行加 `.warm`，直连行 `hidden`，`#ignoredRules` 显示。
   - 未连接时数字显示 `—`。
4. **实时遥测**：`#stageLatency / #stageUp / #stageDown` 与顶栏同源同规则；`.telemetry` 内部用局部 CSS 变量 `--chart-line / --chart-area` 决定折线颜色（蓝 / 暖 / 暗色自动跟随主题）。`#sparkLine` 的 `points` 与 `#sparkArea` 的 `d` 由 `drawSpark()` 根据 `state.latencyHistory`（最近 30 个 `/api/status` 样本）生成；样本不足 2 个时为空。
5. **接管链路卡**按状态切换三行文案与右侧状态字（正常 / 接管中 / 释放中 / 待启用 / 异常），状态字的类为 `ok / busy / off / err`（见 `app.css` 的 `.capture-row > i.xxx`）。
6. **最近热更新** `#recentUpdates` 由 `renderRecentUpdates()` 渲染，只展示归类为「规则」的事件（规则增删、配置下发、热更新）最新 3 条；没有记录时显示空态文字。
7. **隐藏/显示约定**：`#offlineState` 与 `#connectBody` 始终互斥；`.head-meta` 在离线错误态时由 JS 置 `hidden`（避免显示「正在读取状态」占位）。
8. `#connPort`（舞台里的「主通道 01」）与首次启用表单的端口输入框**不能同名**——表单输入框使用 `srvPortInput` 等独立 id（历史教训：早期重名导致 `getElementById("connPort")` 取到了 `<em>`，提交时报 `value.trim` 错误）。

---

## 7. 分流规则页 `<section class="page page-rules" data-page="rules">`

```text
.page-head（#rulesHeadPill / #rulesHeadPillSub / #rulesHeadNote > #rulesHeadNoteText）
.truth-banner（服务器是唯一真源 … + #truthTag）
.rules-layout
  ├─ section.white-card.rules-main
  │    ├─ .rules-head > .rules-title（h2 服务器规则库 + #rulesCount）+ label.search > input#rulesSearch
  │    ├─ form#addRuleForm.add-rule
  │    │     ├─ input#addRuleInput.text-input
  │    │     ├─ button#addRuleBtn.btn.blue > #addRuleBtnText「添加到服务器」
  │    │     └─ span.add-note「添加后立即热更新」
  │    ├─ #rulesFlash.rules-flash[role=status]（hidden；JS 按结果写入 .ok/.error）
  │    ├─ #ruleList.rule-list[tabindex=0]（JS 填充：规则行 / 骨架屏 / 空态 / 错误态）
  │    └─ .rules-foot > #rulesFootLeft + 固定提示
  └─ aside.rules-side
       ├─ section.white-card.hot-card > .card-head（实时标签）+ #rulesTimeline.timeline.tl-scroll + .soft-note
       └─ section.white-card.origin-card（规则存在服务器，不在本机 + origin-diagram + 说明）
```

- 添加表单用真正的 `<form>`：回车或点按钮都走 `submit` 事件（`preventDefault` 后调用 `submitAddRule()`）。输入框 `maxlength=253`、`autocomplete=off`、`spellcheck=false`。
- 搜索框是 `type="search"` 的真实输入框，输入时只重绘 `#ruleList`（不重建输入框，不丢焦点），清空后恢复全部规则。
- 每一行由 `ruleRowHtml()` 生成：首字母色块（按域名哈希取 7 套色板之一）、域名、说明「命中 X 及其全部子域 → 经服务器」、来源标签（`服务器保存` / 本次会话新加的 `本次添加`）、移除按钮（`data-remove="域名"`，移除中禁用并显示「移除中…」）。列表行内**没有任何导入 / 导出 / 本地文件入口**。
- `#rulesFlash` 成功态为绿色带 `LIVE` 标签，失败态为红色无 LIVE；失败时**不修改列表与计数**，并保留输入内容。
- `#rulesTimeline` 展示归类为「规则」的事件（最多 10 条，可滚动），每条含时间、来源小标签（规则 / 配置 / 热更新）与事件文本；没有事件时显示空态。

---

## 8. 节点配置页 `<section class="page page-config" data-page="config">`

```text
.page-head（… + #cfgHeadNote > #cfgHeadNoteText）
.config-layout
  ├─ section.white-card.node-card#cfgNode      ← 整块由 renderConfigNode() 写入
  └─ aside.config-side（三张静态说明卡）
       ├─ .truth-card（唯一真源在服务器 + truth-diagram）
       ├─ .local-card（本机只保留什么：4 条 scope-row）
       └─ .how-card（服务器配置，在服务器改：3 步 + 小字说明）
```

`#cfgNode` 由 JS 生成的内容（结构固定，带 `.node-head` / `.node-meta` / `.section-label` / `.config-grid` / `.config-cell` / `.local-path` / `.readonly-note`）：

| 区块 | 数据来源（`GET /api/config`） | 展示形式 |
|---|---|---|
| 节点标题 | `server.host`、`server.port` | 主机名 +「端口 8443 · TLS · 证书指纹固定」 |
| 在线胶囊 `#cfgOnline` | `/api/status.server.online`（优先）或 `config.server.online` | 在线 / 离线（`.online-pill.off`） |
| 元信息 | `/api/status` 的 `connectedSeconds / configVersion / rulesVersion / rulesCount` 与 `config.config.*` | 主通道 01 · 已连接 00:42:18 · 配置版本 cfg-47 · 规则 v12 · 24 条（`#cfgOnline / #cfgMetaTime / #cfgMetaCfg / #cfgMetaRules` 由 `updateConfigLive()` 每秒刷新） |
| 服务器保存的配置 | `config.defaultMode / ports / maxConnections / idleMs / connectMs / frameBytes / rulesVersion / configVersion` | 8 个 `.config-cell`：默认模式、允许端口、最大并发、空闲超时（整秒显示「300 秒」）、建连超时、帧大小上限（字节 → KB/MB）、规则版本、配置版本 |
| 握手与设备身份 | `server.tlsPinMasked`、`server.host/port`、`local.storesRules` | 传输与校验、证书指纹（等宽）、节点地址、本机角色（只读客户端） |
| 本机连接信息路径 | `local.configPath`（可选） | `.local-path`：「本机连接信息保存在 … （仅连接信息，不含规则或配置副本）」 |
| 只读说明 | 静态 | 「本客户端不写本地规则或配置副本……」 |

- 加载中显示 `.state-block` + 旋转指示；请求失败且无缓存数据时显示错误块与 `data-action="retry-config"` 重试按钮；已有旧数据时在卡片顶部追加 `.stale-note` 并继续展示旧配置。
- 页面里没有任何输入框或编辑按钮：配置的修改入口只有服务器端控制台，客户端唯一的写入口是「分流规则」页。

---

## 9. 通道页 `<section class="page page-channels" data-page="channels">`

```text
.page-head（#chHeadPill「API v2」+ 固定「接口提案 · 基础」+ #chHeadNote）
.channel-layout
  ├─ .channel-main
  │    ├─ section.white-card.channels-card
  │    │     ├─ .card-head（我的通道 + #chCountTag）
  │    │     ├─ .channel-head-row（通道 / 类型 / 模式 / 状态 / 说明）
  │    │     ├─ #channelRows.channel-rows[tabindex=0]   ← JS 渲染真实通道
  │    │     └─ .soft-note（通道不持有规则副本）
  │    └─ section.white-card.handshake-log（最近握手 + #hsLog）
  └─ aside.channel-side
       ├─ section.white-card.api-card（握手与能力：api-row 列表、#apiVerRow、code-block、接口提案说明）
       └─ section.white-card.shared-card（规则热更新，对所有通道生效 + #sharedChips）
```

- 列表**完全来自 `GET /api/channels` 的 `channels[]`**，没有写死的「画廊 API」示例行，也不提供「新建应用通道」这类后台未提供的假按钮。
- 每行 `.channel-row` 五列：`name + id`（主通道用显示器图标、蓝色；其它通道用通道/链接图标）、类型（`kind` 的中文映射，未知值原样显示并保留 `title`）、模式（`smart/global` → 智能 / 全局）、状态（`status` → 在线 / 空闲 / 等待握手 / 离线 / 异常，未知值原样显示，类 `.state.on/.idle/.off/.err`）、说明（`detail`，超长省略并带 `title`）。
- 加载中、失败（`data-action="retry-channels"` 重试）、空列表各有独立空态/错误块。
- 顶栏胶囊文字用 `apiVersion`（`v2` → 「API v2」）；`#apiVerRow` 同步。`chHeadNote` 第一行是通道数量，第二行是「共享服务器 v12 规则 · 配置 cfg-47」，随 `/api/status` 更新。
- 右侧 `api-card` 里的握手示例（HELLO / CHANNEL_OPEN / OPEN）是静态协议示意，`aria-hidden="true"`，并在卡片底部明确写着「接口提案 / 基础」；它不参与任何真实请求。

---

## 10. 活动页 `<section class="page page-activity" data-page="activity">`

```text
.page-head（实时 · 仅本机 / 不记录页面内容、请求头或令牌）
.activity-layout
  ├─ section.white-card.activity-card
  │    ├─ .activity-toolbar > #actTabs.tabs（5 个 button.tab[data-tab=all|rule|route|handshake|system]，各带 <em> 计数）
  │    │                  + label.search > input#actSearch
  │    ├─ #actList.activity-list[tabindex=0]（JS 渲染事件行 / 骨架屏 / 空态 / 错误态）
  │    └─ .rules-foot > #actFootLeft + 「事件来自本机服务 · 实时刷新」
  └─ aside.activity-side
       ├─ .today-card（今日路由：#todayTunnel / #todayDirect / #todayRatioBar / #todayRatioText）
       ├─ .server-live（#syncConfig / #syncRules / #syncServer / #syncLastHot）
       └─ .soft-note.light（隐私说明）
```

- 事件行结构：`<time>HH:MM:SS</time> + .act-tag.<分类> + <p>事件文本</p>`。分类只有 `rule / route / handshake / system` 四种，与 Tab 一一对应；Tab 按钮的 `em` 显示各分类条数。
- 过滤逻辑（`renderActivityList()`）：先按当前 Tab 过滤分类，再按 `#actSearch` 关键词（不区分大小写，匹配 `text`、`type`、`cat`）。过滤无结果时显示空态块，脚注显示「筛选 X / 共 N 条事件」。
- 右侧「今日路由」由 `/api/status` 的 `tunneledConnections`、`directConnections` 计算：数字 + 比例条宽度（`#todayRatioBar.style.width`）+ 文案。未连接时显示 0 与「连接建立后显示分流比例。」；连接但无活动连接时也有独立文案。
- 「服务器状态」四行：配置版本、规则版本与条数、服务器 `host:port · 在线/离线`、最近热更新（最新一条「规则」类事件的时间）。

---

## 11. 偏好页 `<section class="page page-preferences" data-page="preferences">`

```text
.page-head（主题偏好提交到本机服务 / 不影响服务器规则与节点配置）
.pref-layout
  ├─ .pref-col
  │    ├─ section.white-card.pref-card（APPEARANCE / 外观）
  │    │     ├─ p.pref-lead
  │    │     ├─ .theme-options[role=radiogroup]
  │    │     │     ├─ button#themeLight.theme-option[data-theme-choice=light][role=radio]
  │    │     │     └─ button#themeDark.theme-option[data-theme-choice=dark][role=radio]
  │    │     │           每个含 .theme-preview（纯 CSS 迷你界面：.tp-bar / .tp-body / .tp-card）+ .theme-option-meta（标题 + .theme-check）
  │    │     └─ #themeNote.pref-note > #themeNoteText
  │    └─ section.white-card.pref-card.local-pref-card（只改本机界面偏好：3 行只读说明，#prefCurrentTheme）
  └─ .pref-col.side
       ├─ section.white-card.about-card（ABOUT：图标 + #aboutSource / #aboutTheme / #aboutMode / #aboutRules + .about-actions > #quitBtn > #quitBtnText）
       └─ section.white-card.shortcut-card（这些不在“偏好”里：分流规则 / 节点配置快捷按钮 + 3 步说明）
```

- 偏好页**只有浅色 / 暗色两个主题选项**，没有旧版四主题、强调色、密度、托盘开关等 API 未提供的假开关；「启动与通知」等本机设置被删除，改为说明性只读行。
- 两个主题按钮是 `role="radio"`，JS 切换 `.selected` 与 `aria-checked`；`.theme-preview` 的配色来自 `--pv-*` 固定色板（浅色预览始终展示浅色效果、暗色预览始终展示暗色效果，不随当前主题变化）。
- 主题提交中按钮 `disabled`，`#themeNoteText` 实时显示「正在保存主题偏好：POST /api/preferences {theme:"dark"}…」；成功变绿、失败变红并自动回滚到上一个主题。
- `#quitBtn`（危险操作样式 `.btn.danger-ghost`）点击后由 `app.js` 弹出确认弹层，确认才调用 `POST /api/quit`。

---

## 12. 首次启用 / 未配置引导页 `<section class="page page-setup setup-page" data-page="setup">`

该视图不是顶部导航项：当 `/api/status` 中 `admin=false`、`serverConfigured=false` 或 `engineAvailable=false` 时，连接页自动切到这里（导航仍高亮「连接」）；三项全部满足后自动回到连接页。也可用 `?page=setup` 直接打开（条件已满足时会自动回到连接页）。

```text
.setup-wrap
  ├─ #setupCard.setup-card
  │    ├─ .setup-head（kicker + #setupTitle + #setupDesc）
  │    ├─ .setup-checks（三项：#chkAdmin / #chkServer / #chkEngine，各含 .check-ic 与 #chkXxxText）
  │    ├─ .setup-grid（两块 .setup-panel）
  │    │    ├─ 方式一 · 导入 bootstrap 配置（推荐）
  │    │    │    ├─ input#bootstrapFile[type=file][hidden]
  │    │    │    ├─ .file-row > button#bootstrapPickBtn + span#bootstrapFileName
  │    │    │    └─ .setup-panel-actions > button#bootstrapSubmitBtn（span#bootstrapSubmitText）+ #bootstrapMsg.setup-msg
  │    │    └─ 方式二 · 手动填写连接信息（POST /api/connection）
  │    │         └─ form#connectionForm.conn-form
  │    │              ├─ label.field > input#srvHostInput（host，必填，跨两列）
  │    │              ├─ label.field > input#srvPortInput（port，1–65535 整数）
  │    │              ├─ label.field > input#srvTokenInput[type=password]（token）
  │    │              ├─ label.field > input#srvPinInput（tlsCertSha256，跨两列）
  │    │              └─ .setup-panel-actions > button#connectionSubmitBtn + #connectionMsg.setup-msg
  │    ├─ .setup-admin
  │    │    ├─ .setup-admin-copy（管理员授权说明）
  │    │    ├─ .setup-actions > button#elevateBtn（#elevateBtnText）+ button#setupRecheckBtn（#setupRecheckText）
  │    │    └─ #elevateMsg.setup-result[hidden]
  │    └─ .setup-notes（三条勾选说明）
  └─ aside.setup-side（setup-art 圆环插画 + setup-facts（#setupFactServer）+ #setupSideNote）
```

- 检查项：`#chkAdmin` / `#chkServer` / `#chkEngine` 的类在 `ok`（绿勾）与 `bad`（红叉 + 红底）之间切换；未拿到状态时保持中性并显示「正在检测…」。标题与说明随未通过项数量变化：
  - 仅 admin 未通过 → 「需要管理员权限」；
  - 仅 serverConfigured 未通过 → 「配置服务器连接」；
  - 仅 engineAvailable 未通过 → 「接管引擎不可用」；
  - 多项未通过 → 「完成首次启用」；状态未到 → 「正在检测启用条件…」。
- **bootstrap 导入**：隐藏的 `<input type="file" accept=".json,application/json,text/plain">` 由「选择 bootstrap 文件」按钮触发；`change` 后读取文本（上限 1 MB，走 `File.text()`，降级 `FileReader`），只展示文件名与大小，点击「导入并应用」才 `POST /api/bootstrap {content}`（原样提交文件文本）。`#bootstrapSubmitBtn` 在未选文件 / 提交中禁用。
- **手动字段**：`host` 必填且不允许空白、`:`、`/`；`port` 必须是 1–65535 的整数；`token` 为密码输入框，保存成功后立即清空；`tlsCertSha256` 按管理员提供的内容原样提交。四个字段全部放进请求体 `{host, port, tlsCertSha256, token}`（空字符串也保留字段，由后端判定）。
- **管理员授权**：`#elevateBtn` 调用 `POST /api/elevate`；后端可能只返回「请手动以管理员身份运行」之类的提示（HTTP 200 + `{ok:false}` 或 `{ok:true,message}` 都按各自结果显示在 `#elevateMsg`）；成功后页面会立即轮询并额外在 1.5 秒 / 3.5 秒后补查，服务重启后能自动检测通过并离开本页。`#setupRecheckBtn` 触发一次立即轮询。
- 注意表单 id 前缀统一为 `srv*Input`，不与连接页的 `#connPort` 等冲突。

---

## 13. 覆盖层

- `#toastStack.toast-stack`：固定在右下角（`z-index: 80`），最多保留 4 条；单条结构由 `toast()` 生成：`.toast.success|error|info > .toast-ic + .toast-text + .toast-x`。文案用 `textContent` 写入，天然转义。
- `#modalRoot.modal-root[hidden]`：固定全屏（`z-index: 90`），打开时由 `confirmDialog()` 写入 `.modal-backdrop` + `.modal[role=dialog][aria-modal=true]`（`.modal-ic`、`h3#modalTitle`、`p#modalText`、`.modal-actions` 两个按钮 `data-modal="cancel|ok"`）。支持 Esc 取消、Tab 在两个按钮间循环、点击遮罩取消、关闭后焦点回到触发按钮。当前只用于「退出 ShadowRelay」确认。

---

## 14. 关键 id 速查（仅列容易被 JS 依赖、改动时需同步 `app.js` 的）

| 区域 | id |
|---|---|
| 顶栏 | `topMetrics`、`topLatencyWrap`、`topLatency`、`topUpWrap`、`topUp`、`topDownWrap`、`topDown`、`topStatus`、`topStatusText`、`prefBtn` |
| 画布 | `main`、`bannerLayer` |
| 连接 | `connectSub`、`headPill`、`headSrvDot`、`headSrvHost`、`headVer`、`headNote`、`offlineState`、`offlineTitle`、`offlineMsg`、`offlineRetry`、`offlineHint`、`connectBody`、`modeSmart`、`modeGlobal`、`stage`、`connLine`、`connStateLabel`、`connTime`、`stageTitle`、`stageDesc`、`stageLatency`、`stageUp`、`stageDown`、`sparkLine`、`sparkArea`、`connectBtn`、`connectBtnIcon`、`connectBtnText`、`stageNote`、`flow`、`flowOk`、`flowOkText`、`lanes`、`laneServer`、`laneServerLabel`、`laneServerDest`、`laneDirect`、`laneDirectNum`、`ignoredRules`、`storeTitle`、`storeTag`、`storeTagText`、`storeLead`、`storeRulesVer`、`storePorts`、`storeCfgVer`、`storeFoot`、`captureTag`、`captureTagText`、`capNicSub`、`capNicState`、`capRouteSub`、`capRouteState`、`capDnsSub`、`capDnsState`、`recentUpdates`、`recentFoot` |
| 规则 | `rulesHeadPill`、`rulesHeadPillSub`、`rulesHeadNote`、`rulesHeadNoteText`、`truthTag`、`rulesCount`、`rulesSearch`、`addRuleForm`、`addRuleInput`、`addRuleBtn`、`addRuleBtnText`、`rulesFlash`、`ruleList`、`rulesFootLeft`、`rulesTimeline` |
| 配置 | `cfgHeadNote`、`cfgHeadNoteText`、`cfgNode`（动态生成 `cfgOnline`、`cfgMetaTime`、`cfgMetaCfg`、`cfgMetaRules`） |
| 通道 | `chHeadPill`、`chHeadNote`、`chCountTag`、`channelRows`、`hsLog`、`sharedChips`、`apiVerRow` |
| 活动 | `actTabs`、`actSearch`、`actList`、`actFootLeft`、`todayTunnel`、`todayDirect`、`todayRatioBar`、`todayRatioText`、`syncConfig`、`syncRules`、`syncServer`、`syncLastHot` |
| 偏好 | `themeLight`、`themeDark`、`themeNote`、`themeNoteText`、`prefCurrentTheme`、`aboutSource`、`aboutTheme`、`aboutMode`、`aboutRules`、`quitBtn`、`quitBtnText` |
| 首次启用 | `setupTitle`、`setupDesc`、`chkAdmin`、`chkAdminText`、`chkServer`、`chkServerText`、`chkEngine`、`chkEngineText`、`bootstrapFile`、`bootstrapPickBtn`、`bootstrapFileName`、`bootstrapSubmitBtn`、`bootstrapSubmitText`、`bootstrapMsg`、`connectionForm`、`srvHostInput`、`srvPortInput`、`srvTokenInput`、`srvPinInput`、`connectionSubmitBtn`、`connectionSubmitText`、`connectionMsg`、`elevateBtn`、`elevateBtnText`、`setupRecheckBtn`、`setupRecheckText`、`elevateMsg`、`setupFactServer`、`setupSideNote` |
| 覆盖层 | `toastStack`、`modalRoot` |

**维护提醒**：`id` 在同一文档内必须唯一（`getElementById` 只返回第一个）。新增表单或动态节点时，先用类似 `grep -o 'id="[^"]*"' index.html | sort | uniq -d` 的命令确认没有重复。

---

## 15. 与审批稿 `design/shadowrelay-v2/index.html` 的差异

| 变更 | 原因 |
|---|---|
| 删除 `.win-sep`、`.win-controls` 与假窗口按钮 | 真实应用运行在 Edge app 窗口，窗口按钮由系统提供 |
| 顶栏右侧新增 `#topMetrics`（延迟 / 上行 / 下行） | 需求：顶部实时展示 `latencyMs`、`speedUpBps`、`speedDownBps` |
| 连接页新增 `#offlineState`、舞台 `.telemetry`（含延迟折线） | 错误态与实时遥测；原稿为静态示意 |
| 连接页的假数据全部换成 `id` 占位，由 `/api/status`、`/api/config` 填充 | 不再照搬 82 条、v12、hk-edge-01 等写死内容（主机、版本、条数均来自接口） |
| 分流规则页把输入框改为真实表单；规则行由 `/api/rules` 渲染 | 原稿是 `readonly` 的假输入与 8 行静态规则 |
| 节点配置页 `#cfgNode` 改为 JS 渲染；新增 `local.configPath` 行 | 配置只读来自 `/api/config`，并展示契约新增的 `local` 字段 |
| 通道页删除「新建应用通道」「管理 / 握手详情」假按钮；列表由 `/api/channels` 渲染 | 后端没有这些写接口，避免误导 |
| 活动页的静态 16 条事件改为 `/api/activity`；Tab 换成真实按钮并带计数 | 真实活动列表与过滤 |
| 偏好页删除密度 / 托盘 / 强调色 / 动效 / 自动连接等假开关；只保留浅色、暗色两个主题选项与说明卡 | 只有 `POST /api/preferences {theme}` 一个真实偏好 |
| 首次启用页从纯说明改为可操作表单（bootstrap 导入、手动连接字段、管理员授权、重新检测） | 需求：未配置 / 非管理员 / 引擎不可用时的引导流程 |
| 原 `setup` 页面不再作为 `?screen=setup` 的静态入口，而是由状态驱动的 `data-page="setup"` | URL 兼容参数见下节 |
| 新增 `#toastStack`、`#modalRoot` | 动作结果提示与退出确认弹层 |
| 图标精灵移除未使用的 `i-rules`、`i-sliders`，新增 `i-bolt / i-up / i-down / i-alert / i-refresh / i-file / i-upload` | 只保留实际引用的图标 |

---

## 16. URL 参数与入口

| 参数 | 作用 |
|---|---|
| `?token=…` | 本机 HTTP 服务的访问令牌，`app.js` 将其放入所有 `/api` 请求的 `X-SR-Token` 头；缺失时（非 mock）显示「缺少访问令牌」错误态且不轮询 |
| `?mock=1` | 启用离线演示数据（不发起任何真实 `fetch`）。**离线预览 / 截图用**：`index.html?mock=1` |
| `?mockState=…` | mock 初始状态：`connected-smart`（默认）、`connected-global` / `global`、`disconnected`、`connecting`、`error`、`setup-unconfigured`（或 `setup` / `unconfigured`）、`setup-admin`、`setup-engine`、`setup-all` |
| `?page=…` | 初始视图：`connect`、`rules`、`config`、`channels`、`activity`、`preferences`、`setup`（兼容旧稿的 `screen=connect-smart` 等写法） |
| `?theme=dark` | 首帧即应用暗色，避免闪烁；拿到 `/api/status.theme` 后以服务端为准（mock 下会作为 mock 的初始主题） |

---

## 17. 怎么扩展

1. **给已有页面加字段**：
   - 在 `index.html` 对应卡片里加元素并给唯一 `id`；
   - 在 `app.js` 的 `normalizeStatus()` / `normalizeConfig()` / `normalizeRules()` / `normalizeChannel()` 中把后端新字段纳入归一化对象（给出安全默认值）；
   - 在对应的 `renderXxx()` 里用 `setText(id, …)` 或 `innerHTML`（动态值必须 `esc()`）写入；需要每秒更新的放 `applyStatus()` 的分发分支，不需要的放数据加载完成后的渲染函数，避免无谓重建 DOM。
2. **加一个导航页**：
   - 增加 `<button class="nav-item" data-nav="newpage">` 与 `<section class="page page-newpage" data-page="newpage">`；
   - 在 `app.js` 的 `NAV_PAGES` / `PAGE_TITLES` 与 `onEnterPage()` 中登记，并写好加载函数和渲染函数；
   - 在 `app.css` 中为 `.page-newpage` 指定 `--page-min` 与布局。
3. **加一条顶栏指标**：复制一个 `.top-metric`（带 `title` 与 `id`），在 `renderTopbar()` 中更新文本并切换 `.is-off` / `.is-global`。
4. **加新的写接口**：在 `app.js` 的交互动作区新增 `handleXxx()`，模式与现有动作一致——加 `state.busy` 互斥锁、`request()` 调用、成功/失败 toast、`pollNow()`、必要时 `invalidateData()`；在 `mockHandle()` 里实现同名 mock 分支，保证 `?mock=1` 自测可覆盖。
5. **加新的 mock 场景**：在 `initMock()` 的 `variant` 分支里设置初始 `admin / engineAvailable / serverConfigured / state / mode / server` 等字段，并可用 `?mockState=xxx` 直接截图验收。
