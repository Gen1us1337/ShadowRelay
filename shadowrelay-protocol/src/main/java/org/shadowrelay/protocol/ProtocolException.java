package org.shadowrelay.protocol;

import java.io.IOException;

/** 对端发送了不符合协议的帧或握手字段。 */
public class ProtocolException extends IOException {
    public ProtocolException(String message) {
        super(message);
    }
}
