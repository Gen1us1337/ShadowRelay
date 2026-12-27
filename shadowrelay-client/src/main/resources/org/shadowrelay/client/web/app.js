/* =====================================================================
   ShadowRelay · Relay Air（生产版）前端脚本
   ---------------------------------------------------------------------
   纯原生 JS，无外部依赖。整体结构：
     0. 常量 / 运行环境（?token=、?mock=1、?page=、?theme=、?mockState=）
     1. 小工具与格式化（速率、延迟、时长、版本号、端口、字节、毫秒）
     2. 全局状态 state
     3. API 客户端 request()：统一带 X-SR-Token、统一错误模型 ApiError
     4. 离线演示服务 mock（?mock=1，独立模拟全部 /api 端点）
     5. 主题 applyTheme()
     6. 状态归一化 + 轮询（每 1 秒 GET /api/status，页面卸载才停止）
     7. 视图路由 navigate() / onEnterPage()
     8. 各页渲染函数（只更新变化的部分，输入框与滚动位置不被轮询破坏）
     9. 交互动作（连接、模式、规则增删、主题、首次启用、退出）
    10. 事件绑定与启动 init()
   ===================================================================== */
(function () {
  "use strict";

  /* ===================================================================
     0. 常量 / 运行环境
     =================================================================== */
  var API_BASE = "";                 // 页面由本机 HTTP 服务同源托管
  var POLL_MS = 1000;                // 状态轮询间隔（1 秒）
  var POLL_TIMEOUT = 4000;           // 单次 status 轮询超时
  var REQ_TIMEOUT = 15000;           // 普通请求超时
  var KB = 1024;
  var MB = 1048576;                  // 1 MB/s 的阈值（每秒字节数）
  var SPARK_MAX = 30;                // 延迟趋势保留最近 30 个样本
  var TEST_QUERY = /[?&]mock=1(?:&|$)/.test(String(window.location.search || ""));

  var NAV_PAGES = ["connect", "rules", "config", "channels", "activity", "preferences", "setup"];
  var params = new URLSearchParams(window.location.search);
  var MOCK = TEST_QUERY || params.get("mock") === "1" || params.get("mock") === "true";
  var TOKEN = params.get("token") || "";
  var START_PAGE = normalizePage(params.get("page") || params.get("screen") || "connect");
  var MOCK_STATE = String(params.get("mockState") || params.get("state") || "").trim().toLowerCase();
  var THEME_OVERRIDE = params.get("theme") === "dark" ? "dark" : (params.get("theme") === "light" ? "light" : "");

  /* ===================================================================
     1. 小工具与格式化
     =================================================================== */
  function byId(id) { return document.getElementById(id); }
  function all(sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); }
  function pad2(n) { return (n < 10 ? "0" : "") + n; }
  function esc(v) {
    return String(v == null ? "" : v).replace(/[&<>"']/g, function (ch) {
      return ch === "&" ? "&amp;" : ch === "<" ? "&lt;" : ch === ">" ? "&gt;" : ch === '"' ? "&quot;" : "&#39;";
    });
  }
  function setText(id, text) { var el = byId(id); if (el) el.textContent = text; }
  function toNum(v, fallback) {
    if (typeof v === "number") return Number.isFinite(v) ? v : fallback;
    if (v === null || v === undefined || v === "") return fallback;
    var n = Number(v);
    return Number.isFinite(n) ? n : fallback;
  }
  function normalizeMode(v) { return /global|全局/i.test(String(v == null ? "" : v)) ? "global" : "smart"; }
  function normalizeTheme(v) { return String(v == null ? "" : v).toLowerCase() === "dark" ? "dark" : "light"; }
  function normalizePage(p) {
    var s = String(p == null ? "" : p).trim().toLowerCase();
    if (s === "connect-smart" || s === "connect-global" || s === "connect") return "connect";
    if (s === "pref" || s === "preferences") return "preferences";
    return NAV_PAGES.indexOf(s) >= 0 ? s : "connect";
  }
  /** 连接状态归一化：后端返回大写字面量 DISCONNECTED / CONNECTING / CONNECTED / ERROR，这里统一成小写并容错别名 */
  function normalizeConnState(v) {
    var s = String(v == null ? "" : v).trim().toLowerCase();
    if (!s) return "disconnected";
    if (s === "connected" || s === "up" || s === "on" || s === "online" || s === "running") return "connected";
    if (s === "connecting" || s === "starting" || s === "reconnecting") return "connecting";
    if (s === "disconnecting" || s === "stopping") return "disconnecting";
    if (s === "error" || s === "failed" || s === "fault") return "error";
    if (s === "disconnected" || s === "down" || s === "off" || s === "offline" || s === "idle" || s === "stopped") return "disconnected";
    return s; // 未知取值：原样保留，按“未连接”处理但界面可看出真实值
  }
  function fmtMode(mode, long) {
    var g = normalizeMode(mode) === "global";
    if (long) return g ? "全局模式" : "智能模式";
    return g ? "全局" : "智能";
  }
  function fmtClock(d) { return pad2(d.getHours()) + ":" + pad2(d.getMinutes()) + ":" + pad2(d.getSeconds()); }
  function fmtDuration(totalSec) {
    var sec = Math.max(0, Math.floor(Number(totalSec) || 0));
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    return pad2(h) + ":" + pad2(m) + ":" + pad2(s);
  }
  function fmtCount(n) {
    var v = Number(n);
    return Number.isFinite(v) ? Math.round(v).toLocaleString("en-US") : "0";
  }
  function fmtNumOrDash(n) {
    var v = Number(n);
    return Number.isFinite(v) ? fmtCount(v) : "—";
  }
  /**
   * 速率格式化（契约：speedUpBps / speedDownBps 为每秒字节数）
   *   - 断线：—（由调用方传入 live=false）
   *   - < 1 MB/s（1048576 B/s）：KB/s，取整；0 → “0 KB/s”
   *   - >= 1 MB/s：MB/s，保留 1 位小数，如 “18.6 MB/s”
   */
  function fmtRate(bps, live) {
    if (!live) return "—";
    var n = Number(bps);
    var v = (Number.isFinite(n) && n > 0) ? n : 0;
    if (v < MB) return Math.min(1023, Math.round(v / KB)) + " KB/s";
    return (v / MB).toFixed(1) + " MB/s";
  }
  /** 延迟格式化为 “128 ms”；断线或未知（null / 0 / 非数字）显示 “—” */
  function fmtLatency(ms, live) {
    if (!live) return "—";
    var n = Number(ms);
    if (!Number.isFinite(n) || n <= 0) return "—";
    return Math.round(n) + " ms";
  }
  /** 版本号：rulesVersion 整数 → “v12”；configVersion 字符串 “cfg-47” 原样，整数 47 → “cfg-47” */
  function fmtVersion(v, prefix) {
    if (v === null || v === undefined || v === "") return "—";
    var s = String(v).trim();
    if (s === "") return "—";
    if (prefix === "v") return /^v/i.test(s) ? s : "v" + s;
    if (prefix === "cfg") return /^cfg-/i.test(s) ? s : "cfg-" + s;
    return s;
  }
  function normPorts(ports) {
    var out = [];
    if (Array.isArray(ports)) {
      ports.forEach(function (p) { var n = toNum(p, NaN); if (Number.isFinite(n) && n > 0) out.push(n); });
    } else if (typeof ports === "string") {
      ports.split(/[,\s/]+/).forEach(function (p) { var n = toNum(p, NaN); if (Number.isFinite(n) && n > 0) out.push(n); });
    }
    return out;
  }
  function fmtPorts(ports) {
    var arr = normPorts(ports);
    if (!arr.length) return "—";
    var shown = arr.slice(0, 8).join(" / ");
    return arr.length > 8 ? shown + " …" : shown;
  }
  /** 毫秒时长：整秒显示 “300 秒”，否则 “1500 毫秒” */
  function fmtMillis(ms) {
    var n = Number(ms);
    if (!Number.isFinite(n)) return "—";
    if (n >= 1000 && n % 1000 === 0) return (n / 1000) + " 秒";
    return n + " 毫秒";
  }
  function fmtBytes(n) {
    var v = Number(n);
    if (!Number.isFinite(v)) return "—";
    if (v >= MB) return (Math.round((v / MB) * 100) / 100) + " MB";
    if (v >= KB) return (Math.round((v / KB) * 10) / 10) + " KB";
    return Math.round(v) + " B";
  }
  /** 事件时间：已经是 HH:MM(:SS) 的原样显示；ISO 字符串或时间戳转换为本地 HH:MM:SS；无法解析的原样显示 */
  function timeText(t) {
    if (t === null || t === undefined || t === "") return "--:--";
    if (typeof t === "number") {
      var d0 = new Date(t < 1e12 ? t * 1000 : t);
      return isNaN(d0.getTime()) ? String(t) : fmtClock(d0);
    }
    var s = String(t).trim();
    if (/^\d{1,2}:\d{2}(:\d{2})?$/.test(s)) {
      var parts = s.split(":");
      return pad2(parseInt(parts[0], 10)) + ":" + parts[1] + (parts[2] ? ":" + parts[2] : "");
    }
    var d = new Date(s);
    if (!isNaN(d.getTime())) return fmtClock(d);
    return s;
  }
  function hashString(s) {
    var h = 5381;
    for (var i = 0; i < s.length; i++) h = ((h << 5) + h + s.charCodeAt(i)) >>> 0;
    return h;
  }

  /* 事件类型 → 分类（规则 / 路由 / 握手 / 系统）。event.type 由后端定义；未知类型按文本关键词兜底 */
  var EVENT_TYPE_ALIASES = {
    rule: "rule", rules: "rule", rule_add: "rule", rule_remove: "rule", rule_update: "rule", config: "rule",
    hot_update: "rule", hotupdate: "rule", hot: "rule", update: "rule",
    route: "route", routing: "route", traffic: "route", connect: "route", disconnect: "route", reconnect: "route",
    handshake: "handshake", session: "handshake", channel: "handshake", auth: "handshake",
    system: "system", engine: "system", mode: "system", error: "system", warning: "system",
    preference: "system", preferences: "system", setup: "system", elevate: "system", bootstrap: "system", connection: "system"
  };
  var CAT_LABELS = { rule: "规则", route: "路由", handshake: "握手", system: "系统" };
  function classifyEvent(type, text) {
    var t = String(type == null ? "" : type).trim().toLowerCase();
    if (t && EVENT_TYPE_ALIASES[t]) return EVENT_TYPE_ALIASES[t];
    if (t) {
      if (/rule|hot|config|规则|配置|热更新/.test(t)) return "rule";
      if (/route|traffic|路由/.test(t)) return "route";
      if (/hand|session|channel|auth|握手|通道/.test(t)) return "handshake";
      return "system";
    }
    var txt = String(text == null ? "" : text);
    if (/热更新|规则|配置|已保存到服务器|移除 |添加 /.test(txt)) return "rule";
    if (/路由|命中|直连|接管完成|路由接管|断开/.test(txt)) return "route";
    if (/握手|通道|认证/.test(txt)) return "handshake";
    return "system";
  }
  function normalizeEvent(raw) {
    var e = (raw && typeof raw === "object") ? raw : {};
    var text = e.text == null ? "" : String(e.text);
    var type = e.type == null ? "" : String(e.type);
    return { time: e.time, timeText: timeText(e.time), type: type, text: text, cat: classifyEvent(type, text) };
  }
  function normalizeEvents(list) {
    return (Array.isArray(list) ? list : []).map(normalizeEvent);
  }

  /* ===================================================================
     2. 全局状态
     =================================================================== */
  var state = {
    mock: MOCK,
    token: TOKEN,
    page: START_PAGE,
    /* 轮询与状态 */
    status: null,              // 归一化后的 /api/status（见 normalizeStatus）
    statusAt: 0,
    statusError: null,         // 最近一次轮询错误（ApiError）
    authError: null,           // 401/403 或缺少 token
    statusTried: false,        // 是否至少完成过一次轮询
    polling: false,
    pollStopped: false,
    pollTimer: null,
    autoSetup: false,          // 是否由连接页自动进入首次启用页（用于完成后的提示）
    latencyHistory: [],        // 最近 30 个延迟样本（ms）
    dismissedError: "",        // 已被用户关闭的 status.error 文案
    /* 主题 */
    theme: THEME_OVERRIDE || "light",
    themePending: null,        // 正在提交的主题（等待 POST /api/preferences）
    themeNotice: "",           // "" | "ok" | "err"
    themeNoticeMsg: "",
    /* 规则页 */
    rules: null,               // {version, domains, ports, count, source}
    rulesAt: 0, rulesFailAt: 0, rulesLoading: false, rulesError: null,
    rulesFilter: "",
    rulesPending: null,        // null | "add"
    rulesPendingRemove: {},    // domain -> true
    rulesFlash: null,          // {kind:"ok"|"error", title, detail}
    rulesAdded: {},            // 本次会话新添加的域名（仅用于“本次添加”标记）
    /* 节点配置页 */
    config: null, configAt: 0, configFailAt: 0, configLoading: false, configError: null,
    /* 通道页 */
    channels: { items: [], apiVersion: "", loaded: false, loading: false, error: null, at: 0, failAt: 0 },
    /* 活动 / 事件 */
    events: [],                // 当前展示的事件（优先来自 /api/activity）
    statusEvents: [],          // 最近一次 /api/status.activity 归一化结果
    statusEventsSig: "",
    eventsFromApi: false,      // 是否已成功读取过 /api/activity
    activityLoading: false, activityLoadingUi: false, activityError: null,
    lastActivityRequestAt: 0,
    activityTab: "all",
    activityQuery: "",
    /* 动作互斥锁 */
    busy: { connect: false, mode: false, add: false, elevate: false, recheck: false, bootstrap: false, connection: false, quit: false },
    /* 首次启用表单 */
    setup: { bootstrapContent: "", bootstrapName: "" },
    /* 各渲染块的签名缓存（避免每秒重建 DOM） */
    _bannerSig: "", _recentSig: "", _timelineSig: "", _hsSig: "", _actSig: "", _chRowsSig: ""
  };

  /* ===================================================================
     3. API 客户端
     =================================================================== */
  function ApiError(message, status, payload) {
    this.name = "ApiError";
    this.message = message || "请求失败";
    this.status = status || 0;
    this.payload = payload || null;
  }
  ApiError.prototype = Object.create(Error.prototype);
  ApiError.prototype.constructor = ApiError;

  /**
   * 统一请求入口：所有 /api 请求都带 X-SR-Token 头（token 取自页面 URL ?token=）。
   * 返回解析后的 JSON；失败一律抛 ApiError：
   *   - 网络错误 / 超时：status = 0
   *   - HTTP 非 2xx：status = HTTP 状态码，message 取响应体 message / error
   *   - HTTP 200 但 {ok:false}：按业务失败处理，message 取 message / error
   * 约定：GET 直接返回数据对象；POST 返回 {ok, message?, data?, error?, ...}。
   */
  function request(method, path, body, opts) {
    opts = opts || {};
    if (MOCK) return mockRequest(method, path, body);
    if (!state.token) return Promise.reject(new ApiError("缺少访问令牌（URL 需要携带 ?token=）", 401));
    var ctrl = typeof AbortController === "function" ? new AbortController() : null;
    var timeout = opts.timeout || REQ_TIMEOUT;
    var timer = setTimeout(function () { if (ctrl) ctrl.abort(); }, timeout);
    var headers = { "Accept": "application/json", "X-SR-Token": state.token };
    var init = { method: method, headers: headers, cache: "no-store" };
    if (ctrl) init.signal = ctrl.signal;
    if (body !== undefined) { headers["Content-Type"] = "application/json"; init.body = JSON.stringify(body); }
    return fetch(API_BASE + path, init).then(function (res) {
      clearTimeout(timer);
      return res.text().then(function (raw) {
        var data = null, unparsable = false;
        if (raw) {
          try { data = JSON.parse(raw); } catch (e) { data = null; unparsable = raw.trim() !== ""; }
        }
        if (!res.ok) {
          var msg = (data && (data.message || data.error)) || ("请求失败（HTTP " + res.status + "）");
          throw new ApiError(msg, res.status, data);
        }
        if (data === null) {
          if (unparsable) throw new ApiError("服务返回了无法识别的响应（不是 JSON）", res.status);
          return {};
        }
        if (data && data.ok === false) throw new ApiError(data.message || data.error || "操作失败", res.status, data);
        return data;
      });
    }, function (err) {
      clearTimeout(timer);
      if (err instanceof ApiError) throw err;
      if (err && err.name === "AbortError") throw new ApiError("请求超时，请稍后重试", 0);
      throw new ApiError("无法连接本机服务，请确认 ShadowRelay 正在运行", 0);
    });
  }

  /* ===================================================================
     4. 离线演示服务（?mock=1）
     与真实后端使用同一套路径 / 外层结构；state 故意返回大写以验证归一化逻辑。
     =================================================================== */
  var MOCK_DOMAINS = [
    "pixiv.net", "pximg.net", "pixiv.org", "nicovideo.jp", "youtube.com", "googlevideo.com",
    "ytimg.com", "google.com", "gstatic.com", "x.com", "twimg.com", "discord.com",
    "discordapp.net", "reddit.com", "github.com", "githubusercontent.com", "telegram.org",
    "t.me", "wikipedia.org", "openai.com", "spotify.com", "soundcloud.com", "steamcommunity.com", "bilibili.com"
  ];
  var mock = null;

  function mockInitialEvents(now) {
    function ago(sec) { return fmtClock(new Date(now - sec * 1000)); }
    return [
      { time: ago(8), type: "rule", text: "添加 pixiv.net · 已保存到服务器并热更新给已连接通道" },
      { time: ago(21), type: "route", text: "命中 api.pixiv.net:443 → 规则 pixiv.net → 服务器" },
      { time: ago(64), type: "route", text: "直连 calendar.google.com:443 → 未命中规则 → 本机直连" },
      { time: ago(92), type: "system", text: "接管完成 · Wintun 虚拟网卡已启用，Windows 路由已接管" },
      { time: ago(130), type: "handshake", text: "主通道 01 · TLS 握手通过，服务器配置 cfg-47 已同步" },
      { time: ago(580), type: "rule", text: "移除 old.example · 已保存到服务器并热更新给已连接通道" },
      { time: ago(602), type: "config", text: "服务器配置 cfg-47 已下发：24 个域名规则，端口 443 / 80" },
      { time: ago(675), type: "system", text: "应用启动 · 检测到 Wintun 已安装，等待连接" },
      { time: ago(720), type: "handshake", text: "设备认证通过 · 已读取服务器规则 v12" },
      { time: ago(726), type: "route", text: "路由接管 · 默认路由指向 Wintun 虚拟网卡，DNS 已切换" },
      { time: ago(735), type: "rule", text: "读取服务器规则 · 24 个域名，端口 443 / 80" },
      { time: ago(900), type: "route", text: "命中 www.youtube.com:443 → 规则 youtube.com → 服务器" },
      { time: ago(935), type: "route", text: "直连 update.example:443 → 未命中规则 → 本机直连" },
      { time: ago(980), type: "system", text: "切换到全局模式 · 规则暂不参与判断" },
      { time: ago(1020), type: "system", text: "切回智能模式 · 规则重新生效" },
      { time: ago(1080), type: "handshake", text: "示例应用会话 0x02 · 已授权，等待对端应用握手" }
    ];
  }
  function mockSetUnconfigured(m) {
    m.serverConfigured = false;
    m.server = { host: "", port: 0, online: false };
  }
  function mockSetDisconnected(m) {
    m.state = "DISCONNECTED";
    m.latencyMs = 0; m.speedUpBps = 0; m.speedDownBps = 0;
    m.activeConnections = 0; m.tunneledConnections = 0; m.directConnections = 0;
    m.connectedSeconds = 0; m.transitionAt = 0; m.lastConnectedTickAt = 0;
  }
  function initMock() {
    var now = Date.now();
    var m = {
      startAt: now, lastConnectedTickAt: now,
      admin: true, engineAvailable: true, serverConfigured: true,
      state: "CONNECTED", error: "",
      mode: "smart", defaultMode: "smart",
      latencyMs: 129, speedUpBps: 524288, speedDownBps: 19503513,
      activeConnections: 36, tunneledConnections: 28, directConnections: 8,
      connectedSeconds: 2538, rulesVersion: 12, configVersion: "cfg-47",
      theme: THEME_OVERRIDE === "dark" ? "dark" : "light",
      server: { host: "hk-edge-01.shadowrelay.example", port: 8443, online: true },
      domains: MOCK_DOMAINS.slice(), ports: [443, 80],
      events: mockInitialEvents(now),
      transitionAt: 0
    };
    var v = MOCK_STATE;
    if (v === "connected-global" || v === "global") {
      m.mode = "global"; m.defaultMode = "global";
      m.activeConnections = 47; m.tunneledConnections = 47; m.directConnections = 0;
      m.latencyMs = 166; m.speedUpBps = 415744; m.speedDownBps = 23488102;
    } else if (v === "disconnected" || v === "idle") {
      mockSetDisconnected(m);
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "已断开 · 系统路由与 DNS 已恢复" });
    } else if (v === "connecting") {
      m.state = "CONNECTING"; m.transitionAt = now + 60000;
      m.connectedSeconds = 0; m.latencyMs = 0; m.speedUpBps = 0; m.speedDownBps = 0;
      m.activeConnections = 0; m.tunneledConnections = 0; m.directConnections = 0;
    } else if (v === "error" || v === "failed") {
      mockSetDisconnected(m);
      m.state = "ERROR";
      m.error = "Wintun 虚拟网卡初始化失败：系统找不到指定的设备。请检查 Wintun 驱动后重新连接。";
      m.events.unshift({ time: fmtClock(new Date(now)), type: "error", text: "连接失败 · Wintun 虚拟网卡初始化失败（系统找不到指定的设备）" });
    } else if (v === "setup-admin") {
      mockSetDisconnected(m); m.admin = false;
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "应用启动 · 当前未以管理员身份运行，等待管理员授权" });
    } else if (v === "setup-engine") {
      mockSetDisconnected(m); m.engineAvailable = false;
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "接管引擎不可用 · 未检测到可用的 Wintun 虚拟网卡" });
    } else if (v === "setup-all") {
      mockSetDisconnected(m); m.admin = false; m.engineAvailable = false; mockSetUnconfigured(m);
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "应用启动 · 尚未完成首次启用（管理员 / 服务器配置 / 引擎均未就绪）" });
    } else if (v === "setup" || v === "setup-unconfigured" || v === "unconfigured") {
      mockSetDisconnected(m); mockSetUnconfigured(m);
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "应用启动 · 尚未配置服务器连接，等待导入 bootstrap 或手动填写" });
    }
    return m;
  }
  /** mock 的“时间推进”：处理连接/断开过渡，并让延迟与速率有平滑的小幅波动（数值仍在契约示例附近） */
  function mockTick(m) {
    var now = Date.now();
    if (m.state === "CONNECTING" && m.transitionAt && now >= m.transitionAt) {
      m.state = "CONNECTED"; m.transitionAt = 0; m.connectedSeconds = 0; m.lastConnectedTickAt = now;
      if (m.serverConfigured) m.server.online = true;
      if (m.mode === "global") { m.activeConnections = 47; m.tunneledConnections = 47; m.directConnections = 0; }
      else { m.activeConnections = 36; m.tunneledConnections = 28; m.directConnections = 8; }
      m.events.unshift({ time: fmtClock(new Date(now)), type: "handshake", text: "连接成功 · 主通道 01 已接管 · " + fmtMode(m.mode, true) + " · 规则 " + fmtVersion(m.rulesVersion, "v") });
      if (m.events.length > 80) m.events.length = 80;
    } else if (m.state === "DISCONNECTING" && m.transitionAt && now >= m.transitionAt) {
      mockSetDisconnected(m);
      m.events.unshift({ time: fmtClock(new Date(now)), type: "system", text: "已断开 · 系统路由与 DNS 已恢复" });
      if (m.events.length > 80) m.events.length = 80;
    }
    if (m.state === "CONNECTED") {
      if (!m.lastConnectedTickAt) m.lastConnectedTickAt = now;
      if (now - m.lastConnectedTickAt >= 1000) {
        var add = Math.floor((now - m.lastConnectedTickAt) / 1000);
        m.connectedSeconds += add;
        m.lastConnectedTickAt += add * 1000;
      }
      var t = (now - m.startAt) / 1000;
      var isGlobal = m.mode === "global";
      var baseLat = isGlobal ? 166 : 128;
      m.latencyMs = Math.max(1, Math.round(baseLat + Math.sin(t / 2.6) * 9 + Math.sin(t / 0.9) * 3));
      var baseUp = isGlobal ? 415744 : 524288;          // 406 KB/s / 512 KB/s
      var baseDown = isGlobal ? 23488102 : 19503513;    // 22.4 MB/s / 18.6 MB/s
      m.speedUpBps = Math.max(0, Math.round(baseUp * (0.985 + 0.035 * Math.sin(t / 1.7 + 0.5))));
      m.speedDownBps = Math.max(0, Math.round(baseDown * (0.99 + 0.04 * Math.sin(t / 2.1 + 0.4))));
    }
  }
  function mockRulesView(m) {
    return { version: m.rulesVersion, domains: m.domains.slice(), ports: m.ports.slice(), count: m.domains.length, source: "server" };
  }
  function mockStatusView(m) {
    return {
      state: m.state, error: m.error || "",
      admin: m.admin, engineAvailable: m.engineAvailable, serverConfigured: m.serverConfigured,
      mode: m.mode, defaultMode: m.defaultMode,
      latencyMs: m.latencyMs, speedUpBps: m.speedUpBps, speedDownBps: m.speedDownBps,
      activeConnections: m.activeConnections, tunneledConnections: m.tunneledConnections, directConnections: m.directConnections,
      connectedSeconds: m.connectedSeconds,
      rulesVersion: m.rulesVersion, rulesCount: m.domains.length, configVersion: m.configVersion,
      theme: m.theme, server: { host: m.server.host, port: m.server.port, online: m.server.online },
      activity: m.events.slice(0, 12)
    };
  }
  function mockChannelsView(m) {
    var list = [];
    if (m.serverConfigured) {
      list.push({
        id: "0x01", name: "Windows VPN · 主通道", kind: "main", mode: m.mode,
        status: m.state === "CONNECTED" ? "online" : (m.state === "CONNECTING" || m.state === "DISCONNECTING" ? "pending" : "idle"),
        detail: m.state === "CONNECTED" ? "这台电脑 · 所有应用已接管" : (m.state === "CONNECTING" ? "这台电脑 · 正在建立握手" : "这台电脑 · 等待连接")
      });
      if (m.state === "CONNECTED") {
        list.push({ id: "0x02", name: "示例应用 · 应用会话", kind: "app", mode: "smart", status: "idle", detail: "外部应用 · 通道已授权，等待对端握手" });
      }
    }
    return { apiVersion: "v2", channels: list };
  }
  function mockConfigView(m) {
    return {
      server: { host: m.server.host, port: m.server.port, tlsPinMasked: m.serverConfigured ? "SHA-256 9F2C…A41E" : "", online: m.server.online },
      config: {
        defaultMode: m.defaultMode, ports: m.ports.slice(), maxConnections: 1024, idleMs: 300000, connectMs: 10000,
        frameBytes: 65536, rulesVersion: m.rulesVersion, configVersion: m.configVersion
      },
      local: { configPath: "device.json", storesRules: false }
    };
  }
  function mockPushEvent(m, type, text) {
    m.events.unshift({ time: fmtClock(new Date()), type: type, text: text });
    if (m.events.length > 80) m.events.length = 80;
  }
  function mockFail(message, status) {
    var e = new Error(message); e.__mock = true; e.status = status || 200; throw e;
  }
  function mockBumpConfig(m) {
    var n = parseInt(String(m.configVersion || "cfg-47").replace(/[^0-9]/g, ""), 10);
    m.configVersion = "cfg-" + ((Number.isFinite(n) ? n : 47) + 1);
  }
  function mockHandle(method, path, body) {
    var m = mock;
    if (!m) mockFail("mock 尚未初始化");
    body = (body && typeof body === "object") ? body : {};
    if (method === "GET") {
      if (path === "/api/status") { mockTick(m); return mockStatusView(m); }
      if (path === "/api/rules") { return mockRulesView(m); }
      if (path === "/api/config") { return mockConfigView(m); }
      if (path === "/api/channels") { return mockChannelsView(m); }
      if (path === "/api/activity") { mockTick(m); return { events: m.events.slice() }; }
      mockFail("未知接口：GET " + path, 404);
    }
    if (method !== "POST") mockFail("不支持的请求方法：" + method, 405);
    if (path === "/api/rules/add" || path === "/api/rules/remove") {
      var isAdd = path === "/api/rules/add";
      var rawDomain = String(body.domain == null ? "" : body.domain).trim().toLowerCase();
      if (!rawDomain) mockFail(isAdd ? "请输入要添加的域名" : "缺少要移除的域名");
      if (/\s|[:/\\]/.test(rawDomain)) mockFail("域名格式不正确：" + rawDomain);
      var dom = rawDomain.replace(/\.$/, "");
      if (isAdd) {
        if (!/^(\*\.)?([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/.test(dom)) mockFail("域名格式不正确：" + rawDomain + "（示例 fanbox.cc）");
        if (m.domains.indexOf(dom) >= 0) mockFail("规则已存在：" + dom);
        m.domains.unshift(dom); // 新规则置顶，便于在演示中立刻看到
        m.rulesVersion += 1;
        mockPushEvent(m, "rule", "添加 " + dom + " · 已保存到服务器并热更新给已连接通道");
        return { ok: true, message: "已保存到服务器并热更新", data: mockRulesView(m) };
      }
      var idx = m.domains.indexOf(dom);
      if (idx < 0) mockFail("规则不存在：" + dom);
      m.domains.splice(idx, 1);
      m.rulesVersion += 1;
      mockPushEvent(m, "rule", "移除 " + dom + " · 已保存到服务器并热更新给已连接通道");
      return { ok: true, message: "已从服务器移除并热更新", data: mockRulesView(m) };
    }
    if (path === "/api/connect") {
      if (m.state === "CONNECTED") return { ok: true, message: "已经处于连接状态" };
      if (m.state === "CONNECTING") return { ok: true, message: "正在连接中，请稍候" };
      if (m.state === "DISCONNECTING") mockFail("正在断开，请稍后再试");
      if (!m.admin) mockFail("需要以管理员身份运行才能连接");
      if (!m.serverConfigured) mockFail("尚未配置服务器连接，请先完成首次启用");
      if (!m.engineAvailable) mockFail("接管引擎不可用，无法连接");
      if (body.mode !== undefined && body.mode !== null) m.mode = normalizeMode(body.mode);
      m.error = ""; m.state = "CONNECTING"; m.transitionAt = Date.now() + 900;
      mockPushEvent(m, "system", "开始连接 · " + fmtMode(m.mode, true) + " · 读取服务器配置 " + fmtVersion(m.configVersion, "cfg"));
      return { ok: true, message: "正在连接…" };
    }
    if (path === "/api/disconnect") {
      if (m.state === "DISCONNECTED") return { ok: true, message: "当前未连接" };
      if (m.state === "DISCONNECTING") return { ok: true, message: "正在断开…" };
      m.state = "DISCONNECTING"; m.transitionAt = Date.now() + 500;
      mockPushEvent(m, "system", "开始断开 · 释放系统路由并恢复 DNS");
      return { ok: true, message: "正在断开 VPN…" };
    }
    if (path === "/api/mode") {
      if (body.mode !== "smart" && body.mode !== "global" && normalizeMode(body.mode) !== body.mode) mockFail("mode 只能为 smart 或 global");
      var want = normalizeMode(body.mode);
      if (m.state === "CONNECTING" || m.state === "DISCONNECTING") mockFail("正在切换连接状态，请稍后再试");
      if (m.mode === want) return { ok: true, message: "已处于" + fmtMode(want, true), mode: m.mode };
      m.mode = want;
      if (m.state === "CONNECTED") {
        if (want === "global") { m.activeConnections = 47; m.tunneledConnections = 47; m.directConnections = 0; }
        else { m.activeConnections = 36; m.tunneledConnections = 28; m.directConnections = 8; }
      }
      mockPushEvent(m, "system", want === "global" ? "切换到全局模式 · 规则暂不参与判断，全部流量进服务器" : "切换到智能模式 · 规则重新生效");
      return { ok: true, message: "已切换到" + fmtMode(want, true), mode: m.mode };
    }
    if (path === "/api/preferences") {
      if (body.theme !== "light" && body.theme !== "dark") mockFail("theme 只能为 light 或 dark");
      m.theme = body.theme;
      mockPushEvent(m, "preference", "界面主题切换为" + (m.theme === "dark" ? "暗色" : "浅色"));
      return { ok: true, message: "主题偏好已保存", theme: m.theme };
    }
    if (path === "/api/bootstrap") {
      var content = typeof body.content === "string" ? body.content : "";
      if (!content.trim()) mockFail("bootstrap 内容为空");
      var parsed;
      try { parsed = JSON.parse(content); } catch (e) { mockFail("bootstrap 文件不是有效的 JSON：" + (e && e.message ? e.message : "解析失败")); }
      var src = (parsed && typeof parsed === "object") ? parsed : {};
      var srv = (src.server && typeof src.server === "object") ? src.server : ((src.connection && typeof src.connection === "object") ? src.connection : src);
      var host = src.host || srv.host || src.serverHost || "";
      var port = toNum(src.port !== undefined ? src.port : srv.port, NaN);
      if (!host || !Number.isFinite(port) || port < 1 || port > 65535) mockFail("bootstrap 内容缺少有效的服务器地址或端口（host / port）");
      m.server = { host: String(host), port: port, online: true };
      m.serverConfigured = true;
      if (src.defaultMode === "smart" || src.defaultMode === "global") m.defaultMode = src.defaultMode;
      mockBumpConfig(m);
      mockPushEvent(m, "system", "已导入 bootstrap 配置 · 服务器 " + m.server.host + ":" + m.server.port + " · 配置 " + m.configVersion);
      return { ok: true, message: "已导入 bootstrap 配置并保存服务器连接信息", server: { host: m.server.host, port: m.server.port } };
    }
    if (path === "/api/connection") {
      var h = String(body.host == null ? "" : body.host).trim();
      var p = toNum(body.port, NaN);
      if (!h || /\s|[:/]/.test(h)) mockFail("host 无效：只填主机名或 IP，不要包含端口、协议或路径");
      if (!Number.isInteger(p) || p < 1 || p > 65535) mockFail("port 无效：需要 1–65535 的整数");
      m.server = { host: h, port: p, online: true };
      m.serverConfigured = true;
      mockBumpConfig(m);
      mockPushEvent(m, "system", "已保存服务器连接信息 · " + h + ":" + p + " · 配置 " + m.configVersion);
      return { ok: true, message: "连接信息已保存 · 服务器 " + h + ":" + p };
    }
    if (path === "/api/elevate") {
      if (m.admin) return { ok: true, message: "当前已经是管理员身份，无需重新启动。" };
      m.admin = true;
      mockPushEvent(m, "system", "已以管理员身份重新启动 · 可以继续完成首次启用");
      return { ok: true, message: "已以管理员身份重新启动（演示模式已模拟 UAC 通过）。" };
    }
    if (path === "/api/quit") {
      return { ok: true, message: "演示模式：已模拟退出请求（预览窗口不会关闭）。" };
    }
    mockFail("未知接口：POST " + path, 404);
  }
  function mockRequest(method, path, body) {
    return new Promise(function (resolve, reject) {
      var delay = (method === "GET" && path === "/api/status") ? 18 : 110;
      setTimeout(function () {
        try { resolve(mockHandle(method, path, body)); }
        catch (err) {
          if (err instanceof ApiError) { reject(err); return; }
          reject(new ApiError((err && err.message) || "演示服务异常", err && err.status ? err.status : 0, null));
        }
      }, delay);
    });
  }

  /* ===================================================================
     5. 主题
     =================================================================== */
  function applyTheme(theme) {
    var t = normalizeTheme(theme);
    state.theme = t;
    document.documentElement.setAttribute("data-theme", t);
    document.documentElement.style.colorScheme = t;
  }

  /* ===================================================================
     6. 状态归一化、轮询与状态分发
     =================================================================== */
  function normalizeStatus(raw) {
    var r = (raw && typeof raw === "object") ? raw : {};
    var conn = normalizeConnState(r.state);
    var srv = (r.server && typeof r.server === "object") ? r.server : {};
    return {
      state: conn,
      connected: conn === "connected",
      error: r.error == null ? "" : String(r.error).trim(),
      admin: r.admin === true,
      engineAvailable: r.engineAvailable === true,
      serverConfigured: r.serverConfigured === true,
      mode: normalizeMode(r.mode !== undefined && r.mode !== null ? r.mode : r.defaultMode),
      defaultMode: normalizeMode(r.defaultMode !== undefined && r.defaultMode !== null ? r.defaultMode : r.mode),
      latencyMs: toNum(r.latencyMs, NaN),
      speedUpBps: toNum(r.speedUpBps, 0),
      speedDownBps: toNum(r.speedDownBps, 0),
      activeConnections: toNum(r.activeConnections, 0),
      tunneledConnections: toNum(r.tunneledConnections, 0),
      directConnections: toNum(r.directConnections, 0),
      connectedSeconds: Math.max(0, toNum(r.connectedSeconds, 0)),
      rulesVersion: r.rulesVersion,
      rulesCount: toNum(r.rulesCount, 0),
      configVersion: r.configVersion,
      theme: normalizeTheme(r.theme),
      server: { host: srv.host == null ? "" : String(srv.host), port: toNum(srv.port, 0), online: srv.online === true },
      activity: Array.isArray(r.activity) ? r.activity.slice() : []
    };
  }
  function needsSetup(S) { return !!S && (!S.admin || !S.serverConfigured || !S.engineAvailable); }
  function setupIssues(S) {
    var out = [];
    if (!S.admin) out.push("admin");
    if (!S.serverConfigured) out.push("server");
    if (!S.engineAvailable) out.push("engine");
    return out;
  }
  function setupStatusLabel(S) {
    var issues = setupIssues(S);
    if (issues.length > 1) return "待完成首次启用";
    if (issues[0] === "admin") return "需要管理员";
    if (issues[0] === "server") return "待配置服务器";
    return "引擎不可用";
  }
  function unwrapStatus(data) {
    // 契约：GET /api/status 直接返回状态对象；这里额外容忍 {status:{...}} 包装
    if (data && typeof data === "object" && data.status && typeof data.status === "object" && !("state" in data)) return data.status;
    return data || {};
  }
  function pushLatencySample(S) {
    if (S.connected && Number.isFinite(S.latencyMs) && S.latencyMs > 0) {
      state.latencyHistory.push(Math.round(S.latencyMs));
      if (state.latencyHistory.length > SPARK_MAX) state.latencyHistory.shift();
    } else if (!S.connected) {
      state.latencyHistory = [];
    }
  }
  function drawSpark() {
    var line = byId("sparkLine"), area = byId("sparkArea");
    if (!line || !area) return;
    var h = state.latencyHistory;
    if (!h || h.length < 2) { line.setAttribute("points", ""); area.setAttribute("d", ""); return; }
    var W = 300, H = 24, padX = 2, padY = 3, denom = SPARK_MAX - 1;
    var min = Math.min.apply(null, h), max = Math.max.apply(null, h);
    if (max - min < 8) { var mid = (max + min) / 2; min = mid - 4; max = mid + 4; }
    var pts = h.map(function (v, i) {
      var x = padX + (i * (W - padX * 2)) / denom;
      var y = padY + (1 - (v - min) / (max - min)) * (H - padY * 2);
      return x.toFixed(1) + "," + y.toFixed(1);
    });
    var lastX = (padX + ((h.length - 1) * (W - padX * 2)) / denom).toFixed(1);
    line.setAttribute("points", pts.join(" "));
    area.setAttribute("d", "M" + pts[0] + " L" + pts.join(" L") + " L" + lastX + "," + (H - padY) + " L" + padX + "," + (H - padY) + " Z");
  }

  /** 启动轮询（重置停止标记并立即拉取一次） */
  function startPolling() {
    state.authError = null;
    state.pollStopped = false;
    state.polling = false;
    clearTimeout(state.pollTimer);
    state.pollTimer = null;
    pollStatus();
  }
  /** 停止轮询：页面卸载 / 令牌失效时调用。注意：不监听 visibilitychange 暂停，隐藏或非激活时照常轮询 */
  function stopPolling() {
    state.pollStopped = true;
    clearTimeout(state.pollTimer);
    state.pollTimer = null;
  }
  function scheduleNextPoll(delay) {
    clearTimeout(state.pollTimer);
    if (state.pollStopped) return;
    state.pollTimer = setTimeout(pollStatus, delay == null ? POLL_MS : delay);
  }
  /** 立即轮询一次（不等待 1 秒间隔）；若已有请求在飞则跳过 */
  function pollNow() {
    if (state.pollStopped || state.polling) return;
    clearTimeout(state.pollTimer);
    pollStatus();
  }
  function pollStatus() {
    if (state.polling || state.pollStopped) return;
    state.polling = true;
    request("GET", "/api/status", undefined, { timeout: POLL_TIMEOUT }).then(function (data) {
      state.statusTried = true;
      state.statusError = null;
      state.authError = null;
      applyStatus(unwrapStatus(data));
    }, function (err) {
      state.statusTried = true;
      if (err && (err.status === 401 || err.status === 403)) {
        state.authError = err;
        state.statusError = err;
        stopPolling(); // 令牌失效：停止轮询，避免每秒 401
      } else {
        state.statusError = err || new ApiError("未知错误", 0);
      }
      afterStatusFailure();
    }).then(function () {
      state.polling = false;
      if (state.pollStopped || state.authError) return;
      scheduleNextPoll(POLL_MS);
    });
  }
  /** 轮询失败（网络 / 5xx / 401）后的界面更新：保留旧状态并给出横幅或整页错误态 */
  function afterStatusFailure() {
    var S = state.status;
    renderTopbar(S);
    renderBanners();
    renderOfflineState();
    if (state.page === "channels") renderChannelsHead();
    if (state.page === "rules") renderRulesHead();
    if (state.page === "config") renderConfigHead();
  }
  /** 把一次成功的 status 应用到界面：归一化 → 主题 → 事件 → 路由 → 各区域渲染 */
  function applyStatus(raw) {
    var S = normalizeStatus(raw);
    var prev = state.status;
    state.status = S;
    state.statusAt = Date.now();
    state.statusTried = true;
    state.statusError = null;
    if (state.dismissedError && S.error !== state.dismissedError) state.dismissedError = "";

    // 主题：等待主题 POST 期间忽略轮询返回的旧值，避免闪烁
    if (!state.themePending) {
      if (S.theme !== state.theme) {
        applyTheme(S.theme);
        if (state.page === "preferences") renderPreferences();
      }
    }
    pushLatencySample(S);
    ingestStatusEvents(S);
    ensureRoute();

    // 顶栏与横幅
    renderTopbar(S);
    renderBanners();
    renderOfflineState();

    // 当前页的状态驱动区域
    if (state.page === "connect") {
      renderConnect(S);
    } else if (state.page === "setup") {
      renderSetup(S);
    } else if (state.page === "rules") {
      renderRulesHead();
    } else if (state.page === "config") {
      renderConfigHead();
      updateConfigLive();
    } else if (state.page === "channels") {
      renderChannelsHead();
      maybeReloadChannels(prev, S);
    } else if (state.page === "activity") {
      renderActivitySide();
    } else if (state.page === "preferences") {
      renderPreferences();
    }
    syncStaleData(prev, S);
  }
  /** 版本号变化 / 连接变化时，让对应页面数据过期并按需重新拉取 */
  function syncStaleData(prev, S) {
    if (!prev) return;
    var rulesChanged = String(prev.rulesVersion) !== String(S.rulesVersion) || prev.rulesCount !== S.rulesCount;
    if (rulesChanged) {
      state.rulesAt = 0;
      if (state.page === "rules" && !state.busy.add && !Object.keys(state.rulesPendingRemove || {}).length) loadRules({ force: true, silent: true });
      if (state.page === "connect") renderConnectStore();
    }
    if (String(prev.configVersion) !== String(S.configVersion)) {
      state.configAt = 0;
      if (state.page === "config") loadConfig({ force: true, silent: true });
      if (state.page === "connect") renderConnectStore();
    }
    if (prev.state !== S.state || prev.mode !== S.mode || prev.server.host !== S.server.host || prev.server.online !== S.server.online) {
      state.channels.at = 0;
      if (state.page === "channels") loadChannels({ force: true, silent: true });
      if (state.page === "connect") renderConnectStore();
    }
  }
  /** 将 status.activity 纳入事件缓存；若 /api/activity 已可用且状态事件签名变化，则节流刷新活动列表 */
  function ingestStatusEvents(S) {
    var raw = S.activity;
    var list = normalizeEvents(raw);
    state.statusEvents = list;
    var sig = raw.map(function (e) { return [e && e.time, e && e.type, e && e.text].join("|"); }).join("||");
    if (sig === state.statusEventsSig) return;
    state.statusEventsSig = sig;
    if (!state.eventsFromApi) {
      state.events = list;
      eventsChanged();
    } else if (!state.activityLoading && Date.now() - state.lastActivityRequestAt >= 900) {
      loadActivity({ silent: true, force: true });
    }
  }
  function eventsChanged() {
    if (state.page === "connect") renderRecentUpdates();
    else if (state.page === "rules") renderRulesTimeline();
    else if (state.page === "channels") renderHandshakeLog();
    else if (state.page === "activity") renderActivityList();
    else if (state.page === "preferences") renderPreferences();
  }
  function invalidateData() {
    state.rulesAt = 0; state.configAt = 0; state.channels.at = 0;
    state.rulesFailAt = 0; state.configFailAt = 0; state.channels.failAt = 0;
    state.lastActivityRequestAt = 0;
  }

  /* ===================================================================
     7. 视图路由
     =================================================================== */
  function syncUrl(target) {
    try {
      var url = new URL(window.location.href);
      if (target === "connect" || target === "setup") url.searchParams.delete("page");
      else url.searchParams.set("page", target);
      url.searchParams.delete("screen");
      window.history.replaceState(null, "", url.toString());
    } catch (e) { /* file:// 或受限环境忽略 */ }
  }
  function navigate(page, opts) {
    opts = opts || {};
    var target = normalizePage(page);
    if (target !== "setup" && target !== "connect" && needsSetup(state.status)) { /* 其它页面允许查看，不强制跳走 */ }
    if (target === "connect" && needsSetup(state.status)) target = "setup";
    if (target === "setup" && state.status && !needsSetup(state.status)) target = "connect";
    if (target === "setup") state.autoSetup = true;
    state.page = target;
    all(".page").forEach(function (sec) { sec.classList.toggle("active", sec.getAttribute("data-page") === target); });
    var navKey = target === "setup" ? "connect" : target;
    all(".topnav [data-nav]").forEach(function (btn) {
      var on = btn.getAttribute("data-nav") === navKey;
      btn.classList.toggle("active", on);
      if (on) btn.setAttribute("aria-current", "page"); else btn.removeAttribute("aria-current");
    });
    var prefBtn = byId("prefBtn");
    if (prefBtn) { prefBtn.classList.toggle("active", target === "preferences"); prefBtn.setAttribute("aria-pressed", target === "preferences" ? "true" : "false"); }
    if (!opts.initial) {
      var main = byId("main");
      if (main) main.scrollTop = 0;
    }
    syncUrl(target);
    onEnterPage(target);
    renderBanners();
  }
  /** 状态每次到达后调用：首次启用条件不满足时连接页显示首次启用视图；条件满足后自动回到连接页 */
  function ensureRoute() {
    var S = state.status;
    if (!S) return;
    if (needsSetup(S)) {
      if (state.page === "connect") { state.autoSetup = true; navigate("setup", { auto: true }); }
    } else if (state.page === "setup") {
      var wasAuto = state.autoSetup;
      state.autoSetup = false;
      navigate("connect", { auto: true });
      if (wasAuto) toast("首次启用检查已通过，已进入连接页。", "success", 3500);
    }
  }
  function onEnterPage(page) {
    if (page === "connect") {
      renderConnect(state.status);
      renderOfflineState();
      loadConfig({ silent: true });
      loadActivity({ silent: true });
    } else if (page === "setup") {
      renderSetup(state.status);
    } else if (page === "rules") {
      renderRules();
      loadRules();
      loadConfig({ silent: true });
      loadActivity({ silent: true });
    } else if (page === "config") {
      renderConfig();
      loadConfig();
    } else if (page === "channels") {
      renderChannels();
      loadChannels();
      loadActivity({ silent: true });
    } else if (page === "activity") {
      renderActivity();
      loadActivity();
    } else if (page === "preferences") {
      renderPreferences();
    }
  }

  /* ===================================================================
     8. 数据加载
     =================================================================== */
  function normalizeRules(raw) {
    var r = (raw && typeof raw === "object") ? raw : {};
    var domains = Array.isArray(r.domains) ? r.domains.filter(function (d) { return typeof d === "string" && d.trim() !== ""; }) : [];
    var ports = normPorts(r.ports);
    var count = toNum(r.count, NaN);
    return { version: r.version, domains: domains, ports: ports, count: Number.isFinite(count) ? count : domains.length, source: r.source == null ? "" : String(r.source) };
  }
  function normalizeConfig(raw) {
    var r = (raw && typeof raw === "object") ? raw : {};
    var srv = (r.server && typeof r.server === "object") ? r.server : {};
    var c = (r.config && typeof r.config === "object") ? r.config : {};
    var local = (r.local && typeof r.local === "object") ? r.local : {};
    return {
      server: { host: srv.host == null ? "" : String(srv.host), port: toNum(srv.port, 0), tlsPinMasked: srv.tlsPinMasked == null ? "" : String(srv.tlsPinMasked), online: srv.online === true },
      config: {
        defaultMode: normalizeMode(c.defaultMode), ports: normPorts(c.ports),
        maxConnections: toNum(c.maxConnections, NaN), idleMs: toNum(c.idleMs, NaN), connectMs: toNum(c.connectMs, NaN), frameBytes: toNum(c.frameBytes, NaN),
        rulesVersion: c.rulesVersion, configVersion: c.configVersion
      },
      local: { configPath: local.configPath == null ? "" : String(local.configPath), storesRules: local.storesRules === true }
    };
  }
  function normalizeChannel(raw) {
    var c = (raw && typeof raw === "object") ? raw : {};
    return {
      id: c.id == null ? "" : String(c.id), name: c.name == null ? "" : String(c.name),
      kind: c.kind == null ? "" : String(c.kind), mode: c.mode == null ? "" : String(c.mode),
      status: c.status == null ? "" : String(c.status), detail: c.detail == null ? "" : String(c.detail)
    };
  }

  function loadRules(opts) {
    opts = opts || {};
    if (state.authError) return Promise.resolve();
    var now = Date.now();
    if (state.rulesLoading) return Promise.resolve();
    if (!opts.force && state.rules && now - state.rulesAt < 8000) return Promise.resolve();
    if (!opts.force && now - state.rulesFailAt < 4000) return Promise.resolve();
    state.rulesLoading = true;
    if (!opts.silent) {
      state.rulesError = null;
      if (state.page === "rules") renderRulesList();
    }
    return request("GET", "/api/rules", undefined, { timeout: 8000 }).then(function (data) {
      state.rules = normalizeRules(data);
      state.rulesAt = Date.now(); state.rulesError = null;
    }, function (err) {
      state.rulesError = err; state.rulesFailAt = Date.now();
    }).then(function () {
      state.rulesLoading = false;
      if (state.page === "rules") { renderRulesList(); renderRulesHead(); renderAddRuleBusy(); }
      renderConnectStore();
    });
  }
  function loadConfig(opts) {
    opts = opts || {};
    if (state.authError) return Promise.resolve();
    var now = Date.now();
    if (state.configLoading) return Promise.resolve();
    if (!opts.force && state.config && now - state.configAt < 8000) return Promise.resolve();
    if (!opts.force && now - state.configFailAt < 4000) return Promise.resolve();
    state.configLoading = true;
    if (!opts.silent) {
      state.configError = null;
      if (state.page === "config") { renderConfigHead(); renderConfigNode(); }
    }
    return request("GET", "/api/config", undefined, { timeout: 8000 }).then(function (data) {
      state.config = normalizeConfig(data);
      state.configAt = Date.now(); state.configError = null;
    }, function (err) {
      state.configError = err; state.configFailAt = Date.now();
    }).then(function () {
      state.configLoading = false;
      if (state.page === "config") renderConfig();
      renderConnectStore();
    });
  }
  function loadChannels(opts) {
    opts = opts || {};
    if (state.authError) return Promise.resolve();
    var c = state.channels, now = Date.now();
    if (c.loading) return Promise.resolve();
    if (!opts.force && c.loaded && now - c.at < 8000) return Promise.resolve();
    if (!opts.force && now - c.failAt < 4000) return Promise.resolve();
    c.loading = true;
    if (!opts.silent) {
      c.error = null;
      if (state.page === "channels") renderChannels();
    }
    return request("GET", "/api/channels", undefined, { timeout: 8000 }).then(function (data) {
      var d = (data && typeof data === "object") ? data : {};
      c.items = (Array.isArray(d.channels) ? d.channels : []).map(normalizeChannel);
      c.apiVersion = d.apiVersion == null ? "" : String(d.apiVersion);
      c.loaded = true; c.error = null; c.at = Date.now();
    }, function (err) {
      c.error = err; c.failAt = Date.now();
    }).then(function () {
      c.loading = false;
      state._chRowsSig = "";
      if (state.page === "channels") renderChannels();
    });
  }
  function loadActivity(opts) {
    opts = opts || {};
    if (state.authError) return Promise.resolve();
    if (state.activityLoading) return Promise.resolve();
    var now = Date.now();
    if (!opts.force && state.eventsFromApi && now - state.lastActivityRequestAt < 4000) return Promise.resolve();
    if (!opts.force && !state.eventsFromApi && now - state.lastActivityRequestAt < 1500) return Promise.resolve();
    state.activityLoading = true;
    state.lastActivityRequestAt = now;
    if (!opts.silent) {
      state.activityLoadingUi = true; state.activityError = null; state._actSig = "";
      if (state.page === "activity") renderActivityList();
    }
    return request("GET", "/api/activity", undefined, { timeout: 8000 }).then(function (data) {
      var list = Array.isArray(data) ? data : (data && Array.isArray(data.events) ? data.events : []);
      state.events = normalizeEvents(list);
      state.eventsFromApi = true; state.activityError = null;
    }, function (err) {
      state.activityError = err;
      if (!state.eventsFromApi) state.events = state.statusEvents || [];
    }).then(function () {
      state.activityLoading = false; state.activityLoadingUi = false;
      eventsChanged();
    });
  }
  function maybeReloadChannels(prev, S) {
    if (!prev) return;
    if (prev.state !== S.state || prev.mode !== S.mode || prev.server.host !== S.server.host || prev.server.online !== S.server.online) {
      loadChannels({ force: true, silent: true });
    }
  }

  /* ===================================================================
     9. 渲染 —— 顶栏 / 横幅 / 整页错误态
     =================================================================== */
  function renderTopbar(S) {
    var statusEl = byId("topStatus"), labelEl = byId("topStatusText");
    var cls = "top-status", label = "未连接";
    if (state.authError) {
      cls = "top-status off";
      label = state.token ? "令牌无效" : "缺少令牌";
    } else if (!S) {
      if (state.statusTried && state.statusError) { cls = "top-status err"; label = "服务不可用"; }
      else { cls = "top-status off"; label = "连接服务中…"; }
    } else if (needsSetup(S)) {
      cls = "top-status off"; label = setupStatusLabel(S);
    } else if (!state.statusError) {
      if (S.state === "connected") {
        if (S.mode === "global") { cls = "top-status warm"; label = "已连接 · 全局"; }
        else { cls = "top-status"; label = "已连接 · 智能"; }
      } else if (S.state === "connecting") { cls = "top-status busy"; label = "正在连接…"; }
      else if (S.state === "disconnecting") { cls = "top-status busy"; label = "正在断开…"; }
      else if (S.state === "error") { cls = "top-status err"; label = "连接异常"; }
      else if (S.state === "disconnected") { cls = "top-status off"; label = "未连接"; }
      else { cls = "top-status off"; label = "状态：" + S.state; }
    }
    if (S && state.statusError) { cls = "top-status err"; label = "服务断线"; }
    if (statusEl) { statusEl.className = cls; statusEl.title = label; }
    if (labelEl) labelEl.textContent = label;

    var live = !!(S && S.connected);
    var lat = S ? fmtLatency(S.latencyMs, live) : "—";
    var up = S ? fmtRate(S.speedUpBps, live) : "—";
    var down = S ? fmtRate(S.speedDownBps, live) : "—";
    setText("topLatency", lat); setText("topUp", up); setText("topDown", down);
    var wrapLat = byId("topLatencyWrap"), wrapUp = byId("topUpWrap"), wrapDown = byId("topDownWrap");
    if (wrapLat) wrapLat.title = "实时延迟 " + lat + "（GET /api/status → latencyMs）";
    if (wrapUp) wrapUp.title = "上行速率 " + up + "（speedUpBps，字节/秒）";
    if (wrapDown) wrapDown.title = "下行速率 " + down + "（speedDownBps，字节/秒）";
    var metrics = byId("topMetrics");
    if (metrics) {
      metrics.classList.toggle("is-global", !!(S && S.mode === "global" && !(S && needsSetup(S))));
      metrics.classList.toggle("is-off", !live);
    }
  }

  function renderBanners() {
    var layer = byId("bannerLayer");
    if (!layer) return;
    var S = state.status;
    var items = [];
    if (state.authError) {
      var missing = !state.token;
      // 连接页会用整页错误态说明令牌问题，其它页面才用横幅提示
      if (state.page !== "connect") {
        items.push({
          key: "auth", cls: "", action: (!missing && state.token) ? { act: "retry-poll", label: "重试" } : null, dismiss: false,
          text: missing ? "缺少访问令牌：请从 ShadowRelay 应用内重新打开本页面（URL 需携带 ?token=…）；离线预览请在地址后加 ?mock=1。" : ("访问令牌无效或已过期：" + (state.authError.message || "认证失败") + "。请从 ShadowRelay 应用内重新打开本页面。")
        });
      }
    } else if (!S && state.statusTried && state.statusError) {
      if (state.page !== "connect") {
        items.push({ key: "down:" + state.statusError.message, cls: "", action: { act: "retry-poll", label: "立即重试" }, dismiss: false, text: "无法连接 ShadowRelay 服务：" + (state.statusError.message || "请求失败") + "。页面会每 1 秒自动重试…" });
      }
    } else if (S && state.statusError) {
      items.push({ key: "net:" + state.statusError.message, cls: "warn", action: { act: "retry-poll", label: "立即重试" }, dismiss: false, text: "与 ShadowRelay 服务的连接中断（" + (state.statusError.message || "请求失败") + "），正在自动重试；下方显示的是最后一次成功获取的状态。" });
    }
    if (S && S.error && !state.authError && state.dismissedError !== S.error) {
      items.push({ key: "status:" + S.error, cls: "", action: null, dismiss: true, text: "ShadowRelay 报告错误：" + S.error });
    }
    var sig = items.map(function (it) { return [it.key, it.text, it.action ? it.action.act : "", it.dismiss ? "1" : "0", it.cls].join("~"); }).join("||");
    if (sig === state._bannerSig) return;
    state._bannerSig = sig;
    layer.innerHTML = items.map(function (it) {
      return '<div class="banner' + (it.cls ? " " + it.cls : "") + '" role="alert">' +
        '<svg class="ic" aria-hidden="true"><use href="#i-alert"/></svg>' +
        '<span class="banner-text">' + esc(it.text) + '</span>' +
        (it.action ? '<button type="button" class="banner-btn" data-action="' + esc(it.action.act) + '">' + esc(it.action.label) + '</button>' : '') +
        (it.dismiss ? '<button type="button" class="banner-x" data-action="dismiss-error" aria-label="关闭提示"><svg class="ic" aria-hidden="true"><use href="#i-close"/></svg></button>' : '') +
        '</div>';
    }).join("");
  }

  function renderOfflineState() {
    var box = byId("offlineState"), body = byId("connectBody");
    if (!box || !body) return;
    var show = false, title = "", msg = "", canRetry = true;
    if (state.authError) {
      show = true;
      var missing = !state.token;
      title = missing ? "缺少访问令牌" : "访问令牌无效或已过期";
      msg = missing
        ? "此页面需要从 ShadowRelay 应用内打开（URL 需携带 ?token=…）。如果你只是想离线预览界面，请在地址后加上 ?mock=1。"
        : ((state.authError.message || "服务拒绝了当前令牌") + "。请从 ShadowRelay 应用内重新打开本页面。");
      canRetry = !missing;
    } else if (!state.status && state.statusTried && state.statusError) {
      show = true;
      title = "无法连接 ShadowRelay 服务";
      msg = (state.statusError.message || "请求失败") + "。请确认 ShadowRelay 正在运行；页面会每 1 秒自动重试读取 /api/status。";
      canRetry = true;
    }
    box.hidden = !show;
    body.hidden = show;
    var meta = document.querySelector("#pageConnect .head-meta");
    if (meta) meta.hidden = show;
    if (!show) return;
    setText("offlineTitle", title);
    setText("offlineMsg", msg);
    var retry = byId("offlineRetry");
    if (retry) retry.hidden = !canRetry;
    // 只有“服务不可达、正在自动重试”时才显示轮询提示；令牌问题不轮询
    var hint = byId("offlineHint");
    if (hint) hint.hidden = !canRetry || !!state.authError;
  }

  /* ===================================================================
     10. 渲染 —— 连接页
     =================================================================== */
  function renderRecentUpdates() {
    var el = byId("recentUpdates");
    if (!el) return;
    var list = hotEvents().slice(0, 3);
    var sig = list.map(function (e) { return e.timeText + "~" + e.cat + "~" + e.text; }).join("|") + "|" + (state.eventsFromApi ? "A" : "S");
    if (sig === state._recentSig) return;
    state._recentSig = sig;
    if (!list.length) {
      el.innerHTML = '<div class="empty-inline">暂无热更新记录。保存规则或服务器下发新配置后会显示在这里。</div>';
      return;
    }
    el.innerHTML = list.map(function (ev) {
      return '<div class="event-row"><i class="event-dot ' + hotDot(ev) + '"></i><b title="' + esc(ev.text) + '">' + esc(ev.text) + '</b><time>' + esc(ev.timeText) + '</time></div>';
    }).join("");
  }
  function renderConnectStore() {
    var S = state.status;
    if (state.page !== "connect" || !S) return;
    var ports = (state.config && state.config.config.ports && state.config.config.ports.length) ? state.config.config.ports : ((state.rules && state.rules.ports) || []);
    setText("storePorts", ports.length ? fmtPorts(ports) : "—");
  }
  function setCaptureRow(prefix, sub, stateText, stateCls) {
    setText(prefix + "Sub", sub);
    var st = byId(prefix + "State");
    if (st) { st.textContent = stateText; st.className = stateCls; }
  }
  function renderConnect(S) {
    if (!byId("connectBody")) return;
    var has = !!S;
    var global = has && S.mode === "global";
    var live = has && S.connected;
    var st = has ? S.state : "disconnected";
    var host = has ? S.server.host : "";

    /* --- 页头 --- */
    setText("connectSub", global ? "不区分目的地——所有应用的流量统一交给服务器。" : "所有应用的流量先进入 Windows VPN，再由你决定它从哪里出门。");
    setText("headSrvHost", host || (has ? "服务器未配置" : "正在读取状态…"));
    var headHost = byId("headSrvHost"); if (headHost) headHost.title = host || "";
    setText("headVer", has ? ("配置 " + fmtVersion(S.configVersion, "cfg")) : "—");
    var dot = byId("headSrvDot");
    if (dot) dot.className = "srv-dot" + (global ? " warm" : "") + ((!has || !S.server.online) ? " off" : "");
    var note1 = "正在读取状态", note2 = "—";
    if (has) {
      if (!S.serverConfigured) { note1 = "尚未配置服务器"; note2 = "请完成首次启用"; }
      else if (!S.server.online) { note1 = "服务器当前离线"; note2 = "正在自动重连"; }
      else if (global) { note1 = "当前全局模式"; note2 = "规则仍保存在服务器"; }
      else if (S.connected) { note1 = "服务器配置已同步"; note2 = "规则保存在服务器"; }
      else { note1 = "尚未连接"; note2 = "规则与配置保存在服务器"; }
    }
    var headNote = byId("headNote");
    if (headNote) headNote.innerHTML = esc(note1) + "<br>" + esc(note2);

    /* --- 模式卡 --- */
    var mode = has ? S.mode : "smart";
    var modeBusy = state.busy.mode || state.busy.connect;
    [["modeSmart", "smart"], ["modeGlobal", "global"]].forEach(function (pair) {
      var el = byId(pair[0]); if (!el) return;
      var on = mode === pair[1];
      el.classList.toggle("selected", on);
      var sd = el.querySelector(".select-dot"); if (sd) sd.classList.toggle("on", on);
      el.setAttribute("aria-pressed", on ? "true" : "false");
      el.disabled = !has || modeBusy || S.state === "connecting" || S.state === "disconnecting";
    });

    /* --- 舞台 --- */
    var stage = byId("stage"), flow = byId("flow");
    if (stage) stage.classList.toggle("warm-stage", global);
    if (flow) flow.classList.toggle("warm", global);

    var connLine = byId("connLine");
    if (connLine) {
      connLine.classList.remove("is-off", "is-busy", "is-err");
      var stateLabel = "未连接";
      if (st === "connected") stateLabel = "已连接";
      else if (st === "connecting") { stateLabel = "正在连接"; connLine.classList.add("is-busy"); }
      else if (st === "disconnecting") { stateLabel = "正在断开"; connLine.classList.add("is-busy"); }
      else if (st === "error") { stateLabel = "连接异常"; connLine.classList.add("is-err"); }
      else { stateLabel = "未连接"; connLine.classList.add("is-off"); }
      setText("connStateLabel", stateLabel);
      setText("connTime", live ? fmtDuration(S.connectedSeconds) : "");
    }

    var title, desc;
    if (!has) { title = "正在读取状态…"; desc = "正在向本机 ShadowRelay 服务读取 /api/status。"; }
    else if (S.connected) {
      if (global) { title = "全局接管中"; desc = "浏览器、下载器、游戏和终端，所有流量都从同一个服务器出口出发。"; }
      else { title = "智能分流中"; desc = "命中规则的连接去你的服务器，其余的留在本机——所有应用都先过 Windows VPN 这一道门。"; }
    } else if (st === "connecting") { title = "正在建立连接…"; desc = "正在准备 Wintun 接管并读取服务器配置，通常不到 1 秒。"; }
    else if (st === "disconnecting") { title = "正在断开…"; desc = "正在释放系统路由并恢复原网络设置，完成后会显示「智能模式待命」或「全局模式待命」。"; }
    else if (st === "error") { title = "连接异常"; desc = "请查看上方错误提示；修复后可以再次点击「连接 VPN」重试。"; }
    else if (global) { title = "全局模式待命"; desc = "点击「连接 VPN」，全部流量都会走服务器出口；规则仍保存在服务器。"; }
    else { title = "智能模式待命"; desc = "点击「连接 VPN」，所有应用会先进入 Windows VPN，再按服务器规则分流。"; }
    setText("stageTitle", title);
    setText("stageDesc", desc);

    /* --- 实时遥测 --- */
    var latTxt = has ? fmtLatency(S.latencyMs, live) : "—";
    var upTxt = has ? fmtRate(S.speedUpBps, live) : "—";
    var downTxt = has ? fmtRate(S.speedDownBps, live) : "—";
    [["stageLatency", latTxt], ["stageUp", upTxt], ["stageDown", downTxt]].forEach(function (pair) {
      var el = byId(pair[0]); if (!el) return;
      el.textContent = pair[1];
      el.classList.toggle("is-off", !live);
    });
    drawSpark();

    /* --- 主按钮 / 文案 --- */
    var cbtn = byId("connectBtn"), ctext = byId("connectBtnText"), cicon = byId("connectBtnIcon");
    if (cbtn) {
      cbtn.classList.remove("dark", "blue");
      var variant = "blue", label = "连接 VPN", disabled = false;
      if (!has) { disabled = true; label = "连接 VPN"; }
      else if (S.connected) { variant = "dark"; label = state.busy.connect ? "正在断开…" : "断开 VPN"; disabled = !!state.busy.connect; }
      else if (st === "connecting") { variant = "blue"; label = "正在连接…"; disabled = true; }
      else if (st === "disconnecting") { variant = "blue"; label = "正在断开…"; disabled = true; }
      else { variant = "blue"; label = "连接 VPN"; disabled = !!state.busy.connect || needsSetup(S); }
      cbtn.classList.add(variant);
      cbtn.disabled = disabled;
      if (ctext) ctext.textContent = label;
      if (cicon) cicon.setAttribute("href", "#i-power");
    }
    var note = !has ? "读取状态后即可操作" : (global ? "全局模式会消耗更多服务器带宽" : (S.connected ? "切换模式会重启接管约 1 秒" : (st === "connecting" || st === "disconnecting" ? "通常不到 1 秒" : "连接后所有应用先经过 Windows VPN")));
    setText("stageNote", note);

    /* --- 流量路径 --- */
    var ok = byId("flowOk");
    if (ok) {
      ok.classList.remove("is-off", "is-busy", "is-err");
      var okText = "未接管";
      if (live) okText = "接管正常";
      else if (has && st === "connecting") { okText = "正在接管…"; ok.classList.add("is-busy"); }
      else if (has && st === "disconnecting") { okText = "正在释放…"; ok.classList.add("is-busy"); }
      else if (has && st === "error") { okText = "接管异常"; ok.classList.add("is-err"); }
      else { okText = "未接管"; ok.classList.add("is-off"); }
      setText("flowOkText", okText);
    }
    var lanes = byId("lanes");
    if (lanes) lanes.classList.toggle("global", global);
    var srvDest = "服务器 · " + (host || (has ? "未配置" : "—"));
    setText("laneServerDest", srvDest);
    var destEl = byId("laneServerDest"); if (destEl) destEl.title = srvDest;
    var laneServer = byId("laneServer"), laneDirect = byId("laneDirect"), ignored = byId("ignoredRules");
    if (global) {
      var activeTxt = live ? fmtCount(S.activeConnections) : "—";
      var lsl = byId("laneServerLabel"); if (lsl) lsl.innerHTML = '全部连接 <b id="laneServerNum">' + esc(activeTxt) + '</b>';
      if (laneServer) laneServer.classList.add("warm");
      if (laneDirect) laneDirect.hidden = true;
      if (ignored) ignored.hidden = false;
    } else {
      var tunTxt = live ? fmtCount(S.tunneledConnections) : "—";
      var lsl2 = byId("laneServerLabel"); if (lsl2) lsl2.innerHTML = '命中规则 <b id="laneServerNum">' + esc(tunTxt) + '</b>';
      if (laneServer) laneServer.classList.remove("warm");
      if (laneDirect) laneDirect.hidden = false;
      if (ignored) ignored.hidden = true;
      setText("laneDirectNum", live ? fmtCount(S.directConnections) : "—");
    }

    /* --- 服务器配置摘要卡 --- */
    setText("storeTitle", global ? "规则还在服务器，只是此刻不参与。" : "配置只存在服务器。");
    setText("storeLead", global ? "全局模式不会删除规则，也不会在本地保存一份；切回智能模式后会重新读取并生效。" : "规则、端口与网络配置由服务器统一保存；本机不保留可编辑的配置副本，每次连接都先读取服务器。");
    var storeTag = byId("storeTag");
    if (storeTag) storeTag.className = "soft-tag" + (global ? " warm" : "");
    var storeRules = byId("storeRulesVer");
    if (storeRules) storeRules.innerHTML = has ? (esc(fmtVersion(S.rulesVersion, "v")) + ' <i>· ' + esc(fmtCount(S.rulesCount)) + ' 条</i>') : "—";
    setText("storeCfgVer", has ? fmtVersion(S.configVersion, "cfg") : "—");
    renderConnectStore();
    setText("storeFoot", global ? "规则仍由服务器保存，随时可切回智能。" : "由服务器管理，无需本地 files。");

    /* --- 接管链路卡 --- */
    var capTag = byId("captureTag");
    if (capTag) {
      if (live) {
        if (global) { capTag.className = "soft-tag warm"; setText("captureTagText", "全局接管"); }
        else { capTag.className = "soft-tag ok"; setText("captureTagText", "全部正常"); }
        setCaptureRow("capNic", "已启用 · IPv4 / IPv6", "正常", "ok");
        setCaptureRow("capRoute", "所有应用已接管", "正常", "ok");
        setCaptureRow("capDns", "由虚拟网卡接管", "正常", "ok");
      } else if (has && st === "connecting") {
        capTag.className = "soft-tag"; setText("captureTagText", "正在接管");
        setCaptureRow("capNic", "正在启用虚拟网卡…", "接管中", "busy");
        setCaptureRow("capRoute", "正在写入系统路由…", "接管中", "busy");
        setCaptureRow("capDns", "正在切换 DNS…", "接管中", "busy");
      } else if (has && st === "disconnecting") {
        capTag.className = "soft-tag"; setText("captureTagText", "正在释放");
        setCaptureRow("capNic", "正在释放虚拟网卡…", "释放中", "busy");
        setCaptureRow("capRoute", "正在恢复系统路由…", "释放中", "busy");
        setCaptureRow("capDns", "正在恢复 DNS…", "释放中", "busy");
      } else if (has && st === "error") {
        capTag.className = "soft-tag err"; setText("captureTagText", "接管异常");
        setCaptureRow("capNic", "初始化失败", "异常", "err");
        setCaptureRow("capRoute", "未接管", "异常", "err");
        setCaptureRow("capDns", "未接管", "异常", "err");
      } else {
        capTag.className = "soft-tag off"; setText("captureTagText", "未接管");
        setCaptureRow("capNic", "连接后启用", "待启用", "off");
        setCaptureRow("capRoute", "连接后接管默认路由", "待启用", "off");
        setCaptureRow("capDns", "连接后切换 DNS", "待启用", "off");
      }
    }

    /* --- 最近热更新卡 --- */
    setText("recentFoot", global ? "切回智能模式后规则会重新生效。" : "规则修改由服务器保存并实时广播。");
    renderRecentUpdates();
  }

  /* ===================================================================
     11. 渲染 —— 分流规则页
     =================================================================== */
  function hotEvents() {
    return (state.events || []).filter(function (e) { return e.cat === "rule"; });
  }
  function hotDot(ev) {
    var s = (ev.type + " " + ev.text).toLowerCase();
    if (/config|配置|下发|同步|广播/.test(s) && !/添加|新增|移除|删除/.test(s)) return "green";
    return "blue";
  }
  function hotTag(ev) {
    var t = ev.type.toLowerCase();
    if (t === "config") return "配置";
    if (t === "rule" || t.indexOf("rule_") === 0) return "规则";
    return "热更新";
  }
  function renderRules() {
    renderRulesHead();
    renderRulesList();
    renderRulesTimeline();
    renderRulesFlash();
    renderAddRuleBusy();
  }
  function renderRulesHead() {
    var S = state.status;
    var host = (S && S.server.host) ? S.server.host : "服务器未配置";
    setText("rulesHeadPill", "保存在服务器");
    setText("rulesHeadPillSub", host + " · " + (S ? fmtVersion(S.rulesVersion, "v") : "—"));
    var note = byId("rulesHeadNote");
    if (note) {
      note.classList.remove("is-ok", "is-off", "is-err");
      if (state.statusError && S) { note.classList.add("is-err"); setText("rulesHeadNoteText", "状态获取中断，正在重试"); }
      else if (!S) { note.classList.add("is-off"); setText("rulesHeadNoteText", state.statusTried && state.statusError ? "服务不可用" : "正在读取连接状态"); }
      else if (!S.serverConfigured) { note.classList.add("is-off"); setText("rulesHeadNoteText", "尚未配置服务器"); }
      else if (S.connected) { note.classList.add("is-ok"); setText("rulesHeadNoteText", "已连接 · 热更新实时生效"); }
      else { note.classList.add("is-off"); setText("rulesHeadNoteText", "未连接 · 规则仍保存在服务器"); }
    }
    var tag = byId("truthTag");
    if (tag) {
      tag.classList.remove("warm", "off");
      if (S && S.connected) {
        if (S.mode === "global") { tag.classList.add("warm"); tag.textContent = "当前：全局模式 · 规则暂不参与"; }
        else { tag.textContent = "当前：智能模式 · 规则生效"; }
      } else {
        tag.classList.add("off");
        tag.textContent = (S && S.state === "connecting") ? "正在连接 · 规则保存在服务器" : "未连接 · 规则保存在服务器";
      }
    }
  }
  function ruleRowHtml(domain) {
    var d = String(domain);
    var letter = (d.replace(/^\*\./, "").charAt(0) || "?").toUpperCase();
    var cls = "c" + (hashString(d) % 7);
    var removing = !!(state.rulesPendingRemove && state.rulesPendingRemove[d]);
    var added = !!state.rulesAdded[d];
    var disabled = removing || state.busy.add;
    return '<div class="rule-row' + (removing ? " pending" : "") + '">' +
      '<span class="domain-chip ' + cls + '" aria-hidden="true">' + esc(letter) + '</span>' +
      '<div class="rule-main"><b title="' + esc(d) + '">' + esc(d) + '</b><span>命中 ' + esc(d) + ' 及其全部子域 → 经服务器</span></div>' +
      '<em class="origin' + (added ? " local" : "") + '">' + (added ? "本次添加" : "服务器保存") + '</em>' +
      '<button type="button" class="remove-btn" data-remove="' + esc(d) + '"' + (disabled ? " disabled" : "") + ' aria-label="从服务器移除 ' + esc(d) + '">' +
      '<svg class="ic" aria-hidden="true"><use href="#i-trash"/></svg><span>' + (removing ? "移除中…" : "移除") + '</span></button>' +
      '</div>';
  }
  function stateBlockHtml(kind, icon, title, msg, action) {
    var html = '<div class="state-block' + (kind ? " " + kind : "") + '">';
    if (kind === "loading") html += '<span class="spinner" aria-hidden="true"></span>';
    else html += '<svg class="ic" aria-hidden="true"><use href="#' + icon + '"/></svg>';
    html += '<b>' + esc(title) + '</b>' + (msg ? '<span class="state-msg">' + esc(msg) + '</span>' : '');
    if (action) html += '<button type="button" class="btn outline" data-action="' + esc(action.act) + '"><svg class="ic" aria-hidden="true"><use href="#i-refresh"/></svg>' + esc(action.label) + '</button>';
    return html + '</div>';
  }
  function ruleSkeletonHtml() {
    var row = '<div class="skeleton-row"><span class="sk sk-chip"></span><div style="flex:1;min-width:0"><span class="sk sk-a"></span><span class="sk sk-b" style="margin-left:0;margin-top:6px"></span></div><span class="sk sk-c"></span></div>';
    return row + row + row + row + row + row;
  }
  function activitySkeletonHtml() {
    var row = '<div class="skeleton-row" style="height:38px"><span class="sk" style="width:46px;height:8px"></span><span class="sk" style="width:34px;height:14px"></span><span class="sk" style="flex:1;height:9px"></span></div>';
    return row + row + row + row + row + row + row + row;
  }
  function renderRulesList() {
    var listEl = byId("ruleList"), countEl = byId("rulesCount"), footEl = byId("rulesFootLeft");
    if (!listEl || !countEl || !footEl) return;
    var R = state.rules;
    var prevScroll = listEl.scrollTop;
    if (!R) {
      countEl.textContent = "— 条";
      if (state.rulesError && !state.rulesLoading) {
        listEl.innerHTML = stateBlockHtml("error", "i-alert", "读取服务器规则失败", state.rulesError.message, state.page === "rules" ? { act: "retry-rules", label: "重试" } : null);
        footEl.textContent = "没有可显示的规则";
      } else {
        listEl.innerHTML = ruleSkeletonHtml();
        footEl.textContent = "正在读取服务器规则…";
      }
      return;
    }
    countEl.textContent = fmtCount(R.count) + " 条";
    var filter = state.rulesFilter.trim().toLowerCase();
    var shown = filter ? R.domains.filter(function (d) { return d.toLowerCase().indexOf(filter) >= 0; }) : R.domains;
    var html = "";
    if (state.rulesError) html += '<div class="stale-note"><svg class="ic" aria-hidden="true"><use href="#i-alert"/></svg><span>刷新失败：' + esc(state.rulesError.message) + '。下面显示的是上次读取的规则。</span></div>';
    if (!R.domains.length) {
      html += stateBlockHtml("", "i-server", "服务器规则库为空", "在上方输入域名并点击「添加到服务器」，保存成功后立即生效。", null);
    } else if (!shown.length) {
      html += stateBlockHtml("", "i-search", "没有匹配的域名", "没有找到包含 “" + state.rulesFilter.trim() + "” 的规则；清空搜索框可查看全部。", null);
    } else {
      html += shown.map(ruleRowHtml).join("");
    }
    listEl.innerHTML = html;
    listEl.scrollTop = Math.min(prevScroll, listEl.scrollHeight);
    if (filter) footEl.textContent = "筛选 " + shown.length + " / 共 " + fmtCount(R.count) + " 条";
    else footEl.textContent = "显示 " + shown.length + " / " + fmtCount(R.count) + " 条" + (shown.length < R.count ? " · 向下滚动查看更多" : "");
  }
  function renderRulesFlash() {
    var el = byId("rulesFlash");
    if (!el) return;
    var f = state.rulesFlash;
    if (!f) { el.hidden = true; el.innerHTML = ""; return; }
    el.hidden = false;
    el.className = "rules-flash " + (f.kind === "error" ? "error" : "ok");
    el.innerHTML = '<span class="flash-check"><svg class="ic" aria-hidden="true"><use href="#' + (f.kind === "error" ? "i-alert" : "i-check") + '"/></svg></span><div class="flash-body"><b class="flash-title"></b><span class="flash-detail"></span></div>' + (f.kind === "error" ? "" : '<span class="flash-live"><i></i>LIVE</span>');
    var b = el.querySelector(".flash-title"), s = el.querySelector(".flash-detail");
    if (b) b.textContent = f.title;
    if (s) s.textContent = f.detail || "";
  }
  function setRulesFlash(kind, title, detail) {
    state.rulesFlash = { kind: kind, title: title, detail: detail || "" };
    renderRulesFlash();
  }
  function renderRulesTimeline() {
    var el = byId("rulesTimeline");
    if (!el) return;
    var list = hotEvents().slice(0, 10);
    var sig = list.map(function (e) { return e.timeText + "~" + e.cat + "~" + e.text; }).join("|") + "|" + (state.events.length ? "E" : "0");
    if (sig === state._timelineSig) return;
    state._timelineSig = sig;
    var prevScroll = el.scrollTop;
    if (!list.length) {
      el.innerHTML = stateBlockHtml("", "i-activity", "暂无热更新记录", "在左侧添加或移除规则、或服务器下发新配置后，会显示在这里。", null);
      return;
    }
    el.innerHTML = list.map(function (ev) {
      return '<div class="tl-item"><span class="tl-dot ' + hotDot(ev) + '"></span><div><div class="tl-top"><time>' + esc(ev.timeText) + '</time><em>' + esc(hotTag(ev)) + '</em></div><b>' + esc(ev.text) + '</b></div></div>';
    }).join("");
    el.scrollTop = prevScroll;
  }
  function renderAddRuleBusy() {
    var input = byId("addRuleInput"), btn = byId("addRuleBtn"), txt = byId("addRuleBtnText");
    if (!input || !btn || !txt) return;
    var removing = Object.keys(state.rulesPendingRemove || {}).some(function (k) { return state.rulesPendingRemove[k]; });
    var adding = !!state.busy.add;
    input.disabled = adding;
    btn.disabled = adding || removing || !state.rules;
    txt.textContent = adding ? "正在保存…" : "添加到服务器";
  }

  /* ===================================================================
     12. 渲染 —— 节点配置页
     =================================================================== */
  function renderConfig() {
    renderConfigHead();
    renderConfigNode();
    updateConfigLive();
  }
  function renderConfigHead() {
    var note = byId("cfgHeadNote"), t = byId("cfgHeadNoteText");
    if (!note || !t) return;
    note.classList.remove("is-ok", "is-off", "is-err");
    var S = state.status, C = state.config;
    if (state.configError && C) { note.classList.add("is-err"); t.textContent = "刷新失败 · 显示上次读取的配置"; }
    else if (state.configError) { note.classList.add("is-err"); t.textContent = "读取配置失败"; }
    else if (!C) { note.classList.add("is-off"); t.textContent = state.configLoading ? "正在读取服务器配置…" : "配置未读取"; }
    else if (!C.server.host) { note.classList.add("is-off"); t.textContent = "服务器尚未配置"; }
    else {
      note.classList.add("is-ok");
      t.textContent = "配置已同步 · " + fmtVersion(C.config.configVersion != null ? C.config.configVersion : (S && S.configVersion), "cfg");
    }
  }
  function configCellHtml(label, value, hint, mono, title) {
    return '<div class="config-cell"><span>' + esc(label) + '</span><b class="' + (mono ? "mono" : "") + '" title="' + esc(title == null ? value : title) + '">' + esc(value) + '</b>' + (hint ? '<em>' + esc(hint) + '</em>' : '') + '</div>';
  }
  function renderConfigNode() {
    var box = byId("cfgNode");
    if (!box) return;
    var C = state.config, S = state.status;
    if (!C) {
      if (state.configError && !state.configLoading) {
        box.innerHTML = stateBlockHtml("error", "i-alert", "读取服务器配置失败", state.configError.message, { act: "retry-config", label: "重试" });
      } else {
        box.innerHTML = stateBlockHtml("loading", "", "正在读取服务器配置…", "GET /api/config · 配置只保存在服务器，客户端只读。", null);
      }
      return;
    }
    var c = C.config, s = C.server;
    var host = s.host || "服务器尚未配置";
    var cfgVer = fmtVersion(c.configVersion != null ? c.configVersion : (S && S.configVersion), "cfg");
    var rulesVer = fmtVersion(c.rulesVersion != null ? c.rulesVersion : (S && S.rulesVersion), "v");
    var rulesCount = S ? S.rulesCount : (state.rules ? state.rules.count : null);
    var html = "";
    if (state.configError) html += '<div class="stale-note"><svg class="ic" aria-hidden="true"><use href="#i-alert"/></svg><span>刷新失败：' + esc(state.configError.message) + '。下面显示的是上次读取的配置。</span></div>';
    html += '<div class="node-head">' +
      '<span class="node-icon"><svg class="ic" aria-hidden="true"><use href="#i-server"/></svg></span>' +
      '<div class="node-title"><div class="kicker">SERVER NODE</div><h2 title="' + esc(host) + '">' + esc(host) + '</h2><p>端口 ' + esc(s.port ? String(s.port) : "—") + ' · TLS · 证书指纹固定</p></div>' +
      '<span class="online-pill" id="cfgOnline"><i></i>在线</span>' +
      '</div>';
    html += '<div class="node-meta"><span>主通道 01</span><span id="cfgMetaTime">—</span><span id="cfgMetaCfg">—</span><span id="cfgMetaRules">—</span></div>';
    html += '<div class="section-label"><span>服务器保存的配置</span><em><svg class="ic" aria-hidden="true"><use href="#i-lock"/></svg>只读 · 由服务器管理</em></div>';
    html += '<div class="config-grid">' +
      configCellHtml("默认模式", fmtMode(c.defaultMode, true), "连接时由服务器下发", false) +
      configCellHtml("允许端口", fmtPorts(c.ports), "所有域名规则共用", true) +
      configCellHtml("最大并发", fmtNumOrDash(c.maxConnections), "服务器端限制", false) +
      configCellHtml("空闲超时", fmtMillis(c.idleMs), "服务端 / 通道共用（idleMs）", false) +
      configCellHtml("建连超时", fmtMillis(c.connectMs), "单次连接建立的等待上限（connectMs）", false) +
      configCellHtml("帧大小上限", fmtBytes(c.frameBytes), "单帧负载上限（frameBytes）", false) +
      configCellHtml("规则版本", rulesVer + (rulesCount !== null && Number.isFinite(Number(rulesCount)) ? " · " + fmtCount(rulesCount) + " 条" : ""), "热更新 · 所有通道", true) +
      configCellHtml("配置版本", cfgVer, "服务器保存的当前版本", true) +
      '</div>';
    html += '<div class="section-label"><span>握手与设备身份</span><em><svg class="ic" aria-hidden="true"><use href="#i-lock"/></svg>服务器下发</em></div>';
    html += '<div class="config-grid sec-grid">' +
      configCellHtml("传输与校验", "TLS · 证书指纹固定", "不安装 CA 根证书", false) +
      configCellHtml("证书指纹", s.tlsPinMasked || "—", "固定校验，不跟随系统信任（tlsPinMasked）", true) +
      configCellHtml("节点地址", s.host ? (s.host + ":" + s.port) : "—", "来自 GET /api/config 的 server", true) +
      configCellHtml("本机角色", "只读客户端", C.local.storesRules ? "local.storesRules = true" : "不保存规则或配置副本", false) +
      '</div>';
    if (C.local.configPath) {
      html += '<div class="local-path"><svg class="ic" aria-hidden="true"><use href="#i-file"/></svg><span>本机连接信息保存在 <code>' + esc(C.local.configPath) + '</code>（仅连接信息，不含规则或配置副本）。</span></div>';
    }
    html += '<div class="readonly-note"><svg class="ic" aria-hidden="true"><use href="#i-info"/></svg><span>本客户端不写本地规则或配置副本。要修改默认模式、端口、并发等配置，请在服务器端管理；分流规则可在「分流规则」页增删，由服务器保存并热更新。</span></div>';
    box.innerHTML = html;
  }
  function updateConfigLive() {
    if (state.page !== "config" || !state.config) return;
    var S = state.status, C = state.config;
    var online = byId("cfgOnline");
    if (online) {
      var on = S ? S.server.online : C.server.online;
      online.className = "online-pill" + (on ? "" : " off");
      online.innerHTML = "<i></i>" + (on ? "在线" : "离线");
    }
    var t = byId("cfgMetaTime");
    if (t) t.textContent = S ? (S.connected ? "已连接 " + fmtDuration(S.connectedSeconds) : (S.state === "connecting" ? "正在连接…" : (S.state === "error" ? "连接异常" : "未连接"))) : "未连接";
    var cf = byId("cfgMetaCfg");
    if (cf) cf.textContent = "配置版本 " + fmtVersion(C.config.configVersion != null ? C.config.configVersion : (S && S.configVersion), "cfg");
    var rf = byId("cfgMetaRules");
    if (rf) rf.textContent = "规则 " + fmtVersion(C.config.rulesVersion != null ? C.config.rulesVersion : (S && S.rulesVersion), "v") + " · " + fmtCount(S ? S.rulesCount : (state.rules ? state.rules.count : 0)) + " 条";
    var sec = byId("cfgHeadNoteText");
    if (sec && !state.configError && C.server.host) {
      var note = byId("cfgHeadNote");
      if (note && !note.classList.contains("is-ok")) { note.classList.remove("is-off", "is-err"); note.classList.add("is-ok"); }
      sec.textContent = "配置已同步 · " + fmtVersion(C.config.configVersion != null ? C.config.configVersion : (S && S.configVersion), "cfg");
    }
  }

  /* ===================================================================
     13. 渲染 —— 通道页
     =================================================================== */
  function labelChannelKind(kind) {
    var k = String(kind || "").toLowerCase();
    if (/^(main|primary|windows|local)$/.test(k)) return "主通道 · 本机接管";
    if (/^(app|application|external|client)$/.test(k)) return "应用会话";
    return kind || "—";
  }
  function labelChannelMode(mode) {
    var m = String(mode || "").toLowerCase();
    if (m === "smart") return "智能";
    if (m === "global") return "全局";
    return mode || "—";
  }
  function labelChannelStatus(status) {
    var s = String(status || "").toLowerCase();
    if (!s) return "—";
    if (/^(online|connected|active|ok|running|open|ready)$/.test(s)) return "在线";
    if (/^(idle|authorized|auth|空闲)$/.test(s)) return "空闲";
    if (/^(pending|waiting|connecting|握手)$/.test(s)) return "等待握手";
    if (/^(offline|disconnected|closed|inactive)$/.test(s)) return "离线";
    if (/^(error|failed|denied|revoked)$/.test(s)) return "异常";
    return status;
  }
  function channelStateClass(status) {
    var s = String(status || "").toLowerCase();
    if (/^(online|connected|active|ok|running|open|ready)$/.test(s)) return "on";
    if (/^(idle|authorized|auth|pending|waiting|connecting|空闲|握手)$/.test(s)) return "idle";
    if (/^(error|failed|denied|revoked)$/.test(s)) return "err";
    return "off";
  }
  function renderChannels() {
    renderChannelsHead();
    renderChannelRows();
    renderSharedChips();
    renderHandshakeLog();
  }
  function renderChannelsHead() {
    var c = state.channels, S = state.status;
    var api = c.apiVersion ? c.apiVersion.replace(/^api\s*/i, "") : "v2";
    setText("chHeadPill", "API " + api);
    setText("apiVerRow", api);
    var line1 = c.loaded ? (c.items.length + " 条通道") : (c.error ? "通道列表不可用" : "正在读取通道…");
    var line2 = S ? ("共享服务器 " + fmtVersion(S.rulesVersion, "v") + " 规则 · 配置 " + fmtVersion(S.configVersion, "cfg")) : "共享服务器规则与配置";
    var note = byId("chHeadNote");
    if (note) note.innerHTML = esc(line1) + "<br>" + esc(line2);
    setText("chCountTag", c.loaded ? (c.items.length + " 条") : "— 条");
  }
  function channelRowHtml(ch, idx) {
    var kind = String(ch.kind || "");
    var kl = kind.toLowerCase();
    var isMain = /main|primary|windows/.test(kl) || /主通道/.test(ch.name);
    var iconCls = isMain ? "blue" : (idx % 2 ? "violet" : "amber");
    var iconId = isMain ? "i-monitor" : (/app|channel|session/.test(kl) ? "i-channels" : "i-link");
    var stCls = channelStateClass(ch.status);
    return '<div class="channel-row">' +
      '<div class="channel-name"><span class="ch-ic ' + iconCls + '"><svg class="ic" aria-hidden="true"><use href="#' + iconId + '"/></svg></span>' +
      '<div class="ch-name-text"><b title="' + esc(ch.name) + '">' + esc(ch.name || "未命名通道") + '</b><em title="' + esc("channel_id " + (ch.id || "—")) + '">' + esc("id " + (ch.id || "—")) + '</em></div></div>' +
      '<span title="' + esc(kind) + '">' + esc(labelChannelKind(kind)) + '</span>' +
      '<span title="' + esc(ch.mode) + '">' + esc(labelChannelMode(ch.mode)) + '</span>' +
      '<span class="state ' + stCls + '" title="' + esc(ch.status) + '"><i></i>' + esc(labelChannelStatus(ch.status)) + '</span>' +
      '<span class="ch-detail" title="' + esc(ch.detail) + '">' + esc(ch.detail || "—") + '</span>' +
      '</div>';
  }
  function renderChannelRows() {
    var el = byId("channelRows");
    if (!el) return;
    var c = state.channels;
    var sig = c.items.map(function (it) { return [it.id, it.name, it.kind, it.mode, it.status, it.detail].join("~"); }).join("|") + "|" + (c.loading ? "L" : "") + "|" + (c.error ? "E" + c.error.message : "") + "|" + (c.loaded ? "K" : "");
    if (sig === state._chRowsSig) return;
    state._chRowsSig = sig;
    if (c.error && !c.loaded) {
      el.innerHTML = stateBlockHtml("error", "i-alert", "读取通道列表失败", c.error.message, { act: "retry-channels", label: "重试" });
      return;
    }
    if (!c.loaded) {
      el.innerHTML = stateBlockHtml("loading", "", "正在读取通道…", "GET /api/channels · API " + (c.apiVersion ? c.apiVersion : "v2"), null);
      return;
    }
    if (!c.items.length) {
      el.innerHTML = stateBlockHtml("", "i-channels", "服务器还没有返回通道", "连接成功后，Windows 主通道与外部应用会话会显示在这里。", null);
      return;
    }
    el.innerHTML = c.items.map(channelRowHtml).join("");
  }
  function renderSharedChips() {
    var el = byId("sharedChips");
    if (!el) return;
    var items = state.channels.items;
    if (!items.length) { el.innerHTML = '<span>暂无通道</span>'; return; }
    el.innerHTML = items.map(function (ch) { return '<span title="' + esc(ch.name) + '">' + esc(ch.name || ("通道 " + ch.id)) + '</span>'; }).join("");
  }
  function renderHandshakeLog() {
    var el = byId("hsLog");
    if (!el) return;
    var list = (state.events || []).filter(function (e) { return e.cat === "handshake"; }).slice(0, 6);
    var sig = list.map(function (e) { return e.timeText + "~" + e.text; }).join("|") + "|" + (state.events.length ? "E" : "0");
    if (sig === state._hsSig) return;
    state._hsSig = sig;
    if (!list.length) {
      el.innerHTML = stateBlockHtml("", "i-link", "暂无握手事件", "主通道或应用通道完成握手后，会显示在这里。", null);
      return;
    }
    el.innerHTML = list.map(function (ev) {
      var tagCls = /失败|错误|拒绝|超时|异常/.test(ev.text) ? "idle" : (/成功|通过|完成/.test(ev.text) ? "ok" : (/等待|授权|空闲/.test(ev.text) ? "idle" : "info"));
      var tagText = tagCls === "ok" ? "握手" : (tagCls === "idle" ? "通道" : "握手");
      return '<div><time>' + esc(ev.timeText) + '</time><span class="hs-tag ' + tagCls + '">' + tagText + '</span><p>' + esc(ev.text) + '</p></div>';
    }).join("");
  }

  /* ===================================================================
     14. 渲染 —— 活动页
     =================================================================== */
  function renderActivity() {
    renderActivityTabs();
    renderActivitySide();
    renderActivityList();
  }
  function renderActivityTabs() {
    var counts = { all: state.events.length, rule: 0, route: 0, handshake: 0, system: 0 };
    (state.events || []).forEach(function (e) { if (counts[e.cat] != null) counts[e.cat]++; });
    all("#actTabs [data-tab]").forEach(function (btn) {
      var tab = btn.getAttribute("data-tab");
      var on = tab === state.activityTab;
      btn.classList.toggle("active", on);
      btn.setAttribute("aria-selected", on ? "true" : "false");
      var em = btn.querySelector("em");
      if (em) em.textContent = String(counts[tab] || 0);
    });
  }
  function actRowHtml(ev) {
    return '<div class="act-row"><time>' + esc(ev.timeText) + '</time><span class="act-tag ' + esc(ev.cat) + '">' + esc(CAT_LABELS[ev.cat] || "系统") + '</span><p>' + esc(ev.text) + '</p></div>';
  }
  function renderActivityList() {
    var el = byId("actList"), foot = byId("actFootLeft");
    if (!el || !foot) return;
    var q = state.activityQuery.trim().toLowerCase();
    var events = state.events || [];
    var list = events.filter(function (e) {
      if (state.activityTab !== "all" && e.cat !== state.activityTab) return false;
      if (!q) return true;
      return e.text.toLowerCase().indexOf(q) >= 0 || e.type.toLowerCase().indexOf(q) >= 0 || e.cat.indexOf(q) >= 0;
    });
    var first = events[0], last = events[events.length - 1];
    var sig = [state.activityTab, q, events.length, first ? first.timeText + first.text : "", last ? last.timeText + last.text : "",
      state.activityLoadingUi ? "L" : "", state.eventsFromApi ? "A" : "S", state.activityError ? "E" + state.activityError.message : ""].join("|");
    if (sig === state._actSig) { renderActivityTabs(); return; }
    state._actSig = sig;
    var prevScroll = el.scrollTop;
    if (!events.length && state.activityLoadingUi) {
      el.innerHTML = activitySkeletonHtml();
      foot.textContent = "正在读取活动…";
    } else if (!events.length && state.activityError) {
      el.innerHTML = stateBlockHtml("error", "i-alert", "读取活动失败", state.activityError.message, { act: "retry-activity", label: "重试" });
      foot.textContent = "没有可显示的事件";
    } else if (!events.length) {
      el.innerHTML = stateBlockHtml("", "i-activity", "暂无活动事件", "连接、规则变更、握手与路由事件会显示在这里。", null);
      foot.textContent = "共 0 条事件 · 实时更新";
    } else if (!list.length) {
      el.innerHTML = stateBlockHtml("", "i-search", "没有符合筛选条件的事件", "试试切换事件类型或清空过滤关键词。", null);
      foot.textContent = "筛选 0 / 共 " + events.length + " 条事件";
    } else {
      el.innerHTML = list.map(actRowHtml).join("");
      foot.textContent = (state.activityTab === "all" && !q) ? ("共 " + events.length + " 条事件 · 实时更新") : ("筛选 " + list.length + " / 共 " + events.length + " 条事件");
    }
    el.scrollTop = prevScroll;
    renderActivityTabs();
  }
  function renderActivitySide() {
    if (!byId("todayTunnel")) return;
    var S = state.status;
    var connected = !!(S && S.connected);
    var tun = connected ? S.tunneledConnections : 0;
    var dir = connected ? S.directConnections : 0;
    var total = tun + dir;
    setText("todayTunnel", fmtCount(tun));
    setText("todayDirect", fmtCount(dir));
    var ratio = total > 0 ? Math.max(0, Math.min(100, Math.round((tun / total) * 100))) : 0;
    var bar = byId("todayRatioBar");
    if (bar) bar.style.width = ratio + "%";
    setText("todayRatioText", total > 0 ? (ratio + "% 的活动连接进入服务器；其余保持本机直连。") : (connected ? "当前没有活动连接，分流比例暂不可用。" : "连接建立后显示分流比例。"));
    setText("syncConfig", S ? fmtVersion(S.configVersion, "cfg") : "—");
    setText("syncRules", S ? (fmtVersion(S.rulesVersion, "v") + " · " + fmtCount(S.rulesCount) + " 条") : "—");
    var srvText = (S && S.server.host) ? (S.server.host + (S.server.port ? ":" + S.server.port : "") + " · " + (S.server.online ? "在线" : "离线")) : (S ? "未配置" : "—");
    var srvEl = byId("syncServer");
    if (srvEl) { srvEl.textContent = srvText; srvEl.title = srvText; }
    var hot = hotEvents();
    setText("syncLastHot", hot.length ? hot[0].timeText : "—");
  }

  /* ===================================================================
     15. 渲染 —— 偏好页
     =================================================================== */
  function renderPreferences() {
    if (!byId("themeLight")) return;
    var theme = state.theme;
    [["themeLight", "light"], ["themeDark", "dark"]].forEach(function (pair) {
      var el = byId(pair[0]);
      if (!el) return;
      var on = theme === pair[1];
      el.classList.toggle("selected", on);
      el.setAttribute("aria-checked", on ? "true" : "false");
      el.disabled = !!state.themePending;
    });
    var label = theme === "dark" ? "暗色" : "浅色";
    setText("prefCurrentTheme", label);
    var note = byId("themeNote"), noteText = byId("themeNoteText");
    if (note && noteText) {
      note.classList.remove("is-ok", "is-err");
      if (state.themePending) {
        noteText.textContent = "正在保存主题偏好：POST /api/preferences {theme:" + (state.themePending === "dark" ? '"dark"' : '"light"') + "}…";
      } else if (state.themeNotice === "ok") {
        note.classList.add("is-ok");
        noteText.textContent = "已切换到" + label + "主题，并已保存到本机服务。";
      } else if (state.themeNotice === "err") {
        note.classList.add("is-err");
        noteText.textContent = "主题保存失败：" + (state.themeNoticeMsg || "未知错误") + "。已恢复为上一个主题。";
      } else {
        noteText.textContent = "当前主题：" + label + "。主题保存在本机服务，重启后由 /api/status.theme 恢复。";
      }
    }
    var S = state.status;
    var host = (S && S.server.host) ? (S.server.host + (S.server.port ? ":" + S.server.port : "")) : "未配置";
    var srcEl = byId("aboutSource");
    if (srcEl) { srcEl.textContent = "服务器 " + host; srcEl.title = host; }
    setText("aboutTheme", "Relay Air · " + label);
    setText("aboutMode", S ? (fmtMode(S.mode, true) + (S.connected ? " · 已连接" : (S.state === "error" ? " · 连接异常" : " · 未连接"))) : "—");
    setText("aboutRules", S ? (fmtVersion(S.rulesVersion, "v") + " · " + fmtCount(S.rulesCount) + " 条") : "—");
    var qb = byId("quitBtn");
    if (qb) qb.disabled = !!state.busy.quit;
    setText("quitBtnText", state.busy.quit ? "正在退出…" : "退出 ShadowRelay");
  }

  /* ===================================================================
     16. 渲染 —— 首次启用 / 未配置引导页
     =================================================================== */
  function renderSetup(S) {
    if (!byId("setupTitle")) return;
    var checks = [
      { id: "chkAdmin", ok: S ? S.admin : null, text: !S ? "正在检测…" : (S.admin ? "已以管理员身份运行" : "当前不是管理员：需要管理员权限启用 Wintun 并接管系统路由") },
      { id: "chkServer", ok: S ? S.serverConfigured : null, text: !S ? "正在检测…" : (S.serverConfigured ? ("已读取服务器连接配置：" + (S.server.host || "已配置") + (S.server.port ? ":" + S.server.port : "")) : "尚未配置服务器：导入 bootstrap JSON，或在下方手动填写连接信息") },
      { id: "chkEngine", ok: S ? S.engineAvailable : null, text: !S ? "正在检测…" : (S.engineAvailable ? "Wintun 虚拟网卡与 Windows VPN 服务可用" : "接管引擎不可用：请确认已安装 Wintun，并尝试以管理员身份重新启动") }
    ];
    checks.forEach(function (c) {
      var el = byId(c.id);
      if (!el) return;
      el.classList.toggle("ok", c.ok === true);
      el.classList.toggle("bad", c.ok === false);
      setText(c.id + "Text", c.text);
      var ic = el.querySelector(".check-ic");
      var stateKey = c.ok === false ? "bad" : (c.ok === true ? "ok" : "wait");
      if (ic && ic.getAttribute("data-state") !== stateKey) {
        ic.setAttribute("data-state", stateKey);
        ic.innerHTML = '<svg class="ic" aria-hidden="true"><use href="#' + (c.ok === false ? "i-close" : (c.ok === true ? "i-check" : "i-info")) + '"/></svg>';
      }
    });
    var title = "启用 Windows VPN 接管";
    var desc = "还需要完成下面的检查项，ShadowRelay 才能接管这台电脑的流量。所有步骤只发生在首次启用或修复时。";
    if (S) {
      var issues = setupIssues(S);
      if (issues.length === 1) {
        if (issues[0] === "admin") { title = "需要管理员权限"; desc = "当前不是以管理员身份运行。请点击「重新以管理员启动」，在 Windows UAC 提示中确认后回到本页；页面会自动重新检测。"; }
        else if (issues[0] === "server") { title = "配置服务器连接"; desc = "还没有服务器连接信息。导入管理员提供的 bootstrap JSON，或在下方手动填写服务器地址、端口与凭据。"; }
        else { title = "接管引擎不可用"; desc = "Wintun 虚拟网卡或 Windows VPN 服务未能初始化。请确认已安装 Wintun，然后以管理员身份重新启动。"; }
      } else if (issues.length > 1) {
        title = "完成首次启用";
        desc = "还有 " + issues.length + " 项检查未通过：请按下面的步骤补齐（管理员授权、服务器配置、接管引擎）。全部通过后会自动进入连接页。";
      }
    } else {
      title = "正在检测启用条件…";
      desc = "正在读取 /api/status；检测完成后会在这里显示还需要补齐的步骤。";
    }
    setText("setupTitle", title);
    setText("setupDesc", desc);
    var fact = byId("setupFactServer");
    if (fact) {
      var factText = (S && S.serverConfigured && S.server.host) ? ("服务器 " + S.server.host) : "服务器未配置";
      if (fact.textContent !== factText) { fact.innerHTML = "<i></i>" + esc(factText); }
      fact.title = factText;
    }
    var elev = byId("elevateBtn");
    if (elev) elev.disabled = !!state.busy.elevate || !S || state.authError != null;
    setText("elevateBtnText", state.busy.elevate ? "正在请求管理员权限…" : ((S && S.admin) ? "重新以管理员启动" : "以管理员身份重新启动"));
    var recheck = byId("setupRecheckBtn");
    if (recheck) recheck.disabled = !!state.busy.recheck || !!state.authError;
    setText("setupRecheckText", state.busy.recheck ? "检测中…" : "重新检测");
    var bSub = byId("bootstrapSubmitBtn");
    if (bSub) { bSub.disabled = !!state.busy.bootstrap || !state.setup.bootstrapContent.trim(); }
    setText("bootstrapSubmitText", state.busy.bootstrap ? "正在导入…" : "导入并应用");
    var cBtn = byId("connectionSubmitBtn");
    if (cBtn) cBtn.disabled = !!state.busy.connection;
    setText("connectionSubmitText", state.busy.connection ? "正在保存…" : "保存并应用");
  }
  function setSetupMsg(el, text, kind) {
    if (!el) return;
    el.textContent = text || "";
    el.className = "setup-msg" + (kind ? " " + kind : "");
  }
  function setElevateResult(kind, text) {
    var el = byId("elevateMsg");
    if (!el) return;
    el.hidden = false;
    el.className = "setup-result " + (kind === "error" ? "error" : "ok");
    el.textContent = text;
  }
  function readTextFile(file) {
    if (file && typeof file.text === "function") return file.text();
    return new Promise(function (resolve, reject) {
      try {
        var fr = new FileReader();
        fr.onload = function () { resolve(String(fr.result == null ? "" : fr.result)); };
        fr.onerror = function () { reject(new Error("读取失败")); };
        fr.readAsText(file);
      } catch (e) { reject(e); }
    });
  }

  /* ===================================================================
     17. Toast 与确认弹层
     =================================================================== */
  function toast(message, kind, ms) {
    var stack = byId("toastStack");
    if (!stack) return;
    var k = kind === "success" ? "success" : (kind === "error" ? "error" : "info");
    var icon = k === "success" ? "i-check" : (k === "error" ? "i-alert" : "i-info");
    var el = document.createElement("div");
    el.className = "toast " + k;
    el.setAttribute("role", k === "error" ? "alert" : "status");
    el.innerHTML = '<span class="toast-ic"><svg class="ic" aria-hidden="true"><use href="#' + icon + '"/></svg></span><span class="toast-text"></span><button type="button" class="toast-x" aria-label="关闭提示">×</button>';
    el.querySelector(".toast-text").textContent = String(message == null ? "" : message);
    function close() { if (el.parentNode) el.parentNode.removeChild(el); }
    el.querySelector(".toast-x").addEventListener("click", close);
    stack.appendChild(el);
    while (stack.children.length > 4) stack.removeChild(stack.firstChild);
    setTimeout(close, ms || (k === "error" ? 6000 : 3500));
  }
  function confirmDialog(opts) {
    return new Promise(function (resolve) {
      var root = byId("modalRoot");
      if (!root) { resolve(false); return; }
      var prevFocus = document.activeElement;
      root.innerHTML = '<div class="modal-backdrop" data-modal="cancel"></div>' +
        '<div class="modal" role="dialog" aria-modal="true" aria-labelledby="modalTitle" aria-describedby="modalText">' +
        '<div class="modal-ic" aria-hidden="true"><svg class="ic"><use href="#' + esc(opts.icon || "i-alert") + '"/></svg></div>' +
        '<h3 id="modalTitle"></h3><p id="modalText"></p>' +
        '<div class="modal-actions"><button type="button" class="btn outline" data-modal="cancel"></button><button type="button" class="btn ' + (opts.danger ? "danger" : "blue") + '" data-modal="ok"></button></div>' +
        '</div>';
      root.hidden = false;
      root.querySelector("#modalTitle").textContent = opts.title || "确认操作";
      root.querySelector("#modalText").textContent = opts.text || "";
      var cancelBtn = root.querySelector('.modal-actions [data-modal="cancel"]'), okBtn = root.querySelector('.modal-actions [data-modal="ok"]');
      cancelBtn.textContent = opts.cancelText || "取消";
      okBtn.textContent = opts.confirmText || "确认";
      function finish(val) {
        document.removeEventListener("keydown", onKey, true);
        root.hidden = true; root.innerHTML = "";
        if (prevFocus && typeof prevFocus.focus === "function") { try { prevFocus.focus(); } catch (e) { /* ignore */ } }
        resolve(val);
      }
      function onKey(ev) {
        if (ev.key === "Escape") { ev.preventDefault(); finish(false); }
        else if (ev.key === "Tab") {
          var f = [cancelBtn, okBtn];
          var idx = f.indexOf(document.activeElement);
          ev.preventDefault();
          f[(idx + (ev.shiftKey ? -1 : 1) + f.length) % f.length].focus();
        }
      }
      root.addEventListener("click", function onClick(ev) {
        var t = ev.target instanceof Element ? ev.target.closest("[data-modal]") : null;
        if (!t) return;
        root.removeEventListener("click", onClick);
        finish(t.getAttribute("data-modal") === "ok");
      });
      document.addEventListener("keydown", onKey, true);
      okBtn.focus();
    });
  }

  /* ===================================================================
     18. 交互动作
     =================================================================== */
  function handleConnectClick() {
    var S = state.status;
    if (!S || state.busy.connect) return;
    if (S.state === "connecting" || S.state === "disconnecting") return;
    state.busy.connect = true;
    renderConnect(S);
    var p;
    if (S.connected) {
      p = request("POST", "/api/disconnect", {}, { timeout: REQ_TIMEOUT }).then(function (resp) {
        toast((resp && resp.message) || "正在断开 VPN…", "info", 2500);
      }, function (err) {
        toast("断开失败：" + (err.message || "请求失败"), "error");
      });
    } else {
      p = request("POST", "/api/connect", { mode: S.mode }, { timeout: REQ_TIMEOUT }).then(function (resp) {
        toast((resp && resp.message) || "正在连接 VPN…", "info", 2500);
      }, function (err) {
        toast("连接失败：" + (err.message || "请求失败"), "error");
      });
    }
    p.then(function () {
      state.busy.connect = false;
      invalidateData();
      pollNow();
      if (state.page === "connect") renderConnect(state.status);
    });
  }
  function switchMode(mode) {
    mode = normalizeMode(mode);
    var S = state.status;
    if (!S || state.busy.mode || state.busy.connect) return;
    if (S.mode === mode) return;
    if (needsSetup(S)) { navigate("connect"); return; }
    if (S.state === "connecting" || S.state === "disconnecting") { toast("正在切换连接状态，请稍后再切换模式。", "info", 2500); return; }
    state.busy.mode = true;
    if (state.page === "connect") renderConnect(S);
    request("POST", "/api/mode", { mode: mode }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      toast((resp && resp.message) || ("已切换到" + fmtMode(mode, true)), "success", 2500);
      invalidateData();
    }, function (err) {
      toast("切换模式失败：" + (err.message || "请求失败"), "error");
    }).then(function () {
      state.busy.mode = false;
      pollNow();
      if (state.page === "connect") renderConnect(state.status);
    });
  }
  function chooseTheme(theme) {
    theme = normalizeTheme(theme);
    if (state.themePending || theme === state.theme) return;
    var prev = state.theme;
    state.themePending = theme;
    state.themeNotice = ""; state.themeNoticeMsg = "";
    applyTheme(theme);
    renderPreferences();
    request("POST", "/api/preferences", { theme: theme }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      state.themePending = null;
      var saved = normalizeTheme(resp && resp.theme ? resp.theme : theme);
      applyTheme(saved);
      state.themeNotice = "ok"; state.themeNoticeMsg = "";
      toast("已切换到" + (saved === "dark" ? "暗色" : "浅色") + "主题" + ((resp && resp.message) ? " · " + resp.message : ""), "success");
      renderPreferences();
      pollNow();
    }, function (err) {
      state.themePending = null;
      state.themeNotice = "err";
      state.themeNoticeMsg = err.message || "请求失败";
      applyTheme(prev);
      toast("主题保存失败：" + (err.message || "请求失败") + "，已恢复为" + (prev === "dark" ? "暗色" : "浅色") + "主题。", "error");
      renderPreferences();
    });
  }
  function submitAddRule() {
    if (state.busy.add || state.rulesPending) return;
    var input = byId("addRuleInput");
    if (!input) return;
    var domain = input.value.trim().toLowerCase();
    if (!domain) {
      setRulesFlash("error", "请输入要添加的域名", "例如 fanbox.cc；只会提交给服务器，本机不保存规则副本。");
      input.focus();
      return;
    }
    if (/\s/.test(domain) || /[:/\\]/.test(domain)) {
      setRulesFlash("error", "域名格式不正确", "请输入纯域名（例如 fanbox.cc），不要包含 http://、端口或路径。");
      input.focus();
      return;
    }
    state.rulesPending = "add"; state.busy.add = true;
    renderRulesList(); renderAddRuleBusy();
    request("POST", "/api/rules/add", { domain: domain }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      var rulesRaw = resp && resp.data ? resp.data : (resp && resp.rules ? resp.rules : null);
      if (rulesRaw) { state.rules = normalizeRules(rulesRaw); state.rulesAt = Date.now(); state.rulesError = null; state.rulesFailAt = 0; }
      var added = domain;
      if (state.rules && state.rules.domains.indexOf(domain) < 0) {
        var match = state.rules.domains.filter(function (d) { var s = d.toLowerCase(); return s === domain || s === "*." + domain || ("*." + s) === domain; })[0];
        if (match) added = match;
      }
      state.rulesAdded[added] = true;
      input.value = "";
      var verText = state.rules ? fmtVersion(state.rules.version, "v") : "—";
      setRulesFlash("ok", added + " 已保存到服务器", ((resp && resp.message) ? resp.message + " · " : "") + "服务器 " + verText + " · " + fmtClock(new Date()));
      toast(added + " 已保存到服务器并热更新", "success", 3000);
      invalidateData();
      loadActivity({ force: true, silent: true });
      pollNow();
      if (!rulesRaw) loadRules({ force: true, silent: true });
    }, function (err) {
      setRulesFlash("error", "添加失败 · 服务器规则未改变", (err.message || "请求失败") + "。输入内容已保留，可以修改后重试。");
      toast("添加失败：" + (err.message || "请求失败"), "error");
    }).then(function () {
      state.rulesPending = null; state.busy.add = false;
      renderRulesList(); renderAddRuleBusy();
      if (state.page === "rules") renderRulesHead();
    });
  }
  function removeRule(domain) {
    domain = String(domain || "");
    if (!domain) return;
    if (state.busy.add || (state.rulesPendingRemove && state.rulesPendingRemove[domain])) return;
    state.rulesPendingRemove[domain] = true;
    renderRulesList(); renderAddRuleBusy();
    request("POST", "/api/rules/remove", { domain: domain }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      var rulesRaw = resp && resp.data ? resp.data : (resp && resp.rules ? resp.rules : null);
      if (rulesRaw) { state.rules = normalizeRules(rulesRaw); state.rulesAt = Date.now(); state.rulesError = null; state.rulesFailAt = 0; }
      else if (state.rules) {
        state.rules = normalizeRules({
          version: state.rules.version, domains: state.rules.domains.filter(function (d) { return d !== domain; }),
          ports: state.rules.ports, count: Math.max(0, state.rules.count - 1), source: state.rules.source
        });
      }
      delete state.rulesAdded[domain];
      var verText = state.rules ? fmtVersion(state.rules.version, "v") : "—";
      setRulesFlash("ok", "已从服务器移除 " + domain, ((resp && resp.message) ? resp.message + " · " : "") + "服务器 " + verText + " · " + fmtClock(new Date()));
      toast(domain + " 已从服务器移除并热更新", "success", 3000);
      invalidateData();
      loadActivity({ force: true, silent: true });
      pollNow();
      if (!rulesRaw) loadRules({ force: true, silent: true });
    }, function (err) {
      setRulesFlash("error", "移除 " + domain + " 失败 · 规则仍在服务器", (err.message || "请求失败") + "。列表未改动，可以稍后重试。");
      toast("移除失败：" + (err.message || "请求失败"), "error");
    }).then(function () {
      delete state.rulesPendingRemove[domain];
      renderRulesList(); renderAddRuleBusy();
      if (state.page === "rules") renderRulesHead();
    });
  }
  function handleElevate() {
    if (state.busy.elevate) return;
    state.busy.elevate = true;
    renderSetup(state.status);
    request("POST", "/api/elevate", {}, { timeout: REQ_TIMEOUT }).then(function (resp) {
      var msg = (resp && resp.message) || "已请求以管理员身份重新启动，请在 UAC 提示中确认。";
      setElevateResult("ok", msg + " 若服务重启，本页会自动重新检测并在条件满足后进入连接页。");
      toast(msg, "success", 5000);
      invalidateData(); pollNow();
      setTimeout(function () { pollNow(); }, 1500);
      setTimeout(function () { pollNow(); }, 3500);
    }, function (err) {
      var msg = (err && err.message) || "请求失败";
      setElevateResult("error", "无法自动请求管理员权限：" + msg + " 请手动右键 ShadowRelay 图标，选择「以管理员身份运行」，然后回到本页点击「重新检测」。");
      toast("管理员授权请求失败：" + msg, "error");
    }).then(function () {
      state.busy.elevate = false;
      if (state.page === "setup") renderSetup(state.status);
    });
  }
  function handleBootstrapPick() {
    var input = byId("bootstrapFile");
    if (input) { input.value = ""; input.click(); }
  }
  function handleBootstrapFileChange(ev) {
    var file = ev.target.files && ev.target.files[0];
    var msgEl = byId("bootstrapMsg"), nameEl = byId("bootstrapFileName");
    state.setup.bootstrapContent = ""; state.setup.bootstrapName = "";
    if (!file) {
      if (nameEl) { nameEl.textContent = "尚未选择文件"; nameEl.classList.remove("has-file"); nameEl.removeAttribute("title"); }
      renderSetup(state.status);
      return;
    }
    if (file.size > 1048576) {
      if (nameEl) { nameEl.textContent = file.name; nameEl.classList.remove("has-file"); nameEl.title = file.name; }
      setSetupMsg(msgEl, "文件过大（超过 1 MB），请确认选择的是 bootstrap JSON 文件。", "error");
      renderSetup(state.status);
      return;
    }
    readTextFile(file).then(function (text) {
      state.setup.bootstrapContent = String(text == null ? "" : text);
      state.setup.bootstrapName = file.name;
      if (nameEl) {
        nameEl.textContent = file.name + " · " + fmtBytes(file.size);
        nameEl.classList.toggle("has-file", state.setup.bootstrapContent.trim() !== "");
        nameEl.title = file.name;
      }
      var ok = state.setup.bootstrapContent.trim() !== "";
      setSetupMsg(msgEl, ok ? "已读取文件；点击「导入并应用」提交到本机服务（POST /api/bootstrap）。" : "文件内容为空，请重新选择。", ok ? "" : "error");
      renderSetup(state.status);
    }, function () {
      state.setup.bootstrapContent = ""; state.setup.bootstrapName = "";
      if (nameEl) { nameEl.textContent = "读取失败"; nameEl.classList.remove("has-file"); }
      setSetupMsg(msgEl, "读取文件失败，请重试。", "error");
      renderSetup(state.status);
    });
  }
  function handleBootstrapSubmit() {
    if (state.busy.bootstrap) return;
    var msgEl = byId("bootstrapMsg");
    var content = state.setup.bootstrapContent;
    if (!content || !content.trim()) {
      setSetupMsg(msgEl, "请先选择 bootstrap JSON 文件。", "error");
      return;
    }
    state.busy.bootstrap = true;
    renderSetup(state.status);
    request("POST", "/api/bootstrap", { content: content }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      var srv = resp && resp.server ? resp.server : null;
      var tail = (srv && srv.host) ? ("（" + srv.host + (srv.port ? ":" + srv.port : "") + "）") : "";
      setSetupMsg(msgEl, ((resp && resp.message) || "bootstrap 配置已导入并应用。") + tail, "ok");
      toast("bootstrap 配置已导入", "success", 3500);
      invalidateData(); pollNow();
    }, function (err) {
      setSetupMsg(msgEl, "导入失败：" + (err.message || "请求失败") + "。请检查文件内容后重试。", "error");
      toast("bootstrap 导入失败：" + (err.message || "请求失败"), "error");
    }).then(function () {
      state.busy.bootstrap = false;
      if (state.page === "setup") renderSetup(state.status);
    });
  }
  function handleConnectionSubmit(ev) {
    if (ev) ev.preventDefault();
    if (state.busy.connection) return;
    var msgEl = byId("connectionMsg");
    var hostEl = byId("srvHostInput"), portEl = byId("srvPortInput"), tokenEl = byId("srvTokenInput"), pinEl = byId("srvPinInput");
    var host = hostEl.value.trim();
    var portRaw = portEl.value.trim();
    var token = tokenEl.value.trim();
    var pin = pinEl.value.trim();
    if (!host) { setSetupMsg(msgEl, "请填写服务器地址 host。", "error"); hostEl.focus(); return; }
    if (/\s/.test(host) || /[:/]/.test(host)) { setSetupMsg(msgEl, "host 只填主机名或 IP，不要包含端口、http:// 或路径。", "error"); hostEl.focus(); return; }
    var port = Number(portRaw);
    if (!/^\d+$/.test(portRaw) || !Number.isInteger(port) || port < 1 || port > 65535) { setSetupMsg(msgEl, "端口 port 需要是 1–65535 的整数，例如 8443。", "error"); portEl.focus(); return; }
    state.busy.connection = true;
    renderSetup(state.status);
    request("POST", "/api/connection", { host: host, port: port, tlsCertSha256: pin, token: token }, { timeout: REQ_TIMEOUT }).then(function (resp) {
      setSetupMsg(msgEl, (resp && resp.message) || ("连接信息已保存：" + host + ":" + port), "ok");
      toast("服务器连接信息已保存", "success", 3500);
      tokenEl.value = "";
      invalidateData(); pollNow();
    }, function (err) {
      setSetupMsg(msgEl, "保存失败：" + (err.message || "请求失败"), "error");
      toast("连接信息保存失败：" + (err.message || "请求失败"), "error");
    }).then(function () {
      state.busy.connection = false;
      if (state.page === "setup") renderSetup(state.status);
    });
  }
  function handleSetupRecheck() {
    if (state.busy.recheck) return;
    state.busy.recheck = true;
    renderSetup(state.status);
    pollNow();
    setTimeout(function () {
      state.busy.recheck = false;
      if (state.page === "setup") renderSetup(state.status);
    }, 700);
  }
  function handleQuit() {
    if (state.busy.quit) return;
    confirmDialog({
      title: "退出 ShadowRelay？",
      text: "退出会断开 VPN 并恢复系统网络设置；下次打开应用后需要重新连接。",
      confirmText: "退出应用", cancelText: "取消", danger: true, icon: "i-power"
    }).then(function (ok) {
      if (!ok) return;
      state.busy.quit = true;
      renderPreferences();
      request("POST", "/api/quit", {}, { timeout: 8000 }).then(function (resp) {
        toast((resp && resp.message) || "已请求退出应用。", "info", 4500);
      }, function (err) {
        toast("退出失败：" + (err.message || "请求失败"), "error");
      }).then(function () {
        state.busy.quit = false;
        if (state.page === "preferences") renderPreferences();
      });
    });
  }
  function handleAction(act) {
    if (act === "retry-poll") {
      if (!MOCK && !state.token) return;
      startPolling();
      renderBanners();
      renderOfflineState();
    } else if (act === "retry-rules") {
      state.rulesError = null; loadRules({ force: true });
    } else if (act === "retry-config") {
      state.configError = null; loadConfig({ force: true });
    } else if (act === "retry-channels") {
      state.channels.error = null; state._chRowsSig = ""; loadChannels({ force: true });
    } else if (act === "retry-activity") {
      loadActivity({ force: true });
    } else if (act === "dismiss-error") {
      state.dismissedError = state.status ? state.status.error : "";
      renderBanners();
    }
  }

  /* ===================================================================
     19. 事件绑定与启动
     =================================================================== */
  function bindEvents() {
    /* 统一委托：导航、模式卡、移除规则、活动 Tab、主题选项、内联动作 */
    document.addEventListener("click", function (ev) {
      var t = ev.target instanceof Element ? ev.target : null;
      if (!t) return;
      var nav = t.closest("[data-nav]");
      if (nav) { ev.preventDefault(); navigate(nav.getAttribute("data-nav")); return; }
      var modeBtn = t.closest("[data-mode]");
      if (modeBtn) { switchMode(modeBtn.getAttribute("data-mode")); return; }
      var removeBtn = t.closest("[data-remove]");
      if (removeBtn) { removeRule(removeBtn.getAttribute("data-remove")); return; }
      var tabBtn = t.closest("#actTabs [data-tab]");
      if (tabBtn) { state.activityTab = tabBtn.getAttribute("data-tab"); state._actSig = ""; renderActivityList(); return; }
      var themeBtn = t.closest("[data-theme-choice]");
      if (themeBtn) { chooseTheme(themeBtn.getAttribute("data-theme-choice")); return; }
      var actionEl = t.closest("[data-action]");
      if (actionEl) { handleAction(actionEl.getAttribute("data-action")); return; }
    });

    var connectBtn = byId("connectBtn");
    if (connectBtn) connectBtn.addEventListener("click", handleConnectClick);

    var addForm = byId("addRuleForm");
    if (addForm) addForm.addEventListener("submit", function (ev) { ev.preventDefault(); submitAddRule(); });
    var rulesSearch = byId("rulesSearch");
    if (rulesSearch) rulesSearch.addEventListener("input", function () { state.rulesFilter = rulesSearch.value; renderRulesList(); });

    var actSearch = byId("actSearch");
    if (actSearch) actSearch.addEventListener("input", function () { state.activityQuery = actSearch.value; state._actSig = ""; renderActivityList(); });

    var pickBtn = byId("bootstrapPickBtn");
    if (pickBtn) pickBtn.addEventListener("click", handleBootstrapPick);
    var fileInput = byId("bootstrapFile");
    if (fileInput) fileInput.addEventListener("change", handleBootstrapFileChange);
    var bootBtn = byId("bootstrapSubmitBtn");
    if (bootBtn) bootBtn.addEventListener("click", handleBootstrapSubmit);

    var connForm = byId("connectionForm");
    if (connForm) connForm.addEventListener("submit", handleConnectionSubmit);

    var elevBtn = byId("elevateBtn");
    if (elevBtn) elevBtn.addEventListener("click", handleElevate);
    var recheckBtn = byId("setupRecheckBtn");
    if (recheckBtn) recheckBtn.addEventListener("click", handleSetupRecheck);

    var quitBtn = byId("quitBtn");
    if (quitBtn) quitBtn.addEventListener("click", handleQuit);

    /* 页面卸载（关闭窗口 / 刷新 / 跳到别处）时停止轮询 */
    window.addEventListener("pagehide", stopPolling);
    window.addEventListener("beforeunload", stopPolling);
    /* 页面重新可见时立即补一次轮询；隐藏期间不暂停（浏览器可能节流定时器，但代码始终照常调度） */
    document.addEventListener("visibilitychange", function () { if (!document.hidden) pollNow(); });
  }

  function init() {
    applyTheme(state.theme);
    bindEvents();
    if (MOCK) {
      mock = initMock();
    } else if (!state.token) {
      state.authError = new ApiError("缺少访问令牌（URL 需要携带 ?token=）", 401);
      state.statusTried = true;
    }
    navigate(START_PAGE, { initial: true });
    renderTopbar(state.status);
    renderBanners();
    renderOfflineState();
    if (state.authError) return; // 没有令牌且非 mock：不轮询，直接显示错误态
    startPolling();
  }

  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init);
  else init();
})();
