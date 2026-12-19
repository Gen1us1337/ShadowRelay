package org.shadowrelay.platform.linux;

import java.io.IOException;
import org.shadowrelay.platform.SystemProxyController;

/**
 * Linux 客户端（终端模式）不自动改写桌面环境的代理设置。
 * 启动本地代理后向用户显示 PAC 地址；浏览器是否支持 PAC 由具体环境决定。
 */
public final class LinuxSystemProxy implements SystemProxyController {
    @Override
    public String displayName() {
        return "Linux 终端";
    }

    @Override
    public boolean supportsAutomaticProxy() {
        return false;
    }

    @Override
    public void applyPac(String pacUrl) throws IOException {
        throw new IOException("Linux 终端版不会自动修改桌面代理设置，请使用显示的 PAC 或本地代理地址");
    }

    @Override
    public void restore() throws IOException {
        // 终端版不修改系统设置，因此没有需要恢复的状态。
    }

    @Override
    public String pacHint(String pacUrl) {
        return "PAC 地址：" + pacUrl
                + System.lineSeparator()
                + "若浏览器不支持 PAC，可在需要代理的机器上手工配置 HTTP 代理（仅本机回环端口更安全）。";
    }
}
