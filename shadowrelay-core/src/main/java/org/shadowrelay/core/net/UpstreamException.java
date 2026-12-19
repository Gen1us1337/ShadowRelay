package org.shadowrelay.core.net;

import java.io.IOException;
import org.shadowrelay.protocol.RelayStatus;

/** 上游 DNS 或连接失败，映射为协议状态码。 */
public final class UpstreamException extends IOException {
    private final RelayStatus status;

    public UpstreamException(RelayStatus status, String message) {
        super(message);
        this.status = status;
    }

    public UpstreamException(RelayStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public RelayStatus status() {
        return status;
    }
}
