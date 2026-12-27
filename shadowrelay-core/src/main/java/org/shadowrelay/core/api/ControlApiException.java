package org.shadowrelay.core.api;

import java.io.IOException;

/** 服务器控制 API 返回的业务错误（ok=false）。保留错误码便于界面和调用方判断。 */
public final class ControlApiException extends IOException {
    private final String code;

    public ControlApiException(String code, String message) {
        super(message == null || message.isBlank() ? code : message);
        this.code = code == null ? "INTERNAL_ERROR" : code;
    }

    public String code() {
        return code;
    }
}
