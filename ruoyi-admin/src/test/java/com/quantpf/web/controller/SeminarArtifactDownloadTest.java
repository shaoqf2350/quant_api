package com.quantpf.web.controller;

import com.quantpf.research.report.ReportArtifactRepository;
import com.quantpf.research.seminar.SeminarArtifactReader;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.seminar.SeminarBriefReviewService;
import com.quantpf.research.seminar.SeminarTaskService;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 4B-2 模式 B 下载校正（详设 §5.8 IMPL-2.5）。
 *
 * <p>T1 REJECTED→46207 / T2 PENDING+任务PENDING→46208 / T3 PENDING+任务已结束→200 /
 * T4 APPROVED→200 且 X-Content-SHA256 正确 / T5 state 非就绪→46209 /
 * T6 他人任务→46206 / T7 字节篡改→503 / T8 证明 {@code read()} 的 SQL 未被污染。</p>
 *
 * <p>T9 连库（opt-in）：真库跑 T1/T2/T4 并断言审计行 {@code mode=REVIEW}、actor=真实 userId。</p>
 */
class SeminarArtifactDownloadTest {

    private static final long PK = 7710000000000000001L;
    private static final String ARTIFACT_ID = Long.toString(PK);
    private static final long OWNER = 7L;
    private static final byte[] BODY = "# 报告\n\n中性。\n".getBytes(StandardCharsets.UTF_8);
    private static final String SHA = sha256(BODY);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<SeminarArtifactStorage> ports = mock(ObjectProvider.class);
    private final ReportArtifactRepository artifacts = mock(ReportArtifactRepository.class);
    private final SeminarBriefReviewService reviews = mock(SeminarBriefReviewService.class);

    private MockedStatic<LoginHelper> login;
    private LoginUser user;
    private SeminarArtifactReader reader;
    private QuantResearchSeminarController controller;

    @BeforeEach
    void setUp() {
        user = new LoginUser();
        user.setUserId(OWNER);
        login = mockStatic(LoginHelper.class);
        login.when(LoginHelper::getLoginUser).thenReturn(user);
        login.when(LoginHelper::getUserId).thenReturn(OWNER);
        when(ports.getIfAvailable()).thenReturn(storage);
        when(storage.read(anyLong(), anyString(), anyInt())).thenReturn(BODY);
        reader = new SeminarArtifactReader(jdbc, ports);
        controller = new QuantResearchSeminarController(mock(SeminarTaskService.class), reader, reviews, artifacts);
    }

    @AfterEach
    void tearDown() {
        login.close();
    }

    // ---------------------------------------------------------------- helpers

    @SuppressWarnings("unchecked")
    private void givenDownloadRow(String kind, String state, String validation, String review, String taskStatus,
                                  byte[] bytes, String sha) {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(row(kind, 1L, "k", (long) bytes.length, sha, "text/markdown",
                state, validation, review, "1", taskStatus), 0));
        });
    }

    @SuppressWarnings("unchecked")
    private void givenReadRow(String kind, byte[] bytes, String sha) {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            return List.of(mapper.mapRow(row(kind, 1L, "k", (long) bytes.length, sha, "text/markdown",
                "AVAILABLE", "PASSED", "PENDING", "1", "FINISHED"), 0));
        });
    }

    private static ResultSet row(Object... values) throws java.sql.SQLException {
        ResultSet rs = mock(ResultSet.class);
        for (int i = 0; i < values.length; i++) {
            int index = i + 1;
            Object value = values[i];
            if (value instanceof Long l) {
                lenient().when(rs.getLong(index)).thenReturn(l);
            } else if (value instanceof String s) {
                lenient().when(rs.getString(index)).thenReturn(s);
            }
        }
        return rs;
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private int codeOf(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(org.dromara.common.core.exception.ServiceException.class, call).getCode();
    }

    // ---------------------------------------------------------------- T1..T8

    @Test
    @DisplayName("T1 REJECTED → 46207")
    void rejectedIsForbidden() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "REJECTED", "FINISHED", BODY, SHA);
        assertEquals(46207, codeOf(() -> reader.download(ARTIFACT_ID)));
    }

    @Test
    @DisplayName("T2 PENDING 且任务 PENDING → 46208")
    void pendingWithPendingTask() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "PENDING", "PENDING", BODY, SHA);
        assertEquals(46208, codeOf(() -> reader.download(ARTIFACT_ID)));
    }

    @Test
    @DisplayName("T3 PENDING 但任务已结束 → 200（只在任务 PENDING 时拦）")
    void pendingWithFinishedTaskAllowed() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "PENDING", "FINISHED", BODY, SHA);
        var file = reader.download(ARTIFACT_ID);
        assertArrayEquals(BODY, file.bytes());
        assertEquals("PENDING", file.humanReviewState());
    }

    @Test
    @DisplayName("T4 APPROVED → 200，X-Content-SHA256 与字节一致")
    void approvedDownloadsWithShaHeader() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "APPROVED", "PENDING", BODY, SHA);
        var response = controller.download(ARTIFACT_ID);
        assertArrayEquals(BODY, response.getBody());
        assertEquals(SHA, response.getHeaders().getFirst("X-Content-SHA256"));
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("report-" + PK + ".md", response.getHeaders().getContentDisposition().getFilename());
    }

    @Test
    @DisplayName("T5 state='FAILED' → 46209")
    void notReadyMapsTo46209() {
        givenDownloadRow("REPORT", "FAILED", "PASSED", "APPROVED", "FINISHED", BODY, SHA);
        assertEquals(46209, codeOf(() -> reader.download(ARTIFACT_ID)));
    }

    @Test
    @DisplayName("T6 他人任务 → 46206，不泄露存在性")
    void otherOwnersArtifactIsNotFound() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        assertEquals(46206, codeOf(() -> reader.download(ARTIFACT_ID)));
    }

    @Test
    @DisplayName("T7 字节被篡改 → 503（不是 46206）")
    void corruptedBytesMapTo503() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "APPROVED", "FINISHED", BODY, SHA);
        when(storage.read(anyLong(), anyString(), anyInt())).thenReturn(new byte[] {1, 2});
        assertEquals(503, codeOf(() -> reader.download(ARTIFACT_ID)));
    }

    @Test
    @DisplayName("T8 read() 的 SQL 未被污染：仍过滤 state/validation 与 REJECTED")
    void readSqlUnchanged() {
        givenReadRow("REPORT", BODY, SHA);
        reader.read(ARTIFACT_ID);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).query(sql.capture(), any(RowMapper.class), any(), any());
        String readSql = sql.getValue();
        assertTrue(readSql.contains("a.state='AVAILABLE' AND a.validation_state='PASSED'"),
            "read() 必须保留就绪过滤");
        assertTrue(readSql.contains("a.human_review_state<>'REJECTED'"), "read() 必须保留 REJECTED 过滤");
    }

    @Test
    @DisplayName("T8b lookupDownload 的 SQL 只过滤归属，不带状态过滤")
    void downloadSqlFiltersOwnershipOnly() {
        givenDownloadRow("REPORT", "AVAILABLE", "PASSED", "APPROVED", "FINISHED", BODY, SHA);
        reader.download(ARTIFACT_ID);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).query(sql.capture(), any(RowMapper.class), any(), any());
        String downloadSql = sql.getValue();
        assertFalse(downloadSql.contains("a.state='AVAILABLE' AND a.validation_state='PASSED'"),
            "download 不得在 SQL 里过滤就绪，否则 404/409 混淆");
        assertFalse(downloadSql.contains("a.human_review_state<>'REJECTED'"),
            "download 不得在 SQL 里过滤审核态");
        assertTrue(downloadSql.contains("t.owner_id=?") && downloadSql.contains("t.del_flag=0"));
    }

    @Test
    @DisplayName("T9 连库：REJECTED→46207、PENDING+任务PENDING→46208、APPROVED→200，审计 mode=REVIEW")
    void realDatabaseReviewSemantics() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var realJdbc = new JdbcTemplate(ds);
        var tm = new DataSourceTransactionManager(ds);
        var tx = new TransactionTemplate(tm);
        var ids = new cn.hutool.core.lang.Snowflake(31, 19);
        var realReader = new SeminarArtifactReader(realJdbc, ports);
        var realRepo = new ReportArtifactRepository(realJdbc, ids);
        var realController = new QuantResearchSeminarController(mock(SeminarTaskService.class), realReader,
            reviews, realRepo);

        long task = ids.nextId();
        long snapshot = ids.nextId();
        long oss = ids.nextId();
        long artifact = ids.nextId();
        String sha = SHA;

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            seedTask(realJdbc, task, snapshot, "PENDING", OWNER);
            seedBatch(realJdbc, ids, task);
            seedOss(realJdbc, oss);
            long batch = realJdbc.queryForObject(
                "SELECT pk_id FROM quantpf_research_seminar_ta_batch WHERE task_id=?", Long.class, task);
            seedArtifact(realJdbc, artifact, task, batch, oss, sha, BODY.length, "PENDING");
            assertEquals(46208, codeOf(() -> realReader.download(Long.toString(artifact))));

            realJdbc.update("UPDATE quantpf_research_seminar_artifact SET human_review_state='REJECTED' "
                + "WHERE pk_id=?", artifact);
            assertEquals(46207, codeOf(() -> realReader.download(Long.toString(artifact))));

            realJdbc.update("UPDATE quantpf_research_seminar_artifact SET human_review_state='APPROVED' "
                + "WHERE pk_id=?", artifact);
            var response = realController.download(Long.toString(artifact));
            assertArrayEquals(BODY, response.getBody());
            assertEquals(sha, response.getHeaders().getFirst("X-Content-SHA256"));

            Integer audits = realJdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_audit_record WHERE action='seminar.report.download' "
                    + "AND aggregate_id=? AND detail->>'$.mode'='REVIEW' AND actor_id=?", Integer.class,
                Long.toString(artifact), Long.toString(OWNER));
            System.out.println("EVIDENCE-T9 REVIEW_AUDIT_ROWS=" + audits);
            assertTrue(audits != null && audits >= 1, "审计必须落 mode=REVIEW 且 actor=真实 userId");
        });
    }

    private static void seedTask(JdbcTemplate jdbc, long task, long snapshot, String status, long owner) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,?,'PRIVATE','模式B下载验证','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),?,
                'READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, String.format("%019d", task % 1_000_000_000_000_000_000L), owner, status, snapshot,
            "a".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64));
    }

    private static void seedOss(JdbcTemplate jdbc, long oss) {
        jdbc.update("""
            INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
            VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',1,'contentType','text/markdown'),7,UTC_TIMESTAMP(3))
            """, oss, "quant/research/test/report.md", "report.md", ".md", "https://oss.invalid/x", "minio");
    }

    private static void seedBatch(JdbcTemplate jdbc, cn.hutool.core.lang.Snowflake ids, long task) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',1,'ACCEPTED')
            """, ids.nextId(), task, "2026120499" + String.format("%09d", ids.nextId() % 1_000_000_000L),
            java.time.LocalDate.now().toString(), java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0),
            "e".repeat(64));
    }

    private static void seedArtifact(JdbcTemplate jdbc, long pk, long task, long batch, long oss, String sha,
                                     long bytes, String review) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents','test','RPT-1','report-600000','1',?,?,?,?,?,
                'AVAILABLE','PASSED',?,'AI_DRAFT',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),NULL,UTC_TIMESTAMP(3),0,
                UTC_TIMESTAMP(3),7,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, pk, task, batch, "TDL-1", oss, "quant/research/test/report.md", sha, bytes, "text/markdown",
            review);
    }
}