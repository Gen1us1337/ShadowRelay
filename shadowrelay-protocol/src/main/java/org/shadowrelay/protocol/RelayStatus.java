package org.shadowrelay.protocol;

/** OPEN 与 PONG 的控制状态码。 */
public enum RelayStatus {
    OK(0, "成功"),
    BAD_REQUEST(1, "请求格式错误"),
    AUTH_FAILED(2, "认证失败：令牌无效"),
    FORBIDDEN_TARGET(3, "目标不在允许列表中"),
    DNS_FAILED(4, "香港节点解析目标域名失败"),
    CONNECT_TIMEOUT(5, "香港节点连接目标超时"),
    CONNECT_REFUSED(6, "目标拒绝了香港节点的连接"),
    CONNECT_FAILED(7, "香港节点连接目标失败"),
    SERVER_BUSY(8, "香港节点并发已满，请稍后再试"),
    TOO_LARGE(9, "请求超过大小限制"),
    INTERNAL_ERROR(10, "香港节点内部错误");

    private final int code;
    private final String message;

    RelayStatus(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int code() {
        return code;
    }

    public String message() {
        return message;
    }

    public static RelayStatus fromCode(int code) {
        for (RelayStatus s : values()) {
            if (s.code == code) {
                return s;
            }
        }
        return INTERNAL_ERROR;
    }
}
