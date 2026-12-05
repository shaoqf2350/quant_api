package com.quantpf.research.report;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 4B-1 模式 A 的真实 SQL 验证（隔离库 opt-in）。
 *
 * <p>T7 两版本选最新（按 {@code available_at}，非字符串）+ 三态可下载；
 * T8 audit 表出现 {@code action='seminar.report.download'}。</p>
 */
class ReportDownloadSqlTest {

    private static final String TAS = "TDL-1";

    @Test
    @DisplayName("T7 真库两版本选最新 + 三态均可下载；T8 审计行存在")
    void picksNewestAndAudits() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var ids = new Snowflake(29, 17);
        var tx = new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));

        long task = ids.nextId();
        long snapshot = ids.nextId();
        long batch = ids.nextId();
        String pcode = "2026120499" + String.format("%09d", ids.nextId() % 1_000_000_000L);

        byte[] v1 = "# v1\n".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "# v2\n".getBytes(StandardCharsets.UTF_8);
        String sha1 = HmacCanonical.sha256Hex(v1);
        String sha2 = HmacCanonical.sha256Hex(v2);

        SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
        when(storage.read(anyLong(), anyString(), anyInt())).thenAnswer(inv -> v2);
        @SuppressWarnings("unchecked")
        ObjectProvider<SeminarArtifactStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        var properties = new TaWorkflowProperties();
        properties.getTarget().setEnvironment("TEST");

        var repository = new ReportArtifactRepository(jdbc, ids);
        var service = new ReportDownloadService(repository, provider, properties);

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            seedTask(jdbc, task, snapshot);
            seedSubject(jdbc, ids, task, snapshot);
            seedBatch(jdbc, batch, task, pcode);

            long oss1 = ids.nextId();
            long oss2 = ids.nextId();
            insertOss(jdbc, oss1, "quant/research/test/a/" + TAS + "/" + sha1 + ".md");
            insertOss(jdbc, oss2, "quant/research/test/a/" + TAS + "/" + sha2 + ".md");
            insertArtifact(jdbc, ids, task, batch, oss1, "quant/research/test/a/" + TAS + "/" + sha1 + ".md",
                sha1, v1.length, "9", "PENDING", LocalDateTime.parse("2026-12-04T08:00:00"));
            insertArtifact(jdbc, ids, task, batch, oss2, "quant/research/test/a/" + TAS + "/" + sha2 + ".md",
                sha2, v2.length, "10", "PENDING", LocalDateTime.parse("2026-12-04T10:00:00"));

            // T7-a：版本 '10' 的 available_at 更新 → 必须取 '10'（不是字符串排序的 '9'）
            ReportDownloadResult newest = service.download(pcode, TAS, "req-1", "ta-ps-key");
            assertEquals(sha2, newest.sha256());
            assertEquals("10", newest.artifactVersion());

            // T7-b：三态均允许（模式 A 不拦 human_review_state）
            for (String review : List.of("PENDING", "APPROVED", "REJECTED")) {
                jdbc.update("UPDATE quantpf_research_seminar_artifact SET human_review_state=? "
                    + "WHERE ta_batch_id=? AND artifact_version='10'", review, batch);
                assertEquals(sha2, service.download(pcode, TAS, "req-2", "ta-ps-key").sha256(),
                    "模式 A 不得因审核态拒绝：" + review);
            }

            // v2 退出可用 → 回落到 v1
            jdbc.update("UPDATE quantpf_research_seminar_artifact SET state='QUARANTINED', validation_state='NEEDS_REVIEW' "
                + "WHERE ta_batch_id=? AND artifact_version='10'", batch);
            when(storage.read(anyLong(), anyString(), anyInt())).thenAnswer(inv -> v1);
            assertEquals(sha1, service.download(pcode, TAS, "req-3", "ta-ps-key").sha256(),
                "v2 隔离后必须回落 v1");

            // T8：审计行
            Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_audit_record WHERE action='seminar.report.download' "
                    + "AND request_id IN ('req-1','req-2','req-3')", Integer.class);
            System.out.println("EVIDENCE-T8 AUDIT_ROWS=" + rows);
            assertEquals(true, rows != null && rows >= 3, "下载审计必须落库");
        });
    }

    private static void seedTask(JdbcTemplate jdbc, long task, long snapshot) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','PS-1 下载验证','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'PREPARING',
                'READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), snapshot, "a".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64));
    }

    private static void seedSubject(JdbcTemplate jdbc, Snowflake ids, long task, long snapshot) {
        Optional<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1)).stream().findFirst();
        Assumptions.assumeTrue(instrument.isPresent(), "隔离库无 19 位 instrument");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',?,?,?,'tradingagents','TEST',
                'QUEUED',UTC_TIMESTAMP(3))
            """, ids.nextId(), task, "CN_STOCK:SSE:600000", instrument.get(), snapshot, "b".repeat(64), TAS);
    }

    private static void seedBatch(JdbcTemplate jdbc, long batch, long task, String pcode) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',1,'ACCEPTED')
            """, batch, task, pcode, LocalDate.ofInstant(Instant.now(), ZoneOffset.UTC).toString(),
            LocalDateTime.now(ZoneOffset.UTC).withNano(0), "e".repeat(64));
    }

    private static void insertOss(JdbcTemplate jdbc, long ossId, String key) {
        jdbc.update("""
            INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
            VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',1,'contentType','text/markdown'),7,UTC_TIMESTAMP(3))
            """, ossId, key, "test.md", ".md", "https://oss.invalid/x", "minio");
    }

    private static void insertArtifact(JdbcTemplate jdbc, Snowflake ids, long task, long batch, long ossId,
                                       String objectKey, String sha256, long bytes, String version, String review,
                                       LocalDateTime availableAt) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents','test',?,?,?,?,?,?,?,?,'AVAILABLE','PASSED',?,'AI_DRAFT',
                ?,?,NULL,?,0,?,7,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, ids.nextId(), task, batch, TAS, "RPT-" + version, "report-600000", version, ossId, objectKey,
            sha256, bytes, "text/markdown", review, availableAt, availableAt, availableAt, availableAt);
    }
}