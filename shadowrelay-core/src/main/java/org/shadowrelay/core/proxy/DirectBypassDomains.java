package org.shadowrelay.core.proxy;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.shadowrelay.core.config.HostRules;

/**
 * 智能模式下的“直连白名单”：DSH 及模型 API 的 /v1 域名。
 *
 * <p>Wintun 的 HTTPS 请求在本地代理处只暴露 {@code CONNECT host:port}，路径被 TLS 加密，
 * 无法按 URL 路径判断 `/v1`。因此本类以“域名”为粒度：内置常见 AI API 域名，并自动读取
 * DSH 本机配置里带 {@code /v1} 路径的 baseURL（配置文件只读，不记录密钥）。命中后：
 * 智能模式绕过服务器规则直接连接；全局模式不调用本白名单，保持全部公网流量走服务器。</p>
 *
 * <p>可通过 {@code -Dshadowrelay.direct.whitelist=a.com,b.com} 或环境变量
 * {@code SHADOWRELAY_DIRECT_WHITELIST} 追加自定义域名；DSH 配置目录可用
 * {@code -Dshadowrelay.dsh.home=<dir>} 覆盖（默认 {@code ~/.dsh}）。</p>
 */
public final class DirectBypassDomains {
    private static final long REFRESH_INTERVAL_MS = 30_000L;
    private static final long MAX_CONFIG_BYTES = 2L * 1024 * 1024;
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern V1_SEGMENT = Pattern.compile("(^|/)v1(/|$)");
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    /** 内置的 DSH / 常见模型 API 域名（后缀匹配会同时覆盖其子域）。 */
    private static final List<String> BUILT_IN = List.of(
            // DSH 官方账号 / 平台 / 静态资源（api./harness./platform./fe-static. 等）
            "deepseek.com",
            // 当前 DSH profile 中配置的 /v1 提供商（动态发现失败时的兜底）
            "4sapi.ai", "ai.rainyun.com",
            // OpenAI / Anthropic / Gemini
            "api.openai.com", "api.anthropic.com", "platform.claude.com",
            "generativelanguage.googleapis.com",
            // DSH 内置 provider 目录中的 /v1 域名
            "ai-gateway.vercel.sh", "api.ant-ling.com", "api.cerebras.ai", "api.fireworks.ai",
            "api.groq.com", "api.kimi.com", "api.meta.ai", "api.moonshot.ai", "api.moonshot.cn",
            "api.pixels.test", "api.together.ai", "api.typesafe.ai", "api.x.ai",
            "api.xiaomimimo.com", "gateway.ai.cloudflare.com", "inference.baseten.co",
            "integrate.api.nvidia.com", "opencode.ai", "openrouter.ai", "router.huggingface.co",
            "token-plan.maas.qianwenaiapi.com", "token-plan.maas.qwencloudapi.com",
            // 常见兼容 /v1 的国内模型 API
            "api.siliconflow.cn", "api.minimax.chat", "api.minimaxi.com", "api.mistral.ai",
            "api.together.xyz", "api.deepinfra.com", "api.perplexity.ai", "api.cohere.ai",
            "dashscope.aliyuncs.com", "open.bigmodel.cn");

    private final Path dshHome;
    private final boolean discoverDsh;
    private final List<String> extras;
    private final Object scanLock = new Object();
    private volatile List<String> domains;
    private volatile long lastScanAt = Long.MIN_VALUE;

    private DirectBypassDomains(Path dshHome, boolean discoverDsh, List<String> extras) {
        this.dshHome = dshHome;
        this.discoverDsh = discoverDsh;
        this.extras = List.copyOf(extras);
        this.domains = scan();
        this.lastScanAt = System.currentTimeMillis();
    }

    /** 生产入口：~/.dsh 自动发现 + 内置域名 + 显式追加项。 */
    public static DirectBypassDomains loadDefault() {
        String configured = System.getProperty("shadowrelay.dsh.home", "").trim();
        Path home = configured.isEmpty()
                ? Path.of(System.getProperty("user.home", ""), ".dsh")
                : Path.of(configured);
        return new DirectBypassDomains(home, true, extraDomains());
    }

    /** 测试入口：显式指定 DSH 配置目录；extras 仍从系统属性读取。 */
    static DirectBypassDomains forHome(Path dshHome, boolean discoverDsh) {
        return new DirectBypassDomains(dshHome, discoverDsh, extraDomains());
    }

    /** 是否命中直连白名单（只供智能模式调用；全局模式必须跳过本判断）。 */
    public boolean matches(String host) {
        if (host == null || host.isBlank() || IPV4.matcher(host.trim()).matches()) {
            return false;
        }
        refreshIfStale();
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return HostRules.matchesAny(domains, normalized);
    }

    /** 当前生效的域名快照（用于日志/诊断）。 */
    public List<String> domains() {
        refreshIfStale();
        return domains;
    }

    private void refreshIfStale() {
        long now = System.currentTimeMillis();
        if (now - lastScanAt < REFRESH_INTERVAL_MS) {
            return;
        }
        synchronized (scanLock) {
            now = System.currentTimeMillis();
            if (now - lastScanAt < REFRESH_INTERVAL_MS) {
                return;
            }
            domains = scan();
            lastScanAt = now;
        }
    }

    private List<String> scan() {
        Set<String> result = new LinkedHashSet<>(BUILT_IN);
        result.addAll(extras);
        if (discoverDsh && dshHome != null) {
            discoverDsh(dshHome, result);
        }
        return List.copyOf(result);
    }

    private static List<String> extraDomains() {
        Set<String> result = new LinkedHashSet<>();
        addConfiguredDomains(result, System.getProperty("shadowrelay.direct.whitelist", ""));
        addConfiguredDomains(result, System.getenv("SHADOWRELAY_DIRECT_WHITELIST"));
        // 环境变量中的 base URL / endpoint（例如 OPENAI_BASE_URL）；只收带 /v1 路径的域名。
        for (var entry : System.getenv().entrySet()) {
            String key = entry.getKey();
            if (key == null || entry.getValue() == null) {
                continue;
            }
            String upper = key.toUpperCase(Locale.ROOT);
            if (!(upper.contains("BASE_URL") || upper.contains("BASEURL") || upper.contains("API_BASE")
                    || upper.contains("API_URL") || upper.endsWith("_ENDPOINT"))) {
                continue;
            }
            for (String url : findUrls(entry.getValue())) {
                addUrlIfV1(result, url);
            }
        }
        return List.copyOf(result);
    }

    private static void addConfiguredDomains(Set<String> result, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        for (String token : raw.split("[,;\\s]+")) {
            String value = trimTrailing(token.trim());
            if (value.isEmpty()) {
                continue;
            }
            if (value.startsWith("http://") || value.startsWith("https://")) {
                addUrlHost(result, value);
            } else {
                addDomain(result, value);
            }
        }
    }

    private static void discoverDsh(Path dshHome, Set<String> result) {
        if (!Files.isDirectory(dshHome)) {
            return;
        }
        addUrlsFromFile(dshHome.resolve(".credentials.yaml"), result);
        Path profiles = dshHome.resolve("profiles");
        if (!Files.isDirectory(profiles)) {
            return;
        }
        try (DirectoryStream<Path> profileDirs = Files.newDirectoryStream(profiles)) {
            for (Path profileDir : profileDirs) {
                if (!Files.isDirectory(profileDir)) {
                    continue;
                }
                try (DirectoryStream<Path> configs = Files.newDirectoryStream(profileDir)) {
                    for (Path config : configs) {
                        String name = config.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (!Files.isRegularFile(config) || !name.startsWith("cordis")
                                || !(name.endsWith(".yml") || name.endsWith(".yaml"))) {
                            continue;
                        }
                        try {
                            if (Files.size(config) > MAX_CONFIG_BYTES) {
                                continue;
                            }
                        } catch (IOException ignored) {
                            continue;
                        }
                        addUrlsFromFile(config, result);
                    }
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void addUrlsFromFile(Path file, Set<String> result) {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            if (Files.size(file) > MAX_CONFIG_BYTES) {
                return;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            for (String url : findUrls(text)) {
                addUrlIfV1(result, url);
            }
        } catch (IOException ignored) {
            // 读不到 DSH 配置时只保留内置白名单，不影响 VPN 主流程。
        }
    }

    private static List<String> findUrls(String text) {
        List<String> urls = new ArrayList<>();
        Matcher matcher = URL.matcher(text == null ? "" : text);
        while (matcher.find()) {
            urls.add(matcher.group());
        }
        return urls;
    }

    private static void addUrlIfV1(Set<String> result, String raw) {
        URI uri;
        try {
            uri = new URI(trimTrailing(raw));
        } catch (URISyntaxException e) {
            return;
        }
        if (uri.getHost() == null || uri.getPath() == null) {
            return;
        }
        if (!V1_SEGMENT.matcher(uri.getPath().toLowerCase(Locale.ROOT)).find()) {
            return;
        }
        addDomain(result, uri.getHost());
    }

    private static void addUrlHost(Set<String> result, String raw) {
        try {
            URI uri = new URI(trimTrailing(raw));
            if (uri.getHost() != null) {
                addDomain(result, uri.getHost());
            }
        } catch (URISyntaxException ignored) {
        }
    }

    private static void addDomain(Set<String> result, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        try {
            String domain = HostRules.normalizeDomain(raw);
            if (domain.equals("localhost") || IPV4.matcher(domain).matches()) {
                return;
            }
            result.add(domain);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private static String trimTrailing(String value) {
        String text = value == null ? "" : value.trim();
        while (text.endsWith(",") || text.endsWith(";") || text.endsWith(")") || text.endsWith("]")
                || text.endsWith("}") || text.endsWith(".")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }
}
