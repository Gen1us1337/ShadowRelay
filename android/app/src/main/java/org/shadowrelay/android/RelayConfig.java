package org.shadowrelay.android;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** 客户端连接/规则/主题配置。令牌保存在应用私有 SharedPreferences 内，不写日志。 */
final class RelayConfig {
    static final String PREF_KEY = "shadowrelay_config_v1";
    String serverHost = "";
    int serverPort = 8443;
    String tlsCertSha256 = "";
    String token = "";
    ArrayList<String> domains = new ArrayList<>();
    ArrayList<Integer> ports = new ArrayList<>(Arrays.asList(443, 80));
    String theme = "neon";

    static RelayConfig load(SharedPreferences sp) {
        String raw = sp.getString(PREF_KEY, null);
        RelayConfig c = new RelayConfig();
        if (raw != null) {
            try {
                JSONObject o = new JSONObject(raw);
                c.serverHost = o.optString("serverHost", "");
                c.serverPort = o.optInt("serverPort", 8443);
                c.tlsCertSha256 = o.optString("tlsCertSha256", "");
                c.token = o.optString("token", "");
                c.domains = new ArrayList<>();
                JSONArray d = o.optJSONArray("domains");
                if (d != null) {
                    for (int i = 0; i < d.length(); i++) {
                        c.domains.add(d.optString(i));
                    }
                }
                c.ports = new ArrayList<>();
                JSONArray p = o.optJSONArray("ports");
                if (p != null) {
                    for (int i = 0; i < p.length(); i++) {
                        c.ports.add(p.optInt(i));
                    }
                }
                if (c.ports.isEmpty()) {
                    c.ports.addAll(Arrays.asList(443, 80));
                }
                String theme = o.optString("theme", "neon");
                c.theme = isTheme(theme) ? theme : "neon";
            } catch (Exception ignored) {
            }
        }
        return c;
    }

    static boolean isTheme(String name) {
        return "neon".equals(name) || "frost".equals(name) || "noir".equals(name) || "lilac".equals(name);
    }

    void save(SharedPreferences sp) {
        try {
            JSONObject o = new JSONObject();
            o.put("serverHost", serverHost);
            o.put("serverPort", serverPort);
            o.put("tlsCertSha256", tlsCertSha256);
            o.put("token", token);
            o.put("domains", new JSONArray(domains));
            o.put("ports", new JSONArray(ports));
            o.put("theme", theme);
            sp.edit().putString(PREF_KEY, o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    RelayConfig copy() {
        RelayConfig c = new RelayConfig();
        c.serverHost = serverHost;
        c.serverPort = serverPort;
        c.tlsCertSha256 = tlsCertSha256;
        c.token = token;
        c.domains = new ArrayList<>(domains);
        c.ports = new ArrayList<>(ports);
        c.theme = theme;
        return c;
    }

    boolean isConfigured() {
        return serverHost != null && !serverHost.trim().isEmpty()
                && serverPort > 0 && serverPort <= 65535
                && tlsCertSha256 != null && tlsCertSha256.matches("[0-9a-fA-F]{64}")
                && token != null && !token.trim().isEmpty()
                && domains != null && !domains.isEmpty()
                && ports != null && !ports.isEmpty();
    }

    static String normalizeHost(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("服务器地址不能为空");
        }
        String h = raw.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || h.contains("://") || h.contains("/") || h.contains(" ")
                || h.contains("\t") || h.contains("\n") || h.contains("@")) {
            throw new IllegalArgumentException("服务器地址应是 IP 或域名，不带 http:// 与端口");
        }
        return h;
    }

    static String normalizeFingerprint(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("证书指纹不能为空");
        }
        String f = raw.replaceAll("[^0-9a-fA-F]", "").toLowerCase(Locale.ROOT);
        if (f.length() != 64) {
            throw new IllegalArgumentException("证书 SHA-256 指纹应为 64 位十六进制");
        }
        return f;
    }

    static String normalizeDomain(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("域名不能为空");
        }
        String d = raw.trim().toLowerCase(Locale.ROOT);
        if (d.startsWith("*.")) {
            d = d.substring(2);
        }
        while (d.endsWith(".")) {
            d = d.substring(0, d.length() - 1);
        }
        if (d.isEmpty() || d.length() > 253 || d.contains("://") || d.contains("/") || d.contains(":")
                || d.contains(" ") || d.contains("\t") || d.contains("\n") || d.contains("..")
                || !d.matches("[a-z0-9][a-z0-9.-]*[a-z0-9]")
                || d.matches("[0-9.]+")) {
            throw new IllegalArgumentException("域名格式不正确：" + raw);
        }
        return d;
    }

    static ArrayList<String> normalizeDomains(List<String> raw) {
        if (raw == null) {
            throw new IllegalArgumentException("至少保留一个域名");
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String d : raw) {
            out.add(normalizeDomain(d));
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("至少保留一个域名");
        }
        if (out.size() > 256) {
            throw new IllegalArgumentException("域名规则最多 256 条");
        }
        return new ArrayList<>(out);
    }

    static ArrayList<Integer> parsePorts(String text) {
        if (text == null) {
            throw new IllegalArgumentException("至少填写一个端口");
        }
        TreeSet<Integer> set = new TreeSet<>();
        for (String part : text.trim().split("[,\\s]+")) {
            if (part.isEmpty()) {
                continue;
            }
            int port;
            try {
                port = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("端口必须是数字：" + part);
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("端口必须在 1–65535 之间：" + port);
            }
            set.add(port);
        }
        if (set.isEmpty()) {
            throw new IllegalArgumentException("至少填写一个端口");
        }
        if (set.size() > 64) {
            throw new IllegalArgumentException("端口最多 64 个");
        }
        return new ArrayList<>(set);
    }

    static String normalizePorts(List<Integer> ports) {
        StringBuilder sb = new StringBuilder();
        for (Integer p : ports) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        return sb.toString();
    }
}
