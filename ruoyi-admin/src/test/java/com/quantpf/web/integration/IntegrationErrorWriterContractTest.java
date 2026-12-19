package com.quantpf.web.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 机器接口失败信封契约守卫（R35）。
 *
 * <p>为什么加：TA 侧的排障完全依赖 {@code error.message}；历史上 PS-2 把时钟偏差、签名错、
 * nonce 重放都塌缩成一句「未授权」，导致对接方无法自助定位。本用例把「失败必须带具体原因」
 * 钉成断言，防止回退。</p>
 *
 * @author QuantPF
 */
class IntegrationErrorWriterContractTest {

    private final IntegrationErrorWriter writer = new IntegrationErrorWriter();

    @Test
    @DisplayName("R35-1 失败体形状固定：ok=false + error{code,message,retryable,requestId}")
    void envelopeShape() {
        ResponseEntity<Map<String, Object>> resp =
            writer.write(400, "INVALID_PARAM", "externalArtifactKey 格式不合法", false, "req-1");
        assertEquals(HttpStatus.BAD_REQUEST, resp.getStatusCode());
        Map<String, Object> body = resp.getBody();
        assertNotNull(body);
        assertEquals(Boolean.FALSE, body.get("ok"));
        assertFalse(body.containsKey("schemaVersion"), "未指定 schemaVersion 时不得出现该字段");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body.get("error");
        assertEquals("INVALID_PARAM", error.get("code"));
        assertEquals("externalArtifactKey 格式不合法", error.get("message"));
        assertEquals(Boolean.FALSE, error.get("retryable"));
        assertEquals("req-1", error.get("requestId"));
        System.out.println("EVIDENCE-R35-1 SHAPE=ok:false+error{code,message,retryable,requestId}");
    }

    @Test
    @DisplayName("R35-2 空 message 必须被拒（不得悄悄返回无原因失败）")
    void blankMessageRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> writer.write(401, "UNAUTHORIZED", "", false, "req-2"));
        assertThrows(IllegalArgumentException.class,
            () -> writer.write(401, "UNAUTHORIZED", "   ", false, "req-2"));
        assertThrows(IllegalArgumentException.class,
            () -> writer.write(401, "UNAUTHORIZED", null, false, "req-2"));
        System.out.println("EVIDENCE-R35-2 BLANK_MESSAGE_REJECTED=true");
    }

    @Test
    @DisplayName("R35-3 超长 message 截断到 200 字，避免污染响应")
    void longMessageTruncated() {
        String longMsg = "x".repeat(500);
        ResponseEntity<Map<String, Object>> resp = writer.write(400, "INVALID_PARAM", longMsg, false, "req-3");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) resp.getBody().get("error");
        assertEquals(200, ((String) error.get("message")).length());
        System.out.println("EVIDENCE-R35-3 MESSAGE_MAX=200");
    }

    @Test
    @DisplayName("R35-4 AGENT-DATA 失败体带 schemaVersion，与成功体同形")
    void agentDataCarriesSchemaVersion() {
        ResponseEntity<Map<String, Object>> resp = writer.write(401, "qpf.agent.data.v1",
            "AUTH_SIGNATURE_INVALID", "签名不匹配", false, "req-4");
        assertEquals("qpf.agent.data.v1", resp.getBody().get("schemaVersion"));
        assertTrue(resp.getBody().containsKey("error"));
        System.out.println("EVIDENCE-R35-4 SCHEMA_VERSION=present");
    }
}
