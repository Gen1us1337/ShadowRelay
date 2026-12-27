package org.shadowrelay.protocol;

/**
 * ShadowRelay 应用层协议常量。
 *
 * <p>协议 v1 运行在 TLS 1.3 之上，每条本地连接使用一条独立的 TLS 连接。
 * 所有多字节整数均为网络字节序（大端）。</p>
 */
public final class Protocol {
    private Protocol() {
    }

    public static final int VERSION = 1;

    /** 单帧负载上限，也是 u16 长度字段能表达的最大值。 */
    public static final int MAX_WIRE_PAYLOAD = 65_535;
    /** 握手/控制帧负载上限。 */
    public static final int MAX_CONTROL_PAYLOAD = 2_048;
    /** RULE_SYNC 可以携带多组域名/CIDR/端口，单独提高上限。 */
    public static final int MAX_RULE_PAYLOAD = 32_768;
    /**
     * 控制 API 帧（API_REQUEST / API_RESPONSE / API_EVENT）的 JSON 负载上限。
     * 与 RULE_SYNC 同档（32 KiB），不受数据帧 frameBytes 影响，保证规则快照一定能装进单帧。
     */
    public static final int MAX_API_PAYLOAD = 32_768;
    public static final int MAX_ADDRESS_BYTES = 255;
    public static final int MAX_TOKEN_BYTES = 512;
    public static final int MAX_MESSAGE_BYTES = 512;

    public static final int TYPE_OPEN = 1;
    public static final int TYPE_OPEN_RESULT = 2;
    public static final int TYPE_DATA = 3;
    public static final int TYPE_FIN = 4;
    public static final int TYPE_RST = 5;
    public static final int TYPE_PING = 6;
    public static final int TYPE_PONG = 7;
    public static final int TYPE_RULE_SYNC = 8;
    public static final int TYPE_RULE_SYNC_RESULT = 9;
    /** 控制 API 请求（客户端 → 服务端，JSON 信封 {"id","op","token","args"}）。 */
    public static final int TYPE_API_REQUEST = 10;
    /** 控制 API 响应（服务端 → 客户端，JSON 信封 {"id","ok","data","error"}）。 */
    public static final int TYPE_API_RESPONSE = 11;
    /** 控制 API 服务端推送事件（JSON 信封 {"event","data"}）。 */
    public static final int TYPE_API_EVENT = 12;
    /** 全局模式 OPEN：负载与 OPEN 相同，但跳过域名/端口/CIDR 白名单（仍做公网/SSRF 校验）。 */
    public static final int TYPE_OPEN_GLOBAL = 13;

    public static final int ADDRESS_DOMAIN = 1;
    public static final int ADDRESS_IPV4 = 2;
    public static final int ADDRESS_IPV6 = 3;

    /** 是否为控制 API 的 JSON 帧类型（10/11/12）。 */
    public static boolean isApiType(int type) {
        return type == TYPE_API_REQUEST || type == TYPE_API_RESPONSE || type == TYPE_API_EVENT;
    }

    public static boolean isKnownType(int type) {
        return type >= TYPE_OPEN && type <= TYPE_OPEN_GLOBAL;
    }
}
