package org.shadowrelay.client;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.shadowrelay.core.api.ApiMessages;

/**
 * Relay Air 原生 Swing 界面与业务控制器之间的最小接口。
 *
 * <p>生产环境由 {@link RelayController} 实现；测试/视觉回归可以注入内存 Mock，
 * 从而在不启动真实 Wintun、不连接服务器的前提下渲染所有页面状态。</p>
 */
interface RelayUiSource {
    RelayController.State state();

    String lastError();

    String theme();

    boolean isAdministrator();

    boolean engineAvailable();

    boolean serverConfigured();

    String serverHost();

    int serverPort();

    String serverPinMasked();

    /** 完整证书 SHA-256 指纹（不是秘密，用于手动编辑连接信息时回填）。 */
    String serverPin();

    String mode();

    String defaultMode();

    long latencyMs();

    long speedUpBps();

    long speedDownBps();

    int activeConnections();

    int tunneledConnections();

    int directConnections();

    long connectedSeconds();

    long rulesVersion();

    List<String> domains();

    List<Integer> ports();

    List<String> ipCidrs();

    List<RelayController.ActivityEvent> activity();

    ApiMessages.ConfigData serverConfig();

    Path configPath();

    Path configDir();

    Path engineDir();

    String loadToken();

    void connect() throws IOException;

    void disconnect();

    String setMode(String requested) throws IOException;

    ApiMessages.RulesSnapshot addRule(String domain) throws IOException;

    ApiMessages.RulesSnapshot removeRule(String domain) throws IOException;

    ApiMessages.RulesSnapshot refreshRules() throws IOException;

    ApiMessages.ConfigData refreshConfig() throws IOException;

    List<RelayController.ChannelView> channels() throws IOException;

    void setTheme(String requested);

    String elevateMessage();

    void importBootstrap(String json) throws IOException;

    void updateConnection(String host, int port, String pin, String token) throws IOException;

    void close();
}
