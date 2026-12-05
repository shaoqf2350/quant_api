package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.seminar.TaContentHashService;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TA-1 批次幂等与节流前置测试（详设 §4.6 §5.1 §6.10）。
 *
 * <p>幂等口径：同 PCode 同 hash 返回既有批次<b>且不新增行</b>；异 hash 抛 409；
 * 节流命中时<b>不写 outbox、不建批次</b>。</p>
 */
class SeminarTaBatchIdempotencyTest {

    private static final String PCODE = "2026120402000000001";
    private static final String HASH = "82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TaWorkflowProperties properties = new TaWorkflowProperties();
    private final SeminarTaThrottle throttle = mock(SeminarTaThrottle.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<TaWorkflowGateway> gatewayProvider = mock(ObjectProvider.class);
    private final TaWorkflowGateway gateway = mock(TaWorkflowGateway.class);

    private SeminarTaBatchService service() {
        properties.setEnabled(true);
        when(gatewayProvider.getIfAvailable()).thenReturn(gateway);
        when(gateway.target()).thenReturn(new TaWorkflowGateway.Target("TEST", "tradingagents", "qpf-dify-ta-workflow"));
        return spy(new SeminarTaBatchService(jdbc, new Snowflake(1, 1),
            new TaWorkflowRequestBuilder(new TaContentHashService()), properties, throttle, gatewayProvider));
    }

    private static SeminarTaBatchService.Frozen frozen(String hash) {
        return new SeminarTaBatchService.Frozen(1761400000000028001L, 1761400000000029001L, PCODE, "a_share",
            "2026-12-04", Instant.parse("2026-12-04T01:00:00Z"), "grant-20261204-001",
            List.of(new TaContentHashService.Asset("600000", "SSE", "STOCK", "1761400000000028111")), hash);
    }

    @Test
    @DisplayName("同 PCode 同 hash 幂等返回既有批次，不新增任何行")
    void existsReturnsExistingWithoutInsert() {
        SeminarTaBatchService service = service();
        doReturn(frozen(HASH)).when(service).freeze(anyLong(), any());
        doReturn(Optional.of(new SeminarTaBatchService.BatchRow(9001L, HASH, "ACCEPTED"))).when(service).findBatch(anyString());

        var created = service.createBatch(1761400000000028001L, 7L);

        assertFalse(created.created());
        assertEquals(9001L, created.batchId());
        assertEquals(PCODE, created.pcode());
        verify(jdbc, never()).update(contains("INSERT INTO quantpf_research_seminar_ta_batch"), any(Object[].class));
        verify(jdbc, never()).update(contains("INSERT INTO quantpf_research_integration_outbox"), any(Object[].class));
        verify(throttle, never()).requireCapacity();
    }

    @Test
    @DisplayName("同 PCode 异 hash 抛 409 PCODE_CONFLICT，且不写库")
    void conflictThrows409() {
        SeminarTaBatchService service = service();
        doReturn(frozen(HASH)).when(service).freeze(anyLong(), any());
        doReturn(Optional.of(new SeminarTaBatchService.BatchRow(9001L, "b".repeat(64), "ACCEPTED")))
            .when(service).findBatch(anyString());

        var ex = assertThrows(ServiceException.class, () -> service.createBatch(1761400000000028001L, 7L));

        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().startsWith("PCODE_CONFLICT"));
        verify(jdbc, never()).update(contains("INSERT INTO quantpf_research_seminar_ta_batch"), any(Object[].class));
    }

    @Test
    @DisplayName("无既有批次时先过节流再写批次与 outbox")
    void createWritesBatchAndOutbox() {
        SeminarTaBatchService service = service();
        doReturn(frozen(HASH)).when(service).freeze(anyLong(), any());
        doReturn(Optional.empty()).when(service).findBatch(anyString());

        var created = service.createBatch(1761400000000028001L, 7L);

        assertTrue(created.created());
        assertEquals(PCODE, created.pcode());
        assertEquals(HASH, created.contentHash());
        verify(throttle).requireCapacity();
        verify(jdbc, times(1)).update(contains("INSERT INTO quantpf_research_seminar_ta_batch"), any(Object[].class));
        verify(jdbc, times(1)).update(contains("INSERT INTO quantpf_research_integration_outbox"), any(Object[].class));
    }

    @Test
    @DisplayName("节流命中时不写 outbox、不建批次")
    void throttleBlocksBeforeInsert() {
        SeminarTaBatchService service = service();
        doReturn(frozen(HASH)).when(service).freeze(anyLong(), any());
        doReturn(Optional.empty()).when(service).findBatch(anyString());
        doThrow(new ServiceException("等待 TA 容量", 503)).when(throttle).requireCapacity();

        var ex = assertThrows(ServiceException.class, () -> service.createBatch(1761400000000028001L, 7L));

        assertEquals(503, ex.getCode());
        verify(jdbc, never()).update(contains("INSERT INTO quantpf_research_seminar_ta_batch"), any(Object[].class));
        verify(jdbc, never()).update(contains("INSERT INTO quantpf_research_integration_outbox"), any(Object[].class));
    }

    @Test
    @DisplayName("幂等判定纯函数")
    void decidePure() {
        var row = new SeminarTaBatchService.BatchRow(1L, "h", "PENDING");
        assertEquals(SeminarTaBatchService.Decision.CREATE, SeminarTaBatchService.decide(Optional.empty(), "h"));
        assertEquals(SeminarTaBatchService.Decision.EXISTS, SeminarTaBatchService.decide(Optional.of(row), "h"));
        assertEquals(SeminarTaBatchService.Decision.CONFLICT, SeminarTaBatchService.decide(Optional.of(row), "x"));
    }
}