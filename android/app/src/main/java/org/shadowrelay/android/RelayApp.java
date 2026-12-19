package org.shadowrelay.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** 进程级状态中心：Android Activity / VPN Service / 本地代理 / WebView 桥共享。 */
final class RelayApp {
    private static RelayApp instance;
    private final SharedPreferences prefs;
    private final File logFile;
    private final File rulesFile;
    private final Object lock = new Object();
    private final List<String> logs = Collections.synchronizedList(new ArrayList<>());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile RelayConfig config;
    private volatile boolean vpnRunning;
    private volatile boolean vpnStarting;
    private volatile boolean busy;
    private volatile String busyText = "";
    private volatile String lastError = "";
    private volatile String lastNotice = "";
    private final AtomicInteger noticeSeq = new AtomicInteger(0);
    private volatile long lastLatency = -1;
    private volatile LocalProxy proxy;
    private final AtomicLong statActive = new AtomicLong();
    private final AtomicLong statTotal = new AtomicLong();
    private final AtomicLong statUp = new AtomicLong();
    private final AtomicLong statDown = new AtomicLong();

    private RelayApp(Context context) {
        prefs = context.getSharedPreferences("shadowrelay", Context.MODE_PRIVATE);
        logFile = new File(context.getFilesDir(), "client.log");
        rulesFile = new File(context.getFilesDir(), RulesFile.FILE_NAME);
        config = RelayConfig.load(prefs);
        loadRecentLogs();
        loadStandaloneRules();
    }

    static synchronized RelayApp get(Context context) {
        if (instance == null) {
            instance = new RelayApp(context.getApplicationContext());
        }
        return instance;
    }

    static RelayApp get() {
        if (instance == null) {
            throw new IllegalStateException("RelayApp 尚未初始化");
        }
        return instance;
    }

    RelayConfig config() {
        return config;
    }

    boolean isConfigured() {
        return config.isConfigured();
    }

    boolean isVpnRunning() {
        return vpnRunning;
    }

    boolean isVpnStarting() {
        return vpnStarting;
    }

    boolean isBusy() {
        return busy;
    }

    void setVpnStarting(boolean value) {
        vpnStarting = value;
    }

    void setVpnRunning(boolean value) {
        vpnRunning = value;
        if (value) {
            vpnStarting = false;
        }
    }

    void setVpnError(String message) {
        vpnRunning = false;
        vpnStarting = false;
        lastError = message == null ? "VPN 启动失败" : message;
    }

    void clearError() {
        lastError = "";
    }

    void setLatency(long latency) {
        lastLatency = latency;
    }

    void log(String message) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        String line = ts + " " + message;
        synchronized (logs) {
            logs.add(line);
            while (logs.size() > 300) {
                logs.remove(0);
            }
        }
        try (FileOutputStream out = new FileOutputStream(logFile, true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private void loadRecentLogs() {
        try {
            if (logFile.isFile()) {
                String all;
                try (FileInputStream in = new FileInputStream(logFile)) {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) != -1 && buffer.size() < 1024 * 1024) {
                        buffer.write(chunk, 0, n);
                    }
                    all = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
                }
                String[] lines = all.split("\\r?\\n");
                int start = Math.max(0, lines.length - 100);
                for (int i = start; i < lines.length; i++) {
                    if (!lines[i].trim().isEmpty()) {
                        logs.add(lines[i]);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 规则独立存放于 filesDir/rules.json；首次从旧版本升级时用原 prefs 中的规则生成该文件。 */
    private void loadStandaloneRules() {
        if (rulesFile.isFile()) {
            try {
                RulesFile.Rules stored = RulesFile.parse(RulesFile.read(rulesFile));
                RelayConfig c = config.copy();
                c.domains = stored.domains;
                c.ports = stored.ports;
                c.save(prefs);
                config = c;
                return;
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                log("独立规则文件读取失败，已回退到本地配置：" + message);
            }
        }
        if (!config.domains.isEmpty()) {
            try {
                RulesFile.write(rulesFile, config);
            } catch (IOException e) {
                log("初始化独立规则文件失败：" + e.getMessage());
            }
        }
    }

    private void saveStandaloneRules(RelayConfig cfg) {
        try {
            RulesFile.write(rulesFile, cfg);
        } catch (IOException e) {
            log("独立规则文件写入失败（连接中的规则已在内存/服务端生效）：" + e.getMessage());
        }
    }

    private void notice(String message) {
        lastNotice = message;
        noticeSeq.incrementAndGet();
    }

    void statsConnectionOpened() {
        statActive.incrementAndGet();
        statTotal.incrementAndGet();
    }

    void statsConnectionClosed() {
        statActive.updateAndGet(v -> Math.max(0, v - 1));
    }

    void addUp(long n) {
        statUp.addAndGet(n);
    }

    void addDown(long n) {
        statDown.addAndGet(n);
    }

    String stateJson() {
        try {
            JSONObject o = new JSONObject();
            RelayConfig c = config;
            o.put("configured", c.isConfigured());
            o.put("vpnRunning", vpnRunning);
            o.put("vpnStarting", vpnStarting);
            o.put("busy", busy);
            o.put("busyText", busyText);
            o.put("lastError", lastError);
            o.put("lastNotice", lastNotice);
            o.put("noticeSeq", noticeSeq.get());
            o.put("latency", lastLatency);
            o.put("theme", c.theme);
            o.put("host", c.serverHost);
            o.put("port", c.serverPort);
            o.put("fingerprint", c.tlsCertSha256);
            o.put("domains", new JSONArray(c.domains));
            o.put("ports", new JSONArray(c.ports));
            JSONObject stats = new JSONObject();
            stats.put("active", statActive.get());
            stats.put("total", statTotal.get());
            stats.put("up", statUp.get());
            stats.put("down", statDown.get());
            o.put("stats", stats);
            JSONArray logArray = new JSONArray();
            synchronized (logs) {
                int start = Math.max(0, logs.size() - 120);
                for (int i = start; i < logs.size(); i++) {
                    logArray.put(logs.get(i));
                }
            }
            o.put("logs", logArray);
            return o.toString();
        } catch (Exception e) {
            return "{\"configured\":false,\"lastError\":\"状态序列化失败\"}";
        }
    }

    void importBootstrap(String text) throws Exception {
        if (vpnRunning || vpnStarting) {
            throw new IllegalStateException("请先断开 VPN 再导入连接配置");
        }
        synchronized (lock) {
            JSONObject o = new JSONObject(text);
            if (o.optInt("schemaVersion", 1) != 1) {
                throw new IllegalArgumentException("不支持的导入配置版本");
            }
            RelayConfig c = new RelayConfig();
            c.serverHost = RelayConfig.normalizeHost(o.getString("serverHost"));
            c.serverPort = o.getInt("serverPort");
            if (c.serverPort < 1 || c.serverPort > 65535) {
                throw new IllegalArgumentException("服务器端口非法");
            }
            c.tlsCertSha256 = RelayConfig.normalizeFingerprint(o.getString("tlsCertSha256"));
            c.token = o.getString("token").trim();
            if (c.token.isEmpty()) {
                throw new IllegalArgumentException("导入文件里没有客户端令牌");
            }
            List<String> rawDomains = new ArrayList<>();
            JSONArray d = o.optJSONArray("domains");
            if (d != null) {
                for (int i = 0; i < d.length(); i++) {
                    rawDomains.add(d.getString(i));
                }
            }
            c.domains = RelayConfig.normalizeDomains(rawDomains);
            ArrayList<Integer> ports = new ArrayList<>();
            JSONArray p = o.optJSONArray("ports");
            if (p != null) {
                for (int i = 0; i < p.length(); i++) {
                    ports.add(p.getInt(i));
                }
            }
            c.ports = RelayConfig.parsePorts(RelayConfig.normalizePorts(ports));
            c.theme = RelayConfig.isTheme(config.theme) ? config.theme : "neon";
            try {
                RulesFile.write(rulesFile, c);
            } catch (IOException e) {
                throw new IOException("规则文件写入失败：" + e.getMessage(), e);
            }
            c.save(prefs);
            config = c;
            lastError = "";
            log("已导入连接配置：" + c.serverHost + ":" + c.serverPort + "，规则 " + c.domains.size() + " 条");
        }
    }

    void setTheme(String name) {
        if (!RelayConfig.isTheme(name)) {
            return;
        }
        synchronized (lock) {
            if (!name.equals(config.theme)) {
                RelayConfig c = config.copy();
                c.theme = name;
                c.save(prefs);
                config = c;
            }
        }
    }

    void addDomainAsync(String raw) {
        if (busy) {
            return;
        }
        submit("正在添加域名…", () -> {
            String domain = RelayConfig.normalizeDomain(raw);
            RelayConfig c = config.copy();
            if (c.domains.contains(domain)) {
                throw new IllegalArgumentException("规则已存在：" + domain);
            }
            c.domains.add(domain);
            applyRules(c, "已添加域名 " + domain);
        });
    }

    void removeDomainAsync(String raw) {
        if (busy) {
            return;
        }
        submit("正在移除域名…", () -> {
            String domain = RelayConfig.normalizeDomain(raw);
            RelayConfig c = config.copy();
            if (!c.domains.remove(domain)) {
                throw new IllegalArgumentException("规则不存在：" + domain);
            }
            if (c.domains.isEmpty()) {
                throw new IllegalArgumentException("至少保留一个域名规则");
            }
            applyRules(c, "已移除域名 " + domain);
        });
    }

    void setPortsAsync(String portText) {
        if (busy) {
            return;
        }
        submit("正在修改端口…", () -> {
            RelayConfig c = config.copy();
            ArrayList<Integer> ports = RelayConfig.parsePorts(portText);
            if (ports.equals(c.ports)) {
                log("端口未变化");
                return;
            }
            c.ports = ports;
            applyRules(c, "允许端口已更新为 " + RelayConfig.normalizePorts(ports));
        });
    }

    /** 从独立 rules.json（或现有 client-bootstrap.json，仅取 domains/ports）导入规则。 */
    void importRulesAsync(String text) {
        if (busy) {
            lastError = "正在处理其他操作，请稍候再导入规则";
            return;
        }
        submit("正在导入分流规则…", () -> {
            RulesFile.Rules rules = RulesFile.parse(text);
            RelayConfig c = config.copy();
            c.domains = rules.domains;
            c.ports = rules.ports;
            applyRules(c, "已导入分流规则文件：" + c.domains.size() + " 个域名，端口 "
                    + RelayConfig.normalizePorts(c.ports));
            notice("分流规则导入成功：" + c.domains.size() + " 个域名");
        });
    }

    String exportRulesJson() {
        return RulesFile.toJson(config);
    }

    private void applyRules(RelayConfig candidate, String successText) throws Exception {
        if (vpnRunning) {
            String msg;
            try {
                msg = RelayClient.syncRules(candidate);
            } catch (IOException e) {
                throw new IllegalStateException("服务器未应用：" + e.getMessage(), e);
            }
            synchronized (lock) {
                config = candidate;
                candidate.save(prefs);
            }
            saveStandaloneRules(candidate);
            log(successText + "；服务器白名单已热同步：" + (msg == null || msg.trim().isEmpty() ? "OK" : msg));
        } else {
            synchronized (lock) {
                config = candidate;
                candidate.save(prefs);
            }
            saveStandaloneRules(candidate);
            log(successText + "（已保存本机；连接时会自动热同步服务端）");
        }
    }

    void testNodeAsync() {
        if (busy) {
            return;
        }
        if (!config.isConfigured()) {
            lastError = "请先导入 client-bootstrap.json";
            return;
        }
        submit("正在测试节点…", () -> {
            try {
                lastLatency = RelayClient.ping(config);
                log("节点可用：TLS 1.3 证书指纹与令牌验证通过，延迟约 " + lastLatency + " ms");
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        });
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void submit(String label, ThrowingRunnable task) {
        synchronized (lock) {
            if (busy) {
                return;
            }
            busy = true;
            busyText = label;
            lastError = "";
        }
        worker.execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                lastError = msg;
                log("操作未应用：" + msg);
            } finally {
                busy = false;
                busyText = "";
            }
        });
    }

    LocalProxy startProxy() throws IOException {
        synchronized (lock) {
            if (proxy == null) {
                proxy = new LocalProxy(this);
            }
            proxy.start();
            return proxy;
        }
    }

    void stopProxy() {
        synchronized (lock) {
            if (proxy != null) {
                proxy.stop();
            }
        }
    }
}
