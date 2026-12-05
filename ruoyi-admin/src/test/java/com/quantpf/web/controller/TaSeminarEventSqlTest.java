package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.TaSeminarEvent;
import com.quantpf.research.seminar.TaSeminarEventInbox;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 4C-1 PS-2 入站回执的真实 SQL 验证（隔离库 opt-in）。
 *
 * <p>T11：ACCEPTED→PENDING、重投幂等、IGNORED_STALE→SENT+processing_result、
 * QUARANTINED 三列可空；并断言 4C-1 未写业务表。</p>
 */
class TaSeminarEventSqlTest {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    private static String body(String eventId, int sequence, String pcode, String tas) {
        return """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"%s","eventSequence":%d,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"DONE","decision":"NEUTRAL","summary":"中性",
             "attempt":1,"completedAt":"2026-12-04T09:00:00Z","warnings":[],
             "report":{"externalReportId":"RPT-1","externalArtifactKey":"report-600000-1","artifactVersion":"1",
                       "objectKey":"quant/research/test/a.md","sha256":"%s","sizeBytes":24,"mime":"text/markdown"}}
            """.formatted(eventId, sequence, pcode, tas, "a".repeat(64));
    }

    private static TaSeminarEventInbox.Caller caller(byte[] raw, String requestId) {
        return new TaSeminarEventInbox.Caller("TEST", "tradingagents", "dify-ta-workflow", "ta-ps-key",
            Instant.now(), "nonce-" + requestId, requestId, HmacCanonical.sha256Hex(raw), "b".repeat(64),
            "c".repeat(64));
    }

    @Test
    @DisplayName("T11 真库：ACCEPTED→PENDING / 重投幂等 / IGNORED_STALE→SENT / QUARANTINED 可空")
    void realDatabaseInboxStates() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(31, 29);
        var inbox = new TaSeminarEventInbox(jdbc, ids);

        long task = ids.nextId();
        long snapshot = ids.nextId();
        long batch = ids.nextId();
        String pcode = "2026120498" + String.format("%09d", ids.nextId() % 1_000_000_000L);

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            seedTask(jdbc, task, snapshot);
            seedBatch(jdbc, batch, task, pcode);
            seedSubject(jdbc, ids, task, snapshot);

            // T1：ACCEPTED → PENDING
            byte[] first = body("evt-sql-1", 1, pcode, "TDL-1").getBytes(StandardCharsets.UTF_8);
            var event1 = TaSeminarEvent.parse(first, JSON);
            Map<String, String> receipt = inbox.receive(caller(first, "req-sql-1"), event1);
            assertEquals("ACCEPTED", receipt.get("status"));
            var row = jdbc.queryForMap("""
                SELECT status,next_retry_at,processed_at,processing_result,task_id,ta_batch_id,tas_code,
                       execution_id,snapshot_id,quarantined_at
                FROM quantpf_research_integration_inbox WHERE event_id='evt-sql-1'
                """);
            assertEquals("PENDING", row.get("status"));
            assertNotNull(row.get("next_retry_at"));
            assertNull(row.get("processed_at"));
            assertNull(row.get("processing_result"));
            assertEquals(task, ((Number) row.get("task_id")).longValue());
            assertEquals(batch, ((Number) row.get("ta_batch_id")).longValue());
            assertEquals("TDL-1", row.get("tas_code"));
            assertNull(row.get("execution_id"), "TA 链路无 execution，走 V1_51_0 新增分支");
            assertNull(row.get("snapshot_id"));
            assertNull(row.get("quarantined_at"));

            // T2：同 eventId 同 body 重投 → 原 receiptId，行数不变
            int before = count(jdbc);
            Map<String, String> replayed = inbox.receive(caller(first, "req-sql-2"), TaSeminarEvent.parse(first, JSON));
            assertEquals(receipt.get("receiptId"), replayed.get("receiptId"));
            assertEquals(before, count(jdbc));

            // T4：序列倒退 → SENT + IGNORED_STALE
            jdbc.update("UPDATE quantpf_research_seminar_subject SET last_event_sequence=5 "
                + "WHERE task_id=? AND tas_code='TDL-1'", task);
            byte[] stale = body("evt-sql-2", 3, pcode, "TDL-1").getBytes(StandardCharsets.UTF_8);
            Map<String, String> staleReceipt = inbox.receive(caller(stale, "req-sql-3"), TaSeminarEvent.parse(stale, JSON));
            assertEquals("IGNORED_STALE", staleReceipt.get("status"));
            var staleRow = jdbc.queryForMap("""
                SELECT status,processed_at,processing_result FROM quantpf_research_integration_inbox
                WHERE event_id='evt-sql-2'
                """);
            assertEquals("SENT", staleRow.get("status"));
            assertNotNull(staleRow.get("processed_at"));
            assertEquals("IGNORED_STALE", staleRow.get("processing_result"));

            // T11：QUARANTINED 允许三列全空（V1_51_0 第一分支）
            byte[] unknown = body("evt-sql-3", 1, "2026120498000000001", "TDL-X")
                .getBytes(StandardCharsets.UTF_8);
            Map<String, String> quarantine = inbox.receive(caller(unknown, "req-sql-4"), TaSeminarEvent.parse(unknown, JSON));
            assertEquals("QUARANTINED", quarantine.get("status"));
            var qRow = jdbc.queryForMap("""
                SELECT status,quarantined_at,last_error_code,task_id,ta_batch_id,tas_code
                FROM quantpf_research_integration_inbox WHERE event_id='evt-sql-3'
                """);
            assertEquals("QUARANTINED", qRow.get("status"));
            assertNotNull(qRow.get("quarantined_at"));
            assertEquals("UNKNOWN_SUBJECT", qRow.get("last_error_code"));
            assertNull(qRow.get("task_id"));
            assertNull(qRow.get("ta_batch_id"));
            assertNull(qRow.get("tas_code"));

            // 4C-1 未推进业务：subject.last_event_sequence 仍是 5，没有 execution/artifact
            assertEquals(5L, jdbc.queryForObject(
                "SELECT last_event_sequence FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code='TDL-1'",
                Long.class, task));
            assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task));
            assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE task_id=?", Long.class, task));
            System.out.println("EVIDENCE-T11 INBOX_ROWS=" + count(jdbc) + " BUSINESS_WRITES=0");
            assertTrue(count(jdbc) >= 3);
        });
    }

    private static int count(JdbcTemplate jdbc) {
        Integer value = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_integration_inbox WHERE event_id LIKE 'evt-sql-%'", Integer.class);
        return value == null ? 0 : value;
    }

    private static void seedTask(JdbcTemplate jdbc, long task, long snapshot) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','PS-2 入站验证','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),
                'DISCUSSING','READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), snapshot, "a".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64));
    }

    private static void seedBatch(JdbcTemplate jdbc, long batch, long task, String pcode) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',1,'ACCEPTED')
            """, batch, task, pcode, java.time.LocalDate.now().toString(),
            java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0), "e".repeat(64));
    }

    private static void seedSubject(JdbcTemplate jdbc, Snowflake ids, long task, long snapshot) {
        List<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!instrument.isEmpty(), "隔离库无 19 位 instrument");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at,last_event_sequence)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',?,?,'TDL-1','tradingagents',
                'TEST','QUEUED',UTC_TIMESTAMP(3),0)
            """, ids.nextId(), task, "CN_STOCK:SSE:600000", instrument.getFirst(), snapshot, "b".repeat(64));
    }
}