package org.shadowrelay.core.config;

import org.shadowrelay.core.log.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 香港 Linux 服务端的 JSON 配置。步骤生成的中文注释只写在文档里，文件保持纯 JSON。 */
public final class ServerConfig {
    public int schemaVersion = 1;
    /** 客户端连接时使用的公网 IP 或域名（只用于生成导入配置，不参与监听绑定）。 */
    public String publicHost = "";
    /** 公网端口；0 表示与 listen.port 相同。 */
    public int publicPort = 0;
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
        /** 透明 IP 模式的公网 IPv4/CIDR 白名单；由客户端 RULE_SYNC 热同步或服务端菜单维护。 */
        public List<String> allowedIpCidrs = new ArrayList<>();
        public List<Integer> allowedPorts = new ArrayList<>(List.of(443, 80));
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
