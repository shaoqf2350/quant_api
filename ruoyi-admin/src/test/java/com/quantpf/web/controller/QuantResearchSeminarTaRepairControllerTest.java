package com.quantpf.web.controller;

import com.quantpf.research.ta.ops.TaOpsException;
import com.quantpf.research.ta.ops.TaRepairService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** TA-4 控制器直调（不启 Spring / Sa-Token）。 */
class QuantResearchSeminarTaRepairControllerTest {

    private final TaRepairService service = mock(TaRepairService.class);
    private final QuantResearchSeminarTaRepairController controller =
        new QuantResearchSeminarTaRepairController(service);

    private static Map<String, Object> body(String tasCode, String symbol, String action) {
        return Map.of("tasCode", tasCode, "symbol", symbol, "action", action);
    }

    @Test
    @DisplayName("REJECTED → ACTION_NOT_ALLOWED")
    void rejectedMaps() {
        when(service.repair(anyLong(), anyString(), anyString(), anyString(), any()))
            .thenReturn(new TaRepairService.Outcome("reanalyze", "REJECTED", "不允许", "DONE"));
        var r = controller.repair(9L, body("TAS1", "600000", "reanalyze"));
        assertNotEquals(200, r.getCode());
        assertEquals("ACTION_NOT_ALLOWED", r.getMsg());
    }

    @Test
    @DisplayName("RepairRejected(TASK_ARCHIVED) → ACTION_NOT_ALLOWED")
    void archivedMaps() {
        when(service.repair(anyLong(), anyString(), anyString(), anyString(), any()))
            .thenThrow(new TaRepairService.RepairRejected("TASK_ARCHIVED"));
        var r = controller.repair(9L, body("TAS1", "600000", "reanalyze"));
        assertNotEquals(200, r.getCode());
        assertEquals("ACTION_NOT_ALLOWED", r.getMsg());
    }

    @Test
    @DisplayName("缺参 → INVALID_PARAM 且 service 零调用")
    void missingParams() {
        var r = controller.repair(9L, Map.of("tasCode", "TAS1"));
        assertEquals("INVALID_PARAM", r.getMsg());
        verify(service, never()).repair(anyLong(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("TaOpsException(UNAVAILABLE) → TA_OUTBOUND_UNAVAILABLE")
    void unavailableMaps() {
        when(service.repair(anyLong(), anyString(), anyString(), anyString(), any()))
            .thenThrow(TaOpsException.unavailable("down"));
        var r = controller.repair(9L, body("TAS1", "600000", "reupload"));
        assertEquals("TA_OUTBOUND_UNAVAILABLE", r.getMsg());
    }

    @Test
    @DisplayName("正常 → R.ok 且 data 恰好 4 字段")
    void okShape() {
        when(service.repair(anyLong(), anyString(), anyString(), anyString(), any()))
            .thenReturn(new TaRepairService.Outcome("reanalyze", "ACCEPTED", "已受理", "QUEUED"));
        var r = controller.repair(9L, body("TAS1", "600000", "reanalyze"));
        assertEquals(200, r.getCode());
        assertEquals(4, r.getData().size());
        assertEquals("ACCEPTED", r.getData().get("status"));
        assertEquals("QUEUED", r.getData().get("taStatus"));
        System.out.println("EVIDENCE-R23 KEYS=" + r.getData().keySet());
    }
}