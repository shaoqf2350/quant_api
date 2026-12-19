package com.quantpf.web.integration;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 机器接口的统一错误 envelope（详设 §4.9、§5.7 第 7 条）。
 *
 * <p>形状固定：{@code {"ok":false,"error":{"code","message","retryable","requestId"}}}；
 * 不走本系统通用的 {@code R} 包装（机器接口要真实 HTTP 状态码）。</p>
 */
@Component
public class IntegrationErrorWriter {

    /**
     * 写错误响应。
     *
     * @param status    HTTP 状态码
     * @param code      契约错误码（§9 白名单）
     * @param message   简短说明（不得含 secret/签名/文件内容）
     * @param retryable 是否可重试
     * @param requestId 本次请求 ID
     * @return 响应
     */
    public ResponseEntity<Map<String, Object>> write(int status, String code, String message,
                                                     boolean retryable, String requestId) {
        return write(status, null, code, message, retryable, requestId);
    }

    /**
     * 写错误响应（带 {@code schemaVersion}，供 AGENT-DATA 契约使用）。
     *
     * <p>AGENT-DATA（{@code /api/quant/agent/data/v1/**}）的成功体带 {@code schemaVersion=qpf.agent.data.v1}，
     * 失败体必须同形，否则 TA 侧严格 Schema 会拒。<b>旧的 5 参重载行为保持不变</b>，
     * 避免污染已验收的 4A/4B 机器接口。</p>
     *
     * @param status        HTTP 状态码
     * @param schemaVersion 非空时写入 {@code schemaVersion} 顶层字段
     * @param code          契约错误码
     * @param message       简短说明（不得含 secret/签名/文件内容）
     * @param retryable     是否可重试（仅 429/503 为 true）
     * @param requestId     回显 {@code X-Request-Id}
     * @return 响应
     */
    public ResponseEntity<Map<String, Object>> write(int status, String schemaVersion, String code, String message,
                                                     boolean retryable, String requestId) {
        // R35 契约守卫：失败必须给 TA 具体原因；空/空白 message 属于实现缺陷，直接暴露而不是悄悄回 200
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("失败响应的 message 不得为空（契约 §4.9）");
        }
        String safeMessage = message.length() > 200 ? message.substring(0, 200) : message;
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", safeMessage);
        error.put("retryable", retryable);
        error.put("requestId", requestId);
        Map<String, Object> body = new LinkedHashMap<>();
        if (schemaVersion != null) {
            body.put("schemaVersion", schemaVersion);
        }
        body.put("ok", false);
        body.put("error", error);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body);
    }

    /**
     * 写成功响应。
     *
     * @param payload 业务字段
     * @return 响应
     */
    public ResponseEntity<Map<String, Object>> ok(Map<String, Object> payload) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.putAll(payload);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}