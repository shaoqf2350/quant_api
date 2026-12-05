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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * R18–R21：TA-4 连库断（序列不重置、旧产物不动、ARCHIVED 零写、审计 JSON）。
 */
class TaRepairSqlTest {

    private static final String HASH = "a".repeat(64);

    @Test
    @DisplayName("R18 reanalyze：序列 7→7、artifact 1→1（含 update_time 不变）、execution=0、batch SUBMITTED 且两列 NULL")
    void reanalyzeKeepsSequence() {
        withDb((jdbc, ids, task, batch, subject) -> {
            String tasCode = "TAS-" + (batch % 100000);
            long artifactId = seedArtifact(jdbc, ids, task, batch, tasCode, "AVAILABLE");
            long seqBefore = jdbc.queryForObject(
                "SELECT last_event_sequence FROM quantpf_research_seminar_subject WHERE pk_id=?", Long.class,
                subject);
            int artifactsBefore = count(jdbc, "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id=?",
                batch);
            assertEquals(1, artifactsBefore, "必须真有 1 条产物行，否则行数断言是空的");
            String artifactUpdateBefore = updateTime(jdbc, batch);
            var client = mock(TaRepairClient.class);
            when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", tasCode,
                "reanalyze", "ACCEPTED", "已受理"));
            new TaRepairService(jdbc, client, usable()).repair(batch, tasCode, "600000", "reanalyze", null);

            assertEquals("QUEUED", jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE pk_id=?", String.class, subject));
            assertEquals(seqBefore, jdbc.queryForObject(
                "SELECT last_event_sequence FROM quantpf_research_seminar_subject WHERE pk_id=?", Long.class, subject));
            assertEquals(artifactsBefore, count(jdbc,
                "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id=?", batch));
            assertEquals(artifactUpdateBefore, updateTime(jdbc, batch), "旧产物 update_time 不得变化");
            assertEquals("AVAILABLE", jdbc.queryForObject(
                "SELECT state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, artifactId));
            assertEquals(0, count(jdbc,
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", task));
            Map<String, Object> b = jdbc.queryForMap(
                "SELECT status,error_code,accepted_at FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", batch);
            assertEquals("SUBMITTED", b.get("status"));
            assertNull(b.get("error_code"));
            assertNull(b.get("accepted_at"));
            System.out.println("EVIDENCE-R18 SEQ=" + seqBefore + "->" + seqBefore + " ARTIFACTS=" + artifactsBefore
                + "->" + artifactsBefore + " ARTIFACT_UPDATE_SAME=true EXECUTIONS=0 BATCH=SUBMITTED");
        });
    }

    @Test
    @DisplayName("R18-b task=FINISHED 时 reanalyze → DISCUSSING 且 outcome/finished_at 被清空（ck_rst_terminal）")
    void reanalyzeFromFinishedClearsTerminal() {
        withDb((jdbc, ids, task, batch, subject) -> {
            String tasCode = "TAS-" + (batch % 100000);
            jdbc.update("UPDATE quantpf_research_seminar_task SET status='FINISHED',outcome='SUCCESS',"
                + "finished_at=UTC_TIMESTAMP(3) WHERE pk_id=?", task);
            var client = mock(TaRepairClient.class);
            when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", tasCode,
                "reanalyze", "ACCEPTED", "已受理"));
            new TaRepairService(jdbc, client, usable()).repair(batch, tasCode, "600000", "reanalyze", null);
            Map<String, Object> t = jdbc.queryForMap(
                "SELECT status,outcome,finished_at,archived_at FROM quantpf_research_seminar_task WHERE pk_id=?", task);
            assertEquals("DISCUSSING", t.get("status"));
            assertNull(t.get("outcome"));
            assertNull(t.get("finished_at"));
            assertNull(t.get("archived_at"));
            System.out.println("EVIDENCE-R18B FINISHED->DISCUSSING OUTCOME=NULL FINISHED_AT=NULL");
        });
    }

    @Test
    @DisplayName("R19 reupload：旧 artifact state/update_time 不变、行数不变、task 终态不回退")
    void reuploadKeepsOldArtifact() {
        withDb((jdbc, ids, task, batch, subject) -> {
            long artifactId = seedArtifact(jdbc, ids, task, batch, "TAS-" + (batch % 100000), "FAILED");
            String stateBefore = jdbc.queryForObject(
                "SELECT state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, artifactId);
            String updateBefore = updateTime(jdbc, batch);
            int before = count(jdbc,
                "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id=?", batch);
            var client = mock(TaRepairClient.class);
            when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", "TAS-" + (batch % 100000),
                "reupload", "ACCEPTED", "已受理"));
            new TaRepairService(jdbc, client, usable()).repair(batch, "TAS-" + (batch % 100000), "600000", "reupload", null);
            assertEquals(stateBefore, jdbc.queryForObject(
                "SELECT state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, artifactId));
            assertEquals(before, count(jdbc,
                "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id=?", batch));
            assertEquals(updateBefore, updateTime(jdbc, batch), "旧产物 update_time 不得变化");
            assertEquals("DISCUSSING", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task));
            System.out.println("EVIDENCE-R19 STATE=" + stateBefore + "->" + stateBefore + " ARTIFACTS=" + before
                + "->" + before + " ARTIFACT_UPDATE_SAME=true TASK=DISCUSSING");
        });
    }

    @Test
    @DisplayName("R19-b task=FINISHED 时 reupload 成功 → 业务终态不回退（仍 FINISHED）")
    void reuploadKeepsFinishedTask() {
        withDb((jdbc, ids, task, batch, subject) -> {
            String tasCode = "TAS-" + (batch % 100000);
            seedArtifact(jdbc, ids, task, batch, tasCode, "FAILED");
            jdbc.update("UPDATE quantpf_research_seminar_task SET status='FINISHED',outcome='SUCCESS',"
                + "finished_at=UTC_TIMESTAMP(3) WHERE pk_id=?", task);
            var client = mock(TaRepairClient.class);
            when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", tasCode,
                "reupload", "ACCEPTED", "已受理"));
            new TaRepairService(jdbc, client, usable()).repair(batch, tasCode, "600000", "reupload", null);
            assertEquals("FINISHED", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task));
            System.out.println("EVIDENCE-R19B TASK=FINISHED UNCHANGED");
        });
    }

    @Test
    @DisplayName("R20 ARCHIVED：reanalyze 与 reupload 均拒绝，三表值前后完全相同")
    void archivedZeroWrites() {
        withDb((jdbc, ids, task, batch, subject) -> {
            jdbc.update("UPDATE quantpf_research_seminar_task SET status='ARCHIVED',outcome='SUCCESS',finished_at=UTC_TIMESTAMP(3),archived_at=UTC_TIMESTAMP(3) "
                + "WHERE pk_id=?", task);
            var client = mock(TaRepairClient.class);
            var service = new TaRepairService(jdbc, client, usable());
            String subjectBefore = jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE pk_id=?", String.class, subject);
            String batchBefore = jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, batch);
            assertThrows(TaRepairService.RepairRejected.class,
                () -> service.repair(batch, "TAS-" + (batch % 100000), "600000", "reanalyze", null));
            assertThrows(TaRepairService.RepairRejected.class,
                () -> service.repair(batch, "TAS-" + (batch % 100000), "600000", "reupload", 999L));
            assertEquals(subjectBefore, jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE pk_id=?", String.class, subject));
            assertEquals(batchBefore, jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, batch));
            assertEquals("ARCHIVED", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task));
            assertEquals(0, count(jdbc,
                "SELECT COUNT(*) FROM quantpf_research_ta_anomaly WHERE ta_batch_id=?", batch));
            System.out.println("EVIDENCE-R20 SUBJECT=SAME BATCH=SAME TASK=ARCHIVED");
        });
    }

    @Test
    @DisplayName("R21 审计：行≥1、detail 是合法 JSON、result ∈ {OK,FAILED}")
    void auditIsJson() {
        withDb((jdbc, ids, task, batch, subject) -> {
            var client = mock(TaRepairClient.class);
            when(client.repair(any())).thenReturn(new TaRepairResponse(true, "1234567890123456789", "TAS-" + (batch % 100000),
                "recallback", "IGNORED", "已忽略"));
            new TaRepairService(jdbc, client, usable()).repair(batch, "TAS-" + (batch % 100000), "600000", "recallback", null);
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT result,detail,JSON_VALID(detail) AS valid FROM quantpf_audit_record
                WHERE action='seminar.ta.repair' AND aggregate_id=? ORDER BY occurred_at DESC
                """, Long.toString(batch));
            assertTrue(!rows.isEmpty(), "审计行应 ≥1");
            assertEquals(1, ((Number) rows.getFirst().get("valid")).intValue());
            assertEquals("OK", rows.getFirst().get("result"));
            System.out.println("EVIDENCE-R21 AUDIT_ROWS=" + rows.size() + " JSON_VALID=1 RESULT="
                + rows.getFirst().get("result"));
        });
    }

    private interface Body {
        void run(JdbcTemplate jdbc, Snowflake ids, long task, long batch, long subject);
    }

    private void withDb(Body body) {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(21, 3);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long task = ids.nextId();
            long batch = ids.nextId();
            String tasCode = "TAS-" + (batch % 100000);
            seedTask(jdbc, task);
            seedBatch(jdbc, batch, task, "12345678901234567" + String.format("%02d", batch % 100));
            long subject = seedSubject(jdbc, ids, task, tasCode);
            body.run(jdbc, ids, task, batch, subject);
        });
    }

    private static TaOpsProperties usable() {
        var props = new TaOpsProperties();
        props.setEnabled(true);
        props.setBaseUrl("https://ta.example.com");
        props.setKeyId("k");
        return props;
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String updateTime(JdbcTemplate jdbc, long batch) {
        return jdbc.queryForObject(
            "SELECT DATE_FORMAT(MAX(update_time),'%Y-%m-%d %H:%i:%s.%f') FROM quantpf_research_seminar_artifact "
                + "WHERE ta_batch_id=?", String.class, batch);
    }

    private static void seedTask(JdbcTemplate jdbc, long task) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','5C','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'DISCUSSING',
                'READY',?,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), task);
    }

    private static void seedBatch(JdbcTemplate jdbc, long batch, long task, String pcode) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
                'grant-1',1,'RUNNING')
            """, batch, task, pcode, java.time.LocalDate.now().toString(),
            java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0));
    }

    private static long seedSubject(JdbcTemplate jdbc, Snowflake ids, long task, String tasCode) {
        List<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!instrument.isEmpty(), "隔离库无 19 位 instrument");
        long pk = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at,last_event_sequence)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',NULL,NULL,?, 'tradingagents',
                'TEST','DONE',UTC_TIMESTAMP(3),7)
            """, pk, task, "CN_STOCK:SSE:600000", instrument.getFirst(), tasCode);
        return pk;
    }

    private static long seedArtifact(JdbcTemplate jdbc, Snowflake ids, long task, long batch, String tasCode,
                                     String state) {
        List<Long> oss = jdbc.query("SELECT oss_id FROM sys_oss LIMIT 1", (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!oss.isEmpty(), "隔离库无 sys_oss 行");
        long pk = ids.nextId();
        boolean available = "AVAILABLE".equals(state);
        boolean rejected = "FAILED".equals(state);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents','test',?,?,?,?,?,?,?,?,?,?,?,'AI_DRAFT',UTC_TIMESTAMP(3),
                IF(?,UTC_TIMESTAMP(3),NULL),NULL,UTC_TIMESTAMP(3),?,UTC_TIMESTAMP(3),7,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, pk, task, batch, tasCode, "RPT-" + pk, "report-" + pk, "v1", available ? oss.getFirst() : null,
            "quant/r19.md", HASH, 9, "text/markdown", state, rejected ? "REJECTED" : "PASSED",
            rejected ? "REJECTED" : "APPROVED", available, rejected ? 0 : 0);
        return pk;
    }
}