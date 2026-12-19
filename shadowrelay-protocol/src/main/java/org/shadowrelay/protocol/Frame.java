package org.shadowrelay.protocol;

/**
 * 协议帧：version(1) + type(1) + payloadLength(u16) + payload。
 */
public record Frame(int type, byte[] payload) {
    public Frame {
        if (!Protocol.isKnownType(type)) {
            throw new IllegalArgumentException("未知的帧类型: " + type);
        }
        if (payload == null) {
            throw new IllegalArgumentException("payload 不能为空");
        }
    }
}
