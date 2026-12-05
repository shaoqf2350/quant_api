package com.quantpf.web.controller;

import com.quantpf.research.ta.ops.LocalStateMergeService;
import com.quantpf.research.ta.ops.SeminarTaReconcileScheduler;
import com.quantpf.research.ta.ops.TaQueryResponse;
import com.quantpf.research.ta.ops.TaReconcileJob;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R13/R14：控制器直调（不启 Spring 上下文、不走 MockMvc，避免 Sa-Token 拦截）。
 */
class QuantResearchSeminarTaControllerTest {

    private final SeminarTaReconcileScheduler scheduler = mock(SeminarTaReconcileScheduler.class);
    private final TaReconcileJob job = mock(TaReconcileJob.class);
    private final LocalStateMergeService merge = mock(LocalStateMergeService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final QuantResearchSeminarTaController controller =
        new QuantResearchSeminarTaController(scheduler, job, merge, jdbc);

    @Test
    @DisplayName("R13-a query 返回 7 字段，attempts=null 不 NPE，本地三态来自 merge")
    void queryReturnsSevenFields() {
        when(scheduler.queryOne(1L, "1760000000000000001", "TAS1")).thenReturn(new TaQueryResponse(true,
            "1760000000000000001", "TAS1", "a_share", "600000", "QUEUED", null, null, null, null, null, null, null));
        when(merge.merge(1L, "TAS1")).thenReturn(new LocalStateMergeService.LocalState("PENDING", "PENDING",
            "DISCUSSING"));
        var result = controller.query(1L, Map.of("pcode", "1760000000000000001", "tasCode", "TAS1"));
        assertEquals(200, result.getCode());
        Map<String, Object> data = result.getData();
        assertEquals(7, data.size());
        assertTrue(data.containsKey("attempts"));
        assertNull(data.get("attempts"));
        assertEquals("PENDING", data.get("validationStatus"));
        assertEquals("DISCUSSING", data.get("businessStatus"));
        System.out.println("EVIDENCE-R13 KEYSET=" + data.keySet());
    }

    @Test
    @DisplayName("R13-b pcode 为空 → R.code≠200 且 scheduler 零调用")
    void queryRejectsBlankPcode() {
        var result = controller.query(1L, Map.of("pcode", "", "tasCode", "TAS1"));
        assertNotEquals(200, result.getCode());
        verify(scheduler, never()).queryOne(org.mockito.ArgumentMatchers.anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("R14-a reconcile 走 job.runOnce，不再直接调 client")
    void reconcileUsesJob() {
        when(job.runOnce(anyString(), anyString()))
            .thenReturn(new TaReconcileJob.ReconcileSummary(2, 5, 3, "OK"));
        var result = controller.reconcile(null);
        assertEquals(200, result.getCode());
        assertEquals(2, result.getData().get("pages"));
        assertEquals(5, result.getData().get("tasks"));
        assertEquals(3, result.getData().get("anomalies"));
        assertEquals("OK", result.getData().get("code"));
        verify(job, org.mockito.Mockito.times(1)).runOnce(anyString(), anyString());
    }

    @Test
    @DisplayName("R14-b UNAVAILABLE → R.fail(TA_OUTBOUND_UNAVAILABLE)")
    void reconcileUnavailable() {
        when(job.runOnce(anyString(), anyString()))
            .thenReturn(new TaReconcileJob.ReconcileSummary(0, 0, 0, "UNAVAILABLE"));
        var result = controller.reconcile(null);
        assertNotEquals(200, result.getCode());
        assertEquals("TA_OUTBOUND_UNAVAILABLE", result.getMsg());
    }

    @Test
    @DisplayName("R14-c body=null → 默认 Asia/Shanghai 前一日+当日")
    void reconcileDefaultDates() {
        when(job.runOnce(anyString(), anyString()))
            .thenReturn(new TaReconcileJob.ReconcileSummary(1, 1, 0, "OK"));
        controller.reconcile(null);
        var captor = ArgumentCaptor.forClass(String.class);
        verify(job).runOnce(captor.capture(), captor.capture());
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        assertEquals(today.toString(), captor.getAllValues().get(1));
        assertEquals(today.minusDays(1).toString(), captor.getAllValues().get(0));
        System.out.println("EVIDENCE-R14 FROM=" + captor.getAllValues().get(0) + " TO=" + captor.getAllValues().get(1));
    }
}