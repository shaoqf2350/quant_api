package com.quantpf.research.ta.ops;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R11：TA-3 对账前后本地三表状态必须不变（诊断有、治疗无）。
 */
class TaReconcileR11Test {

    @Test
    @DisplayName("R11 runOnce 只写 anomaly + last_reconciled_at，subject/artifact/task 三表零变更")
    void reconcileNeverMutatesLocalState() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(31, 5);
        var props = new TaOpsProperties();
        props.setEnabled(true);
        props.setBaseUrl("https://ta.example.com");
        props.setKeyId("k");
        var client = mock(TaReconcileClient.class);
        var anomalies = new TaAnomalyService(jdbc, ids);
        var comparator = new TaReconcileComparator(jdbc, anomalies);
        var job = new TaReconcileJob(props, client, comparator, jdbc);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long task = ids.nextId();
            long batch = ids.nextId();
            String pcode = "1234567890123456789";
            seedTask(jdbc, task);
            seedBatch(jdbc, batch, task, pcode);
            long subjectId = seedSubject(jdbc, ids, task);
            long artifactId = seedArtifact(jdbc, ids, task, batch);
            String subjectBefore = jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE pk_id=?", String.class, subjectId);
            String taskBefore = jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task);
            java.sql.Timestamp artifactUpdate = jdbc.queryForObject(
                "SELECT update_time FROM quantpf_research_seminar_artifact WHERE pk_id=?", java.sql.Timestamp.class,
                artifactId);
            when(client.reconcile(any())).thenReturn(new TaReconcileResponse(true, null, 1,
                List.of(new TaReconcileResponse.Task(pcode, "a_share", "2026-12-04", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "DONE",
                    List.of(new TaReconcileResponse.Item("600000", "TDL-R11", "DONE", "AVAILABLE", null, null))))));
            var summary = job.runOnce("2026-12-04", "2026-12-05");
            assertEquals(1, summary.pages());

            String subjectAfter = jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE pk_id=?", String.class, subjectId);
            String artifactState = jdbc.queryForObject(
                "SELECT state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, artifactId);
            java.sql.Timestamp artifactAfter = jdbc.queryForObject(
                "SELECT update_time FROM quantpf_research_seminar_artifact WHERE pk_id=?", java.sql.Timestamp.class,
                artifactId);
            String taskAfter = jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task);
            Integer anomaliesCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_ta_anomaly WHERE ta_batch_id=? AND anomaly_type='STATUS_MISMATCH'",
                Integer.class, batch);
            Integer auditRows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_audit_record WHERE action='seminar.ta.reconcile' AND aggregate_id=?",
                Integer.class, "2026-12-04~2026-12-05");
            String lastReconciled = jdbc.queryForObject(
                "SELECT last_reconciled_at FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class,
                batch);

            assertEquals("RUNNING", subjectAfter);
            assertEquals("AVAILABLE", artifactState);
            assertEquals(artifactUpdate, artifactAfter);
            assertEquals("DISCUSSING", taskAfter);
            assertEquals(1, anomaliesCount);
            assertNotNull(lastReconciled);
            assertTrue(auditRows >= 1, "审计明细未落库（detail JSON 写法）");
            System.out.println("EVIDENCE-R11 SUBJECT_BEFORE=" + subjectBefore + " AFTER=" + subjectAfter
                + " ARTIFACT_STATE=" + artifactState + " ARTIFACT_UPDATE_SAME=" + artifactUpdate.equals(artifactAfter)
                + " TASK_BEFORE=" + taskBefore + " AFTER=" + taskAfter + " ANOMALY_DELTA=" + anomaliesCount
                + " AUDIT_ROWS=" + auditRows);
        });
    }

    private static void seedTask(JdbcTemplate jdbc, long task) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','R11','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'DISCUSSING',
                'READY',?,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), task);
    }

    private static void seedBatch(JdbcTemplate jdbc, long batch, long task, String pcode) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa','grant-1',1,'RUNNING')
            """, batch, task, pcode, java.time.LocalDate.now().toString(),
            java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0));
    }

    private static long seedSubject(JdbcTemplate jdbc, Snowflake ids, long task) {
        List<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!instrument.isEmpty(), "隔离库无 19 位 instrument");
        long pk = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at,last_event_sequence)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',NULL,NULL,'TDL-R11',
                'tradingagents','TEST','RUNNING',UTC_TIMESTAMP(3),NULL)
            """, pk, task, "CN_STOCK:SSE:600000", instrument.getFirst());
        return pk;
    }

    private static long seedArtifact(JdbcTemplate jdbc, Snowflake ids, long task, long batch) {
        long pk = ids.nextId();
        List<Long> oss = jdbc.query("SELECT oss_id FROM sys_oss LIMIT 1", (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!oss.isEmpty(), "隔离库无 sys_oss 行");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents','test','RPT-R11','report-600000','v1',?,'quant/r11.md',
                'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',9,'text/markdown',
                'AVAILABLE','PASSED','APPROVED','AI_DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),NULL,UTC_TIMESTAMP(3),0,
                UTC_TIMESTAMP(3),7,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, pk, task, batch, "TDL-R11", oss.getFirst());
        return pk;
    }
}