package org.shadowrelay.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.shadowrelay.core.api.ApiMessages;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.log.Log;

/**
 * Relay Air 本机 Web UI 服务：仅监听 127.0.0.1，静态资源来自客户端 jar 内
 * {@code /org/shadowrelay/client/web/}，API 仅接受带随机 X-SR-Token 的请求。
 *
 * <p>页面通过 Edge app 窗口打开；浏览器/Edge 与 Java 之间没有公网暴露面。</p>
 */
public final class RelayWebServer implements AutoCloseable {
    private static final String WEB_ROOT = "/org/shadowrelay/client/web/";
    private static final int MAX_BODY = 1024 * 1024;
    private static final ObjectMapper JSON = ApiMessages.mapper();

    private final RelayController controller;
    private final String token;
    private final Runnable onQuit;
    private final HttpServer server;
    private final int port;

    public RelayWebServer(RelayController controller, Runnable onQuit) throws IOException {
        this.controller = controller;
        this.onQuit = onQuit == null ? () -> {
        } : onQuit;
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        this.token = HexFormat.of().formatHex(random);
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        this.port = server.getAddress().getPort();
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.server.createContext("/", this::handle);
        this.server.start();
        Log.info("Relay Air 本机 UI 已启动：http://127.0.0.1:" + port + "/（仅回环）");
    }

    public int port() {
        return port;
    }

    public String appUrl() {
        return "http://127.0.0.1:" + port + "/?token=" + token;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (path.startsWith("/api/")) {
                if (!authorized(exchange)) {
                    sendJson(exchange, 401, error("未授权的本机请求"));
                    return;
                }
                handleApi(exchange, path, method);
                return;
            }
            if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
                sendText(exchange, 405, "Method Not Allowed");
                return;
            }
            serveStatic(exchange, path);
        } catch (Throwable t) {
            Log.warn("Relay Air HTTP 请求处理失败：" + t.getMessage());
            try {
                sendJson(exchange, 500, error("本机界面请求失败：" + t.getMessage()));
            } catch (IOException ignored) {
            }
        } finally {
            exchange.close();
        }
    }

    private void handleApi(HttpExchange exchange, String path, String method) throws IOException {
        try {
            switch (path) {
                case "/api/status" -> sendJson(exchange, 200, status());
                case "/api/rules" -> {
                    if (controller.domains().isEmpty() && controller.serverConfigured()) {
                        try {
                            controller.refreshRules();
                        } catch (Exception ignored) {
                        }
                    }
                    sendJson(exchange, 200, rules());
                }
                case "/api/config" -> {
                    try {
                        controller.refreshConfig();
                    } catch (Exception ignored) {
                    }
                    sendJson(exchange, 200, config());
                }
                case "/api/channels" -> {
                    List<RelayController.ChannelView> channels;
                    try {
                        channels = controller.channels();
                    } catch (Exception e) {
                        channels = List.of();
                    }
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("apiVersion", "v2");
                    body.put("channels", channels);
                    sendJson(exchange, 200, body);
                }
                case "/api/activity" -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("events", events());
                    sendJson(exchange, 200, body);
                }
                case "/api/rules/add", "/api/rules/remove" -> {
                    if (!"POST".equalsIgnoreCase(method)) {
                        sendJson(exchange, 405, error("只支持 POST"));
                        return;
                    }
                    JsonNode body = readJson(exchange);
                    String domain = body.path("domain").asText("");
                    ApiMessages.RulesSnapshot snapshot = path.endsWith("/add")
                            ? controller.addRule(domain) : controller.removeRule(domain);
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("ok", true);
                    result.put("message", path.endsWith("/add")
                            ? "已保存到服务器并热更新" : "已从服务器移除并热更新");
                    result.put("data", ruleData(snapshot));
                    sendJson(exchange, 200, result);
                }
                case "/api/connect" -> {
                    if (!"POST".equalsIgnoreCase(method)) {
                        sendJson(exchange, 405, error("只支持 POST"));
                        return;
                    }
                    JsonNode body = readJson(exchange);
                    String requested = body.path("mode").asText("");
                    if (!requested.isBlank() && controller.state() != RelayController.State.CONNECTED) {
                        controller.setMode(requested);
                    }
                    controller.connect();
                    sendJson(exchange, 200, simple(true, "已连接 · " + controller.mode()));
                }
                case "/api/disconnect" -> {
                    controller.disconnect();
                    sendJson(exchange, 200, simple(true, "已断开 VPN"));
                }
                case "/api/mode" -> {
                    JsonNode body = readJson(exchange);
                    String next = controller.setMode(body.path("mode").asText("smart"));
                    Map<String, Object> result = simple(true, "已切换模式");
                    result.put("mode", next);
                    sendJson(exchange, 200, result);
                }
                case "/api/preferences" -> {
                    JsonNode body = readJson(exchange);
                    controller.setTheme(body.path("theme").asText("light"));
                    Map<String, Object> result = simple(true, "主题已保存");
                    result.put("theme", controller.theme());
                    sendJson(exchange, 200, result);
                }
                case "/api/bootstrap" -> {
                    JsonNode body = readJson(exchange);
                    controller.importBootstrap(body.path("content").asText(""));
                    Map<String, Object> result = simple(true, "连接配置已导入，令牌已写入独立文件");
                    Map<String, Object> serverInfo = new LinkedHashMap<>();
                    serverInfo.put("host", controller.serverHost());
                    serverInfo.put("port", controller.serverPort());
                    result.put("server", serverInfo);
                    sendJson(exchange, 200, result);
                }
                case "/api/connection" -> {
                    JsonNode body = readJson(exchange);
                    controller.updateConnection(body.path("host").asText(""), body.path("port").asInt(8443),
                            body.path("tlsCertSha256").asText(""), body.path("token").asText(""));
                    sendJson(exchange, 200, simple(true, "连接配置已保存"));
                }
                case "/api/elevate" -> sendJson(exchange, 200, simple(false, controller.elevateMessage()));
                case "/api/quit" -> {
                    sendJson(exchange, 200, simple(true, "正在退出"));
                    Thread.ofVirtual().name("shadowrelay-quit").start(() -> {
                        try {
                            Thread.sleep(150);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        onQuit.run();
                    });
                }
                default -> sendJson(exchange, 404, error("未知本机接口：" + path));
            }
        } catch (Exception e) {
            sendJson(exchange, 200, simple(false, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("state", controller.state().name());
        s.put("error", controller.lastError());
        s.put("admin", controller.isAdministrator());
        s.put("engineAvailable", controller.engineAvailable());
        s.put("serverConfigured", controller.serverConfigured());
        s.put("mode", controller.mode());
        s.put("defaultMode", controller.defaultMode());
        s.put("latencyMs", controller.latencyMs());
        s.put("speedUpBps", controller.speedUpBps());
        s.put("speedDownBps", controller.speedDownBps());
        s.put("activeConnections", controller.activeConnections());
        s.put("tunneledConnections", controller.tunneledConnections());
        s.put("directConnections", controller.directConnections());
        s.put("connectedSeconds", controller.connectedSeconds());
        s.put("rulesVersion", controller.rulesVersion());
        s.put("rulesCount", controller.domains().size());
        s.put("configVersion", configVersionLabel());
        s.put("theme", controller.theme());
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("host", controller.serverHost());
        server.put("port", controller.serverPort());
        server.put("online", controller.state() == RelayController.State.CONNECTED);
        s.put("server", server);
        s.put("activity", events());
        return s;
    }

    private String configVersionLabel() {
        ApiMessages.ConfigData cfg = controller.serverConfig();
        return cfg == null || cfg.configVersion() <= 0 ? "" : "cfg-" + cfg.configVersion();
    }

    private Map<String, Object> rules() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", controller.rulesVersion());
        r.put("domains", controller.domains());
        r.put("ports", controller.ports());
        r.put("count", controller.domains().size());
        r.put("source", "server");
        return r;
    }

    private Map<String, Object> ruleData(ApiMessages.RulesSnapshot snapshot) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("version", snapshot.rulesVersion());
        data.put("domains", snapshot.domains());
        data.put("ports", snapshot.ports());
        data.put("count", snapshot.domains().size());
        return data;
    }

    private Map<String, Object> config() {
        ApiMessages.ConfigData cfg = controller.serverConfig();
        ClientConfig local = controller.copyConfig();
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("host", controller.serverHost());
        server.put("port", controller.serverPort());
        server.put("tlsPinMasked", controller.serverPinMasked());
        server.put("online", controller.state() == RelayController.State.CONNECTED);
        result.put("server", server);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("defaultMode", cfg != null && cfg.defaultMode() != null ? cfg.defaultMode() : controller.defaultMode());
        c.put("ports", cfg != null ? cfg.ports() : controller.ports());
        c.put("maxConnections", cfg != null ? cfg.limits().maxConnections() : local.limits.maxConnections);
        c.put("idleMs", cfg != null ? cfg.timeouts().idleMs() : local.timeouts.idleMs);
        c.put("connectMs", cfg != null ? cfg.timeouts().connectMs() : local.timeouts.connectMs);
        c.put("frameBytes", cfg != null ? cfg.limits().frameBytes() : local.limits.frameBytes);
        c.put("rulesVersion", cfg != null ? cfg.rulesVersion() : controller.rulesVersion());
        c.put("configVersion", cfg != null ? "cfg-" + cfg.configVersion() : "");
        c.put("publicHost", cfg != null ? cfg.publicHost() : controller.serverHost());
        c.put("publicPort", cfg != null ? cfg.publicPort() : controller.serverPort());
        result.put("config", c);
        Map<String, Object> localView = new LinkedHashMap<>();
        localView.put("configPath", controller.configPath().toString());
        localView.put("storesRules", false);
        localView.put("engineDir", controller.engineDir().toString());
        localView.put("engineAvailable", controller.engineAvailable());
        result.put("local", localView);
        return result;
    }

    private List<Map<String, Object>> events() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RelayController.ActivityEvent event : controller.activity()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("time", event.time());
            e.put("type", event.type());
            e.put("text", event.text());
            list.add(e);
        }
        return list;
    }

    private static Map<String, Object> simple(boolean ok, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("message", message == null ? "" : message);
        return m;
    }

    private static Map<String, Object> error(String message) {
        return simple(false, message);
    }

    private boolean authorized(HttpExchange exchange) {
        String presented = exchange.getRequestHeaders().getFirst("X-SR-Token");
        if (presented == null) {
            return false;
        }
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = readBody(exchange.getRequestBody());
        if (bytes.length == 0) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(bytes);
        } catch (Exception e) {
            throw new IOException("请求 JSON 格式错误");
        }
    }

    private static byte[] readBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > MAX_BODY) {
                throw new IOException("请求体过大");
            }
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private void serveStatic(HttpExchange exchange, String path) throws IOException {
        String name;
        if (path == null || path.isEmpty() || "/".equals(path)) {
            name = "index.html";
        } else {
            name = path.substring(1);
        }
        if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
            sendText(exchange, 404, "Not Found");
            return;
        }
        byte[] body;
        try (InputStream in = RelayWebServer.class.getResourceAsStream(WEB_ROOT + name)) {
            if (in == null) {
                sendText(exchange, 404, "Not Found");
                return;
            }
            body = in.readAllBytes();
        }
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType(name));
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, body.length);
        if (!"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static String contentType(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (lower.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (lower.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (lower.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        Log.info("Relay Air 本机 UI 已停止");
    }
}
