package org.shadowrelay.core.proxy;

import java.util.List;

/** 生成不依赖 PAC 扩展函数的 JS 脚本；只有命中域名后缀的请求才会使用本地代理。 */
public final class PacScript {
    private PacScript() {
    }

    public static String build(List<String> domains, String listenHost, int listenPort) {
        StringBuilder rules = new StringBuilder();
        for (String domain : domains) {
            if (!domain.matches("[a-z0-9.-]+")) {
                throw new IllegalArgumentException("PAC 域名包含非法字符: " + domain);
            }
            if (rules.length() > 0) {
                rules.append(", ");
            }
            rules.append('"').append(domain).append('"');
        }
        String host = listenHost.contains(":") ? "[" + listenHost + "]" : listenHost;
        String proxy = "PROXY " + host + ":" + listenPort;
        return String.join("\n",
                "// ShadowRelay PAC v1 — generated locally, no remote script is loaded.",
                "function FindProxyForURL(url, host) {",
                "    if (!host) return \"DIRECT\";",
                "    host = host.toLowerCase();",
                "    if (host.charAt(host.length - 1) === \".\") host = host.substring(0, host.length - 1);",
                "    var rules = [" + rules + "];",
                "    for (var i = 0; i < rules.length; i++) {",
                "        var rule = rules[i];",
                "        if (host === rule || (host.length > rule.length + 1 &&",
                "                host.lastIndexOf(\".\" + rule) === host.length - rule.length - 1)) {",
                "            return \"" + proxy + "\";",
                "        }",
                "    }",
                "    return \"DIRECT\";",
                "}",
                "");
    }
}
