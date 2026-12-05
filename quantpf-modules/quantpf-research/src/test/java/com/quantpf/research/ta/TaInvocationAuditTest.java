package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * TA-1 调用留痕测试（详设 §5.3）。
 *
 * <p>核心不变量：一个批次一行（{@code uk_invocation_idem}），重试只能 UPDATE。</p>
 */
class TaInvocationAuditTest {

    private static final String PCODE = "2026120402000000001";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TaInvocationAuditService audit = new TaInvocationAuditService(jdbc, new Snowflake(1, 1));

    private static TaInvocationAuditService.Submission submission() {
        return new TaInvocationAuditService.Submission(1761400000000028001L, 1761400000000028002L, PCODE, "a_share",
            "2026-12-04", 1, "82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33",
            "grant-20261204-001", "a".repeat(64));
    }

    @Test
    @DisplayName("begin 使用 ON DUPLICATE KEY UPDATE，重试不新增行")
    void beginUpsertsSingleRow() {
        audit.begin(submission(), 7L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getValue().contains("ON DUPLICATE KEY UPDATE"));
        assertTrue(sql.getValue().contains("INSERT INTO quantpf_dify_invocation"));
    }

    @Test
    @DisplayName("受理成功写 FINISHED 并落 TASCode 数组")
    void acceptedWritesFinished() {
        var receipt = new TaWorkflowReceipt(true, PCODE, "created", "ACCEPTED",
            Instant.parse("2026-12-01T07:00:03Z"), "run-1",
            List.of(new TaWorkflowReceipt.Item("600000", "2026120120101000018", "QUEUED")));
        audit.accepted(PCODE, receipt, 200, 512L, 7L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(sql.capture(), args.capture());
        assertTrue(sql.getValue().contains("status='FINISHED'"));
        assertTrue(java.util.Arrays.asList(args.getValue()).contains("[\"2026120120101000018\"]"));
        assertEquals(PCODE, args.getValue()[args.getValue().length - 1]);
    }

    @Test
    @DisplayName("失败只允许 ERROR / TIMEOUT 两个状态")
    void failedStatusWhitelist() {
        audit.failed(PCODE, "TIMEOUT", null, "ACCEPTANCE_UNKNOWN", 20000L, 7L);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(sql.capture(), args.capture());
        assertEquals("TIMEOUT", args.getValue()[0]);
        assertEquals("ACCEPTANCE_UNKNOWN", args.getValue()[2]);
    }

    @Test
    @DisplayName("未登记状态直接拒绝，不写库")
    void rejectsUnknownStatus() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
            () -> TaInvocationAuditService.statusOrThrow("RETRY"));
    }
}