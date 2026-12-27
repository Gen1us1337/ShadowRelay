package org.shadowrelay.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** 帧的读写与边界校验。 */
public final class FrameIO {
    private FrameIO() {
    }

    public static Frame read(InputStream input, int dataFrameMaxBytes) throws IOException {
        DataInputStream in = input instanceof DataInputStream d ? d : new DataInputStream(input);
        int version;
        try {
            version = in.readUnsignedByte();
        } catch (EOFException e) {
            throw new EOFException("对端已关闭连接");
        }
        int type = in.readUnsignedByte();
        int length = in.readUnsignedShort();
        if (version != Protocol.VERSION) {
            throw new ProtocolException("不支持的协议版本: " + version);
        }
        if (!Protocol.isKnownType(type)) {
            throw new ProtocolException("未知的帧类型: " + type);
        }
        int limit;
        if (type == Protocol.TYPE_DATA) {
            limit = Math.max(1, Math.min(dataFrameMaxBytes, Protocol.MAX_WIRE_PAYLOAD));
        } else if (type == Protocol.TYPE_RULE_SYNC) {
            limit = Protocol.MAX_RULE_PAYLOAD;
        } else if (Protocol.isApiType(type)) {
            // 控制 API 的 JSON 帧与 RULE_SYNC 同档：固定 32 KiB，不受数据帧 frameBytes 影响。
            limit = Protocol.MAX_API_PAYLOAD;
        } else {
            limit = Protocol.MAX_CONTROL_PAYLOAD;
        }
        if (length > limit) {
            throw new ProtocolException("帧长度 " + length + " 超过允许值 " + limit);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Frame(type, payload);
    }

    public static void write(OutputStream output, int type, byte[] payload) throws IOException {
        if (!Protocol.isKnownType(type)) {
            throw new IllegalArgumentException("未知的帧类型: " + type);
        }
        if (payload == null || payload.length > Protocol.MAX_WIRE_PAYLOAD) {
            throw new IllegalArgumentException("帧负载长度非法");
        }
        synchronized (output) {
            DataOutputStream out = output instanceof DataOutputStream d ? d : new DataOutputStream(output);
            out.writeByte(Protocol.VERSION);
            out.writeByte(type);
            out.writeShort(payload.length);
            out.write(payload);
            out.flush();
        }
    }

    public static void writeData(OutputStream output, byte[] buffer, int offset, int length) throws IOException {
        byte[] copy = new byte[length];
        System.arraycopy(buffer, offset, copy, 0, length);
        write(output, Protocol.TYPE_DATA, copy);
    }

    public static void writeFin(OutputStream output) throws IOException {
        write(output, Protocol.TYPE_FIN, new byte[0]);
    }

    public static void writeRst(OutputStream output, String message) throws IOException {
        write(output, Protocol.TYPE_RST, encodeMessage(message));
    }

    public static byte[] encodeMessage(String message) {
        byte[] bytes = (message == null ? "" : message).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > Protocol.MAX_MESSAGE_BYTES) {
            byte[] clipped = new byte[Protocol.MAX_MESSAGE_BYTES];
            System.arraycopy(bytes, 0, clipped, 0, clipped.length);
            return clipped;
        }
        return bytes;
    }

    public static String decodeMessage(byte[] payload) {
        return new String(payload, java.nio.charset.StandardCharsets.UTF_8);
    }
}
