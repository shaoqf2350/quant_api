package com.quantpf.research.ta.ops;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M1–M7：TA 字段映射（真 SQL 文本断言，不连库）。
 *
 * <p>关键边界：UNKNOWN 不进批次汇总、终态只进不退、artifact 一个字节都不改、
 * contentHash 漂移只记异常、accepted_at 用 COALESCE 不覆盖。</p>
 */
class TaStatusMapperTest {

    private static final long BATCH = 9L;
    private static final long TASK = 7L;
    private static final String TAS = "TDL-1";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TaOpsProperties props = new TaOpsProperties();
    private final List<Write> writes = new ArrayList<>();
    private List<Map<String, Object>> counts = List.of();
    private final List<Map<String, Object>> subjectRows = new ArrayList<>();
    private String batchStatus = "ACCEPTED";
    private String contentHash = "a".repeat(64);
    private long localAvailable = 0;

    private record Write(String sql, Object[] args) {
    }

    @BeforeEach
    void setUp() {
        props.setProvider("tradingagents");
        props.setEnvironment("test");
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("GROUP BY ta_status")) {
                return counts;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pk_id", BATCH);
            row.put("task_id", TASK);
            row.put("status", batchStatus);
            row.put("content_hash", contentHash);
            return List.of(row);
        });
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            if (subjectRows.isEmpty()) {
                return List.of();
            }
            var rs = mock(java.sql.ResultSet.class);
            when(rs.getString(1)).thenReturn(String.valueOf(subjectRows.getFirst().get("ta_status")));
            return List.of(mapper.mapRow(rs, 0));
        });
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(localAvailable);
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            Object[] all = inv.getArguments();
            Object[] args = all.length > 1 && all[all.length - 1] instanceof Object[] array
                ? array : java.util.Arrays.copyOfRange(all, 1, all.length);
            writes.add(new Write(sql, args));
            return 1;
        });
    }

    private TaStatusMapper mapper() {
        return new TaStatusMapper(jdbc, props, new Snowflake(5, 5));
    }

    private static TaQueryResponse response(String external, String artifact, String hash) {
        return new TaQueryResponse(true, "2026120402000000001", TAS, "a_share", "600000", external, artifact,
            null, null, 1, "2026-12-04T09:00:00Z", null, hash);
    }

    private List<Write> byFragment(String fragment) {
        return writes.stream().filter(w -> w.sql().contains(fragment)).toList();
    }

    private static Object statusArg(Write write) {
        for (Object arg : write.args()) {
            if ("QUEUED".equals(arg) || "RUNNING".equals(arg) || "DONE".equals(arg) || "FAILED".equals(arg)
                || "TIMED_OUT".equals(arg) || "UNKNOWN".equals(arg) || "ACCEPTED".equals(arg)
                || "PARTIAL_FAILED".equals(arg)) {
                return arg;
            }
        }
        return null;
    }

    @Test
    @DisplayName("M1 六个 externalStatus 逐个映射到 subject")
    void mapsSixStatuses() {
        for (String status : List.of("QUEUED", "RUNNING", "DONE", "FAILED", "TIMED_OUT", "UNKNOWN")) {
            writes.clear();
            counts = List.of(count(status, 1L));
            mapper().applyTaFields(BATCH, TAS, response(status, "PENDING_UPLOAD", contentHash));
            List<Write> subject = byFragment("UPDATE quantpf_research_seminar_subject");
            assertEquals(1, subject.size(), status);
            assertEquals(status, statusArg(subject.getFirst()), status);
        }
    }

    @Test
    @DisplayName("M2 批次已 DONE，TA 返回 RUNNING → 批次仍 DONE（终态只进不退）")
    void terminalGuard() {
        batchStatus = "DONE";
        counts = List.of(count("RUNNING", 3L));
        mapper().applyTaFields(BATCH, TAS, response("RUNNING", "AVAILABLE", contentHash));
        assertTrue(byFragment("SET status=?accepted_at=COALESCE").isEmpty());
        assertFalse(byFragment("ta_batch SET status").stream().anyMatch(w -> "RUNNING".equals(statusArg(w))));
    }

    @Test
    @DisplayName("M3 UNKNOWN 只写 subject，批次不参与汇总")
    void unknownNotInRollup() {
        counts = List.of(count("UNKNOWN", 1L));
        mapper().applyTaFields(BATCH, TAS, response("UNKNOWN", "PENDING_UPLOAD", contentHash));
        assertEquals(1, byFragment("UPDATE quantpf_research_seminar_subject").size());
        verify(jdbc, never()).queryForList(org.mockito.ArgumentMatchers.contains("GROUP BY ta_status"),
            any(Object[].class));
        assertTrue(byFragment("ta_batch SET status").isEmpty());
    }

    @Test
    @DisplayName("M4 DONE/DONE/FAILED → 批次 PARTIAL_FAILED")
    void mixedRollup() {
        counts = List.of(count("DONE", 2L), count("FAILED", 1L));
        mapper().applyTaFields(BATCH, TAS, response("DONE", "PENDING_UPLOAD", contentHash));
        List<Write> batch = byFragment("quantpf_research_seminar_ta_batch");
        assertTrue(batch.stream().anyMatch(w -> "PARTIAL_FAILED".equals(statusArg(w))), "应写 PARTIAL_FAILED");
    }

    @Test
    @DisplayName("M5 TA 报 AVAILABLE 但本地无可用行 → 只记 anomaly，artifact 零写")
    void artifactNeverTouched() {
        localAvailable = 0;
        mapper().applyTaFields(BATCH, TAS, response("DONE", "AVAILABLE", contentHash));
        assertTrue(byFragment("UPDATE quantpf_research_seminar_artifact").isEmpty(), "不得改 artifact");
        assertTrue(byFragment("quantpf_research_ta_anomaly").stream()
            .anyMatch(w -> "ARTIFACT_MISSING".equals(w.args()[3])));
    }

    @Test
    @DisplayName("M6 contentHash 不等 → 不写 content_hash、写 anomaly、状态不推进")
    void contentHashDrift() {
        mapper().applyTaFields(BATCH, TAS, response("DONE", "AVAILABLE", "b".repeat(64)));
        assertTrue(byFragment("UPDATE quantpf_research_seminar_subject").isEmpty(), "漂移时不得推进 subject");
        assertTrue(byFragment("content_hash=").isEmpty(), "不得覆盖 content_hash");
        assertTrue(byFragment("quantpf_research_ta_anomaly").stream()
            .anyMatch(w -> "STATUS_MISMATCH".equals(w.args()[3])));
        assertTrue(byFragment("quantpf_research_ta_anomaly").stream()
            .anyMatch(w -> java.util.Arrays.toString(w.args()).contains("CONTENT_HASH")), "detail 必须含 CONTENT_HASH");
    }

    @Test
    @DisplayName("M7 首次 ACCEPTED 填 accepted_at，第二次不覆盖（COALESCE）")
    void acceptedAtFilledOnce() {
        counts = List.of(count("QUEUED", 1L));
        mapper().applyTaFields(BATCH, TAS, response("QUEUED", "PENDING_UPLOAD", contentHash));
        List<Write> batch = byFragment("quantpf_research_seminar_ta_batch");
        assertTrue(batch.stream().anyMatch(w -> w.sql().contains("accepted_at=COALESCE")), "必须用 COALESCE");
        assertTrue(batch.stream().anyMatch(w -> "ACCEPTED".equals(statusArg(w))));
        writes.clear();
        counts = List.of(count("RUNNING", 1L));
        mapper().applyTaFields(BATCH, TAS, response("RUNNING", "PENDING_UPLOAD", contentHash));
        assertTrue(byFragment("SET status=?").stream()
            .allMatch(w -> w.sql().contains("accepted_at=COALESCE")), "第二次仍走 COALESCE，不覆盖");
        verify(jdbc, atLeastOnce()).update(anyString(), any(Object[].class));
    }

    private static Map<String, Object> count(String status, long n) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ta_status", status);
        row.put("n", n);
        return row;
    }
}