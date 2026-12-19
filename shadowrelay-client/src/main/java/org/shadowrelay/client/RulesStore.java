package org.shadowrelay.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.HostRules;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.config.JsonSupport;

/**
 * 独立分流规则文件（rules.json）：
 * 只保存域名、端口与透明 IP/CIDR 规则，不包含服务器地址、证书指纹或令牌。
 * 也兼容 Android 导出的规则文件（无 ipCidrs 时保留 Windows 现有透明规则）以及 client-bootstrap.json（只取规则）。
 */
public final class RulesStore {
    public static final String FILE_NAME = "rules.json";
    public static final String KIND = "shadowrelay-rules";
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_DOMAINS = 256;
    public static final int MAX_PORTS = 64;
    public static final int MAX_CIDRS = 256;
    private static final long MAX_FILE_BYTES = 512 * 1024;
    private static final Set<String> RULE_FIELDS = Set.of("schemaVersion", "kind", "domains", "ports", "ipCidrs");

    private RulesStore() {
    }

    /** 解析后的规则。ipCidrs 为 null 表示文件里没有该字段（导入时保留当前透明规则）；空列表表示明确清空。 */
    public record RuleSet(List<String> domains, List<Integer> ports, List<String> ipCidrs) {
    }

    public static final class Document {
        public int schemaVersion = SCHEMA_VERSION;
        public String kind = KIND;
        public List<String> domains = new ArrayList<>();
        public List<Integer> ports = new ArrayList<>();
        public List<String> ipCidrs = new ArrayList<>();
    }

    public static Document document(ClientConfig cfg) {
        Document doc = new Document();
        doc.domains = new ArrayList<>(cfg.rules.domains);
        doc.ports = new ArrayList<>(cfg.rules.ports);
        doc.ipCidrs = new ArrayList<>(cfg.transparent.ipCidrs);
        return doc;
    }

    public static String toJson(ClientConfig cfg) throws IOException {
        return JsonSupport.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(document(cfg))
                + System.lineSeparator();
    }

    /** 写入内部分流规则文件（覆盖 client.json 中的旧规则副本，作为规则的权威来源）。 */
    public static void save(Path file, ClientConfig cfg) throws IOException {
        ConfigStore.writeAtomic(file, toJson(cfg).getBytes(StandardCharsets.UTF_8));
    }

    /** 导出给用户选择的文件；格式与内部分流规则文件相同。 */
    public static void export(Path file, ClientConfig cfg) throws IOException {
        save(file, cfg);
    }

    public static RuleSet read(Path file) throws IOException {
        if (file == null) {
            throw new IOException("规则文件路径为空");
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("规则文件不存在：" + file);
        }
        if (Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("规则文件过大（超过 512 KiB）");
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw new IOException("规则文件为空");
        }
        JsonNode root;
        try {
            root = JsonSupport.mapper().readTree(text);
        } catch (JsonProcessingException e) {
            throw new IOException("规则文件不是有效的 JSON：" + e.getOriginalMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IOException("规则文件必须是 JSON 对象");
        }
        int schema = root.has("schemaVersion") ? root.path("schemaVersion").asInt(-1) : SCHEMA_VERSION;
        if (schema != SCHEMA_VERSION) {
            throw new IOException("不支持的规则文件版本：" + schema);
        }
        boolean bootstrap = root.has("serverHost") && root.has("token");
        String kind = root.hasNonNull("kind") ? root.path("kind").asText("") : "";
        if (!kind.isEmpty() && !KIND.equals(kind) && !bootstrap) {
            throw new IOException("不是 ShadowRelay 分流规则文件（kind=" + kind + "）");
        }
        if (!bootstrap) {
            Iterator<String> names = root.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!RULE_FIELDS.contains(name)) {
                    throw new IOException("规则文件包含不支持的字段：" + name);
                }
            }
        }
        JsonNode domainArray = root.get("domains");
        if (domainArray == null || !domainArray.isArray()) {
            throw new IOException("规则文件缺少 domains 数组");
        }
        LinkedHashSet<String> domains = new LinkedHashSet<>();
        for (JsonNode node : domainArray) {
            if (!node.isTextual()) {
                throw new IOException("domains 里的每一项都必须是字符串");
            }
            try {
                domains.add(HostRules.normalizeDomain(node.asText()));
            } catch (IllegalArgumentException e) {
                throw new IOException("域名无效：" + e.getMessage(), e);
            }
        }
        if (domains.size() > MAX_DOMAINS) {
            throw new IOException("域名规则最多 " + MAX_DOMAINS + " 条");
        }
        JsonNode portArray = root.get("ports");
        if (portArray == null || !portArray.isArray() || portArray.isEmpty()) {
            throw new IOException("规则文件缺少 ports 数组（至少一个端口）");
        }
        TreeSet<Integer> ports = new TreeSet<>();
        for (JsonNode node : portArray) {
            if (!node.isIntegralNumber()) {
                throw new IOException("ports 里的每一项都必须是整数端口");
            }
            int port = node.asInt();
            try {
                ClientConfig.checkPort(port, "目标端口");
            } catch (IllegalArgumentException e) {
                throw new IOException(e.getMessage(), e);
            }
            ports.add(port);
        }
        if (ports.size() > MAX_PORTS) {
            throw new IOException("端口规则最多 " + MAX_PORTS + " 条");
        }
        List<String> ipCidrs = null;
        if (root.has("ipCidrs") && !root.get("ipCidrs").isNull()) {
            JsonNode cidrArray = root.get("ipCidrs");
            if (!cidrArray.isArray()) {
                throw new IOException("ipCidrs 必须是数组");
            }
            LinkedHashSet<String> cidrs = new LinkedHashSet<>();
            for (JsonNode node : cidrArray) {
                if (!node.isTextual()) {
                    throw new IOException("ipCidrs 里的每一项都必须是字符串");
                }
                try {
                    cidrs.add(IpRules.normalizeCidr(node.asText()));
                } catch (IllegalArgumentException e) {
                    throw new IOException("IP/CIDR 无效：" + e.getMessage(), e);
                }
            }
            if (cidrs.size() > MAX_CIDRS) {
                throw new IOException("透明 IP/CIDR 规则最多 " + MAX_CIDRS + " 条");
            }
            ipCidrs = new ArrayList<>(cidrs);
        }
        return new RuleSet(new ArrayList<>(domains), new ArrayList<>(ports), ipCidrs);
    }
}
