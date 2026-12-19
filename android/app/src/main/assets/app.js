(function () {
    "use strict";
    var bridge = window.ShadowBridge || null;
    var mockMode = !bridge;
    var state = null;
    var activeTheme = "";
    var currentPage = "overview";
    var lastLogsText = null;
    var lastRulesKey = null;
    var lastErrorShown = "";
    var lastNoticeSeq = -1;
    var toastTimer = null;
    var pages = {
        overview: ["概览", "安全通道与实时流量"],
        rules: ["分流规则", "域名白名单 · 实时热同步"],
        settings: ["连接设置", "节点、导入与外观主题"],
        logs: ["运行日志", "连接元数据 · 不含载荷"]
    };

    function $(id) { return document.getElementById(id); }
    function esc(s) {
        return String(s == null ? "" : s).replace(/[&<>"']/g, function (c) {
            return {"&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;"}[c];
        });
    }
    function icon(name) {
        return '<svg class="ic"><use xlink:href="#ic-' + name + '"></use></svg>';
    }
    function fmtBytes(n) {
        n = Number(n) || 0;
        if (n < 1024) return n + " B";
        var units = ["KB", "MB", "GB", "TB"];
        var i = -1;
        var v = n;
        while (v >= 1024 && i < units.length - 1) { v = v / 1024; i++; }
        return (v >= 100 ? v.toFixed(0) : v.toFixed(1)) + " " + units[i];
    }
    function toast(msg) {
        var el = $("toast");
        el.textContent = msg;
        el.classList.add("show");
        if (toastTimer) clearTimeout(toastTimer);
        toastTimer = setTimeout(function () { el.classList.remove("show"); }, 2800);
    }
    function applyThemeDom(theme) {
        if (theme !== "neon" && theme !== "frost" && theme !== "noir" && theme !== "lilac") theme = "neon";
        document.body.setAttribute("data-theme", theme);
        var meta = document.querySelector('meta[name="theme-color"]');
        if (meta) meta.setAttribute("content", theme === "frost" ? "#EEF4FF" : theme === "noir" ? "#F5EBDD" : theme === "lilac" ? "#120F2E" : "#050A14");
        var opts = document.querySelectorAll(".theme-option");
        for (var i = 0; i < opts.length; i++) {
            opts[i].classList.toggle("active", opts[i].getAttribute("data-theme") === theme);
        }
        activeTheme = theme;
    }
    function selectTheme(theme) {
        applyThemeDom(theme);
        if (bridge) bridge.setTheme(theme);
        else if (state) { state.theme = theme; render(); }
        toast("已切换主题：" + ({neon: "霓虹玻璃", frost: "晴空霜光", noir: "绯月典藏", lilac: "紫罗兰星轨"}[theme] || theme));
    }
    function openDrawer() {
        $("drawer").classList.add("open");
        $("drawer-scrim").classList.add("open");
    }
    function closeDrawer() {
        $("drawer").classList.remove("open");
        $("drawer-scrim").classList.remove("open");
    }
    function setPage(page) {
        if (!pages[page]) page = "overview";
        currentPage = page;
        var secs = document.querySelectorAll(".page");
        for (var i = 0; i < secs.length; i++) secs[i].classList.toggle("active", secs[i].id === "page-" + page);
        $("pageTitle").textContent = pages[page][0];
        $("pageSubtitle").textContent = pages[page][1];
        var navs = document.querySelectorAll(".nav-item");
        for (var j = 0; j < navs.length; j++) navs[j].classList.toggle("active", navs[j].getAttribute("data-nav") === page);
        $("main").scrollTop = 0;
        closeDrawer();
        if (page === "logs") setTimeout(scrollLogs, 60);
    }
    function scrollLogs() {
        var pre = $("logText");
        if (pre) pre.scrollTop = pre.scrollHeight;
    }
    function isConfigured() { return !!(state && state.configured); }
    function isBusy() { return !!(state && (state.busy || state.vpnStarting)); }
    function validateDomain(raw) {
        var d = String(raw || "").trim().toLowerCase();
        if (d.indexOf("*.") === 0) d = d.substring(2);
        while (d.length && d.charAt(d.length - 1) === ".") d = d.substring(0, d.length - 1);
        if (!d || d.length > 253 || !/^[a-z0-9][a-z0-9.-]*[a-z0-9]$/.test(d) || d.indexOf("..") >= 0 || /^[0-9.]+$/.test(d)) return null;
        return d;
    }
    function validatePorts(text) {
        var parts = String(text || "").trim().split(/[,\s]+/);
        var out = [];
        var seen = {};
        for (var i = 0; i < parts.length; i++) {
            if (!parts[i]) continue;
            if (!/^[0-9]+$/.test(parts[i])) return null;
            var p = parseInt(parts[i], 10);
            if (p < 1 || p > 65535) return null;
            if (!seen[p]) { seen[p] = true; out.push(p); }
        }
        out.sort(function (a, b) { return a - b; });
        return out.length ? out : null;
    }

    function handleConnect() {
        if (!isConfigured() && !(state && state.vpnRunning)) {
            setPage("settings");
            toast("请先在“连接设置”导入 client-bootstrap.json");
            return;
        }
        if (isBusy()) return;
        if (bridge) { bridge.toggleVpn(); return; }
        // 浏览器预览 mock
        state.vpnRunning = !state.vpnRunning;
        state.vpnStarting = false;
        state.lastError = "";
        state.logs.push(nowLabel() + (state.vpnRunning ? " [预览] 已连接 VPN（mock）" : " [预览] 已断开（mock）"));
        render();
    }
    function nowLabel() {
        var d = new Date();
        function p(v) { return v < 10 ? "0" + v : "" + v; }
        return p(d.getHours()) + ":" + p(d.getMinutes()) + ":" + p(d.getSeconds());
    }
    function handleTest() {
        if (!isConfigured()) { toast("请先导入 client-bootstrap.json"); return; }
        if (isBusy()) return;
        if (bridge) { bridge.testNode(); return; }
        state.latency = 38;
        state.logs.push(nowLabel() + " [预览] 节点可用：TLS 1.3 指纹与令牌验证通过，延迟约 38 ms");
        render();
        toast("节点可用，延迟约 38 ms");
    }
    function handleImport() {
        if (!bridge) { toast("浏览器预览模式无法选择文件"); return; }
        if (isBusy() || state.vpnRunning) { toast("请先断开 VPN 再导入连接配置"); return; }
        bridge.pickBootstrap();
    }
    function handleImportRules() {
        if (!bridge) { toast("浏览器预览模式无法选择文件"); return; }
        if (isBusy()) { toast(state && state.busyText ? state.busyText : "正在处理…"); return; }
        bridge.pickRules();
    }
    function handleExportRules() {
        if (!isConfigured()) { toast("请先导入连接配置，再导出当前规则"); return; }
        if (isBusy()) { toast(state && state.busyText ? state.busyText : "正在处理…"); return; }
        if (bridge) bridge.exportRules();
        else toast("[预览] 已导出 shadowrelay-rules.json（mock）");
    }
    function handleAddDomain() {
        if (isBusy()) { toast(state && state.busyText ? state.busyText : "正在处理…"); return; }
        var input = $("domainInput");
        var d = validateDomain(input.value);
        if (!d) { toast("域名格式不正确（例如 fanbox.cc / youtube.com）"); return; }
        if (state && state.domains && state.domains.indexOf(d) >= 0) { toast("规则已存在：" + d); return; }
        if (bridge) {
            bridge.addDomain(d);
            input.value = "";
        } else if (state) {
            state.domains.push(d);
            state.logs.push(nowLabel() + " [预览] 已添加域名 " + d);
            input.value = "";
            render();
        }
    }
    function handleRemoveDomain(domain) {
        if (isBusy()) { toast(state && state.busyText ? state.busyText : "正在处理…"); return; }
        if (state && state.domains && state.domains.length <= 1) { toast("至少保留一个域名规则"); return; }
        if (bridge) { bridge.removeDomain(domain); }
        else if (state) {
            state.domains = state.domains.filter(function (d) { return d !== domain; });
            state.logs.push(nowLabel() + " [预览] 已移除域名 " + domain);
            render();
        }
    }
    function handleApplyPorts() {
        if (isBusy()) { toast(state && state.busyText ? state.busyText : "正在处理…"); return; }
        var ports = validatePorts($("portsInput").value);
        if (!ports) { toast("端口格式不正确：请输入 1–65535，以逗号分隔"); return; }
        if (bridge) {
            bridge.setPorts(ports.join(","));
        } else if (state) {
            state.ports = ports;
            state.logs.push(nowLabel() + " [预览] 允许端口已更新为 " + ports.join(","));
            render();
        }
    }
    function render() {
        if (!state) return;
        var theme = state.theme || "neon";
        if (theme !== activeTheme) applyThemeDom(theme);
        var running = !!state.vpnRunning;
        var starting = !!state.vpnStarting;
        var busy = !!state.busy;
        var configured = !!state.configured;
        var ruleLocked = busy || starting;
        var domains = state.domains || [];
        var ports = state.ports || [];

        // status and activity
        var pill = $("statusPill");
        pill.className = "status-pill " + (running ? "ok" : ((starting || busy) ? "warn" : (state.lastError ? "err" : "off")));
        $("statusText").textContent = running ? "已连接" : (starting ? "连接中…" : (busy ? "处理中…" : "未连接"));
        $("activity").classList.toggle("active", starting || busy);

        // hero
        if (running) {
            $("heroTitle").textContent = "安全通道已连接";
            $("heroSub").textContent = "节点在线" + (state.latency >= 0 ? " · 延迟约 " + state.latency + " ms" : "")
                + " · 规则内域名经香港节点，其余网站由本机直连。";
        } else if (configured) {
            $("heroTitle").textContent = "连接你的香港节点";
            $("heroSub").textContent = "启动后，命中分流规则的域名会通过加密隧道，其他网站保持直连。";
        } else {
            $("heroTitle").textContent = "还差一步：导入连接配置";
            $("heroSub").textContent = "在“连接设置”导入服务端生成的 client-bootstrap.json，然后启动 VPN。";
        }
        var connectText = running ? "断开连接" : (starting ? "正在连接…" : (configured ? "启动安全通道" : "去设置导入"));
        $("connectText").textContent = connectText;
        $("connectBtn").classList.toggle("loading", starting);
        $("connectBtn").disabled = starting || busy;
        $("testBtn").disabled = !configured || starting || busy;
        $("testBtn").classList.toggle("loading", busy && /测试/.test(state.busyText || ""));

        // stats
        var st = state.stats || {};
        $("statActive").textContent = st.active || 0;
        $("statTotal").textContent = st.total || 0;
        $("statUp").textContent = fmtBytes(st.up);
        $("statDown").textContent = fmtBytes(st.down);
        $("drawerRuleCount").textContent = domains.length;

        // node
        $("nodeServer").textContent = configured ? state.host + ":" + state.port : "未配置";
        $("nodeLatency").textContent = state.latency >= 0 ? state.latency + " ms" : "—";
        $("nodeTag").textContent = running ? "已连接" : (configured ? "待连接" : "待配置");
        $("rulePreviewText").textContent = domains.length
            ? "已启用 " + domains.length + " 个域名规则 · 端口 " + (ports.join(" / ") || "—")
            : "尚未导入分流规则。导入 client-bootstrap.json 后会自动显示。";
        var chips = domains.slice(0, 5).map(function (d) { return '<span class="chip">' + esc(d) + '</span>'; }).join("");
        if (domains.length > 5) chips += '<span class="chip">+' + (domains.length - 5) + '</span>';
        $("previewChips").innerHTML = chips;
        $("assistantTip").textContent = running
            ? "主人，" + domains.length + " 条规则已经热同步到节点啦。"
            : (configured ? "随时可以启动；我会守护你的分流规则。" : "导入连接配置后，我来帮你守护分流规则。");

        // rules inputs
        var portsInput = $("portsInput");
        if (document.activeElement !== portsInput && portsInput.value !== ports.join(",")) {
            portsInput.value = ports.join(",");
        }
        $("portsInput").disabled = ruleLocked;
        $("domainInput").disabled = ruleLocked;
        $("addDomainBtn").disabled = ruleLocked;
        $("applyPortsBtn").disabled = ruleLocked;
        $("importRulesBtn").disabled = ruleLocked;
        $("exportRulesBtn").disabled = !configured || ruleLocked;
        $("ruleBusyHint").textContent = ruleLocked
            ? (state.busyText || (starting ? "正在连接…" : "正在处理…"))
            : (running ? "连接中修改会自动热同步到服务器；失败不会应用本机规则。" : "当前未连接；规则修改会保存本机，连接时自动热同步到服务端。");
        $("ruleListCount").textContent = domains.length + " 条";
        var rulesKey = domains.join("|") + (ruleLocked ? "|busy" : "") + (running ? "|on" : "|off");
        if (rulesKey !== lastRulesKey) {
            lastRulesKey = rulesKey;
            var html = "";
            for (var i = 0; i < domains.length; i++) {
                html += '<div class="rule-row"><div class="rule-icon">' + icon("globe") + '</div>'
                    + '<div class="rule-domain">' + esc(domains[i]) + '</div>'
                    + '<button class="rule-remove" data-remove="' + esc(domains[i]) + '"' + (ruleLocked ? " disabled" : "") + ' aria-label="移除">'
                    + icon("close") + '</button></div>';
            }
            $("rulesList").innerHTML = html || '<p class="hint">暂无规则。</p>';
        }

        // settings
        $("setServer").textContent = configured ? state.host + ":" + state.port : "未配置";
        var fp = state.fingerprint || "";
        $("setFingerprint").textContent = configured && fp.length > 20 ? fp.substring(0, 12) + "…" + fp.substring(fp.length - 8) : "—";
        $("setPorts").textContent = ports.length ? ports.join(", ") : "—";
        $("setLatency").textContent = state.latency >= 0 ? state.latency + " ms" : "—";
        $("importBtn").disabled = running || starting || busy;
        $("settingsTestBtn").disabled = !configured || starting || busy;
        var opts = document.querySelectorAll(".theme-option");
        for (var t = 0; t < opts.length; t++) {
            opts[t].classList.toggle("active", opts[t].getAttribute("data-theme") === theme);
        }

        // logs
        var logsText = (state.logs || []).join("\n") || "暂无日志";
        if (logsText !== lastLogsText) {
            lastLogsText = logsText;
            $("logText").textContent = logsText;
            if (currentPage === "logs") setTimeout(scrollLogs, 30);
        }

        // error toast
        if (state.lastError) {
            if (state.lastError !== lastErrorShown) {
                lastErrorShown = state.lastError;
                toast(state.lastError);
            }
        } else {
            lastErrorShown = "";
        }
        if (state.lastNotice && state.noticeSeq && state.noticeSeq !== lastNoticeSeq) {
            lastNoticeSeq = state.noticeSeq;
            toast(state.lastNotice);
        }
    }

    function refreshState() {
        if (bridge) {
            try { state = JSON.parse(bridge.getState()); render(); } catch (e) { /* ignore bridge failure */ }
        }
    }

    function bindEvents() {
        $("menuBtn").addEventListener("click", openDrawer);
        $("drawer-scrim").addEventListener("click", closeDrawer);
        var navs = document.querySelectorAll(".nav-item");
        for (var i = 0; i < navs.length; i++) {
            navs[i].addEventListener("click", function () { setPage(this.getAttribute("data-nav")); });
        }
        var gotos = document.querySelectorAll("[data-goto]");
        for (var g = 0; g < gotos.length; g++) {
            gotos[g].addEventListener("click", function () { setPage(this.getAttribute("data-goto")); });
        }
        $("connectBtn").addEventListener("click", handleConnect);
        $("testBtn").addEventListener("click", handleTest);
        $("settingsTestBtn").addEventListener("click", handleTest);
        $("importBtn").addEventListener("click", handleImport);
        $("importRulesBtn").addEventListener("click", handleImportRules);
        $("exportRulesBtn").addEventListener("click", handleExportRules);
        $("addDomainBtn").addEventListener("click", handleAddDomain);
        $("applyPortsBtn").addEventListener("click", handleApplyPorts);
        $("domainInput").addEventListener("keydown", function (e) { if (e.key === "Enter" || e.keyCode === 13) { e.preventDefault(); handleAddDomain(); } });
        $("portsInput").addEventListener("keydown", function (e) { if (e.key === "Enter" || e.keyCode === 13) { e.preventDefault(); handleApplyPorts(); } });
        $("rulesList").addEventListener("click", function (e) {
            var el = e.target;
            while (el && el !== this && !el.getAttribute("data-remove")) el = el.parentNode;
            if (el && el !== this) {
                var domain = el.getAttribute("data-remove");
                if (domain) handleRemoveDomain(domain);
            }
        });
        var opts = document.querySelectorAll(".theme-option");
        for (var t = 0; t < opts.length; t++) {
            opts[t].addEventListener("click", function () { selectTheme(this.getAttribute("data-theme")); });
        }
    }

    window.onNativeToast = function (message) {
        toast(message);
        refreshState();
    };
    window.goPage = setPage;
    window.refreshState = refreshState;
    window.handleAndroidBack = function () {
        if ($("drawer").classList.contains("open")) { closeDrawer(); return true; }
        if (currentPage !== "overview") { setPage("overview"); return true; }
        return false;
    };

    function mockState() {
        return {
            configured: true, vpnRunning: false, vpnStarting: false, busy: false,
            busyText: "", lastError: "", latency: 38, theme: "neon",
            host: "hk.shadowrelay.example", port: 8443,
            fingerprint: "a3".repeat(32),
            domains: ["pixiv.net", "pximg.net", "pixiv.org", "youtube.com", "youtu.be", "googlevideo.com", "google.com", "gmail.com", "instagram.com", "x.com", "telegram.org", "discord.com"],
            ports: [443, 80],
            stats: {active: 3, total: 128, up: 43827200, down: 195454566},
            logs: ["17:01:02 ShadowRelay Android 图形界面已就绪（预览模式）", "17:01:05 节点可用：TLS 1.3 指纹与令牌验证通过，延迟约 38 ms", "17:01:05 服务器白名单已热同步：已热更新白名单：域名 12 个，端口 [80, 443]"]
        };
    }

    bindEvents();
    if (mockMode) {
        state = mockState();
        try {
            var q = String(location.search || "");
            var tm = q.match(/[?&]theme=(neon|frost|noir|lilac)/);
            if (tm) state.theme = tm[1];
            var pg = q.match(/[?&]page=(overview|rules|settings|logs)/);
            if (pg) setPage(pg[1]);
        } catch (e) {
        }
        render();
    } else {
        refreshState();
        setInterval(refreshState, 450);
    }
    setTimeout(function () {
        var s = $("splash");
        if (s) s.classList.add("hide");
        setTimeout(function () { if (s && s.parentNode) s.parentNode.removeChild(s); }, 650);
    }, 2700);
})();
