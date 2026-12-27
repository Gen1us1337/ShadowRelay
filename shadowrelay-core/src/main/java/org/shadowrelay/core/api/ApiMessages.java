package org.shadowrelay.core.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.shadowrelay.protocol.ProtocolException;

/**
 * 控制 API 的 JSON 信封与数据 DTO 编解码。
 *
 * <p>三种帧共用一套 UTF-8 JSON 对象编码（每个帧负载就是一个 JSON 对象，紧凑输出、无缩进）：</p>
 * <ul>
 *   <li>请求（TYPE_API_REQUEST）：{@code {"id":1,"op":"rules.add","token":"...","args":{"domain":"a.example"}}}</li>
 *   <li>响应（TYPE_API_RESPONSE）：{@code {"id":1,"ok":true,"data":{...},"error":null}}，
 *       失败时 {@code ok=false,data=null,error={"code":"BAD_REQUEST","message":"..."}}</li>
 *   <li>事件（TYPE_API_EVENT）：{@code {"event":"rules.changed","data":{...}}}</li>
 * </ul>
 *
 * <p>该类型不依赖服务端运行状态：服务端（RelayServer）用它生成响应/广播事件，
 * 客户端（ControlClient）与测试可以直接复用同一套 DTO 与 {@code decode*} 方法做收发。</p>
 */
public final class ApiMessages {
    private ApiMessages() {
    }

    /** 未指定 clientId 时的默认客户端标识。 */
    public static final String DEFAULT_CLIENT_ID = "windows";
    /** 规则集变化事件名。 */
    public static final String EVENT_RULES_CHANGED = "rules.changed";

    /** 错误码：令牌缺失/无效。 */
    public static final String CODE_UNAUTHORIZED = "UNAUTHORIZED";
    /** 错误码：JSON 信封非法、未知 op、参数缺失或校验失败。 */
    public static final String CODE_BAD_REQUEST = "BAD_REQUEST";
    /** 错误码：服务端内部错误（含写入 server.json 失败并已回滚）。 */
    public static final String CODE_INTERNAL_ERROR = "INTERNAL_ERROR";

    /**
     * 控制 API 专用 ObjectMapper：紧凑输出（不缩进）、反序列化忽略未知字段（便于后续加字段向前兼容）。
     * 不复用 JsonSupport 的 mapper，因为后者开启缩进且拒绝未知字段，适合磁盘配置而不适合线协议。
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    // ------------------------------------------------------------------
    // 信封 DTO
    // ------------------------------------------------------------------

    /** 请求信封。args 为空时是空 JSON 对象；clientId 可缺省。 */
    public record ApiRequest(long id, String op, String token, JsonNode args, String clientId) {
    }

    /** 结构化错误：code 供程序判断，message 供界面直接展示。 */
    public record ApiError(String code, String message) {
    }

    /** 事件信封：event 为事件名，data 为事件负载。 */
    public record ApiEvent(String event, JsonNode data) {
    }

    /** 响应信封：成功时 error 为 null，失败时 data 为 null。 */
    public record ApiResponse(long id, boolean ok, JsonNode data, ApiError error) {
        public static ApiResponse success(long id, Object data) {
            return new ApiResponse(id, true, MAPPER.valueToTree(data), null);
        }

        public static ApiResponse failure(long id, String code, String message) {
            String text = message == null || message.isBlank() ? code : message;
            return new ApiResponse(id, false, null, new ApiError(code, text));
        }
    }

    // ------------------------------------------------------------------
    // 业务数据 DTO
    // ------------------------------------------------------------------

    /** rules.list / rules.changed 使用的完整规则快照。 */
    public record RulesSnapshot(long rulesVersion, List<String> domains, List<Integer> ports, List<String> ipCidrs) {
        public RulesSnapshot {
            domains = domains == null ? List.of() : List.copyOf(domains);
            ports = ports == null ? List.of() : List.copyOf(ports);
            ipCidrs = ipCidrs == null ? List.of() : List.copyOf(ipCidrs);
        }
    }

    /** rules.add 的 data：完整规则快照 + added（规则是否真的新增；已存在时为 false 且版本不变）。 */
    public record RulesAddResult(long rulesVersion, List<String> domains, List<Integer> ports, List<String> ipCidrs,
                                 boolean added) {
        public RulesAddResult {
            domains = domains == null ? List.of() : List.copyOf(domains);
            ports = ports == null ? List.of() : List.copyOf(ports);
            ipCidrs = ipCidrs == null ? List.of() : List.copyOf(ipCidrs);
        }
    }

    /** rules.remove 的 data：完整规则快照 + removed（规则是否真的移除；不存在时为 false 且版本不变）。 */
    public record RulesRemoveResult(long rulesVersion, List<String> domains, List<Integer> ports,
                                    List<String> ipCidrs, boolean removed) {
        public RulesRemoveResult {
            domains = domains == null ? List.of() : List.copyOf(domains);
            ports = ports == null ? List.of() : List.copyOf(ports);
            ipCidrs = ipCidrs == null ? List.of() : List.copyOf(ipCidrs);
        }
    }

    /** ping 的 data。 */
    public record PingData(long serverTime, long rulesVersion, long configVersion, String defaultMode,
                           String credentialId) {
    }

    /** hello 的 data：在 ping 的基础上带上当前会话的 clientId。 */
    public record HelloData(long serverTime, long rulesVersion, long configVersion, String defaultMode,
                            String credentialId, String clientId) {
    }

    /** config.get 的 limits 子对象。 */
    public record LimitsData(int maxConnections, int frameBytes) {
    }

    /** config.get 的 timeouts 子对象。 */
    public record TimeoutsData(int connectMs, int idleMs) {
    }

    /** config.get 的 data。publicPort 为生效端口（配置为 0 时等于 listen.port）。 */
    public record ConfigData(long configVersion, long rulesVersion, String defaultMode, List<String> domains,
                             List<Integer> ports, List<String> ipCidrs, LimitsData limits, TimeoutsData timeouts,
                             String publicHost, int publicPort) {
        public ConfigData {
            domains = domains == null ? List.of() : List.copyOf(domains);
            ports = ports == null ? List.of() : List.copyOf(ports);
            ipCidrs = ipCidrs == null ? List.of() : List.copyOf(ipCidrs);
        }
    }

    /** channels.list 中单个控制通道的登记信息。lastSeenMs 为最后一次收到该会话请求的服务端毫秒时间。 */
    public record ChannelInfo(String channelId, String clientId, String credentialId, boolean connected,
                              long lastSeenMs, String remote) {
    }

    /** channels.list 的 data。 */
    public record ChannelsData(List<ChannelInfo> channels) {
        public ChannelsData {
            channels = channels == null ? List.of() : List.copyOf(channels);
        }
    }

    // ------------------------------------------------------------------
    // 编码
    // ------------------------------------------------------------------

    /** 把任意 DTO 编码为紧凑 UTF-8 JSON 字节。编码失败属于程序错误，抛 IllegalArgumentException。 */
    public static byte[] encode(Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("无法编码控制 API JSON：" + e.getOriginalMessage(), e);
        }
    }

    public static byte[] encodeResponse(ApiResponse response) {
        return encode(response);
    }

    public static byte[] encodeEvent(ApiEvent event) {
        return encode(event);
    }

    /** 构造事件信封，data 由任意 DTO 转换为 JSON 树。 */
    public static ApiEvent event(String event, Object data) {
        return new ApiEvent(event, MAPPER.valueToTree(data));
    }

    /** 构造 rules.changed 事件，data 与 rules.list 的快照结构完全一致。 */
    public static ApiEvent rulesChangedEvent(RulesSnapshot snapshot) {
        return event(EVENT_RULES_CHANGED, snapshot);
    }

    // ------------------------------------------------------------------
    // 解码
    // ------------------------------------------------------------------

    /**
     * 宽松解析请求信封：未知字段忽略；id 缺省为 0；op/token/clientId 缺省为 null；
     * args 缺省或为 null 时归一为空 JSON 对象。只有"不是 JSON 对象 / 字段类型不对"才抛 ProtocolException。
     */
    public static ApiRequest decodeRequest(byte[] payload) throws ProtocolException {
        JsonNode root = parseTree(payload, "API 请求");
        if (!root.isObject()) {
            throw new ProtocolException("API 请求必须是 JSON 对象");
        }
        long id = 0;
        JsonNode idNode = root.get("id");
        if (idNode != null && !idNode.isNull()) {
            if (!idNode.isIntegralNumber() || !idNode.canConvertToLong()) {
                throw new ProtocolException("API 请求字段 id 必须是整数");
            }
            id = idNode.asLong();
        }
        String op = textOrNull(root, "op", "API 请求");
        String token = textOrNull(root, "token", "API 请求");
        String clientId = textOrNull(root, "clientId", "API 请求");
        JsonNode args = root.get("args");
        if (args != null && !args.isNull() && !args.isObject()) {
            throw new ProtocolException("API 请求字段 args 必须是对象");
        }
        return new ApiRequest(id, op == null ? null : op.trim(), token == null ? null : token.trim(),
                args == null || args.isNull() ? emptyArgs() : args, clientId == null ? null : clientId.trim());
    }

    public static byte[] encodeRequest(ApiRequest request) {
        return encode(request);
    }

    public static ApiResponse decodeResponse(byte[] payload) throws ProtocolException {
        return read(payload, ApiResponse.class, "API 响应");
    }

    public static ApiEvent decodeEvent(byte[] payload) throws ProtocolException {
        return read(payload, ApiEvent.class, "API 事件");
    }

    /** 通用解码入口（例如把 data 解码成某个 DTO）：未知字段忽略，类型不匹配抛 ProtocolException。 */
    public static <T> T decode(byte[] payload, Class<T> type, String label) throws ProtocolException {
        return read(payload, type, label);
    }

    // ------------------------------------------------------------------
    // args 读取辅助
    // ------------------------------------------------------------------

    /** 空 args 对象。返回 ObjectNode 便于调用方直接 put 参数（ControlClient 即按此使用）。 */
    public static com.fasterxml.jackson.databind.node.ObjectNode emptyArgs() {
        return MAPPER.createObjectNode();
    }

    /** 读取可选字符串参数：缺失/null 返回 null；非字符串抛 IllegalArgumentException；返回值已 trim。 */
    public static String optionalText(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isTextual()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是字符串");
        }
        return node.asText().trim();
    }

    /** 读取必填字符串参数：缺失或空白抛 IllegalArgumentException。 */
    public static String requireText(JsonNode args, String field) {
        String value = optionalText(args, field);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("缺少参数 " + field);
        }
        return value;
    }

    /** args 中是否存在非 null 的字段。 */
    public static boolean hasArg(JsonNode args, String field) {
        return args != null && args.has(field) && !args.get(field).isNull();
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private static JsonNode parseTree(byte[] payload, String label) throws ProtocolException {
        if (payload == null || payload.length == 0) {
            throw new ProtocolException(label + "负载为空");
        }
        JsonNode node;
        try {
            node = MAPPER.readTree(payload);
        } catch (IOException e) {
            String detail = e instanceof JsonProcessingException j && j.getOriginalMessage() != null
                    ? j.getOriginalMessage() : e.getMessage();
            throw new ProtocolException(label + "不是合法 JSON: " + detail);
        }
        if (node == null || node.isMissingNode()) {
            throw new ProtocolException(label + "不是合法 JSON");
        }
        return node;
    }

    private static String textOrNull(JsonNode root, String field, String label) throws ProtocolException {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new ProtocolException(label + "字段 " + field + " 必须是字符串");
        }
        return node.asText();
    }

    private static <T> T read(byte[] payload, Class<T> type, String label) throws ProtocolException {
        JsonNode root = parseTree(payload, label);
        if (root.isNull()) {
            throw new ProtocolException(label + "内容为空");
        }
        try {
            T value = MAPPER.treeToValue(root, type);
            if (value == null) {
                throw new ProtocolException(label + "内容为空");
            }
            return value;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            String detail = e instanceof JsonProcessingException j && j.getOriginalMessage() != null
                    ? j.getOriginalMessage() : e.getMessage();
            throw new ProtocolException(label + "字段格式错误: " + detail);
        }
    }
}
