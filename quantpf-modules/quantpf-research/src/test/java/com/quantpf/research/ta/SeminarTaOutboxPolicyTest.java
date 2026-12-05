package com.quantpf.research.ta;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * outbox 失败分类、退避与收口测试（详设 §6.6 重试纪律、§5.1 服务端要点 4–6）。
 *
 * <p>期望值固定为设计口径：400→DEAD；503→RETRY 且 +1 分钟；第 4 次→DEAD；
 * 超时/未知→ACCEPTANCE_UNKNOWN 且 attempt 递增。</p>
 */
class SeminarTaOutboxPolicyTest {

    @Test
    @DisplayName("400 不可重试 → DEAD")
    void nonRetryableIsDead() {
        var verdict = SeminarTaOutboxWorker.decide(TaWorkflowGateway.Outcome.NON_RETRYABLE, 1, 4);
        assertTrue(verdict.dead());
        assertNull(verdict.retryDelaySeconds());
    }

    @Test
    @DisplayName("503 → RETRY 且 1 分钟后重试")
    void retryableFirstAttempt() {
        var verdict = SeminarTaOutboxWorker.decide(TaWorkflowGateway.Outcome.RETRYABLE, 1, 4);
        assertFalse(verdict.dead());
        assertEquals(60L, verdict.retryDelaySeconds());
    }

    @Test
    @DisplayName("退避序列 1/5/15 分钟")
    void backoffSequence() {
        assertEquals(60L, SeminarTaOutboxWorker.retryDelaySeconds(1));
        assertEquals(300L, SeminarTaOutboxWorker.retryDelaySeconds(2));
        assertEquals(900L, SeminarTaOutboxWorker.retryDelaySeconds(3));
    }

    @Test
    @DisplayName("第 4 次失败 → DEAD")
    void exhaustedIsDead() {
        var verdict = SeminarTaOutboxWorker.decide(TaWorkflowGateway.Outcome.RETRYABLE, 4, 4);
        assertTrue(verdict.dead());
        assertNull(verdict.retryDelaySeconds());
    }

    @Test
    @DisplayName("超时/结果未知 → ACCEPTANCE_UNKNOWN 且保留重试")
    void unknownKeepsUnknownCode() {
        var verdict = SeminarTaOutboxWorker.decide(TaWorkflowGateway.Outcome.UNKNOWN, 1, 4);
        assertFalse(verdict.dead());
        assertEquals("ACCEPTANCE_UNKNOWN", verdict.errorCode());
        assertEquals(60L, verdict.retryDelaySeconds());
    }

    @Test
    @DisplayName("领取 SQL 只取 TA-1 批次事件，且领取时 attempt_count 原子递增")
    void claimSqlShape() {
        assertTrue(SeminarTaOutboxWorker.CLAIM_SQL.contains("o.event_type='SEMINAR_TA_SUBMIT'"));
        assertTrue(SeminarTaOutboxWorker.CLAIM_SQL.contains("o.schema_version='qpf.ta.task.v1'"));
        assertTrue(SeminarTaOutboxWorker.CLAIM_SQL.contains("o.ta_batch_id IS NOT NULL"));
        assertTrue(SeminarTaOutboxWorker.CLAIM_SQL.contains("o.execution_id IS NULL"));
        assertTrue(SeminarTaOutboxWorker.CLAIM_SQL.contains("FOR UPDATE SKIP LOCKED"));
        assertTrue(SeminarTaOutboxWorker.MARK_SQL.contains("attempt_count=attempt_count+1"));
        assertTrue(SeminarTaOutboxWorker.MARK_SQL.contains("INTERVAL 5 MINUTE"));
        assertFalse(SeminarTaOutboxWorker.MARK_SQL.contains("INSERT"));
    }

    @Test
    @DisplayName("收口异常类型：OUTBOX_* 在 V1_49_0 白名单内且与 TA-3 类型不混用")
    void anomalyTypeWithinCheckConstraint() {
        var allowed = java.util.Set.of("STATUS_MISMATCH", "ARTIFACT_MISSING", "PUSH_MISSING", "SEQUENCE_GAP",
            "OUTBOX_DEAD", "OUTBOX_QUARANTINED");
        assertTrue(allowed.contains(TaBatchFailureCloser.ANOMALY_OUTBOX_DEAD));
        assertTrue(allowed.contains(TaBatchFailureCloser.ANOMALY_OUTBOX_QUARANTINED));
        assertFalse(TaBatchFailureCloser.ANOMALY_OUTBOX_DEAD.equals(TaBatchFailureCloser.ANOMALY_OUTBOX_QUARANTINED));
    }
}