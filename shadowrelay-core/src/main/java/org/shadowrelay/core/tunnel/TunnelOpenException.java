package org.shadowrelay.core.tunnel;

import java.io.IOException;
import org.shadowrelay.protocol.RelayStatus;

/** 服务端以非 OK 状态拒绝了探活或打开目标请求。 */
public final class TunnelOpenException extends IOException {
    private final RelayStatus status;

    public TunnelOpenException(RelayStatus status, String message) {
        super(message == null || message.isBlank() ? status.message() : message);
        this.status = status;
    }

    public RelayStatus status() {
        return status;
    }
}
