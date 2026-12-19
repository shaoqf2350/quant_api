package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.report.ReportArtifactRepository;
import com.quantpf.research.report.ReportForm;
import com.quantpf.research.report.ReportUploadService;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.seminar.TaSeminarIngestion;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 4C-2 摄取 worker 的真实 SQL 验证（隔离库 opt-in，每例 rollback-only）。
 *
 * <p>离线桩无法证明 CHECK/唯一键真的成立，故 T1–T14 全部落真库跑：
 * 断言直接读 subject/ta_batch/task/artifact/inbox 五张表。</p>
 */
class TaSeminarIngestionSqlTest {

    private static final String TAS = "TDL-1";
    private static final byte[] FILE = "# report\n".getBytes(StandardCharsets.UTF_8);
    private static final String FILE_SHA = HmacCanonical.sha256Hex(FILE);

    // ------------------------------------------------------------------ cases

    @Test
    @DisplayName("T1/T12 一致 DONE → subject DONE、batch DONE、task PENDING、inbox SENT+APPLIED")
    void consistentDonePromotes() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120498", "DISCUSSING");
            seedArtifact(jdbc, ids, f, "1", FILE_SHA, "quant/research/test/a.md");
            long inbox = insertInbox(jdbc, ids, f, TAS, doneBody("evt-g1", 1, f.pcode(), "1", FILE_SHA,
                "quant/research/test/a.md"));
            assertEquals("APPLIED", ingestion(jdbc, ids).ingest(inbox, "w", 1).outcome());
            assertEquals("DONE", jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
                String.class, f.task(), TAS));
            assertEquals("DONE", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, f.batch()));
            assertNotNull(jdbc.queryForObject(
                "SELECT accepted_at FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", LocalDateTime.class,
                f.batch()));
            assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, f.task()));
            Map<String, Object> row = jdbc.queryForMap(
                "SELECT status,processed_at,processing_result FROM quantpf_research_integration_inbox WHERE pk_id=?",
                inbox);
            assertEquals("SENT", row.get("status"));
            assertNotNull(row.get("processed_at"));
            assertEquals("APPLIED", row.get("processing_result"));
            System.out.println("EVIDENCE-T12 SUBJECT_DONE=1 BATCH_DONE=1 TASK=PENDING INBOX=SENT/APPLIED");
        }));
    }

    @Test
    @DisplayName("T2 sha256 不一致 → HASH_MISMATCH")
    void hashMismatch() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120497", "DISCUSSING");
            seedArtifact(jdbc, ids, f, "1", FILE_SHA, "quant/research/test/a.md");
            long inbox = insertInbox(jdbc, ids, f, TAS, doneBody("evt-h1", 1, f.pcode(), "1", "b".repeat(64),
                "quant/research/test/a.md"));
            assertEquals("HASH_MISMATCH", assertThrows(TaSeminarIngestion.Failure.class,
                () -> ingestion(jdbc, ids).ingest(inbox, "w", 1)).code());
        }));
    }

    @Test
    @DisplayName("T3 objectKey 大小写不同 → 逐字节判不等（ARTIFACT_MISMATCH）")
    void objectKeyCaseSensitive() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120496", "DISCUSSING");
            seedArtifact(jdbc, ids, f, "1", FILE_SHA, "quant/research/test/A.md");
            long inbox = insertInbox(jdbc, ids, f, TAS, doneBody("evt-o1", 1, f.pcode(), "1", FILE_SHA,
                "quant/research/test/a.md"));
            assertEquals("ARTIFACT_MISMATCH", assertThrows(TaSeminarIngestion.Failure.class,
                () -> ingestion(jdbc, ids).ingest(inbox, "w", 1)).code());
        }));
    }

    @Test
    @DisplayName("T4 找不到 artifact → ARTIFACT_MISMATCH")
    void missingArtifact() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120495", "DISCUSSING");
            long inbox = insertInbox(jdbc, ids, f, TAS, doneBody("evt-m1", 1, f.pcode(), "9", FILE_SHA,
                "quant/research/test/a.md"));
            assertEquals("ARTIFACT_MISMATCH", assertThrows(TaSeminarIngestion.Failure.class,
                () -> ingestion(jdbc, ids).ingest(inbox, "w", 1)).code());
        }));
    }

    @Test
    @DisplayName("T5/T6 reportPending → 只建一行占位、重复事件不建第二行、task 不 PENDING")
    void placeholderOnce() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120494", "DISCUSSING");
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, pendingBody("evt-p1", 1, f.pcode())), "w", 1);
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, pendingBody("evt-p2", 2, f.pcode())), "w", 1);
            assertEquals(1L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM quantpf_research_seminar_artifact
                WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""", Long.class, f.batch(), TAS));
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT state,validation_state,human_review_state,artifact_version,external_artifact_key,
                       external_report_id,execution_id,pending_since,review_since,environment
                FROM quantpf_research_seminar_artifact WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""",
                f.batch(), TAS);
            assertEquals("PENDING_UPLOAD", row.get("state"));
            assertEquals("PENDING", row.get("validation_state"));
            assertEquals("PENDING", row.get("human_review_state"));
            assertEquals("PENDING", row.get("artifact_version"));
            assertEquals("PENDING", row.get("external_artifact_key"));
            assertNull(row.get("external_report_id"));
            assertNull(row.get("execution_id"));
            assertNotNull(row.get("pending_since"));
            assertNull(row.get("review_since"));
            assertEquals("test", row.get("environment"));
            assertEquals("DISCUSSING", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, f.task()));
            System.out.println("EVIDENCE-T5 PLACEHOLDER_ROWS=1 TASK=DISCUSSING");
        }));
    }

    @Test
    @DisplayName("T7 FAILED → subject FAILED、batch FAILED + error_code、task 收口 PENDING")
    void failedEvent() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120493", "DISCUSSING");
            long inbox = insertInbox(jdbc, ids, f, TAS, failedBody("evt-f1", 1, f.pcode(), "TA_TIMEOUT"));
            assertEquals("APPLIED", ingestion(jdbc, ids).ingest(inbox, "w", 1).outcome());
            assertEquals("FAILED", jdbc.queryForObject(
                "SELECT ta_status FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
                String.class, f.task(), TAS));
            assertEquals("FAILED", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, f.batch()));
            assertEquals("TA_TIMEOUT", jdbc.queryForObject(
                "SELECT error_code FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, f.batch()));
            // 2026-12-17 语义：覆盖收口后 DISCUSSING→PENDING，失败标的也计入覆盖。
            assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, f.task()));
        }));
    }

    @Test
    @DisplayName("T8 DONE+FAILED 混合 → ta_batch=PARTIAL_FAILED、task 收口 PENDING")
    void mixedRollup() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120492", "DISCUSSING");
            seedSubject(jdbc, ids, f, "TDL-2", "QUEUED");
            seedArtifact(jdbc, ids, f, "1", FILE_SHA, "quant/research/test/a.md");
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, doneBody("evt-r1", 1, f.pcode(), "1",
                FILE_SHA, "quant/research/test/a.md")), "w", 1);
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, "TDL-2",
                failedBody("evt-r2", 1, f.pcode(), "TA_ERROR")), "w", 1);
            assertEquals("PARTIAL_FAILED", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?", String.class, f.batch()));
            // 2026-12-17 语义：覆盖收口后 DISCUSSING→PENDING，混合结果也计入覆盖。
            assertEquals("PENDING", jdbc.queryForObject(
                "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, f.task()));
            System.out.println("EVIDENCE-T8 MIXED=PARTIAL_FAILED TASK=PENDING");
        }));
    }

    @Test
    @DisplayName("T10 更小 sequence 不回退 last_event_sequence")
    void sequenceNeverRegresses() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120491", "DISCUSSING");
            jdbc.update("UPDATE quantpf_research_seminar_subject SET last_event_sequence=5,ta_status='DONE',"
                + "ta_provider='tradingagents',ta_environment='TEST',ta_updated_at=UTC_TIMESTAMP(3) "
                + "WHERE task_id=? AND tas_code=?", f.task(), TAS);
            seedArtifact(jdbc, ids, f, "1", FILE_SHA, "quant/research/test/a.md");
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, doneBody("evt-s1", 3, f.pcode(), "1",
                FILE_SHA, "quant/research/test/a.md")), "w", 1);
            assertEquals(5L, jdbc.queryForObject(
                "SELECT last_event_sequence FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
                Long.class, f.task(), TAS));
        }));
    }

    @Test
    @DisplayName("T11/T12 4A 接住占位行：覆盖后只有一行、pk 不变、AVAILABLE、报告ID回填")
    void uploadTakesOverPlaceholder() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120490", "DISCUSSING");
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, pendingBody("evt-u1", 1, f.pcode())), "w", 1);
            Long placeholderPk = jdbc.queryForObject("""
                SELECT pk_id FROM quantpf_research_seminar_artifact
                WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""", Long.class, f.batch(), TAS);

            SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
            when(storage.stage(anyString(), any(), anyString()))
                .thenReturn(new SeminarArtifactStorage.Staged("minio", "k", "u", "text/markdown", FILE.length));
            Mockito.doAnswer(inv -> {
                long oss = inv.getArgument(0);
                jdbc.update("""
                    INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
                    VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',?,'contentType',?),7,UTC_TIMESTAMP(3))
                    """, oss, "k", "a.md", ".md", "https://oss.invalid/x", "minio", FILE.length, "text/markdown");
                return null;
            }).when(storage).register(anyLong(), anyLong(), any());
            @SuppressWarnings("unchecked")
            ObjectProvider<SeminarArtifactStorage> ports = mock(ObjectProvider.class);
            when(ports.getIfAvailable()).thenReturn(storage);
            var props = new TaWorkflowProperties();
            props.getTarget().setEnvironment("TEST");
            var service = new ReportUploadService(new ReportArtifactRepository(jdbc, ids), ports,
                new DataSourceTransactionManager(jdbc.getDataSource()), props, ids);
            var form = new ReportForm(f.pcode(), TAS, "600000", "a_share", "RPT-1", "report-600000", "1",
                FILE_SHA, ReportForm.SCHEMA);
            service.upload(form, FILE, "text/markdown", "req-u1");

            assertEquals(1L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM quantpf_research_seminar_artifact
                WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""", Long.class, f.batch(), TAS));
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT pk_id,state,validation_state,human_review_state,artifact_version,pending_since,oss_id,
                       external_report_id
                FROM quantpf_research_seminar_artifact WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""",
                f.batch(), TAS);
            assertEquals(placeholderPk, ((Number) row.get("pk_id")).longValue(), "必须是覆盖不是新插");
            assertEquals("AVAILABLE", row.get("state"));
            assertEquals("PASSED", row.get("validation_state"));
            assertEquals("PENDING", row.get("human_review_state"));
            assertEquals("1", row.get("artifact_version"));
            assertEquals("RPT-1", row.get("external_report_id"));
            assertNull(row.get("pending_since"));
            assertNotNull(row.get("oss_id"));
            System.out.println("EVIDENCE-T11 PLACEHOLDER_PK_UNCHANGED=" + placeholderPk);
        }));
    }

    @Test
    @DisplayName("T13 subject.ta_status 写 PARTIAL_FAILED 必须被库拒绝")
    void partialFailedRejected() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120489", "DISCUSSING");
            assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "UPDATE quantpf_research_seminar_subject SET ta_status='PARTIAL_FAILED' WHERE task_id=? "
                    + "AND tas_code=?", f.task(), TAS));
        }));
    }

    @Test
    @DisplayName("T14 判据是 oss_id：占位转 FAILED 允许空报告ID；挂 oss_id 后必须非空")
    void identityKeyedOnOssId() {
        withDb((jdbc, tx, ids) -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Fixture f = seed(jdbc, ids, "2026120488", "DISCUSSING");
            ingestion(jdbc, ids).ingest(insertInbox(jdbc, ids, f, TAS, pendingBody("evt-i1", 1, f.pcode())), "w", 1);
            long pk = jdbc.queryForObject("""
                SELECT pk_id FROM quantpf_research_seminar_artifact
                WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'""", Long.class, f.batch(), TAS);
            jdbc.update("UPDATE quantpf_research_seminar_artifact SET state='FAILED' WHERE pk_id=?", pk);
            assertEquals("FAILED", jdbc.queryForObject(
                "SELECT state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, pk));
            Long oss = jdbc.queryForObject("SELECT MIN(oss_id) FROM sys_oss", Long.class);
            assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "UPDATE quantpf_research_seminar_artifact SET oss_id=? WHERE pk_id=?", oss, pk));
            System.out.println("EVIDENCE-T14 FAILED_NULL_ID=OK OSS_NULL_ID=REJECTED");
        }));
    }

    // ------------------------------------------------------------------ harness

    private interface DbCase {
        void run(JdbcTemplate jdbc, TransactionTemplate tx, Snowflake ids);
    }

    private void withDb(DbCase body) {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        body.run(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)), new Snowflake(27, 13));
    }

    private TaSeminarIngestion ingestion(JdbcTemplate jdbc, Snowflake ids) {
        var props = new TaWorkflowProperties();
        props.getTarget().setEnvironment("TEST");
        return new TaSeminarIngestion(jdbc, props, ids);
    }

    private record Fixture(long task, long snapshot, long batch, String pcode) {
    }

    private Fixture seed(JdbcTemplate jdbc, Snowflake ids, String pcodePrefix, String taskStatus) {
        long task = ids.nextId();
        long snapshot = ids.nextId();
        long batch = ids.nextId();
        String pcode = pcodePrefix + String.format("%09d", ids.nextId() % 1_000_000_000L);
        Fixture f = new Fixture(task, snapshot, batch, pcode);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','4C-2 摄取','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),?,
                'READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), taskStatus, snapshot,
            "a".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',1,'ACCEPTED')
            """, batch, task, pcode, java.time.LocalDate.now().toString(),
            LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0), "e".repeat(64));
        seedSubject(jdbc, ids, f, TAS, "QUEUED");
        return f;
    }

    private void seedSubject(JdbcTemplate jdbc, Snowflake ids, Fixture f, String tasCode, String taStatus) {
        List<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!instrument.isEmpty(), "隔离库无 19 位 instrument");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at,last_event_sequence)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',?,?,?,'tradingagents','TEST',?,
                UTC_TIMESTAMP(3),0)
            """, ids.nextId(), f.task(), "CN_STOCK:SSE:" + tasCode, instrument.getFirst(), f.snapshot(),
            "b".repeat(64), tasCode, taStatus);
    }

    private void seedArtifact(JdbcTemplate jdbc, Snowflake ids, Fixture f, String version, String sha,
                              String objectKey) {
        long oss = ids.nextId();
        jdbc.update("""
            INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
            VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',9,'contentType','text/markdown'),7,UTC_TIMESTAMP(3))
            """, oss, objectKey, "a.md", ".md", "https://oss.invalid/x", "minio");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents','test','RPT-1','report-600000',?,?,?,?,?,?,
                'AVAILABLE','PASSED','APPROVED','AI_DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),NULL,UTC_TIMESTAMP(3),0,
                UTC_TIMESTAMP(3),7,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, ids.nextId(), f.task(), f.batch(), TAS, version, oss, objectKey, sha, (long) FILE.length,
            "text/markdown");
    }

    private long insertInbox(JdbcTemplate jdbc, Snowflake ids, Fixture f, String tasCode, String body) {
        long pk = ids.nextId();
        String eventId = "evt-" + pk;
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String hash = HmacCanonical.sha256Hex(raw);
        jdbc.update("""
            INSERT INTO quantpf_research_integration_inbox(pk_id,environment,provider,service_principal,event_id,
                event_type,idempotency_key,request_id,task_id,ta_batch_id,tas_code,occurred_at,received_at,
                schema_version,body,body_hash,raw_body_hash,signature_key_id,signature_algorithm,signed_at,nonce,
                signature_digest,signed_header_digest,verified_at,status,lease_owner,lease_until,lease_version,
                receipt_body)
            VALUES (?, 'TEST','tradingagents','dify-ta-workflow',?,'TA_RESULT',?,?,?,?,?, UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3),'qpf.ta.event.v1',?,?,?,'ta-ps-key','HMAC-SHA256',UTC_TIMESTAMP(3),?,?,?,
                UTC_TIMESTAMP(3),'PROCESSING','w',UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,1,
                '{"receiptId":"fixture","status":"ACCEPTED"}')
            """, pk, eventId, eventId, "req-" + pk, f.task(), f.batch(), tasCode, body, hash, hash, "nonce-" + pk,
            "d".repeat(64), "e".repeat(64));
        return pk;
    }

    private static String doneBody(String eventId, int seq, String pcode, String version, String sha,
                                   String objectKey) {
        return """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"%s","eventSequence":%d,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"DONE","decision":"BULLISH","summary":"看多",
             "attempt":1,"completedAt":"2026-12-04T09:00:00Z","warnings":[],
             "report":{"externalReportId":"RPT-1","externalArtifactKey":"report-600000","artifactVersion":"%s",
                       "objectKey":"%s","sha256":"%s","sizeBytes":9,"mime":"text/markdown"}}
            """.formatted(eventId, seq, pcode, TAS, version, objectKey, sha);
    }

    private static String pendingBody(String eventId, int seq, String pcode) {
        return """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"%s","eventSequence":%d,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"DONE","decision":"NEUTRAL","summary":"中性",
             "attempt":1,"completedAt":"2026-12-04T09:00:00Z","warnings":[],"reportPending":true}
            """.formatted(eventId, seq, pcode, TAS);
    }

    private static String failedBody(String eventId, int seq, String pcode, String category) {
        return """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"%s","eventSequence":%d,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"FAILED","attempt":1,
             "completedAt":"2026-12-04T09:00:00Z","warnings":[],
             "failureReason":{"category":"%s","message":"失败"}}
            """.formatted(eventId, seq, pcode, TAS, category);
    }
}