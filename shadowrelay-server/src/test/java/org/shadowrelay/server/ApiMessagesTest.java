package org.shadowrelay.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.shadowrelay.core.api.ApiMessages;
import org.shadowrelay.protocol.ProtocolException;

/** 控制 API JSON 信封与 DTO 编解码的单元测试（不涉及网络与文件）。 */
class ApiMessagesTest {
    @Test
    void requestEnvelopeEncodesAndDecodesRoundTrip() throws Exception {
        ObjectNode args = ApiMessages.mapper().createObjectNode().put("domain", "pixiv.net");
        ApiMessages.ApiRequest request = new ApiMessages.ApiRequest(42L, "rules.add", "tok", args, "desktop");
        ApiMessages.ApiRequest decoded = ApiMessages.decodeRequest(ApiMessages.encodeRequest(request));
        assertEquals(42L, decoded.id());
        assertEquals("rules.add", decoded.op());
        assertEquals("tok", decoded.token());
        assertEquals("pixiv.net", decoded.args().get("domain").asText());
        assertEquals("desktop", decoded.clientId());
    }

    @Test
    void requestDecodingIsLenientForUnknownFieldsAndMissingOptionalParts() throws Exception {
        String json = "{\"id\":9,\"op\":\" ping \",\"token\":\" t \",\"args\":{\"clientId\":\"c1\"},\"extra\":true}";
        ApiMessages.ApiRequest decoded = ApiMessages.decodeRequest(json.getBytes(StandardCharsets.UTF_8));
        assertEquals(9L, decoded.id());
        assertEquals("ping", decoded.op());
        assertEquals("t", decoded.token());
        assertEquals("c1", decoded.args().get("clientId").asText());
        assertNull(decoded.clientId());

        ApiMessages.ApiRequest minimal = ApiMessages.decodeRequest("{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(0L, minimal.id());
        assertNull(minimal.op());
        assertNull(minimal.token());
        assertNotNull(minimal.args());
        assertTrue(minimal.args().isObject());
        assertEquals(0, minimal.args().size());

        ApiMessages.ApiRequest nullArgs = ApiMessages.decodeRequest(
                "{\"id\":1,\"op\":\"ping\",\"args\":null}".getBytes(StandardCharsets.UTF_8));
        assertTrue(nullArgs.args().isObject());
    }

    @Test
    void malformedRequestEnvelopesAreRejected() {
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(new byte[0]));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "not-json".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "[1,2,3]".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "{\"id\":\"abc\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "{\"id\":1.5,\"op\":\"ping\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "{\"id\":1,\"op\":7}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeRequest(
                "{\"id\":1,\"op\":\"ping\",\"args\":[]}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void responseEnvelopeKeepsStableShape() throws Exception {
        ApiMessages.ApiResponse ok = ApiMessages.ApiResponse.success(5L,
                new ApiMessages.RulesSnapshot(3L, List.of("a.example"), List.of(80, 443), List.of()));
        String okJson = new String(ApiMessages.encodeResponse(ok), StandardCharsets.UTF_8);
        // 成功响应 error 字段显式为 null；data 字段存在。
        assertTrue(okJson.contains("\"error\":null"), okJson);
        assertTrue(okJson.contains("\"data\":{"), okJson);
        assertTrue(okJson.startsWith("{\"id\":5,\"ok\":true,\"data\":{"), okJson);
        ApiMessages.ApiResponse decodedOk = ApiMessages.decodeResponse(ApiMessages.encodeResponse(ok));
        assertTrue(decodedOk.ok());
        assertEquals(5L, decodedOk.id());
        assertNull(decodedOk.error());
        assertEquals(3L, decodedOk.data().get("rulesVersion").asLong());
        assertEquals(List.of("a.example"), List.of(decodedOk.data().get("domains").get(0).asText()));

        ApiMessages.ApiResponse failed = ApiMessages.ApiResponse.failure(6L, ApiMessages.CODE_BAD_REQUEST, "缺少参数 domain");
        String failJson = new String(ApiMessages.encodeResponse(failed), StandardCharsets.UTF_8);
        assertTrue(failJson.contains("\"data\":null"), failJson);
        assertTrue(failJson.startsWith("{\"id\":6,\"ok\":false,\"data\":null,\"error\":{"), failJson);
        ApiMessages.ApiResponse decodedFail = ApiMessages.decodeResponse(ApiMessages.encodeResponse(failed));
        assertFalse(decodedFail.ok());
        assertNotNull(decodedFail.error());
        assertEquals("BAD_REQUEST", decodedFail.error().code());
        assertEquals("缺少参数 domain", decodedFail.error().message());
        // 空消息回退为错误码。
        assertEquals("INTERNAL_ERROR",
                ApiMessages.ApiResponse.failure(1L, ApiMessages.CODE_INTERNAL_ERROR, " ").error().message());
    }

    @Test
    void rulesChangedEventMatchesRulesListShape() throws Exception {
        ApiMessages.RulesSnapshot snapshot = new ApiMessages.RulesSnapshot(7L, List.of("a.example", "b.example"),
                List.of(80, 443), List.of("1.1.1.1/32"));
        byte[] payload = ApiMessages.encodeEvent(ApiMessages.rulesChangedEvent(snapshot));
        String json = new String(payload, StandardCharsets.UTF_8);
        assertTrue(json.startsWith("{\"event\":\"rules.changed\",\"data\":{"), json);
        ApiMessages.ApiEvent event = ApiMessages.decodeEvent(payload);
        assertEquals("rules.changed", event.event());
        JsonNode data = event.data();
        // 与直接编码 RulesSnapshot（rules.list 的 data）完全一致（按序列化后的 JSON 比较：
        // 反序列化得到的数字节点是 IntNode，而 valueToTree 产出 LongNode，JsonNode.equals 会区分二者）。
        assertEquals(ApiMessages.mapper().valueToTree(snapshot).toString(), data.toString());
        assertEquals(7L, data.get("rulesVersion").asLong());
        assertEquals(2, data.get("domains").size());
        assertEquals(2, data.get("ports").size());
        assertEquals("1.1.1.1/32", data.get("ipCidrs").get(0).asText());
        // 不存在的字段不出现（结构稳定）。
        assertFalse(data.has("configVersion"), data.toString());
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeEvent("[]".getBytes(StandardCharsets.UTF_8)));
        assertThrows(ProtocolException.class, () -> ApiMessages.decodeEvent(new byte[0]));
    }

    @Test
    void argsHelpersValidateTypesAndRequiredFields() {
        ObjectNode args = ApiMessages.mapper().createObjectNode();
        assertNull(ApiMessages.optionalText(args, "domain"));
        assertFalse(ApiMessages.hasArg(args, "domain"));
        assertThrows(IllegalArgumentException.class, () -> ApiMessages.requireText(args, "domain"));

        args.put("domain", "  pixiv.net  ");
        assertEquals("pixiv.net", ApiMessages.optionalText(args, "domain"));
        assertEquals("pixiv.net", ApiMessages.requireText(args, "domain"));
        assertTrue(ApiMessages.hasArg(args, "domain"));

        args.put("blank", "   ");
        assertEquals("", ApiMessages.optionalText(args, "blank"));
        assertThrows(IllegalArgumentException.class, () -> ApiMessages.requireText(args, "blank"));

        args.put("number", 12);
        IllegalArgumentException nonString = assertThrows(IllegalArgumentException.class,
                () -> ApiMessages.optionalText(args, "number"));
        assertTrue(nonString.getMessage().contains("domain") || nonString.getMessage().contains("number"));
        args.putNull("nothing");
        assertNull(ApiMessages.optionalText(args, "nothing"));
        assertFalse(ApiMessages.hasArg(args, "nothing"));
    }
}
