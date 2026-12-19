package org.shadowrelay.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.shadowrelay.core.config.Bootstrap;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.FilePermissions;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.config.ServerConfig;
import org.shadowrelay.core.config.TokenStore;
import org.shadowrelay.core.tls.CertTools;

/** 服务端初始化与离线管理：证书、令牌、允许域名、客户端引导文件。 */
public final class ServerSetup {
    public static final String TOKEN_FILE = "client-token.txt";
    public static final String BOOTSTRAP_FILE = "client-bootstrap.json";

    private ServerSetup() {
    }

    public static ServerConfig load(Path configPath) throws IOException {
        return new ConfigStore<>(ServerConfig.class, configPath).load()
                .orElseThrow(() -> new IOException("尚未初始化服务端配置：" + configPath
                        + "。请先运行服务端菜单的“初始化/重新配置”"))
                .validate();
    }

    public static Path baseDir(Path configPath) {
        Path parent = configPath.toAbsolutePath().normalize().getParent();
        return parent == null ? Path.of(".").toAbsolutePath().normalize() : parent;
    }

    /** 首次生成或轮换全部凭据。旧证书与旧令牌立即失效；保留超时、限额等已有配置。 */
    public static ServerConfig initialize(Path configPath, String publicHost, int listenPort,
                                          List<String> domains, List<String> ipCidrs,
                                          List<Integer> allowedPorts)
            throws Exception {
        Path absolute = configPath.toAbsolutePath().normalize();
        Path dir = baseDir(absolute);
        Files.createDirectories(dir);
        ConfigStore<ServerConfig> store = new ConfigStore<>(ServerConfig.class, absolute);
        ServerConfig config = new ServerConfig();
        if (Files.exists(absolute)) {
            try {
                config = store.load().orElseGet(ServerConfig::new);
            } catch (IOException ignored) {
                config = new ServerConfig();
            }
        }
        String host = ClientConfig.normalizeConnectHost(publicHost);
        ClientConfig.checkPort(listenPort, "监听端口");
        config.schemaVersion = 1;
        config.publicHost = host;
        config.publicPort = 0;
        config.listen.host = config.listen == null || config.listen.host == null || config.listen.host.isBlank()
                ? "0.0.0.0" : config.listen.host;
        config.listen.port = listenPort;
        config.tls.certFile = "server.crt";
        config.tls.keyFile = "server.key";
        List<String> normalizedDomains = normalizeDomains(domains);
        List<String> normalizedCidrs = normalizeCidrs(ipCidrs);
        if (normalizedDomains.isEmpty() && normalizedCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要允许一个域名或一条 IP/CIDR 规则");
        }
        config.policy.allowedDomainSuffixes = normalizedDomains;
        config.policy.allowedIpCidrs = normalizedCidrs;
        config.policy.allowedPorts = normalizePorts(allowedPorts);
        String token = TokenStore.generate();
        config.auth.clients = new ArrayList<>();
        config.auth.clients.add(new ServerConfig.ClientCredential("default", Hashes.sha256Hex(token)));
        config.validate();
        CertTools.generateAndSave(dir.resolve(config.tls.certFile), dir.resolve(config.tls.keyFile));
        TokenStore.save(dir.resolve(TOKEN_FILE), token);
        store.save(config);
        writeBootstrap(config, absolute);
        return config;
    }

    /** 从现有证书、令牌与配置重新生成客户端导入文件。 */
    public static Path writeBootstrap(ServerConfig config, Path configPath) throws Exception {
        Path dir = baseDir(configPath);
        if (config.publicHost == null || config.publicHost.isBlank()) {
            throw new IOException("server.json 未填写 publicHost，无法生成客户端连接地址");
        }
        String token = TokenStore.load(dir.resolve(TOKEN_FILE));
        if (token.isBlank()) {
            throw new IOException("缺少 " + TOKEN_FILE + "，无法恢复原始令牌；请在服务端菜单重新初始化以轮换凭据");
        }
        CertTools.KeyMaterial cert = CertTools.load(
                dir.resolve(config.tls.certFile), dir.resolve(config.tls.keyFile));
        Bootstrap bootstrap = new Bootstrap();
        bootstrap.schemaVersion = 1;
        bootstrap.serverHost = config.publicHost;
        bootstrap.serverPort = config.publicPort == 0 ? config.listen.port : config.publicPort;
        bootstrap.tlsCertSha256 = cert.fingerprint();
        bootstrap.token = token;
        bootstrap.domains = new ArrayList<>(config.policy.allowedDomainSuffixes);
        bootstrap.ipCidrs = new ArrayList<>(config.policy.allowedIpCidrs);
        bootstrap.ports = new ArrayList<>(config.policy.allowedPorts);
        bootstrap.validate();
        Path file = dir.resolve(BOOTSTRAP_FILE);
        bootstrap.save(file);
        FilePermissions.ownerReadWrite(file);
        return file;
    }

    public static String fingerprint(ServerConfig config, Path configPath) throws Exception {
        Path dir = baseDir(configPath);
        return CertTools.load(dir.resolve(config.tls.certFile), dir.resolve(config.tls.keyFile)).fingerprint();
    }

    public static ServerConfig updateDomains(Path configPath, String domainText) throws IOException {
        Path absolute = configPath.toAbsolutePath().normalize();
        ServerConfig config = load(absolute);
        config.policy.allowedDomainSuffixes = parseDomains(domainText);
        config.validate();
        new ConfigStore<>(ServerConfig.class, absolute).save(config);
        return config;
    }

    public static ServerConfig updateWhitelist(Path configPath, String domainText, String ipCidrText,
                                               String portText) throws IOException {
        Path absolute = configPath.toAbsolutePath().normalize();
        ServerConfig config = load(absolute);
        List<String> normalizedDomains = domainText == null || domainText.isBlank()
                ? new ArrayList<>() : parseDomains(domainText);
        List<String> normalizedCidrs = parseCidrs(ipCidrText);
        if (normalizedDomains.isEmpty() && normalizedCidrs.isEmpty()) {
            throw new IllegalArgumentException("至少需要允许一个域名或一条 IP/CIDR 规则");
        }
        config.policy.allowedDomainSuffixes = normalizedDomains;
        config.policy.allowedIpCidrs = normalizedCidrs;
        config.policy.allowedPorts = parsePorts(portText);
        config.validate();
        new ConfigStore<>(ServerConfig.class, absolute).save(config);
        return config;
    }

    public static ServerConfig updatePublicHost(Path configPath, String publicHost) throws Exception {
        Path absolute = configPath.toAbsolutePath().normalize();
        ServerConfig config = load(absolute);
        config.publicHost = ClientConfig.normalizeConnectHost(publicHost);
        config.validate();
        new ConfigStore<>(ServerConfig.class, absolute).save(config);
        return config;
    }

    public static List<String> parseDomains(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("至少填写一个域名，例如 pixiv.net,pximg.net,pixiv.org");
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : text.trim().split("[,\\s]+")) {
            if (!part.isBlank()) {
                result.add(HostRules.normalizeDomain(part));
            }
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("至少填写一个域名");
        }
        return new ArrayList<>(result);
    }

    /** 解析 "a.b.c.d" 或 "a.b.c.d/prefix"；空白返回空列表。规范化为网络地址/前缀。 */
    public static List<String> parseCidrs(String text) {
        Set<String> result = new LinkedHashSet<>();
        if (text != null) {
            for (String part : text.trim().split("[,\\s]+")) {
                if (!part.isBlank()) {
                    result.add(IpRules.normalizeCidr(part));
                }
            }
        }
        if (result.size() > 256) {
            throw new IllegalArgumentException("IP/CIDR 规则最多 256 条");
        }
        return new ArrayList<>(result);
    }

    public static List<String> normalizeDomains(List<String> rawDomains) {
        Set<String> result = new LinkedHashSet<>();
        if (rawDomains != null) {
            for (String raw : rawDomains) {
                if (raw != null && !raw.isBlank()) {
                    result.add(HostRules.normalizeDomain(raw));
                }
            }
        }
        if (result.size() > 256) {
            throw new IllegalArgumentException("允许域名最多 256 个");
        }
        return new ArrayList<>(result);
    }

    public static List<String> normalizeCidrs(List<String> rawCidrs) {
        Set<String> result = new LinkedHashSet<>();
        if (rawCidrs != null) {
            for (String raw : rawCidrs) {
                if (raw != null && !raw.isBlank()) {
                    result.add(IpRules.normalizeCidr(raw));
                }
            }
        }
        if (result.size() > 256) {
            throw new IllegalArgumentException("IP/CIDR 规则最多 256 条");
        }
        return new ArrayList<>(result);
    }

    public static List<Integer> parsePorts(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("端口不能为空，例如 443,80");
        }
        List<Integer> raw = new ArrayList<>();
        for (String part : text.trim().split("[,\\s]+")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                int port = Integer.parseInt(part);
                raw.add(port);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("端口格式非法：" + part);
            }
        }
        return normalizePorts(raw);
    }

    public static List<Integer> normalizePorts(List<Integer> ports) {
        if (ports == null || ports.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个端口，例如 443,80");
        }
        Set<Integer> result = new TreeSet<>();
        for (Integer port : ports) {
            if (port == null) {
                throw new IllegalArgumentException("端口不能为空");
            }
            ClientConfig.checkPort(port, "端口");
            result.add(port);
        }
        return new ArrayList<>(result);
    }
}
