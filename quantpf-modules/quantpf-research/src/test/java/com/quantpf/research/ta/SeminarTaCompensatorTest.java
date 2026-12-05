package com.quantpf.research.ta;

import com.quantpf.research.seminar.TaContentHashService;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * 派发补偿任务测试（详设 §6.10、§6.6）。
 *
 * <p>不变量：额度不足时**不写 outbox**；补录用已冻结的 contentHash 与 {@code TA1:PCode} 事件 ID；
 * 扫描只覆盖「PENDING 且无 outbox、任务 DISCUSSING、快照未过期」。</p>
 */
class SeminarTaCompensatorTest {

    private static final String PCODE = "2026120402000000001";
    private static final String HASH = "82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SeminarTaBatchService batches = mock(SeminarTaBatchService.class);
    private final SeminarTaThrottle throttle = mock(SeminarTaThrottle.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<TaWorkflowGateway> gatewayProvider = mock(ObjectProvider.class);

    private final TaWorkflowGateway.Target target =
        new TaWorkflowGateway.Target("TEST", "tradingagents", "dify-ta-workflow");

    private SeminarTaDispatchCompensator service() {
        return spy(new SeminarTaDispatchCompensator(jdbc, mock(PlatformTransactionManager.class), gatewayProvider,
            batches, new TaWorkflowRequestBuilder(new TaContentHashService()), throttle));
    }

    private static SeminarTaDispatchCompensator.Pending pending() {
        return new SeminarTaDispatchCompensator.Pending(9001L, 1761400000000028001L, 1761400000000029001L, PCODE,
            "a_share", LocalDate.parse("2026-12-04"), LocalDateTime.parse("2026-12-04T01:00:00"),
            "grant-20261204-001", HASH, LocalDateTime.parse("2026-12-04T01:00:05"));
    }

    private SeminarTaDispatchCompensator prepared() {
        SeminarTaDispatchCompensator service = service();
        doReturn(Optional.of(pending())).when(service).load(9001L);
        doReturn(false).when(service).outboxExists(9001L);
        doReturn(List.of(new TaContentHashService.Asset("600000", "SSE", "STOCK", "1761400000000028111")))
            .when(service).assets(anyLong(), anyLong());
        return service;
    }

    @Test
    @DisplayName("额度足够时补录 outbox（事件 ID 走统一构造点 TA1:{PCode}）")
    void fillsOutboxWhenCapacityAllows() {
        prepared().fill(9001L, target);
        verify(batches).insertOutbox(any(), eq(target), eq(9001L), anyString(), anyString(), anyLong());
        assertEquals("TA1:" + PCODE, SeminarTaBatchService.ta1EventId(PCODE));
    }

    @Test
    @DisplayName("额度不足时跳过：不写 outbox、不置死")
    void skipsWhenCapacityExhausted() {
        SeminarTaDispatchCompensator service = prepared();
        doThrow(new ServiceException("等待 TA 容量", 503)).when(throttle).requireCapacity();
        service.fill(9001L, target);
        verify(batches, never()).insertOutbox(any(), any(), anyLong(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("已有 outbox 的批次不重复补录")
    void skipsWhenOutboxAlreadyExists() {
        SeminarTaDispatchCompensator service = service();
        doReturn(Optional.of(pending())).when(service).load(9001L);
        doReturn(true).when(service).outboxExists(9001L);
        service.fill(9001L, target);
        verify(batches, never()).insertOutbox(any(), any(), anyLong(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("扫描口径：PENDING 且无 outbox、任务 DISCUSSING、快照未过期")
    void scanSqlShape() {
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("b.status='PENDING'"));
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("NOT EXISTS"));
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("o.ta_batch_id=b.pk_id"));
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("t.status='DISCUSSING'"));
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("t.del_flag=0"));
        assertTrue(SeminarTaDispatchCompensator.SCAN_SQL.contains("s.expires_at>UTC_TIMESTAMP(3)"));
        assertTrue(SeminarTaDispatchCompensator.LOAD_SQL.contains("FOR UPDATE"));
        assertFalse(SeminarTaDispatchCompensator.SCAN_SQL.contains("UPDATE"));
    }
}