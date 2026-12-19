package org.shadowrelay.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 独立的分流规则文件（rules.json）：只包含域名与端口，不包含服务器地址/证书指纹/令牌。
 * 可在 Android 的“分流规则”页导入/导出，也可以复用现有 client-bootstrap.json（只提取 domains/ports）。
 */
final class RulesFile {
    static final String FILE_NAME = "rules.json";
    static final String KIND = "shadowrelay-rules";
    static final int SCHEMA = 1;
    private static final int MAX_FILE_BYTES = 512 * 1024;

    private RulesFile() {
    }

    static final class Rules {
        final ArrayList<String> domains;
        final ArrayList<Integer> ports;

        Rules(ArrayList<String> domains, ArrayList<Integer> ports) {
            this.domains = domains;
            this.ports = ports;
        }
    }

    /**
     * 解析独立规则文件，或兼容现有 client-bootstrap.json（只取其中的 domains 与 ports，不导入服务器/令牌）。
     */
    static Rules parse(String text) throws IllegalArgumentException {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("规则文件为空");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("规则文件过大（超过 512 KiB）");
        }
        JSONObject o;
        try {
            o = new JSONObject(text);
        } catch (Exception e) {
            throw new IllegalArgumentException("规则文件不是有效的 JSON 对象");
        }
        int schema = o.optInt("schemaVersion", SCHEMA);
        if (schema != SCHEMA) {
            throw new IllegalArgumentException("不支持的规则文件版本：" + schema);
        }
        String kind = o.optString("kind", "");
        boolean bootstrap = o.has("serverHost") && o.has("token");
        if (!kind.isEmpty() && !KIND.equals(kind) && !bootstrap) {
            throw new IllegalArgumentException("不是 ShadowRelay 分流规则文件（kind=" + kind + "）");
        }
        JSONArray domainArray = o.optJSONArray("domains");
        if (domainArray == null) {
            throw new IllegalArgumentException("规则文件缺少 domains 数组");
        }
        ArrayList<String> rawDomains = new ArrayList<>();
        for (int i = 0; i < domainArray.length(); i++) {
            rawDomains.add(domainArray.optString(i, ""));
        }
        ArrayList<String> domains = RelayConfig.normalizeDomains(rawDomains);
        JSONArray portArray = o.optJSONArray("ports");
        if (portArray == null) {
            throw new IllegalArgumentException("规则文件缺少 ports 数组（例如 [443, 80]）");
        }
        ArrayList<Integer> rawPorts = new ArrayList<>();
        for (int i = 0; i < portArray.length(); i++) {
            rawPorts.add(portArray.optInt(i, 0));
        }
        ArrayList<Integer> ports = RelayConfig.parsePorts(RelayConfig.normalizePorts(rawPorts));
        return new Rules(domains, ports);
    }

    static String toJson(RelayConfig cfg) {
        try {
            JSONObject o = new JSONObject();
            o.put("schemaVersion", SCHEMA);
            o.put("kind", KIND);
            o.put("domains", new JSONArray(cfg.domains));
            o.put("ports", new JSONArray(cfg.ports));
            return o.toString(2);
        } catch (Exception e) {
            throw new IllegalStateException("规则文件序列化失败：" + e.getMessage(), e);
        }
    }

    static void write(File file, RelayConfig cfg) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建规则文件目录");
        }
        byte[] data = (toJson(cfg) + "\n").getBytes(StandardCharsets.UTF_8);
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp, false)) {
            out.write(data);
            out.getFD().sync();
        }
        if (file.exists() && !file.delete()) {
            // 某些文件系统允许直接覆盖；renameTo 仍可能成功。
        }
        if (!tmp.renameTo(file)) {
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(data);
            } finally {
                if (tmp.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            }
        }
    }

    static String read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_FILE_BYTES) {
                    throw new IOException("规则文件过大（超过 512 KiB）");
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
