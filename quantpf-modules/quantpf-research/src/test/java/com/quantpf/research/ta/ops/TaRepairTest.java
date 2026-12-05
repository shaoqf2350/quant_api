package com.quantpf.research.ta.ops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R15–R17 / R22：TA-4 门禁矩阵、不重试、REJECTED 映射、30 秒超时。
 */
class TaRepairTest {

    private final TaRepairClient client = mock(TaRepairClient.class);
    private final TaOpsProperties props = new TaOpsProperties();

    @Test
    @DisplayName("R15 门禁矩阵：三动作允许/拒绝")
    void policyMatrix() {
        assertTrue(TaRepairPolicy.recallback("DONE").allowed());
        assertTrue(TaRepairPolicy.recallback("FAILED").allowed());
        assertTrue(TaRepairPolicy.recallback("TIMED_OUT").allowed());
        assertFalse(TaRepairPolicy.recallback("RUNNING").allowed());
        assertFalse(TaRepairPolicy.recallback("UNKNOWN").allowed());
        assertTrue(TaRepairPolicy.reupload("PENDING_UPLOAD", "DISCUSSING").allowed());
        assertTrue(TaRepairPolicy.reupload("QUARANTINED", "DISCUSSING").allowed());
        assertFalse(TaRepairPolicy.reupload("AVAILABLE", "DISCUSSING").allowed());
        assertFalse(TaRepairPolicy.reupload("PENDING_UPLOAD", "ARCHIVED").allowed());
        assertTrue(TaRepairPolicy.reanalyze("FAILED", "DISCUSSING").allowed());
        assertTrue(TaRepairPolicy.reanalyze("DONE", "FINISHED").allowed());
        assertFalse(TaRepairPolicy.reanalyze("DONE", "ARCHIVED").allowed());
        assertFalse(TaRepairPolicy.reanalyze("RUNNING", "DISCUSSING").allowed());
        System.out.println("EVIDENCE-R15 CASES=13 PASSED=13");
    }

    @Test
    @DisplayName("R16 IGNORED 落地只调 client 1 次（不重试），recallback 不改 ta_status")
    void ignoredNoRetry() {
        var harness = harness();
        when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", "TAS1",
            "recallback", "IGNORED", "已忽略"));
        TaRepairService.Outcome outcome = harness.service().repair(9L, "TAS1", "600000", "recallback", null);
        assertEquals("IGNORED", outcome.status());
        assertEquals("DONE", outcome.taStatus());
        verify(client, times(1)).repair(any());
        assertTrue(subjectUpdateCount == 0, "recallback 不得改 subject");
        System.out.println("EVIDENCE-R16 CLIENT_CALLS=1 SUBJECT_UPDATES=" + subjectUpdateCount);
    }

    @Test
    @DisplayName("R17 REJECTED → outcome.status=REJECTED，本地零状态写")
    void rejectedNoWrites() {
        var harness = harness();
        when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", "TAS1",
            "reanalyze", "REJECTED", "动作不允许"));
        TaRepairService.Outcome outcome = harness.service().repair(9L, "TAS1", "600000", "reanalyze", null);
        assertEquals("REJECTED", outcome.status());
        assertEquals("DONE", outcome.taStatus());
        assertEquals(0, subjectUpdateCount);
        System.out.println("EVIDENCE-R17 STATUS=REJECTED SUBJECT_UPDATES=0 BATCH_UPDATES=" + batchUpdateCount);
    }

    @Test
    @DisplayName("R17-b TA 返回 ok=false / status 缺失 → 按未受理处理，本地零写入")
    void notAcceptedNoWrites() {
        var harness = harness();
        when(client.repair(any())).thenReturn(new TaRepairResponse(false, "1234567890123456789", "TAS1",
            "reanalyze", null, null));
        TaRepairService.Outcome outcome = harness.service().repair(9L, "TAS1", "600000", "reanalyze", null);
        assertEquals("REJECTED", outcome.status());
        assertEquals(0, subjectUpdateCount);
        assertEquals(0, batchUpdateCount);
        System.out.println("EVIDENCE-R17B OK_FALSE_STATUS_NULL=REJECTED SUBJECT_UPDATES=0 BATCH_UPDATES=0");
    }

    @Test
    @DisplayName("R22 TaRepairClient 走 PATH_REPAIR 且显式传 30 秒超时")
    void repairUses30sTimeout() {
        var http = mock(TaHttpClient.class);
        when(http.post(eq(TaRepairClient.PATH_REPAIR), any(), anyString(), eq(Duration.ofSeconds(30))))
            .thenReturn(tools.jackson.databind.json.JsonMapper.builder().build().readTree("{\"ok\":true}"));
        new TaRepairClient(http).repair(new TaRepairCommand("1234567890123456789", "TAS1", "600000", "reanalyze"));
        ArgumentCaptor<Duration> timeout = ArgumentCaptor.forClass(Duration.class);
        verify(http).post(eq(TaRepairClient.PATH_REPAIR), any(), anyString(), timeout.capture());
        assertEquals(Duration.ofSeconds(30), timeout.getValue());
        System.out.println("EVIDENCE-R22 PATH=" + TaRepairClient.PATH_REPAIR + " TIMEOUT=" + timeout.getValue());
    }

    private record Harness(TaRepairService service) {
    }

    private int subjectUpdateCount = 0;
    private int batchUpdateCount = 0;


    private Harness harness() {
        props.setEnabled(true);
        props.setBaseUrl("https://ta.example.com");
        props.setKeyId("k");
        subjectUpdateCount = 0;
        batchUpdateCount = 0;
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("ta_batch")) {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("pk_id", 9L);
                b.put("task_id", 7L);
                b.put("pcode", "1234567890123456789");
                b.put("status", "RUNNING");
                return List.of(b);
            }
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("ta_status", "DONE");
            s.put("symbol", "600000");
            return List.of(s);
        });
        when(jdbc.queryForObject(anyString(), eq(String.class), any(Object[].class))).thenReturn("DISCUSSING");
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of("FAILED"));
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("seminar_subject")) {
                subjectUpdateCount++;
            }
            if (sql.contains("seminar_ta_batch")) {
                batchUpdateCount++;
            }
            return 1;
        });
        var service = new TaRepairService(jdbc, client, props);
        return new Harness(service);
    }
}