package org.shadowrelay.platform;

import java.io.IOException;
import java.util.List;

/**
 * 透明 IP 拦截模式的平台 SPI（后续阶段实现）。
 * Windows 适配器将使用 WinDivert，Linux 适配器将评估 nftables/TPROXY。
 */
public interface TransparentRedirector extends AutoCloseable {
    /**
     * 拦截出站 TCP 流量，把命中 IPv4/CIDR 的连接重定向到本地透明代理。
     * 具体实现必须维护 NAT 映射，并在 FIN/RST/空闲超时后回收表项。
     */
    void start(List<String> ipv4Cidrs) throws IOException;

    @Override
    void close();
}
