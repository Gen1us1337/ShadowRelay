package org.shadowrelay.core.config;

import org.shadowrelay.core.log.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 香港 Linux 服务端的 JSON 配置。步骤生成的中文注释只写在文档里，文件保持纯 JSON。 */
public final class ServerConfig {
    /** 默认工作模式：客户端按服务器规则（白名单 / RULE_SYNC 规则）决定目标是否可访问。 */
    public static final String MODE_SMART = "smart";
    /** 全局模式：客户端用 OPEN_GLOBAL 打开任意公网目标（仍受 allowGlobal 与公网/SSRF 校验约束）。 */
    public static final String MODE_GLOBAL = "global";

    public int schemaVersion = 1;
    /** 客户端连接时使用的公网 IP 或域名（只用于生成导入配置，不参与监听绑定）。 */
    public String publicHost = "";
    /** 公网端口；0 表示与 listen.port 相同。 */
    public int publicPort = 0;
    /**
     * 服务器建议的客户端默认工作模式：{@link #MODE_SMART} 或 {@link #MODE_GLOBAL}。
     * 旧 server.json 缺少该字段时按 "smart" 处理（字段初始值）。
     */
    public String defaultMode = MODE_SMART;
    /**
     * 规则修订号：域名 / IP-CIDR / 端口规则集每成功变化一次递增 1。
     * 旧 server.json 缺少该字段时默认为 1；客户端据此判断本地缓存的规则是否过期。
     */
    public long rulesVersion = 1;
    /**
     * 配置文件修订号：每次成功持久化 server.json 变更（规则变化、默认模式、公网地址、初始化等）递增 1。
     * 旧 server.json 缺少该字段时默认为 1。
     */
    public long configVersion = 1;
    public Listen listen = new Listen();
    public Tls tls = new Tls();
    public Auth auth = new Auth();
    public Policy policy = new Policy();
    public Timeouts timeouts = new Timeouts();
    public Limits limits = new Limits();
    public Logging logging = new Logging();

    public static final class Listen {
        public String host = "0.0.0.0";
        public int port = 8443;
    }

    public static final class Tls {
        public String certFile = "server.crt";
        public String keyFile = "server.key";
    }

    public static final class Auth {
        public List<ClientCredential> clients = new ArrayList<>();
    }

    public static final class ClientCredential {
        public String id = "default";
        public String tokenSha256 = "";

        public ClientCredential() {
        }

        public ClientCredential(String id, String tokenSha256) {
            this.id = id;
            this.tokenSha256 = tokenSha256;
        }
    }

    public static final class Policy {
        public List<String> allowedDomainSuffixes = new ArrayList<>(ClientConfig.DEFAULT_DOMAINS);
        /** 透明 IP 模式的公网 IPv4/CIDR 白名单；由控制 API / 服务端菜单 / 兼容的客户端 RULE_SYNC 维护。 */
        public List<String> allowedIpCidrs = new ArrayList<>();
        public List<Integer> allowedPorts = new ArrayList<>(List.of(443, 80));
        /**
         * 是否允许客户端通过 OPEN_GLOBAL 跳过域名/端口/CIDR 白名单。
         * 关闭后 OPEN_GLOBAL 一律返回 FORBIDDEN_TARGET；OPEN 始终仍按白名单校验。默认 true。
         */
        public boolean allowGlobal = true;
    }

    public static final class Timeouts {
        public int connectMs = 10_000;
        public int idleMs = 300_000;
        public int handshakeMs = 10_000;
    }

    public static final class Limits {
        public int maxConnections = 1_024;
        public int frameBytes = 32_768;
    }

    public static final class Logging {
        public String level = "INFO";
        public String file = "logs/server.log";
    }

    public ServerConfig validate() {
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("不支持的配置版本: " + schemaVersion);
        }
        if (listen == null || listen.host == null || listen.host.isBlank()
                || listen.host.contains(" ") || listen.host.contains("/")) {
            throw new IllegalArgumentException("listen.host 非法");
        }
        if (listen.port < 0 || listen.port > 65_535) {
            throw new IllegalArgumentException("监听端口必须在 0–65535 之间");
        }
        if (publicHost == null) {
            publicHost = "";
        }
        publicHost = publicHost.trim();
        if (!publicHost.isEmpty()) {
            publicHost = ClientConfig.normalizeConnectHost(publicHost);
        }
        if (publicPort < 0 || publicPort > 65_535) {
            throw new IllegalArgumentException("公网端口必须在 0–65535 之间");
        }
        if (defaultMode == null || defaultMode.isBlank()) {
            defaultMode = MODE_SMART;
        }
        defaultMode = defaultMode.trim().toLowerCase(java.util.Locale.ROOT);
        if (!defaultMode.equals(MODE_SMART) && !defaultMode.equals(MODE_GLOBAL)) {
            throw new IllegalArgumentException("defaultMode 只能是 smart 或 global: " + defaultMode);
        }
        if (rulesVersion < 1) {
            throw new IllegalArgumentException("rulesVersion 必须大于等于 1");
        }
        if (configVersion < 1) {
            throw new IllegalArgumentException("configVersion 必须大于等于 1");
        }
        listen.host = listen.host.trim();
        if (tls == null || tls.certFile == null || tls.certFile.isBlank()
                || tls.keyFile == null || tls.keyFile.isBlank()) {
            throw new IllegalArgumentException("tls.certFile 与 tls.keyFile 不能为空");
        }
        tls.certFile = tls.certFile.trim();
        tls.keyFile = tls.keyFile.trim();
        if (auth == null || auth.clients == null || auth.clients.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个客户端凭据 auth.clients");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (ClientCredential credential : auth.clients) {
            if (credential == null || credential.id == null || credential.id.isBlank()) {
                throw new IllegalArgumentException("客户端凭据 id 不能为空");
            }
            credential.id = credential.id.trim();
            if (!ids.add(credential.id)) {
                throw new IllegalArgumentException("客户端凭据 id 重复: " + credential.id);
            }
            if (credential.tokenSha256 == null || !credential.tokenSha256.trim().matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("客户端凭据 tokenSha256 应为 64 位十六进制字符");
            }
            credential.tokenSha256 = credential.tokenSha256.trim().toLowerCase();
        }
        if (policy == null || policy.allowedDomainSuffixes == null || policy.allowedPorts == null) {
            throw new IllegalArgumentException("缺少 policy 配置");
        }
        if (policy.allowedIpCidrs == null) {
            policy.allowedIpCidrs = new ArrayList<>();
        }
        Set<String> domains = new LinkedHashSet<>();
        for (String raw : policy.allowedDomainSuffixes) {
            domains.add(HostRules.normalizeDomain(raw));
        }
        policy.allowedDomainSuffixes = new ArrayList<>(domains);
        Set<String> cidrs = new LinkedHashSet<>();
        for (String rawCidr : policy.allowedIpCidrs) {
            cidrs.add(IpRules.normalizeCidr(rawCidr));
        }
        if (cidrs.size() > 256) {
            throw new IllegalArgumentException("允许的 IP/CIDR 规则最多 256 条");
        }
        policy.allowedIpCidrs = new ArrayList<>(cidrs);
        Set<Integer> ports = new TreeSet<>();
        for (Integer p : policy.allowedPorts) {
            if (p == null) {
                throw new IllegalArgumentException("允许端口不能为空");
            }
            ClientConfig.checkPort(p, "允许的目标端口");
            ports.add(p);
        }
        if (ports.isEmpty()) {
            throw new IllegalArgumentException("至少需要允许一个目标端口");
        }
        policy.allowedPorts = new ArrayList<>(ports);
        if (policy.allowedDomainSuffixes.isEmpty() && policy.allowedIpCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要允许一个目标域名或 IP/CIDR");
        }
        if (timeouts == null) {
            throw new IllegalArgumentException("缺少 timeouts 配置");
        }
        ClientConfig.checkRange(timeouts.connectMs, 1_000, 120_000, "连接上游超时");
        ClientConfig.checkRange(timeouts.idleMs, 5_000, 86_400_000, "空闲超时");
        ClientConfig.checkRange(timeouts.handshakeMs, 1_000, 60_000, "握手超时");
        if (limits == null) {
            throw new IllegalArgumentException("缺少 limits 配置");
        }
        ClientConfig.checkRange(limits.maxConnections, 1, 20_000, "最大并发连接");
        ClientConfig.checkRange(limits.frameBytes, 1_024, 65_535, "单帧字节数");
        if (logging == null || logging.file == null || logging.file.isBlank()) {
            throw new IllegalArgumentException("logging.file 不能为空");
        }
        logging.level = Log.parseLevel(logging.level).name();
        logging.file = logging.file.trim();
        return this;
    }
}
