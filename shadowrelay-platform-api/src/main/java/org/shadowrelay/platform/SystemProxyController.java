package org.shadowrelay.platform;

import java.io.IOException;

/** 设置/恢复浏览器使用的系统代理。平台实现负责保存原有配置，退出时恢复。 */
public interface SystemProxyController {
    String displayName();

    boolean supportsAutomaticProxy();

    /** 将系统自动代理配置指向本地 PAC URL。 */
    void applyPac(String pacUrl) throws IOException;

    /** 恢复调用 applyPac 前的设置；如果设置已被其他程序修改，不得覆盖。 */
    void restore() throws IOException;

    /** 清理之前残留且仍属于 ShadowRelay 的设置。 */
    default void restoreIfOwned() throws IOException {
        restore();
    }

    /** 面向终端用户的 PAC 手动配置提示。 */
    default String pacHint(String pacUrl) {
        return "PAC 地址：" + pacUrl;
    }
}
