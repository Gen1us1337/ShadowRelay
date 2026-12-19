package org.shadowrelay.client;

import java.nio.file.Path;
import org.shadowrelay.core.config.ClientConfig;

/**
 * 手工外网烟测驱动：以临时配置启动 ClientApp，打印 READY 和本地代理端口后保持连接，
 * 让 PowerShell/curl 通过该代理请求真实 HTTPS 站点，再自动清理。
 *
 * 用法：ClientAppCurlDriver <client.json> <client-bootstrap.json> <保持毫秒>
 */
public final class ClientAppCurlDriver {
    private ClientAppCurlDriver() {
    }

    public static void main(String[] args) throws Exception {
        ClientApp app = ClientApp.open(Path.of(args[0]));
        try {
            app.importBootstrap(Path.of(args[1]));
            ClientConfig cfg = app.copyConfig();
            cfg.proxy.autoConfigureSystemProxy = false;
            cfg.validate();
            app.updateConfig(cfg);
            app.start();
            System.out.println("READY port=" + app.localProxyPort() + " latencyMs=" + app.lastLatencyMs());
            System.out.flush();
            long hold = Long.parseLong(args[2]);
            Thread.sleep(hold);
            app.stop();
            System.out.println("DONE");
        } finally {
            app.close();
        }
    }
}
