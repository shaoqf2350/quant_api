package com.quantpf.research.ta;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * HTTP 状态分类与工作流地址归一化测试（详设 §5.1 错误码、§5.1 服务端要点 4）。
 *
 * <p>类名以 {@code Ta*} 开头，确保 {@code -Dtest=Ta*Test,SeminarTa*Test} 能覆盖到。</p>
 */
class TaWorkflowClientTest {

    @Test
    @DisplayName("2xx 视为成功")
    void success() {
        assertEquals(TaWorkflowGateway.Outcome.SUCCESS, DifyTaWorkflowClient.classify(200));
        assertEquals(TaWorkflowGateway.Outcome.SUCCESS, DifyTaWorkflowClient.classify(202));
    }

    @Test
    @DisplayName("400/401/403/404/409/413/415/422 不可重试")
    void nonRetryable() {
        for (int status : new int[] {400, 401, 403, 404, 409, 413, 415, 422}) {
            assertEquals(TaWorkflowGateway.Outcome.NON_RETRYABLE, DifyTaWorkflowClient.classify(status), "status=" + status);
        }
    }

    @Test
    @DisplayName("429/503 明确未受理，可重试")
    void retryable() {
        assertEquals(TaWorkflowGateway.Outcome.RETRYABLE, DifyTaWorkflowClient.classify(429));
        assertEquals(TaWorkflowGateway.Outcome.RETRYABLE, DifyTaWorkflowClient.classify(503));
    }

    @Test
    @DisplayName("5xx 可能已受理，按结果未知处理")
    void unknown() {
        for (int status : new int[] {500, 502, 504, 599}) {
            assertEquals(TaWorkflowGateway.Outcome.UNKNOWN, DifyTaWorkflowClient.classify(status), "status=" + status);
        }
    }

    @Test
    @DisplayName("错误码稳定可分类")
    void errorCodes() {
        assertEquals("DIFY_REJECTED_400", DifyTaWorkflowClient.errorCode(TaWorkflowGateway.Outcome.NON_RETRYABLE, 400));
        assertEquals("DIFY_UNAVAILABLE", DifyTaWorkflowClient.errorCode(TaWorkflowGateway.Outcome.RETRYABLE, 503));
        assertEquals("DIFY_RATE_LIMITED", DifyTaWorkflowClient.errorCode(TaWorkflowGateway.Outcome.RETRYABLE, 429));
        assertEquals("ACCEPTANCE_UNKNOWN", DifyTaWorkflowClient.errorCode(TaWorkflowGateway.Outcome.UNKNOWN, 502));
        assertNull(DifyTaWorkflowClient.errorCode(TaWorkflowGateway.Outcome.SUCCESS, 200));
    }

    @Test
    @DisplayName("工作流地址归一化到 /v1/workflows/run")
    void workflowUri() {
        assertEquals("https://dify.example.com/v1/workflows/run",
            DifyTaWorkflowClient.workflowUri("https://dify.example.com/v1").toString());
        assertEquals("https://dify.example.com/v1/workflows/run",
            DifyTaWorkflowClient.workflowUri("https://dify.example.com/v1/workflows/run").toString());
        assertEquals("http://127.0.0.1:3000/v1/workflows/run",
            DifyTaWorkflowClient.workflowUri("http://127.0.0.1:3000/v1/").toString());
    }

    @Test
    @DisplayName("非法工作流地址拒绝装配")
    void rejectsBadUri() {
        assertThrows(IllegalArgumentException.class, () -> DifyTaWorkflowClient.workflowUri("ftp://dify/v1"));
        assertThrows(IllegalArgumentException.class, () -> DifyTaWorkflowClient.workflowUri("https://dify.example.com/chat"));
        assertThrows(IllegalArgumentException.class,
            () -> DifyTaWorkflowClient.workflowUri("https://user:pass@dify.example.com/v1"));
    }
}