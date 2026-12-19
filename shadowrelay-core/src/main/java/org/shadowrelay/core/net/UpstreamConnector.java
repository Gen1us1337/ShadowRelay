package org.shadowrelay.core.net;

import java.io.IOException;
import java.net.Socket;

/** 上游连接抽象。生产实现为 PublicUpstreamConnector；测试可注入本地回显连接器。 */
@FunctionalInterface
public interface UpstreamConnector extends AutoCloseable {
    Socket connect(String domain, int port, int connectTimeoutMs) throws IOException;

    @Override
    default void close() throws Exception {
    }
}
