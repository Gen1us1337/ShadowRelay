package org.shadowrelay.core.config;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 服务端初始化后生成的客户端导入文件。含原始令牌，因此只保存在服务端 data 目录并应尽快安全传输给客户端。
 */
public final class Bootstrap {
    public int schemaVersion = 1;
    public String serverHost = "";
    public int serverPort = 8443;
    public String tlsCertSha256 = "";
    public String token = "";
    public List<String> domains = new ArrayList<>();
    public List<String> ipCidrs = new ArrayList<>();
    public List<Integer> ports = new ArrayList<>();

    public Bootstrap validate() {
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("不支持的导入配置版本: " + schemaVersion);
        }
        serverHost = ClientConfig.normalizeConnectHost(serverHost);
        ClientConfig.checkPort(serverPort, "服务器端口");
        tlsCertSha256 = Hashes.normalizeFingerprint(tlsCertSha256);
        if (token == null || token.trim().length() < 16 || token.trim().length() > 512) {
            throw new IllegalArgumentException("导入配置中的令牌无效");
        }
        token = token.trim();
        Set<String> normalizedDomains = new LinkedHashSet<>();
        if (domains != null) {
            for (String d : domains) {
                normalizedDomains.add(HostRules.normalizeDomain(d));
            }
        }
        domains = new ArrayList<>(normalizedDomains);
        Set<String> normalizedCidrs = new LinkedHashSet<>();
        if (ipCidrs != null) {
            for (String cidr : ipCidrs) {
                normalizedCidrs.add(IpRules.normalizeCidr(cidr));
            }
        }
        ipCidrs = new ArrayList<>(normalizedCidrs);
        if (domains.isEmpty() && ipCidrs.isEmpty()) {
            domains = new ArrayList<>(ClientConfig.DEFAULT_DOMAINS);
        }
        Set<Integer> normalizedPorts = new TreeSet<>();
        if (ports != null) {
            for (Integer p : ports) {
                if (p != null) {
                    ClientConfig.checkPort(p, "目标端口");
                    normalizedPorts.add(p);
                }
            }
        }
        if (normalizedPorts.isEmpty()) {
            normalizedPorts.addAll(List.of(80, 443));
        }
        ports = new ArrayList<>(normalizedPorts);
        return this;
    }

    public static Bootstrap load(Path path) throws IOException {
        return JsonSupport.mapper().readValue(path.toFile(), Bootstrap.class);
    }

    public void save(Path path) throws IOException {
        ConfigStore.writeTextAtomic(path, JsonSupport.mapper().writerWithDefaultPrettyPrinter()
                .writeValueAsString(this) + System.lineSeparator());
    }
}
