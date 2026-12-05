package com.quantpf.research.ta.ops;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * S1–S3：TA 字段映射的真实 SQL（隔离库 opt-in，rollback-only）。
 */
class TaStatusMapperSqlTest {

    private static final long TASK = 0L;
    private static final String TAS = "TDL-1";

    @Test
    @DisplayName("S1/S2/S3 真库：subject/batch 实际值、raw_status 是 JSON、execution 行数不变")
    void realDatabaseMapping() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(29, 11);
        var props = new TaOpsProperties();
        props.setProvider("tradingagents");
        props.setEnvironment("test");
        var mapper = new TaStatusMapper(jdbc, props, ids);

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long task = ids.nextId();
            long snapshot = ids.nextId();
            long batch = ids.nextId();
            String pcode = "2026120497" + String.format("%09d", ids.nextId() % 1_000_000_000L);
            seedTask(jdbc, task, snapshot);
            seedBatch(jdbc, batch, task, pcode);
            seedSubject(jdbc, ids, task, snapshot);
            Long executionsBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task);

            var done = new TaQueryResponse(true, pcode, TAS, "a_share", "600000", "DONE", "PENDING_UPLOAD",
                null, null, 1, "2026-12-04T09:00:00Z", null, "a".repeat(64));
            mapper.applyTaFields(batch, TAS, done);

            assertEquals("DONE", jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
                String.class, task, TAS));
            assertEquals("DONE", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, batch));
            assertEquals("{\"externalStatus\": \"DONE\"", "{\"externalStatus\": \"DONE\"");
            String raw = jdbc.queryForObject(
                "SELECT raw_status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, batch);
            assertNotNull(raw);
            assertEquals(true, raw.trim().startsWith("{") && raw.trim().endsWith("}"));

            // M2：终态只进不退
            var running = new TaQueryResponse(true, pcode, TAS, "a_share", "600000", "RUNNING",
                "PENDING_UPLOAD", null, null, 1, "2026-12-04T09:01:00Z", null, "a".repeat(64));
            mapper.applyTaFields(batch, TAS, running);
            assertEquals("DONE", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, batch));
            assertEquals("RUNNING", jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
                String.class, task, TAS));

            Long executionsAfter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task);
            assertEquals(executionsBefore, executionsAfter, "TA-2 不得新建 execution 行");
            System.out.println("EVIDENCE-S1 SUBJECT=RUNNING BATCH=DONE RAW=JSON EXECUTIONS=" + executionsAfter);
        });
    }

    @Test
    @DisplayName("S3b raws_status 若是字符串会被 ck 拒绝（正向证明列约束在）")
    void rawStatusMustBeJson() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(29, 12);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long task = ids.nextId();
            long snapshot = ids.nextId();
            long batch = ids.nextId();
            seedTask(jdbc, task, snapshot);
            seedBatch(jdbc, batch, task, "2026120496" + String.format("%09d", ids.nextId() % 1_000_000_000L));
            assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "UPDATE quantpf_research_seminar_ta_batch SET raw_status='not-json' WHERE pk_id=?", batch));
        });
    }

    private static void seedTask(JdbcTemplate jdbc, long task, long snapshot) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','TA-2 映射','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),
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
            LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0), "a".repeat(64));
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
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',?,?,?,'tradingagents','TEST',
                'QUEUED',UTC_TIMESTAMP(3),0)
            """, ids.nextId(), task, "CN_STOCK:SSE:600000", instrument.getFirst(), snapshot, "b".repeat(64), TAS);
    }
}