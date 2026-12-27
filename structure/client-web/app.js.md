# web/app.js —— Relay Air 生产版前端逻辑说明

> 文件位置：`shadowrelay-client/src/main/resources/org/shadowrelay/client/web/app.js`
> 运行环境：Edge（Chromium）app 窗口，纯原生 ES2017 语法，无任何第三方库、无打包步骤。
> 配套：`index.html`（DOM 与 id）、`app.css`（主题与状态类）。
> 整体是一个 IIFE：`(function () { "use strict"; … })()`，末尾根据 `document.readyState` 决定立即或等 `DOMContentLoaded` 后调用 `init()`。

---

## 1. 模块划分（源码中的注释分节）

| 节 | 内容 |
|---|---|
| 0 | 常量与运行环境：URL 参数、`MOCK`、`TOKEN`、`START_PAGE`、`MOCK_STATE`、`THEME_OVERRIDE` |
| 1 | 小工具与格式化：`esc / byId / all / setText`、`fmtRate / fmtLatency / fmtDuration / fmtVersion / fmtPorts / fmtMillis / fmtBytes / timeText`、状态归一化、事件归类 |
| 2 | 全局状态 `state` |
| 3 | API 客户端：`ApiError`、`request()` |
| 4 | 离线演示服务：`initMock / mockTick / mockHandle / mockRequest`（`?mock=1`） |
| 5 | 主题：`applyTheme()` |
| 6 | 状态归一化与轮询：`normalizeStatus / pollStatus / applyStatus / syncStaleData / ingestStatusEvents` 等 |
| 7 | 视图路由：`navigate / ensureRoute / onEnterPage / syncUrl` |
| 8 | 数据加载：`loadRules / loadConfig / loadChannels / loadActivity` 及四个 `normalize*` |
| 9–16 | 各区域渲染：顶栏/横幅/离线态、连接页、规则页、配置页、通道页、活动页、偏好页、首次启用页 |
| 17 | `toast()` 与 `confirmDialog()` |
| 18 | 交互动作：连接、模式、主题、规则增删、首次启用（bootstrap / 手动字段 / 管理员授权 / 重新检测）、退出 |
| 19 | 事件绑定与启动：`bindEvents()`、`init()` |

---

## 2. 运行环境与 URL 参数

```js
var API_BASE = "";          // 页面由本机 HTTP 服务同源托管，/api 请求直接走相对路径
var POLL_MS = 1000;         // /api/status 轮询间隔
var POLL_TIMEOUT = 4000;    // 单次 status 请求超时
var REQ_TIMEOUT = 15000;    // 普通请求（动作、数据加载）超时；退出为 8000
var KB = 1024, MB = 1048576, SPARK_MAX = 30;
```

| URL 参数 | 代码 | 说明 |
|---|---|---|
| `?token=…` | `TOKEN = params.get("token") \|\| ""` | 放进所有 `/api` 请求的 `X-SR-Token` 头；不写进日志、不在页面回显。缺失且非 mock 时进入「缺少访问令牌」错误态并**不轮询** |
| `?mock=1`（或 `mock=true`） | `MOCK` | 启用离线演示数据；`request()` 与 `mockRequest()` 分流，页面**不发起任何真实 `fetch`**。`TEST_QUERY` 正则额外保证第一次 `URLSearchParams` 构造异常时也能识别 |
| `?mockState=…`（别名 `state`） | `MOCK_STATE` | 仅 mock 使用：`connected-smart`（默认）、`connected-global`/`global`、`disconnected`/`idle`、`connecting`、`error`/`failed`、`setup`/`setup-unconfigured`/`unconfigured`、`setup-admin`、`setup-engine`、`setup-all` |
| `?page=…`（别名 `screen`） | `START_PAGE` | 初始视图：`connect / rules / config / channels / activity / preferences / setup`；旧稿的 `connect-smart`、`connect-global` 映射为 `connect`，`pref` 映射为 `preferences`，未知值回退 `connect` |
| `?theme=dark\|light` | `THEME_OVERRIDE` | 首帧主题（避免暗色闪白）；拿到 `/api/status.theme` 后以服务端为准；mock 下同时作为 mock 的初始主题，保证状态与界面一致 |

**启动顺序 `init()`**：

1. `applyTheme(state.theme)`（`THEME_OVERRIDE || "light"`）；
2. `bindEvents()`；
3. `MOCK ? mock = initMock() : (!state.token && (state.authError = new ApiError("缺少访问令牌…", 401), state.statusTried = true))`；
4. `navigate(START_PAGE, { initial: true })`（切 section、导航高亮、进入页面加载）；
5. `renderTopbar(state.status); renderBanners(); renderOfflineState();`
6. 若 `state.authError` 直接返回（不轮询）；否则 `startPolling()` 立即发起第一次 `GET /api/status`。

---

## 3. 全局状态 `state`

| 分组 | 字段 | 说明 |
|---|---|---|
| 环境 | `mock`、`token`、`page` | 当前模式、令牌、当前视图（`connect / setup / rules / config / channels / activity / preferences`） |
| 轮询 | `status`、`statusAt`、`statusError`、`authError`、`statusTried`、`polling`、`pollStopped`、`pollTimer` | `status` 是 **`normalizeStatus()` 之后的归一化对象**（不是原始 JSON）；`statusError` 是最近一次轮询的 `ApiError`，成功后清空；`authError` 一旦出现会停止轮询 |
| 首次启用 | `autoSetup` | 是否因首次启用条件不满足而自动进入 `setup`（用于完成后弹「首次启用检查已通过」） |
| 遥测 | `latencyHistory` | 最近 30 个延迟样本（ms），断线即清空 |
| 横幅 | `dismissedError` | 用户点 `×` 关闭过的 `status.error` 文案；错误变化或清除后重置 |
| 主题 | `theme`、`themePending`、`themeNotice`、`themeNoticeMsg` | `themePending` 非空时忽略轮询返回的旧主题；`themeNotice` 为 `""/"ok"/"err"` |
| 规则页 | `rules`、`rulesAt`、`rulesFailAt`、`rulesLoading`、`rulesError`、`rulesFilter`、`rulesPending`、`rulesPendingRemove`、`rulesFlash`、`rulesAdded` | 见 §7.3 |
| 配置页 | `config`、`configAt`、`configFailAt`、`configLoading`、`configError` | 最近一次 `/api/config` 归一化结果与加载状态 |
| 通道页 | `channels: { items, apiVersion, loaded, loading, error, at, failAt }` | |
| 事件 | `events`、`statusEvents`、`statusEventsSig`、`eventsFromApi`、`activityLoading`、`activityLoadingUi`、`activityError`、`lastActivityRequestAt`、`activityTab`、`activityQuery` | 见 §8 |
| 动作互斥 | `busy: { connect, mode, add, elevate, recheck, bootstrap, connection, quit }` | 每个写操作一个布尔锁，防止重复提交并驱动按钮禁用/文案 |
| 表单 | `setup: { bootstrapContent, bootstrapName }` | 读取后的 bootstrap 文件文本与文件名 |
| 缓存签名 | `_bannerSig`、`_recentSig`、`_timelineSig`、`_hsSig`、`_actSig`、`_chRowsSig` | 避免每秒重绘相同内容 |

> 设计原则：**原始接口数据只在 `normalize*` 里读一次**，其后所有渲染只读归一化对象，字段缺失都有安全默认值（数字默认 0、字符串默认 `""`、数组默认 `[]`），不会因后端少字段而抛错。

---

## 4. 工具与格式化规则

### 4.1 速率 `fmtRate(bps, live)`

契约：`speedUpBps` / `speedDownBps` 是**每秒字节数**。

```js
if (!live) return "—";                          // 未连接 / 连接中 / 断开中 / 异常：一律 —
var v = (Number.isFinite(Number(bps)) && Number(bps) > 0) ? Number(bps) : 0;
if (v < 1048576) return Math.min(1023, Math.round(v / 1024)) + " KB/s";
return (v / 1048576).toFixed(1) + " MB/s";
```

| 输入（B/s） | 显示 | 说明 |
|---|---|---|
| 断线 / 非 connected 状态 | `—` | 含 `null`、`0` 等任何值 |
| `0`（connected） | `0 KB/s` | 连接但暂无流量 |
| `512` | `1 KB/s` | 512 B/s 四舍五入为 1 KB/s |
| `524288`（512×1024） | `512 KB/s` | 小于 1 MB/s 用 KB/s，取整 |
| `1048575` | `1023 KB/s` | 上限钳制，避免出现「1024 KB/s」 |
| `1048576` | `1.0 MB/s` | 达到 1 MB/s 改用 MB/s，保留 1 位小数 |
| `19503513` | `18.6 MB/s` | 例如 18.6 MB/s |
| `≥ 1024 MB/s` | 仍为 MB/s（如 `2048.0 MB/s`） | 契约未要求 GB/s，保持一致 |

顶栏（`#topUp/#topDown`）与连接页遥测（`#stageUp/#stageDown`）都调用同一个函数。

### 4.2 延迟 `fmtLatency(ms, live)`

- `live=false` → `—`；`ms` 非数字、`<= 0` → `—`（把 0 视为「尚无样本」）；否则 `Math.round(ms) + " ms"`（如 `128 ms`）。

### 4.3 其他格式化

| 函数 | 规则 | 示例 |
|---|---|---|
| `fmtDuration(sec)` | 非负整数秒 → `HH:MM:SS`（小时可超过 99，不截断） | 2538 → `00:42:18` |
| `fmtClock(date)` | 本地时间 `HH:MM:SS` | `14:32:08` |
| `timeText(t)` | 已是 `H:MM(:SS)` 的原样（补零小时）；数字按秒（`<1e12`）或毫秒时间戳；其它可被 `Date` 解析的字符串转本地 `HH:MM:SS`；无法解析原样返回 | `"9:05"` → `"09:05"`；ISO → `14:32:08` |
| `fmtMode(mode, long)` | `global` → 全局模式 / 全局；否则 智能模式 / 智能 | `fmtMode("global") === "全局"` |
| `fmtVersion(v, "v")` | `null/""` → `—`；字符串已以 `v` 开头原样；否则加 `v` | `12` → `v12`，`"v12"` → `v12` |
| `fmtVersion(v, "cfg")` | 已以 `cfg-` 开头原样；否则加 `cfg-` | `47` → `cfg-47`，`"cfg-47"` → `cfg-47` |
| `fmtPorts(ports)` | 数组或字符串统一为数字数组，` / ` 连接；超过 8 个截断加 ` …`；空 → `—` | `[443, 80]` → `443 / 80` |
| `fmtMillis(ms)` | 非数字 → `—`；`>=1000` 且是整千 → `N 秒`；否则 `N 毫秒` | `300000` → `300 秒`，`1500` → `1500 毫秒` |
| `fmtBytes(n)` | `>=1MB` → `x.xx MB`（最多 2 位）；`>=1KB` → `x.x KB`（最多 1 位）；否则 `N B` | `65536` → `64 KB` |
| `fmtCount(n)` | 四舍五入 + 千分位（`en-US`） | `1284` → `1,284`，`1024` → `1,024` |
| `fmtNumOrDash(n)` | 非数字 → `—`，否则 `fmtCount` | |
| `esc(v)` | 转义 `& < > " '`，所有拼进 `innerHTML` 的动态文本都必须经过它（或改用 `textContent`） | |

### 4.4 归一化函数

- `normalizeMode(v)`：匹配 `global|全局` → `"global"`，其余 `"smart"`。
- `normalizeTheme(v)`：`"dark"`（忽略大小写）→ `"dark"`，其余 `"light"`。
- `normalizePage(p)`：见 §2 的 page 映射；依赖先初始化的 `NAV_PAGES`（`NAV_PAGES` 必须定义在 `START_PAGE` 计算之前）。
- `normalizeConnState(v)`：后端返回 `DISCONNECTED / CONNECTING / CONNECTED / ERROR`，一律转小写；额外容错 `up/on/online/running → connected`、`starting/reconnecting → connecting`、`stopping → disconnecting`、`failed/fault → error`、`down/off/offline/idle/stopped → disconnected`；未知非空值原样返回（按「未连接」渲染，但顶栏会显示 `状态：xxx` 便于排错）。**后端没有 `DISCONNECTING` 状态，但前端保留对它的兼容**。

---

## 5. API 客户端

### 5.1 `request(method, path, body, opts)` 的行为

1. `MOCK` 模式下直接返回 `mockRequest(...)`，不触碰网络。
2. 非 mock 且 `!state.token` → 立即 `reject(ApiError("缺少访问令牌（URL 需要携带 ?token=）", 401))`。
3. `fetch(API_BASE + path, { method, headers, cache: "no-store", signal })`，请求头：
   - `Accept: application/json`
   - `X-SR-Token: <URL ?token=>`
   - 仅当 `body !== undefined` 时再加 `Content-Type: application/json` 并 `JSON.stringify(body)`。
4. 超时：`AbortController` + `setTimeout`（`opts.timeout || 15000`）；`AbortError` → `ApiError("请求超时，请稍后重试", 0)`。
5. 解析：`res.text()` → 尝试 `JSON.parse`：
   - `!res.ok`（401/403/404/500…）：`message = body.message || body.error || "请求失败（HTTP N）"` → 抛 `ApiError(message, res.status, body)`；
   - 2xx 但响应体非空且不是 JSON：抛 `ApiError("服务返回了无法识别的响应（不是 JSON）", res.status)`；
   - 2xx 且为空体：返回 `{}`；
   - 2xx 且 `body.ok === false`：**按业务失败处理**，抛 `ApiError(body.message || body.error || "操作失败", res.status, body)`；
   - 否则返回解析后的 JSON。
6. 网络层异常（TypeError 等）：`ApiError("无法连接本机服务，请确认 ShadowRelay 正在运行", 0)`。

`ApiError` 结构：`{ name: "ApiError", message, status, payload }`，`status === 0` 表示网络 / 超时，`401/403` 表示令牌问题，其余为 HTTP 状态码（业务失败通常是 200）。

### 5.2 使用到的接口一览（与后端契约一致）

| 方法 | 路径 | 请求体 | 期望响应 | 调用点 |
|---|---|---|---|---|
| GET | `/api/status` | — | 状态对象（字段见 §6.1）；轮询专用 | `pollStatus()` 每 1 秒 |
| GET | `/api/rules` | — | `{version, domains, ports, count, source?}` | `loadRules()` |
| POST | `/api/rules/add` | `{domain}` | `{ok, message, data:{version,domains,ports,count}}`（兼容 `rules` 字段；缺 data 时回退重新 GET） | `submitAddRule()` |
| POST | `/api/rules/remove` | `{domain}` | 同上 | `removeRule()` |
| GET | `/api/config` | — | `{server:{host,port,tlsPinMasked,online?}, config:{defaultMode,ports,maxConnections,idleMs,connectMs,frameBytes,rulesVersion,configVersion}, local:{configPath?,storesRules?}}` | `loadConfig()` |
| GET | `/api/channels` | — | `{apiVersion?, channels:[{id,name,kind,mode,status,detail}]}` | `loadChannels()` |
| GET | `/api/activity` | — | `{events:[{time,type,text}]}`（也兼容直接返回数组） | `loadActivity()` |
| POST | `/api/connect` | `{mode}` | `{ok, message}` | `handleConnectClick()` 连接时 |
| POST | `/api/disconnect` | `{}` | `{ok, message}` | `handleConnectClick()` 断开时 |
| POST | `/api/mode` | `{mode}` | `{ok, message, mode?}` | `switchMode()` |
| POST | `/api/preferences` | `{theme}` | `{ok, message, theme?}` | `chooseTheme()` |
| POST | `/api/bootstrap` | `{content}`（文件原文） | `{ok, message, server?:{host,port}}` | `handleBootstrapSubmit()` |
| POST | `/api/connection` | `{host, port, tlsCertSha256, token}` | `{ok, message}` | `handleConnectionSubmit()` |
| POST | `/api/elevate` | `{}` | `{ok, message}` | `handleElevate()` |
| POST | `/api/quit` | `{}` | `{ok, message}` | `handleQuit()`（确认弹层后） |

说明：

- 无参数的 POST 统一发送空对象 `{}`（带 `Content-Type: application/json`），便于后端统一按 JSON 解析；`/api/disconnect`、`/api/elevate`、`/api/quit` 属于此类。
- 对 `/api/rules/add|remove`，响应里的规则快照从 `resp.data` 读取；如果后端只返回消息，则回退用本地增量更新并触发一次 `GET /api/rules` 校验。
- 对 `/api/mode`、`/api/preferences`，响应里的 `mode` / `theme` 可选——缺省时以前端请求值为准，下一次轮询会以 `/api/status` 最终校正。
- `GET /api/status` 正常直接返回状态对象；`unwrapStatus()` 额外容忍 `{status:{...}}` 包装（若顶层没有 `state` 字段且存在 `status` 对象）。

### 5.3 数据加载器

| 函数 | 触发时机 | 缓存 / 退避 | 写入与渲染 |
|---|---|---|---|
| `loadRules({force, silent})` | 进入规则页、规则页版本变化、手动重试、规则增删后 | 有数据时 8 秒内不重复请求；失败后 4 秒内不重试；`authError` 时直接返回；`rulesLoading` 期间并发调用合并 | `state.rules = normalizeRules(data)`；完成后若在规则页调用 `renderRulesList / renderRulesHead / renderAddRuleBusy`，并 `renderConnectStore()` 刷新端口 |
| `loadConfig({force, silent})` | 进入配置页、进入连接页（静默，用于端口摘要）、配置版本变化、手动重试 | 8 秒 / 失败 4 秒 | 完成后在配置页 `renderConfig()`，并 `renderConnectStore()` |
| `loadChannels({force, silent})` | 进入通道页、状态/模式/服务器变化、手动重试 | 8 秒 / 失败 4 秒 | 写入 `state.channels`，完成后在通道页 `renderChannels()` |
| `loadActivity({force, silent})` | 进入活动/规则/通道/连接页（静默）、`status.activity` 签名变化、规则增删后、手动重试 | 已成功读过 `/api/activity` 后 4 秒内不重复（`force` 除外）；未成功过时 1.5 秒内不重复 | 成功：`state.events = normalizeEvents(events)`、`eventsFromApi = true`、清 `activityError`；失败：保留已有事件，若从未成功则回退 `statusEvents`；最后 `eventsChanged()` |

- 规则 / 配置列表页“进入即渲染缓存 → 再后台静默刷新”，切换页面无空白等待；加载中且无缓存时展示骨架屏或 `.state-block`（加载中）。
- 请求失败只写入对应的 `error` 字段并展示错误块（带重试按钮），不会清空已有的旧数据；旧数据存在时会附带 `.stale-note` 提示（规则列表、配置节点卡）。
- 所有 `normalize*` 对数组元素做类型过滤（如 `domains` 只保留非空字符串），保证渲染层拿到的都是干净数据。

---

## 6. 状态轮询与状态机

### 6.1 `normalizeStatus(raw)` 输出

| 字段 | 来源 | 归一化 |
|---|---|---|
| `state` | `raw.state` | `normalizeConnState` → 小写；`connected = state === "connected"` |
| `error` | `raw.error` | `trim()` 字符串，缺省 `""` |
| `admin`、`engineAvailable`、`serverConfigured` | 同名布尔 | 严格 `=== true` |
| `mode`、`defaultMode` | `raw.mode` / `raw.defaultMode` | `normalizeMode`，互相兜底 |
| `latencyMs` | 同名 | 数字或 `NaN` |
| `speedUpBps`、`speedDownBps` | 同名 | 数字，缺省 0 |
| `activeConnections`、`tunneledConnections`、`directConnections` | 同名 | 数字，缺省 0 |
| `connectedSeconds` | 同名 | 非负数字 |
| `rulesVersion`、`configVersion`、`rulesCount` | 同名 | 原始值（版本号展示时格式化） |
| `theme` | 同名 | `light` / `dark` |
| `server` | `{host, port, online}` | 字符串 / 数字 / 严格布尔 |
| `activity` | `raw.activity` | 原始数组；用于事件缓存（见 §8） |

### 6.2 轮询实现

```text
startPolling()  → authError=null, pollStopped=false, polling=false, 清旧定时器, pollStatus()
pollStatus()（polling/pollStopped 时直接 return）
  ├─ 成功：statusTried=true, statusError=null, authError=null → applyStatus(unwrapStatus(data))
  ├─ 失败：
  │    ├─ err.status ∈ {401,403} → authError=err, statusError=err, stopPolling()（不再每秒打 401）
  │    └─ 其它（网络/超时/5xx）→ statusError=err → afterStatusFailure()（保留旧 status）
  └─ then：polling=false；若未停止且无 authError → scheduleNextPoll(1000)
```

- **节拍**：每次请求结算后 `setTimeout(…, 1000)` 排下一次（不是 `setInterval`），慢请求不会叠加并发；`pollStatus` 有 `polling` 重入保护。
- **不因隐藏/非激活暂停**：没有在 `visibilitychange` 里停止或降频；只有 `pagehide` 与 `beforeunload` 调用 `stopPolling()`（清定时器、置 `pollStopped`）。`visibilitychange` 回调只在页面重新可见时调用 `pollNow()` 提前补一次（不改变原有调度逻辑）。浏览器后台节流可能让 timer 延后，但代码始终照常调度。
- **立即刷新 `pollNow()`**：写操作成功后、规则增删后、切换主题后、点击「重试连接」时清掉等待中的定时器立即拉取；若正有请求在飞则跳过（正在飞的那次会在 `then` 里排下一次）。
- **超时**：status 请求 4 秒超时，超时按网络错误处理，并照常排下一次轮询。
- `afterStatusFailure()`：保留旧 `status` 与旧遥测，更新顶栏（「服务断线」）、横幅（「连接中断，正在自动重试…」）、离线态，以及当前页的页头提示；不重建列表。
- 401 后「重试」：横幅 / 离线卡上的 `data-action="retry-poll"` 会调用 `startPolling()` 重新开始。

### 6.3 `applyStatus(raw)` 一次成功轮询的完整流程

1. `S = normalizeStatus(raw)`；保存 `prev = state.status`；写入 `state.status`、`statusAt`；清 `statusError`；若 `dismissedError` 与新的 `S.error` 不同则清空。
2. **主题**：`!themePending` 且 `S.theme !== state.theme` → `applyTheme(S.theme)`，在偏好页时重绘选项。
3. `pushLatencySample(S)`：connected 且 `latencyMs > 0` → 推入 `latencyHistory`（上限 30）；非 connected → 清空。
4. `ingestStatusEvents(S)`：更新事件缓存（§8）。
5. `ensureRoute()`：处理连接页 ↔ 首次启用页切换（§6.5）。
6. `renderTopbar(S)`、`renderBanners()`、`renderOfflineState()`。
7. 按 `state.page` 更新当前页的状态驱动区域：
   - `connect` → `renderConnect(S)`（整页增量更新，含遥测、按钮、车道、三卡、最近热更新）
   - `setup` → `renderSetup(S)`
   - `rules` → `renderRulesHead()`（列表由数据加载/动作驱动，不逐秒重建）
   - `config` → `renderConfigHead(); updateConfigLive()`（仅刷 newNode 元信息与在线胶囊）
   - `channels` → `renderChannelsHead(); maybeReloadChannels(prev,S)`（连接/模式/服务器变化时静默重载列表）
   - `activity` → `renderActivitySide()`
   - `preferences` → `renderPreferences()`
8. `syncStaleData(prev, S)`：`rulesVersion/rulesCount` 变化 → `rulesAt=0`，在规则页且无进行中的增删时 `loadRules({force:true,silent:true})`；`configVersion` 变化 → `configAt=0`，在配置页时 `loadConfig({force:true,silent:true})`；`state/mode/server.host/server.online` 变化 → `channels.at=0`，在通道页时 `loadChannels({force:true,silent:true})`；在连接页时刷新端口摘要。

### 6.4 连接状态机与界面映射

后端实际只会返回 4 个 state（`CONNECTED / CONNECTING / DISCONNECTED / ERROR`）；前端容错 `DISCONNECTING` 及若干别名。

| 状态 | 顶栏胶囊 | 舞台标题（智能 / 全局） | `conn-line` | 主按钮 | 接管链路 | 遥测 |
|---|---|---|---|---|---|---|
| `connected` | 已连接 · 智能（绿）/ 已连接 · 全局（暖） | 智能分流中 / 全局接管中 | 已连接 + 计时（绿色；全局暖色） | 断开 VPN（`.btn.dark`，可点） | 全部正常 / 全局接管（暖） | 实时值 |
| `connecting` | 正在连接…（`.busy`） | 正在建立连接… | 正在连接（`.is-busy`，点呼吸） | 正在连接…（禁用） | 正在接管（三行 busy） | — |
| `disconnecting`（兼容） | 正在断开…（`.busy`） | 正在断开… | 正在断开（`.is-busy`） | 正在断开…（禁用） | 正在释放（三行 busy） | — |
| `disconnected` | 未连接（`.off`） | 智能模式待命 / 全局模式待命 | 未连接（`.is-off`，隐藏计时） | 连接 VPN（`.btn.blue`，可点） | 未接管（三行 待启用） | — |
| `error` | 连接异常（`.err`） | 连接异常 | 连接异常（`.is-err`） | 连接 VPN（可重试） | 接管异常（三行 异常/红） | — |
| 未知值 | 状态：xxx（`.off`） | 待命标题 | 未连接 | 连接 VPN | 未接管 | — |
| 尚无状态 | 连接服务中… / 服务不可用 | 正在读取状态… | 未连接 | 禁用 | — | — |

- 顶栏状态优先级：`authError`（令牌无效/缺少令牌）＞ 无 `status`（连接服务中/服务不可用）＞ `needsSetup` 文案（需要管理员 / 待配置服务器 / 引擎不可用 / 待完成首次启用）＞ 连接状态 ＞ `statusError`（服务断线）覆盖为红。
- 按钮点击（`handleConnectClick`）：`connected` → `POST /api/disconnect {}`；`disconnected / error` → `POST /api/connect {mode}`；`connecting / disconnecting` 忽略。`busy.connect` 期间按钮显示「正在断开…/正在连接…」并禁用。请求结算后 `invalidateData(); pollNow()`，界面状态以轮询结果为准（前端不做乐观状态切换）。
- 模式点击（`switchMode(mode)`）：与当前 `mode` 相同则忽略；`needsSetup` 时跳转首次启用页；`connecting/disconnecting` 时提示稍后；`busy.mode` 时忽略。`POST /api/mode {mode}` 成功后 toast 并 `invalidateData(); pollNow()`；失败 toast 错误，下一次轮询保持原模式。
- 模式卡禁用条件：无 status、`busy.mode || busy.connect`、`connecting / disconnecting`。

### 6.5 首次启用状态机

- `needsSetup(S) = !!S && (!S.admin || !S.serverConfigured || !S.engineAvailable)`；`setupIssues(S)` 返回未通过项数组 `admin / server / engine`。
- `navigate()` 的解析规则：
  - 目标是 `connect` 且 `needsSetup` → 实际进入 `setup`（`state.autoSetup = true`）；
  - 目标是 `setup` 但已有 status 且三项都满足 → 实际进入 `connect`；
  - 顶部导航始终高亮「连接」（`navKey = target === "setup" ? "connect" : target`）。
- `ensureRoute()`（每次成功轮询后）：
  - `needsSetup` 且当前在连接页 → 自动 `navigate("setup")`；
  - 当前在 `setup` 且已不满足 `needsSetup` → `navigate("connect")`；若此前是自动进入的（`autoSetup`）额外 toast「首次启用检查已通过，已进入连接页。」。
- 其它页面不会被强制跳走；用户从其它页面点「连接」时才按最新状态落到 `connect` 或 `setup`。
- `renderSetup(S)` 只增量更新检查项、标题描述、侧栏事实与按钮状态；**不会重建表单**，所以轮询不会清掉用户正在填写的 host/port/token 或已选的 bootstrap 文件。

### 6.6 主题状态机

```text
chooseTheme(next):
  忽略条件：themePending 非空 或 next === state.theme
  prev = state.theme；themePending = next；themeNotice = ""；applyTheme(next)；renderPreferences()
  POST /api/preferences {theme: next}
    ├─ 成功：themePending = null；saved = normalizeTheme(resp.theme || next)；applyTheme(saved)；
    │        themeNotice = "ok"；toast；renderPreferences()；pollNow()
    └─ 失败：themePending = null；themeNotice = "err"；themeNoticeMsg = err.message；applyTheme(prev)；toast 失败；renderPreferences()
```

- 提交期间 `applyStatus` 不覆盖主题（避免旧值闪回）；提交成功后的下一次轮询会返回新主题，与本地一致。
- 其它窗口/服务端主动改主题：轮询发现 `S.theme !== state.theme` 时直接应用；偏好页同时重绘选中态与说明。

### 6.7 规则页状态机

| 动作 | 锁 | 校验（客户端） | 请求 | 成功 | 失败 |
|---|---|---|---|---|---|
| 添加 | `rulesPending="add"` + `busy.add`（两者同时用于禁用输入与全部移除按钮） | 非空；不含空白与 `: / \`（纯域名） | `POST /api/rules/add {domain}`（已 `trim().toLowerCase()`） | 用 `resp.data` 归一化更新 `state.rules`；`rulesAdded[added]=true`；清空输入；绿色 `rulesFlash`（标题「X 已保存到服务器」，明细 = 服务器 message + 服务器版本 + 当前时间）；toast；`invalidateData()`；`loadActivity(force,silent)`；`pollNow()`；无 data 时 `loadRules(force,silent)` | 红色 `rulesFlash`（标题「添加失败 · 服务器规则未改变」+ 错误信息 + 保留输入提示）；toast；**输入内容保留、列表与计数不变** |
| 移除 | `rulesPendingRemove[domain]=true`（该行禁用并显示「移除中…」；添加按钮同时禁用） | 无（直接提交） | `POST /api/rules/remove {domain}` | 用 `resp.data` 更新规则；删除 `rulesAdded[domain]`；绿色 flash（「已从服务器移除 X」）；toast；刷新活动与状态 | 红色 flash（「移除 X 失败 · 规则仍在服务器」+ 错误信息）；toast；列表不动 |

- `rulesFlash` 会一直保留到下一次操作（或刷新页面），不会自动消失，便于阅读服务器返回。
- `invalidateData()` 清空规则/配置/通道/活动的缓存时间与失败退避时间；`pollNow()` 让顶栏、配置摘要、`rulesVersion` 在 1 秒内更新。
- 删除/添加完成后 `renderRulesHead()` 同步头部 pill（如 `v13`）。
- 搜索（`state.rulesFilter`）只影响列表的 `shown` 与脚注，不触发请求；`rulesAdded` 只在本次会话内有效，用于「本次添加」标签。

---

## 7. 事件缓存与活动刷新

- `/api/status.activity` 是事件的快速通路：`ingestStatusEvents(S)` 每次把 `S.activity` 归一化进 `statusEvents`，并计算签名（`time|type|text` 逐条拼接）。
  - 若从未成功读取过 `/api/activity`（`eventsFromApi=false`）：直接把 `statusEvents` 作为 `events` 并 `eventsChanged()`；
  - 若已成功读取过，且 `status.activity` 签名变化：在距离上次请求 ≥ 900ms 且当前没有活动请求时，静默 `loadActivity({force:true, silent:true})` 拉取完整列表。
- `loadActivity()` 成功后设置 `eventsFromApi = true`；`eventsChanged()` 按当前页只刷新与事件有关的区域（连接页最近热更新、规则页时间线、通道页最近握手、活动列表、偏好页[仅重绘]），每个区域都有签名缓存，内容未变时直接返回。
- 事件归类 `classifyEvent(type, text)`：
  1. 先查 `EVENT_TYPE_ALIASES`（小写精确匹配）：`rule / rules / rule_add / rule_remove / rule_update / config / hot_update / hotupdate / hot / update → rule`；`route / routing / traffic / connect / disconnect / reconnect → route`；`handshake / session / channel / auth → handshake`；`system / engine / mode / error / warning / preference(s) / setup / elevate / bootstrap / connection → system`；
  2. 未知但非空的 `type`：按关键词（`rule|hot|config|规则|配置|热更新`、`route|traffic|路由`、`hand|session|channel|auth|握手|通道`）归类，否则 `system`；
  3. `type` 为空时按 `text` 关键词兜底（兼容旧数据）。
- 衍生概念：
  - 「热更新事件」`hotEvents()` = 归类为 `rule` 的事件（规则增删、配置下发、热更新广播）；
  - `hotDot(ev)`：文本/类型含 `config|配置|下发|同步|广播` 且不含增删动词 → 绿点，否则蓝点；`hotTag(ev)`：`config` → 配置，`rule`/`rule_*` → 规则，其余 → 热更新；
  - 活动页 Tab：`all / rule / route / handshake / system`，标签「全部 / 规则 / 路由 / 握手 / 系统」，每个 Tab 的 `em` 显示该分类条数（`renderActivityTabs()` 基于完整 `events` 计数，不受过滤影响）；
  - 活动页搜索：不区分大小写匹配 `text / type / cat`；
  - 今日路由：`tunneledConnections / directConnections` 来自 `/api/status`，连接中且总数 > 0 时计算百分比作为比例条宽度；未连接时数字归零并显示「连接建立后显示分流比例。」；已连接但无活动连接时显示「当前没有活动连接，分流比例暂不可用。」（注意：它是基于**当前活动连接**的统计，不是历史累计；卡片沿用设计稿的「今日路由」标题，文案中以“活动连接”说明口径）。

---

## 8. 视图路由

- 视图入口只有 `navigate(page, opts)`；`opts.initial` 只用于启动，避免重复滚动到顶部。
- 每一步：
  1. `normalizePage`，再按 `needsSetup` 解析 `connect ↔ setup`（见 §6.5）；
  2. `state.page = target`；所有 `.page` 按 `data-page` 切换 `.active`；
  3. 顶栏 `.topnav [data-nav]` 高亮并维护 `aria-current`；`#prefBtn` 同步 `.active` 与 `aria-pressed`；
  4. 非初始导航把 `#main.scrollTop = 0`；
  5. `syncUrl(target)`：用 `history.replaceState` 把 `page` 参数写回 URL（`connect/setup` 时删掉 `page`，并清掉旧的 `screen`），`file://` 等不允许的环境 `try/catch` 忽略；
  6. `onEnterPage(target)`：
     - `connect`：`renderConnect(status)`、`renderOfflineState()`、`loadConfig({silent:true})`、`loadActivity({silent:true})`
     - `setup`：`renderSetup(status)`
     - `rules`：`renderRules()`、`loadRules()`、`loadConfig({silent:true})`、`loadActivity({silent:true})`
     - `config`：`renderConfig()`、`loadConfig()`
     - `channels`：`renderChannels()`、`loadChannels()`、`loadActivity({silent:true})`
     - `activity`：`renderActivity()`、`loadActivity()`
     - `preferences`：`renderPreferences()`
  7. `renderBanners()`（横幅内容与当前页有关：令牌/断网横幅只在非连接页显示，连接页用整页错误态）。
- 所有带 `data-nav` 的元素（顶部导航、齿轮、卡片脚注里的「查看服务器规则 / 全部活动 / 管理规则」、偏好页快捷入口）都由同一点击委托处理。

---

## 9. 渲染函数清单（增量更新与签名缓存）

| 函数 | 写入区域 | 调用时机 | 备注 |
|---|---|---|---|
| `renderTopbar(S)` | 状态胶囊、三指标、`#topMetrics` 的 `is-global/is-off` | 每次轮询、失败后、启动 | 纯文本/类切换 |
| `renderBanners()` | `#bannerLayer` | 每次轮询、导航、失败、重试、关闭 | 以 `_bannerSig` 去重，避免动画重放 |
| `renderOfflineState()` | `#offlineState`、`#connectBody`、`#pageConnect .head-meta`、`#offlineHint` | 每次轮询、进入连接页、重试 | 令牌问题隐藏轮询提示；服务不可达显示轮询提示 |
| `renderConnect(S)` | 连接页全部动态元素 | 在连接页时的每次轮询、进入连接页、动作后 | 见下 |
| `renderRecentUpdates()` | `#recentUpdates` | `renderConnect` 内、事件变化 | `_recentSig` 去重 |
| `renderConnectStore()` | `#storePorts` | 规则/配置加载完成、版本/连接变化、`renderConnect` | 端口优先取 `/api/config`，否则 `/api/rules` |
| `setCaptureRow(prefix, …)` | `capNic/capRoute/capDns` 的 Sub 与 State | `renderConnect` | 三行接管链路 |
| `setRulesFlash / renderRulesFlash` | `#rulesFlash` | 规则动作、进入规则页 | 支持成功/失败两种结构 |
| `renderRulesHead()` | 规则页页头 pill/note、`#truthTag` | 在规则页时的每次轮询、数据加载后、动作后 | |
| `renderRulesList()` | `#rulesCount`、`#ruleList`、`#rulesFootLeft` | 数据变化、搜索、增删中、进入规则页 | 重建前记录 `scrollTop`，重建后恢复（防止轮询/动作把列表滚回顶部）；不触碰 `#addRuleInput` / `#rulesSearch` |
| `renderRulesTimeline()` | `#rulesTimeline` | 进入规则页、事件变化、规则页轮询 | `_timelineSig` 去重，保留滚动位置 |
| `renderAddRuleBusy()` | `#addRuleInput.disabled`、`#addRuleBtn`、`#addRuleBtnText` | 进入规则页、规则数据加载后、增删过程 | 添加中或任意移除中禁用添加按钮 |
| `renderConfigHead()` | `#cfgHeadNote` | 配置页每次轮询、加载状态变化 | |
| `renderConfigNode()` | `#cfgNode` 整块 | 配置加载开始/完成、进入配置页、重试 | 数据未变时不重建（不随每秒轮询重建） |
| `updateConfigLive()` | `#cfgOnline`、`#cfgMetaTime`、`#cfgMetaCfg`、`#cfgMetaRules`、页头 note | 配置页每次轮询 | 只改文本与类 |
| `renderChannels()/renderChannelsHead()/renderChannelRows()/renderSharedChips()/renderHandshakeLog()` | 通道页各区域 | 进入通道页、列表加载完成、事件变化、状态变化 | `channelRows` 用 `_chRowsSig`（含 loading/error/loaded）；握手日志用 `_hsSig` |
| `renderActivity()/renderActivityTabs()/renderActivityList()/renderActivitySide()` | 活动页各区域 | 进入活动页、事件变化、Tab/搜索、每次轮询（侧栏） | 列表签名包含 Tab、关键词、事件首尾、加载/错误状态；重建时保留滚动位置 |
| `renderPreferences()` | 主题选项、`#themeNote`、关于行、退出按钮 | 进入偏好页、主题变更/提交/回滚、每次轮询（在偏好页时） | 按钮在 `themePending` 时禁用 |
| `renderSetup(S)` | 检查项三块、`#setupTitle/#setupDesc`、`#setupFactServer`、`elevateBtn/setupRecheckBtn/bootstrapSubmitBtn/connectionSubmitBtn` 状态与文案 | 在首次启用页时的每次轮询、进入该页 | 不触碰任何输入框、文件选择、消息区；检查图标仅在状态变化时重写 |

`renderConnect(S)` 的写入顺序：页头（副标题/主机/版本/离线点/两行提示）→ 模式卡（`selected`、`select-dot.on`、`aria-pressed`、`disabled`）→ 舞台类（`warm-stage`/`warm`）→ 连接行（类与文案、计时）→ 标题与描述 → 遥测三项与迷你折线 → 主按钮（类、图标、文案、禁用）→ 旁注 → 接管状态 → 车道（智能/全局切换标签、目标、数字、隐藏项）→ 服务器摘要卡 → 接管链路卡 → 最近热更新卡。所有写入都是 `textContent` / `classList` / 小范围 `innerHTML`（数字与标签内联生成时经过 `esc`），不会重建输入框。

---

## 10. 交互动作

| 函数 | 触发 | 关键逻辑 | 成功后 | 失败后 |
|---|---|---|---|---|
| `handleConnectClick()` | `#connectBtn` | 见 §6.4；`busy.connect` 防重 | toast（服务器 message 或默认）、`invalidateData()`、`pollNow()` | toast「连接失败/断开失败：…」；`busy.connect=false`；立即轮询校正 |
| `switchMode(mode)` | 模式卡点击（委托 `[data-mode]`） | 见 §6.4 | toast、`invalidateData()`、`pollNow()` | toast「切换模式失败：…」 |
| `chooseTheme(theme)` | 主题选项点击（委托 `[data-theme-choice]`） | 见 §6.6 | — | — |
| `submitAddRule()` | `#addRuleForm` 的 `submit`（按钮或回车） | 客户端校验见 §6.7 | 见 §6.7 | 见 §6.7 |
| `removeRule(domain)` | 规则行移除按钮（委托 `[data-remove]`） | 见 §6.7 | 见 §6.7 | 见 §6.7 |
| `handleElevate()` | `#elevateBtn` | `busy.elevate`；`POST /api/elevate {}` | `#elevateMsg` 绿色成功条（服务器 message + 说明）；toast；`invalidateData(); pollNow()`，并在 1.5s、3.5s 后再各补一次 `pollNow()` 以覆盖服务重启后延迟 | `#elevateMsg` 红色失败条（错误信息 + 手动以管理员身份运行的建议）；toast |
| `handleBootstrapPick()` | `#bootstrapPickBtn` | 清空后再 `input.click()`，允许重复选择同一文件 | — | — |
| `handleBootstrapFileChange(ev)` | `#bootstrapFile` 的 `change` | 无文件 → 重置；`size > 1MB` → 报错且不读取；`readTextFile(file)`（`file.text()`，降级 `FileReader`）→ 保存 `bootstrapContent/Name`、显示「文件名 · 大小」、更新提示、启用/禁用「导入并应用」 | — | 提示「读取文件失败，请重试。」 |
| `handleBootstrapSubmit()` | `#bootstrapSubmitBtn` | `busy.bootstrap`；内容为空直接报错；`POST /api/bootstrap {content}` | `#bootstrapMsg` 绿色（服务器 message + 服务器 host:port）；toast；`invalidateData(); pollNow()`；若三项条件满足，下一次轮询自动离开 setup 页 | `#bootstrapMsg` 红色「导入失败：…」；toast |
| `handleConnectionSubmit(ev)` | `#connectionForm` 的 `submit` | 校验 host 非空且不含空白/`:`/`/`；port 为 1–65535 的纯数字；`busy.connection`；`POST /api/connection {host, port, tlsCertSha256, token}`（全部字段；`port` 为数字） | `#connectionMsg` 绿色（服务器 message）；toast；清空密码框；`invalidateData(); pollNow()` | `#connectionMsg` 红色「保存失败：…」；toast；字段保留（令牌除外） |
| `handleSetupRecheck()` | `#setupRecheckBtn` | `busy.recheck=true` → `pollNow()` → 700ms 后复位并重绘 | — | — |
| `handleQuit()` | `#quitBtn` | `confirmDialog({title:"退出 ShadowRelay？", …, danger:true, icon:"i-power"})`；取消/遮罩/Esc 均不发送请求；确认后 `busy.quit`，`POST /api/quit {}` | toast（服务器 message 或「已请求退出应用。」）；`busy.quit=false` | toast「退出失败：…」；`busy.quit=false` |
| `handleAction(act)` | 委托 `[data-action]` | `retry-poll`（startPolling + 重绘横幅/离线态；非 mock 且无 token 时忽略）、`retry-rules`、`retry-config`、`retry-channels`、`retry-activity`、`dismiss-error` | — | — |

---

## 11. 错误与降级矩阵

| 场景 | 判定 | 界面表现 | 恢复方式 |
|---|---|---|---|
| 非 mock 且 URL 无 `token` | `init()` 中 `state.authError = ApiError(…, 401)` | 顶栏「缺少令牌」；连接页整页错误「缺少访问令牌」（隐藏重试按钮与轮询提示、隐藏页头 meta）；其它页面顶部红色横幅；**不发起任何请求** | 从应用内带 `?token=` 重新打开，或加 `?mock=1` 预览 |
| 令牌失效（GET 或 POST 返回 401/403） | `request` 抛 `ApiError(status=401/403)`；轮询分支设置 `authError` 并 `stopPolling()` | 顶栏「令牌无效」；连接页整页错误「访问令牌无效或已过期」+ 重试按钮 + 提示轮询已暂停；其它页面红色横幅 + 重试 | 修正令牌重新打开；或点重试（若服务端恢复） |
| 服务不可达且从未拿到状态 | 轮询失败且 `status === null` | 顶栏「服务不可用」；连接页整页错误「无法连接 ShadowRelay 服务」+ 重试 + 「每 1 秒自动重试」提示；其它页面红色横幅 | 1 秒后自动重试／点重试；成功后自动消失 |
| 已有状态但最新轮询失败 | `statusError && status` | 保留旧状态与旧遥测；顶栏变红「服务断线」；全页面暖色横幅「连接中断…显示的是最后一次成功获取的状态」+ 立即重试；页头 note 显示「状态获取中断，正在重试」 | 下一次成功轮询自动清横幅并恢复 |
| 业务失败（HTTP 200 + `{ok:false}`） | `request` 抛 `ApiError(message)` | 按动作不同：toast 错误 / 规则红色 flash / setup 红色消息条 / 主题回滚并红色说明；**不会**把操作显示为成功 | 用户修改后重试 |
| `status.error` 非空 | `S.error && dismissedError !== S.error` | 红色横幅「ShadowRelay 报告错误：…」可点 `×` 关闭；连接页舞台进入「连接异常」并红化接管链路；顶栏「连接异常」 | 后端清空 error 或用户重新连接；错误文案变化会重新弹横幅 |
| 配置文件 / 规则 / 通道 / 活动加载失败 | 各自 `error` 字段 | 无缓存时显示错误块 + 重试按钮（`retry-xxx`）；有旧数据时保留旧数据 + `.stale-note`（规则/配置）；4 秒退避避免风暴 | 重试按钮或 4 秒后自动重试（仅进入页面 / 版本变化时触发） |
| 本地校验失败 | 见 §6.7、§10 | 红色 flash / 红色消息条，焦点回到问题字段；不发请求 | 用户修正 |
| 请求超时 | `AbortError` | `ApiError("请求超时，请稍后重试", 0)`；按对应失败路径展示 | 重试 |
| 页面隐藏 / 关闭 | `visibilitychange` 不暂停；`pagehide`/`beforeunload` 停止 | 关闭后不再有请求；重新可见立即补一次轮询 | — |

---

## 12. 离线演示服务（`?mock=1`）

- 不创建任何真实网络请求：`request()` 首行 `if (MOCK) return mockRequest(...)`；mock 的每个响应都有 18ms（status）或 110ms（其余）延迟，模拟真实异步。
- 响应结构与真实后端一致：GET 直接返回数据对象；POST 返回 `{ok, message, data? | mode | theme | server}`；错误通过抛出 `Error`（带 `status`）被 `mockRequest` 包装成 `ApiError`；`mockStatusView()` 故意返回**大写** `state`（`CONNECTED / CONNECTING / DISCONNECTED / ERROR`），用来验证归一化逻辑。
- 初始数据：
  - 服务器 `hk-edge-01.shadowrelay.example:8443`，`cfg-47`，`v12`，24 条域名（`MOCK_DOMAINS`），端口 `[443, 80]`，配置字段 `maxConnections 1024 / idleMs 300000 / connectMs 10000 / frameBytes 65536`；
  - 连接态默认 `CONNECTED + smart`：`latencyMs≈129`、`speedUpBps≈524288`（512 KB/s）、`speedDownBps≈19503513`（18.6 MB/s）、`active 36 / tunneled 28 / direct 8`、`connectedSeconds 2538`；全局态 `latency≈166`、`406 KB/s`、`22.4 MB/s`、`active 47 / tunneled 47 / direct 0`；
  - 16 条初始事件（`mockInitialEvents`：规则 4、路由 5、握手 3、系统 4 左右），时间按当前时间往前推，保证列表像「刚刚发生」。
- `mockTick(m)` 在每次 `GET /api/status`（以及 `/api/activity`）时执行：
  - 处理 `CONNECTING → CONNECTED`（约 900ms）与 `DISCONNECTING → DISCONNECTED`（约 500ms）过渡，并写入握手/断开事件；
  - 连接中：`connectedSeconds` 按真实经过的整秒推进；`latencyMs` 围绕基准做两条正弦叠加的小幅波动；上行/下行在基准的约 ±3.5% ~ ±4% 内平滑波动（始终落在示例区间：约 500–530 KB/s 与 18–19.3 MB/s；全局约 390–420 KB/s 与 21.5–23.3 MB/s），使折线图与数字都有变化。
- `mockHandle(method, path, body)` 覆盖全部端点：
  - `GET /api/status|rules|config|channels|activity`；
  - `POST /api/connect`：校验 admin / serverConfigured / engineAvailable，置 `CONNECTING` 并排定 900ms 后连接成功；
  - `POST /api/disconnect`：置 `DISCONNECTING`，500ms 后清空遥测与计数；
  - `POST /api/mode`：校验 `smart|global`、拒绝在连接过渡中切换；连接态切换时同步改写计数（全局 47/47/0，智能 36/28/8）并写事件；
  - `POST /api/preferences`：校验 `light|dark`，写事件；
  - `POST /api/bootstrap`：`JSON.parse`（失败报「不是有效的 JSON」）；从顶层或 `server`/`connection` 子对象提取 `host/port`（缺失报错）；写入 `server`、`serverConfigured=true`、`defaultMode`（若提供 smart/global）、`configVersion` 递增（`cfg-47 → cfg-48`）；
  - `POST /api/connection`：校验 host 与 port，写入 `server`、`serverConfigured=true`、`configVersion` 递增；
  - `POST /api/elevate`：非管理员 → 置 `admin=true` 并返回模拟 UAC 通过的消息；已是管理员 → 返回「当前已经是管理员身份」；
  - `POST /api/quit`：只返回消息，不真正关闭窗口；
  - 未知路径 → `ApiError("未知接口：…", 404)`。
- `mockState` 变体：`connected-global`（全局数据）、`disconnected`（清空遥测与计数并加断开事件）、`connecting`（60 秒内保持连接中）、`error`（`state=ERROR` + Wintun 错误文本 + 错误事件）、`setup-unconfigured`（`serverConfigured=false`、host 空、server 离线）、`setup-admin`（`admin=false`）、`setup-engine`（`engineAvailable=false`）、`setup-all`（三项全不满足）。
- mock 的通道视图随状态变化：主通道 `status` 在在线 / 空闲 / 等待握手中切换，`mode` 跟随当前模式；只有连接成功时才多出一条「示例应用 · 应用会话」的空闲通道；未配置服务器时列表为空。通道页渲染代码与真实接口完全相同。
- 主题：mock 的 `theme` 初始取 `?theme=`（无则 `light`），`POST /api/preferences` 会真正改动 mock 的 theme 并在后续 status 返回，因此换主题后切页、刷新（同 URL 参数下重新打开会回到 URL 指定的初始主题）表现与真实后端一致。

---

## 13. 事件绑定与卸载

- **点击委托**（`document.addEventListener("click")`）按以下顺序匹配 `closest`：
  1. `[data-nav]` → `navigate(...)`；
  2. `[data-mode]` → `switchMode(...)`；
  3. `[data-remove]` → `removeRule(...)`；
  4. `#actTabs [data-tab]` → 更新 `activityTab`、清 `_actSig`、`renderActivityList()`；
  5. `[data-theme-choice]` → `chooseTheme(...)`；
  6. `[data-action]` → `handleAction(...)`。
- **直接监听**：`#connectBtn`、`#addRuleForm`（submit）、`#rulesSearch`（input）、`#actSearch`（input）、`#bootstrapPickBtn`、`#bootstrapFile`（change）、`#bootstrapSubmitBtn`、`#connectionForm`（submit）、`#elevateBtn`、`#setupRecheckBtn`、`#quitBtn`。
- **窗口/文档监听**：`window.pagehide` 与 `window.beforeunload` → `stopPolling()`；`document.visibilitychange` → 仅当 `!document.hidden` 时 `pollNow()`。
- 弹层 `confirmDialog` 打开时临时在 `document` 捕获阶段监听 `keydown`（Esc / Tab），关闭时移除；点击处理一次性绑定并在触发后自行解绑。
- Toast 每条自带关闭按钮与自动消失定时器（成功/信息 3.5 秒，错误 6 秒，可传 `ms` 覆盖），超过 4 条自动丢弃最旧的。
- **不重入**：所有动作函数入口都检查各自的 `busy.*` 或 `rulesPending*`；轮询有 `polling` 标志；数据加载有 `*Loading` 标志。

---

## 14. 扩展指南

1. **新增状态字段**：在 `normalizeStatus` 中加读取与默认值 → 在 `renderTopbar` 或对应页面渲染函数里读取归一化字段 → 若字段变化需要触发数据刷新，在 `syncStaleData` 里加比较。不要在渲染函数里直接读 `state.status.raw`。
2. **新增页面**：`index.html` 加 `data-nav` 按钮与 `.page[data-page]` → `app.js` 的 `NAV_PAGES` 加名字、`normalizePage` 可识别（若需要别名）、`onEnterPage` 加进入逻辑、`applyStatus` 的页面分发加状态驱动渲染；`app.css` 加 `.page-xxx { --page-min: … }` 与布局。
3. **新增写接口**：仿照 `switchMode` / `removeRule` 写动作函数（锁 → `request` → 成功 toast/刷新 → 失败 toast/保留旧状态 → `finally` 复位锁并 `pollNow()`）；在 `mockHandle` 里加同名分支（保持外层结构与错误文案风格一致）；再在 `bindEvents` 或委托里接入。若是一次性写操作，成功后调用 `invalidateData()` 让缓存过期。
4. **调整轮询**：只改 `POLL_MS`（毫秒）即可；若需要更长轮询间隔或退避策略，改 `scheduleNextPoll` 的参数。**不要**在 `visibilitychange` 里停止轮询（需求明确要求隐藏/非激活时照常轮询）。
5. **让 mock 呈现新场景**：在 `initMock()` 增加 `MOCK_STATE` 分支，设置 `state / admin / engineAvailable / serverConfigured / mode / server / theme` 等初始字段；可用 `?mock=1&mockState=xxx&page=yyy&theme=dark` 直接截图。
6. **新增错误提示**：横幅类错误在 `renderBanners()` 里新增 item（带 `key/text/action/dismiss`）；表单内错误优先用现有的消息条 / flash 结构；不要用 `alert()` / `confirm()`（已统一为 `toast` / `confirmDialog`）。
7. **安全注意点**：任何拼进 `innerHTML` 的动态值都要 `esc()`；服务器返回的消息（`resp.message`、`err.message`）进入 `textContent`（toast、`.setup-msg`、`#elevateMsg` 等）或经 `esc()`；令牌只在请求头中使用，不写入 DOM、不打印到控制台。
8. **调试技巧**：mock 下所有状态都在闭包里，可在 DevTools 里观察 DOM 文本、`#toastStack`、`document.documentElement.dataset.theme`；非 mock 可用真实 `?token=` 打开并查看 Network 面板中每个 `/api` 请求的 `X-SR-Token` 头。

---

## 15. 自测记录（本次交付时执行）

1. **无头 Edge 静态截图与布局检查**（file:// + `?mock=1`）：覆盖连接（浅/暗、全局/全局暗、未连接、连接异常）、规则（浅/暗）、配置（浅/暗）、通道（浅/暗）、活动（浅/暗）、偏好（浅/暗）、首次启用（未配置 / 非管理员暗色 / 引擎不可用）、无令牌错误态，以及 1200×760 的 6 个页面。检查项：控制台异常、横向溢出元素、被 `overflow: hidden` 裁切的卡片、`#main` 滚动高度、顶栏右边界。最终结果：控制台 0 错误；1440×900 各页 `scrollHeight === clientHeight` 且无横向溢出；1200×760 连接 / 配置 / 首次启用经 `.main` 纵向滚动可用，其余页面完整显示。
2. **mock 交互流程**（无头 Edge + CDP 驱动真实 DOM 事件）：
   - 连接：断开 → 未连接且延迟/速率变 `—`、车道显示 `—`、按钮变「连接 VPN」；连接 → 「正在连接…」→ 已连接（KB/s 与 MB/s 同屏、计时重置、计数 28/8、接管正常）；切换全局 → 暖色舞台、「全部连接 47」、隐藏直连车道、显示「规则已忽略」、摘要卡与脚注切换；切回智能恢复。
   - 规则：搜索「pixiv」得到 2 条并显示「筛选 2 / 共 24 条」；空值、带 `http://` 的输入被客户端拒绝；添加 `Example.COM` 后计数 25、列表出现 `example.com`（小写规范化）、绿色 flash、时间线顶部出现新事件；重复添加 → 红色 flash、计数不变、输入保留；移除 → 计数回到 24、flash 成功、时间线更新；无匹配搜索显示空态。
   - 导航与主题：顶部导航逐页切换；配置页停留 2.3 秒期间 `已连接 00:42:22 → 00:42:24`（证明非连接页轮询持续）；活动页 Tab「路由」筛出 5 条且只含「路由」标签，搜索「pixiv」得 2 条；偏好切暗色 → `html[data-theme=dark]`、背景 `rgb(13, 21, 32)`、选中态/关于卡/提示更新；切回连接页主题保持暗色；退出弹层打开（按钮「取消」「退出应用」）、Esc 关闭、确认后出现 toast；切回浅色成功。
   - 首次启用：未配置态手动表单依次拦截空 host、非法 host、越界端口；合法提交 → 自动进入连接页（`cfg-48`、令牌框清空）→ 可正常连接；`setup-all` 下 bootstrap 文件先读入、非法 JSON 报错、合法 JSON 导入成功后检查项与服务器事实更新，elevate 后管理员项变绿，仅剩引擎不可用并停留在启用页；`setup-admin` 下 elevate 后自动进入连接页并出现两条提示。
   - 错误恢复：`error` 态显示红色横幅与接管异常；点 `×` 关闭横幅；点「连接 VPN」成功进入已连接并清除异常。
3. **非 mock 真实 HTTP 联调**（本地 Node 起“契约替身”服务：同源托管页面静态资源 + 完整实现 `/api/*`，校验请求头/体/方法/轮询节奏，无头 Edge 走真实 `fetch` 路径）：
   - 请求全部携带 `X-SR-Token: tok-ok`；`/api/status` 在 2.6 秒内被请求 3 次；连接页显示 `128 ms / 512 KB/s / 18.6 MB/s`、`v12 · 82 条`、`443 / 80`、`cfg-47`。
   - 请求记录：`POST /api/rules/add {"domain":"new-site.example"}`（Content-Type 为 application/json）；业务失败（HTTP 200 + `{ok:false}`）时红色 flash 且计数/列表不变；`POST /api/rules/remove {"domain":"rule-05.example"}` 后计数 82→81、时间线更新；`POST /api/mode {"mode":"global"}` 后进入全局 UI；`POST /api/preferences {"theme":"dark"}` 后 `data-theme=dark`；`POST /api/connect {"mode":"global"}`、`POST /api/disconnect {}`、`POST /api/quit {}`、`POST /api/elevate {}`、`POST /api/connection {host,port,tlsCertSha256,token}`、`POST /api/bootstrap {content}` 的路径与方法均符合契约。
   - 令牌无效（`?token=tok-bad`）：服务返回 401 后停止轮询（2.7 秒内 `/api/status` 仅 1 次），连接页显示「访问令牌无效或已过期」，页头 meta 隐藏，横幅不重复显示。
   - 全过程浏览器控制台 0 异常、0 错误日志。
4. **离线可复现命令**（PowerShell / bash 均可）：

```bash
# 预览（任意浏览器）
start "" "shadowrelay-client/src/main/resources/org/shadowrelay/client/web/index.html?mock=1"
# 暗色 / 其它页面 / 场景
#   index.html?mock=1&theme=dark
#   index.html?mock=1&page=rules
#   index.html?mock=1&page=config
#   index.html?mock=1&page=channels
#   index.html?mock=1&page=activity
#   index.html?mock=1&page=preferences
#   index.html?mock=1&mockState=setup-unconfigured
#   index.html?mock=1&mockState=setup-admin&theme=dark
```

---

## 16. 已知约定与假设

1. `/api/status` 的 `state` 按后端确认的大写字面量（`DISCONNECTED / CONNECTING / CONNECTED / ERROR`）实现并归一化为小写；额外容错别名与 `DISCONNECTING`（仅兼容，后端当前不会返回）。
2. 所有 POST 响应外层为 `{ok, message?, data?, error?}`；业务失败既可能是 HTTP 200 + `ok:false`，也可能是非 2xx，`request()` 两种都会抛出 `ApiError`；规则快照在 `resp.data` 中读取。
3. 连接 / 断开 / 切换模式后的最终状态以后端 `/api/status` 为准，前端不做本地状态跳跃；mock 用 900ms / 500ms 过渡模拟这一点。
4. `connectedSeconds` 由后端维护，前端只做 `HH:MM:SS` 展示（mock 在自身 tick 中推进）。
5. `latencyMs <= 0` 或非数字视为「未知」，显示 `—`；连接状态下速率为 0 或空显示 `0 KB/s`，断线一律 `—`。
6. 「今日路由」卡片按 `/api/status` 当前活动连接统计（`tunneledConnections` / `directConnections`），不是历史累计值；文案以“活动连接”说明口径。
7. 规则页的「本次添加」标签只代表当前页面会话内由本页成功添加的域名，刷新后全部显示为「服务器保存」；`rulesRule.source` 仅归一化保留，未单独展示（真源语义由横幅与文档说明）。
8. 通道的 `kind / mode / status` 枚举后端未在契约中穷举，前端对常见值做中文映射，未知值原样展示并保留 `title` 原文，避免误译。
9. 事件 `type` 的枚举后端未逐一定义，前端采用「别名表 + 关键词」归类到规则 / 路由 / 握手 / 系统四类；新增类型时在 `EVENT_TYPE_ALIASES` 补一行即可。
10. 真实后端就绪后，只需按表核对 `/api/*` 的路径与字段；页面无需任何构建或改动即可切换（去掉 `?mock=1`、带上 `?token=` 即走真实请求）。
