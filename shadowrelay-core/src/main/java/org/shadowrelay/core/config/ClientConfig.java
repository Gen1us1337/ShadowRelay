package org.shadowrelay.core.config;

import org.shadowrelay.core.log.Log;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 浏览器代理模式客户端的可读 JSON 配置。 */
public final class ClientConfig {
    public int schemaVersion = 1;
    public String mode = "wintun";
    public Server server = new Server();
    public Auth auth = new Auth();
    public Proxy proxy = new Proxy();
    public Rules rules = new Rules();
    public Transparent transparent = new Transparent();
    public Timeouts timeouts = new Timeouts();
    public Limits limits = new Limits();
    public Logging logging = new Logging();

    public static final class Server {
        public String host = "";
        public int port = 8443;
        public String tlsCertSha256 = "";
    }

    public static final class Auth {
        public String tokenFile = "secrets/client.token";
    }

    public static final class Proxy {
        public String listenHost = "127.0.0.1";
        public int listenPort = 17890;
        public boolean autoConfigureSystemProxy = true;
    }

    public static final class Rules {
        public List<String> domains = new ArrayList<>(DEFAULT_DOMAINS);
        public List<Integer> ports = new ArrayList<>(List.of(443, 80));
    }

    /** 新配置/新初始化使用的默认可代理域名；后缀规则会同时匹配其子域名。 */
    public static final List<String> DEFAULT_DOMAINS = List.of(
            // Pixiv
            "pixiv.net", "pximg.net", "pixiv.org",
            // YouTube（页面、图片、脚本、API、视频分片）
            "youtube.com", "youtube.com.hk", "youtube.hk", "youtu.be", "googlevideo.com", "ytimg.com",
            "ggpht.com", "gstatic.com", "googleapis.com", "googleusercontent.com",
            // Google 账号与 Gmail（父域 google.com 覆盖 accounts./mail./myaccount. 等）
            "google.com", "gmail.com", "googlemail.com", "recaptcha.net",
            // Spotify Web Player：主站/登录/API、图片与音频 CDN、短链
            "spotify.com", "scdn.co", "spotifycdn.com", "spotifycdn.net", "pscdn.co",
            "spoti.fi", "spotify.link", "spotifycharts.com", "spotifystatus.com",
            // TikTok 国际版网页：主站/API、图片与视频 CDN、静态资源、直播与字节跳动海外服务
            "tiktok.com", "tiktokv.com", "tiktokv.us", "tiktokcdn.com", "tiktokcdn-us.com",
            "tiktokcdn-eu.com", "tiktokrow-cdn.com", "tiktoklivecdn.com", "ttwstatic.com",
            "byteoversea.com", "byteimg.com", "bytedance.com", "bytedns.net", "ibytedtos.com",
            // Yandex 国际版：搜索/门户/邮箱登录、静态与图片 CDN、区域入口及验证码服务
            "yandex.com", "yandex.ru", "yandex.net", "yastatic.net", "ya.ru",
            "yandex.by", "yandex.kz", "yandex.com.tr", "yandexcloud.net",
            // Pornhub：主站及图片/视频 CDN
            "pornhub.com", "phncdn.com", "pornhubpremium.com",
            // Instagram / Facebook 登录与图片、视频 CDN
            "instagram.com", "cdninstagram.com", "ig.me", "facebook.com", "fbcdn.net", "facebook.net",
            // X（Twitter）页面、API、图片/视频 CDN 与短链
            "x.com", "twitter.com", "twimg.com", "t.co", "twttr.com",
            // Telegram Web 与 CDN
            "telegram.org", "telegram.me", "telegram.dog", "t.me", "telegra.ph", "telesco.pe",
            "telegram-cdn.org", "cdn-telegram.org",
            // Discord 页面、API、资源 CDN 与语音信令域名
            "discord.com", "discord.gg", "discordapp.com", "discordapp.net", "discordcdn.com",
            "discord.media", "discordstatus.com"
    );

    /** 透明 IP 拦截模式（Windows 经 WinDivert 实现）；ipCidrs 是额外的 IP/CIDR 目标列表。 */
    public static final class Transparent {
        public boolean enabled = false;
        public List<String> ipCidrs = new ArrayList<>();
    }

    public static final class Timeouts {
        public int connectMs = 10_000;
        public int idleMs = 300_000;
    }

    public static final class Limits {
        public int maxConnections = 256;
        public int frameBytes = 32_768;
    }

    public static final class Logging {
        public String level = "INFO";
        public String file = "logs/client.log";
    }

    public ClientConfig validate() {
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("不支持的配置版本: " + schemaVersion);
        }
        if (!"wintun".equals(mode) && !"browser-proxy".equals(mode)) {
            throw new IllegalArgumentException("客户端模式只支持 wintun 或 browser-proxy");
        }
        boolean wintun = "wintun".equals(mode);
        if (server == null) {
            throw new IllegalArgumentException("缺少 server 配置");
        }
        server.host = normalizeConnectHost(server.host);
        checkPort(server.port, "服务器端口");
        server.tlsCertSha256 = Hashes.normalizeFingerprint(server.tlsCertSha256);
        if (auth == null || auth.tokenFile == null || auth.tokenFile.isBlank()) {
            throw new IllegalArgumentException("auth.tokenFile 不能为空");
        }
        try {
            Path.of(auth.tokenFile.trim());
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("auth.tokenFile 路径非法");
        }
        auth.tokenFile = auth.tokenFile.trim();
        if (proxy == null) {
            throw new IllegalArgumentException("缺少 proxy 配置");
        }
        proxy.listenHost = proxy.listenHost == null ? "" : proxy.listenHost.trim();
        try {
            if (!InetAddress.getByName(proxy.listenHost).isLoopbackAddress()) {
                throw new IllegalArgumentException("本地代理只允许监听回环地址");
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("proxy.listenHost 非法");
        }
        checkPort(proxy.listenPort, "本地代理端口");
        if (rules == null || rules.domains == null || rules.ports == null) {
            throw new IllegalArgumentException("缺少 rules 配置");
        }
        Set<String> domains = new LinkedHashSet<>();
        for (String raw : rules.domains) {
            domains.add(HostRules.normalizeDomain(raw));
        }
        rules.domains = new ArrayList<>(domains);
        Set<Integer> ports = new java.util.TreeSet<>();
        for (Integer p : rules.ports) {
            if (p == null) {
                throw new IllegalArgumentException("规则端口不能为空");
            }
            checkPort(p, "目标端口");
            ports.add(p);
        }
        if (!wintun && ports.isEmpty()) {
            throw new IllegalArgumentException("至少需要允许一个目标端口");
        }
        rules.ports = new ArrayList<>(ports);
        if (transparent == null) {
            transparent = new Transparent();
        }
        if (transparent.ipCidrs == null) {
            throw new IllegalArgumentException("缺少 transparent.ipCidrs 配置");
        }
        Set<String> cidrs = new LinkedHashSet<>();
        for (String rawCidr : transparent.ipCidrs) {
            cidrs.add(IpRules.normalizeCidr(rawCidr));
        }
        if (cidrs.size() > 256) {
            throw new IllegalArgumentException("透明 IP/CIDR 规则最多 256 条");
        }
        transparent.ipCidrs = new ArrayList<>(cidrs);
        List<IpRules.Cidr> parsedCidrs = new ArrayList<>();
        for (String cidr : transparent.ipCidrs) {
            IpRules.Cidr parsed = IpRules.parseCidr(cidr);
            for (IpRules.Cidr previous : parsedCidrs) {
                if (comparedCidrsOverlap(previous, parsed)) {
                    throw new IllegalArgumentException("透明 IP/CIDR 规则重叠：" + cidr
                            + " 与已有规则重叠；请合并为一个 CIDR 或移除重叠项");
                }
            }
            parsedCidrs.add(parsed);
        }
        if (!wintun && rules.domains.isEmpty() && transparent.ipCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要配置一个分流域名或一条透明 IP/CIDR 规则");
        }
        if (timeouts == null) {
            throw new IllegalArgumentException("缺少 timeouts 配置");
        }
        checkRange(timeouts.connectMs, 1_000, 120_000, "连接超时");
        checkRange(timeouts.idleMs, 5_000, 86_400_000, "空闲超时");
        if (limits == null) {
            throw new IllegalArgumentException("缺少 limits 配置");
        }
        checkRange(limits.maxConnections, 1, 10_000, "最大并发连接");
        checkRange(limits.frameBytes, 1_024, 65_535, "单帧字节数");
        if (logging == null || logging.file == null || logging.file.isBlank()) {
            throw new IllegalArgumentException("logging.file 不能为空");
        }
        logging.level = Log.parseLevel(logging.level).name();
        logging.file = logging.file.trim();
        return this;
    }

    private static boolean comparedCidrsOverlap(IpRules.Cidr a, IpRules.Cidr b) {
        long aStart = a.network() & 0xFFFFFFFFL;
        long aEnd = aStart + (1L << (32 - a.prefix())) - 1;
        long bStart = b.network() & 0xFFFFFFFFL;
        long bEnd = bStart + (1L << (32 - b.prefix())) - 1;
        return aStart <= bEnd && bStart <= aEnd;
    }

    public static String normalizeConnectHost(String raw) {
        String host = raw == null ? "" : raw.trim();
        if (host.isEmpty()) {
            throw new IllegalArgumentException("请填写香港服务器的公网 IP 或域名");
        }
        if (host.length() > 253 || host.contains("://") || host.contains("/") || host.contains(" ")
                || host.contains("\t") || host.contains("\r") || host.contains("\n") || host.contains("@")) {
            throw new IllegalArgumentException("服务器地址格式非法（只填写 IP 或域名，不要带端口和协议）");
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return host.toLowerCase(Locale.ROOT);
    }

    public static void checkPort(int port, String label) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException(label + "必须在 1–65535 之间");
        }
    }

    public static void checkRange(int value, int min, int max, String label) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(label + "必须在 " + min + "–" + max + " 之间");
        }
    }
}
