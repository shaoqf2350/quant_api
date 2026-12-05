package com.quantpf.research.report;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PS-1 落库的真实 SQL 验证（隔离库 33317，opt-in）。
 *
 * <p>覆盖：落库 11 类取值断言、幂等前后 COUNT、并发不同 sha、{@code ck_rsa_source} 真实拒绝。
 * 默认跳过；未注入 {@code QPF_RESEARCH_ACCEPTANCE_JDBC} 时状态为「未验证」。</p>
 */
class ReportUploadSqlTest {

    private static final String PC_PREFIX = "2026120499";

    @Test
    @DisplayName("落库取值断言 + 幂等重复上传不新增行（前后 COUNT）")
    void uploadsAreRecordedWithContractColumns() {
        Fixture f = fixture();
        var ids = f.ids;
        long task = ids.nextId();
        long snapshot = ids.nextId();
        long batch = ids.nextId();
        String pcode = pcode(ids.nextId());
        var service = f.service();

        f.tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            seedTaskAndSnapshot(f.jdbc, task, snapshot, true);
            List<Long> subjects = seedSubjects(f.jdbc, ids, task, snapshot, f.instrument, 3);
            seedBatch(f.jdbc, ids, batch, task, pcode, 3);
            assertEquals(3, subjects.size());

            String tas1 = tasCode(1);
            String body1 = "# 报告一\n\n中性。\n";
            byte[] bytes1 = body1.getBytes(StandardCharsets.UTF_8);
            String sha1 = HmacCanonical.sha256Hex(bytes1);

            ReportUploadResult first = service.upload(form(pcode, tas1, "600000", sha1), bytes1,
                "text/markdown", "req-1");
            assertTrue(first.created());
            int afterFirst = count(f.jdbc, batch);
            assertEquals(1, afterFirst, "首次上传应落 1 行");

            // 证据 ①：再次上传同内容 → 不新增行、返回原 objectKey
            ReportUploadResult second = service.upload(form(pcode, tas1, "600000", sha1), bytes1,
                "text/markdown", "req-2");
            assertFalse(second.created(), "幂等命中必须 created=false");
            assertEquals(first.objectKey(), second.objectKey(), "必须返回库里原 objectKey");
            assertEquals(afterFirst, count(f.jdbc, batch), "幂等命中不得新增行");
            System.out.println("EVIDENCE-1 COUNT_AFTER_FIRST=" + afterFirst + " COUNT_AFTER_REPEAT="
                + count(f.jdbc, batch) + " SAME_OBJECT_KEY=" + first.objectKey().equals(second.objectKey())
                + " CREATED_SECOND=" + second.created());

            // 同批其余标的各传一次 → 共 3 行，uk_rsa_batch_tas_ver 不冲突
            service.upload(form(pcode, tasCode(2), "000001",
                HmacCanonical.sha256Hex("# 报告二\n".getBytes(StandardCharsets.UTF_8))),
                "# 报告二\n".getBytes(StandardCharsets.UTF_8), "text/markdown", "req-3");
            service.upload(form(pcode, tasCode(3), "000002",
                HmacCanonical.sha256Hex("# 报告三\n".getBytes(StandardCharsets.UTF_8))),
                "# 报告三\n".getBytes(StandardCharsets.UTF_8), "text/markdown", "req-4");
            assertEquals(3, count(f.jdbc, batch), "三个标的各一行");

            Map<String, Object> row = f.jdbc.queryForMap(
                "SELECT * FROM quantpf_research_seminar_artifact WHERE ta_batch_id=? AND tas_code=?",
                batch, tas1);
            assertNull(row.get("execution_id"), "TA-1 路径 execution_id 必须为 NULL");
            assertNotNull(row.get("tas_code"));
            assertEquals("REPORT", row.get("kind"));
            assertEquals("tradingagents", row.get("external_system"));
            assertEquals("test", row.get("environment"), "environment 必须小写");
            assertEquals("AVAILABLE", row.get("state"));
            assertEquals("PASSED", row.get("validation_state"));
            assertEquals("PENDING", row.get("human_review_state"));
            assertEquals("AI_DRAFT", row.get("origin_type"));
            assertEquals(0, ((Number) row.get("validated_by")).intValue(), "validated_by 固定 0");
            assertNotNull(row.get("validated_at"));
            assertNull(row.get("pending_since"), "未进入 PENDING_UPLOAD，必须 NULL");
            assertEquals(row.get("received_at"), row.get("review_since"), "review_since 必须等于 received_at");
            assertEquals(sha1, row.get("sha256"));
            assertEquals((long) bytes1.length, ((Number) row.get("content_bytes")).longValue());
            assertTrue(((String) row.get("object_key"))
                    .startsWith("quant/research/test/seminars/" + task + "/" + tas1 + "/"),
                "objectKey 形态与 {env} 必须一致");
            assertTrue(((String) row.get("object_key")).endsWith(".md"));
        });
    }

    @Test
    @DisplayName("并发同版本不同 sha → 一个成功一个 409，且只留 1 行")
    void concurrentDifferentContentConflicts() throws Exception {
        Fixture f = fixture();
        var ids = f.ids;
        long task = ids.nextId();
        long snapshot = ids.nextId();
        long batch = ids.nextId();
        String pcode = pcode(ids.nextId());
        String tas = tasCode(9);
        var service = f.service();
        try {
            // 并发跨连接，必须提交后才互相可见；finally 里按主键清理
            f.tx.executeWithoutResult(status -> {
                seedTaskAndSnapshot(f.jdbc, task, snapshot, true);
                seedSubjects(f.jdbc, ids, task, snapshot, f.instrument, 1, tas);
                seedBatch(f.jdbc, ids, batch, task, pcode, 1);
            });

            byte[] a = "# A\n".getBytes(StandardCharsets.UTF_8);
            byte[] b = "# B\n".getBytes(StandardCharsets.UTF_8);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Future<String>> futures = new ArrayList<>();
                for (byte[] body : List.of(a, b)) {
                    Callable<String> call = () -> {
                        start.await(5, TimeUnit.SECONDS);
                        try {
                            service.upload(form(pcode, tas, "600000", HmacCanonical.sha256Hex(body)), body,
                                "text/markdown", "req-race");
                            return "OK";
                        } catch (ReportUploadException ex) {
                            return ex.code();
                        }
                    };
                    futures.add(pool.submit(call));
                }
                start.countDown();
                List<String> outcomes = new ArrayList<>();
                for (Future<String> future : futures) {
                    outcomes.add(future.get(30, TimeUnit.SECONDS));
                }
                assertEquals(1, outcomes.stream().filter("OK"::equals).count(), "必须恰好一个成功");
                assertEquals(1, outcomes.stream().filter("REPORT_IDENTITY_CONFLICT"::equals).count(),
                    "另一个必须是 409 REPORT_IDENTITY_CONFLICT");
                assertEquals(1, count(f.jdbc, batch), "并发后只能留 1 行");
                System.out.println("EVIDENCE-2 OUTCOMES=" + outcomes + " ROWS_AFTER_RACE=" + count(f.jdbc, batch));
            } finally {
                pool.shutdownNow();
            }
        } finally {
            cleanup(f.dataSource, task);
        }
    }

    @Test
    @DisplayName("ck_rsa_source 真实生效：两种来源都为空必须被数据库拒绝")
    void sourceConstraintRejectsEmptySource() {
        Fixture f = fixture();
        var ids = f.ids;
        long task = ids.nextId();
        long snapshot = ids.nextId();
        f.tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            seedTaskAndSnapshot(f.jdbc, task, snapshot, true);
            DataAccessException ex = org.junit.jupiter.api.Assertions.assertThrows(DataAccessException.class,
                () -> f.jdbc.update("""
                    INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                        external_system,environment,external_artifact_key,artifact_version,state,validation_state,
                        human_review_state,origin_type,received_at)
                    VALUES (?,?,NULL,NULL,NULL,'BRIEF','tradingagents','test','k','1','PENDING_UPLOAD','PENDING',
                        'PENDING','AI_DRAFT',UTC_TIMESTAMP(3))
                    """, ids.nextId(), task));
            String message = rootCause(ex);
            assertTrue(message.contains("ck_rsa_source"), "必须命中 ck_rsa_source，实际：" + message);
        });
    }

    // ---------------------------------------------------------------- fixtures

    private record Fixture(JdbcTemplate jdbc, DataSource dataSource, Snowflake ids,
                           ObjectProvider<SeminarArtifactStorage> provider, SeminarArtifactStorage storage,
                           TaWorkflowProperties properties, TransactionTemplate tx, long instrument,
                           org.springframework.transaction.PlatformTransactionManager manager) {
        ReportUploadService service() {
            return new ReportUploadService(new ReportArtifactRepository(jdbc, ids), provider, manager, properties, ids);
        }
    }

    @SuppressWarnings("unchecked")
    private Fixture fixture() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        assertEquals("jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC", url);
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var manager = new DataSourceTransactionManager(ds);
        var tx = new TransactionTemplate(manager);
        var ids = new Snowflake(19, 13);
        Optional<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1)).stream().findFirst();
        Assumptions.assumeTrue(instrument.isPresent(), "隔离库无 19 位 instrument，跳过");

        SeminarArtifactStorage storage = mock(SeminarArtifactStorage.class);
        when(storage.stage(anyString(), any(), anyString()))
            .thenAnswer(inv -> new SeminarArtifactStorage.Staged("minio", inv.getArgument(0), "https://oss.invalid/x",
                inv.getArgument(2), ((byte[]) inv.getArgument(1)).length));
        org.mockito.Mockito.doAnswer(inv -> {
            long ossId = inv.getArgument(0);
            long owner = inv.getArgument(1);
            SeminarArtifactStorage.Staged staged = inv.getArgument(2);
            jdbc.update("""
                INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,ext1,create_by,create_time)
                VALUES (?,?,?,?,?,?,JSON_OBJECT('fileSize',?,'contentType',?),?,UTC_TIMESTAMP(3))
                """, ossId, staged.key(), "test" + PrivateSuffix.of(staged.key()), PrivateSuffix.of(staged.key()),
                staged.url(), staged.service(), staged.size(), staged.mime(), owner);
            return null;
        }).when(storage).register(anyLong(), anyLong(), any());
        ObjectProvider<SeminarArtifactStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);

        var properties = new TaWorkflowProperties();
        properties.getTarget().setEnvironment("TEST");
        return new Fixture(jdbc, ds, ids, provider, storage, properties, tx, instrument.get(), manager);
    }

    private static void seedTaskAndSnapshot(JdbcTemplate jdbc, long task, long snapshot, boolean allowed) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','PS-1 落库验证','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'PREPARING',
                'READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),?)
            """, task, taskCode(task), snapshot, "a".repeat(64), allowed);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64));
    }

    private static List<Long> seedSubjects(JdbcTemplate jdbc, Snowflake ids, long task, long snapshot,
                                           long instrument, int count, String... tasCodes) {
        String[] symbols = {"600000", "000001", "000002"};
        List<Long> pks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long pk = ids.nextId();
            String tas = tasCodes.length == 0 ? tasCode(i + 1) : tasCodes[0];
            jdbc.update("""
                INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                    symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                    frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at)
                VALUES (?,?,?,'CN_STOCK','STOCK','SSE',?,?,'标的','RESOLVED','PASS',?,?,?,'tradingagents','TEST','QUEUED',
                    UTC_TIMESTAMP(3))
                """, pk, task, "CN_STOCK:SSE:" + symbols[i], symbols[i], instrument, snapshot, "b".repeat(64), tas);
            pks.add(pk);
        }
        return pks;
    }

    private static void seedBatch(JdbcTemplate jdbc, Snowflake ids, long batch, long task, String pcode, int subjects) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',?,'ACCEPTED')
            """, batch, task, pcode, LocalDate.ofInstant(Instant.now(), ZoneOffset.UTC).toString(),
            LocalDateTime.now(ZoneOffset.UTC).withNano(0), "e".repeat(64), subjects);
    }

    private void cleanup(DataSource ds, long task) {
        var jdbc = new JdbcTemplate(ds);
        List<Long> ossIds = jdbc.queryForList(
            "SELECT oss_id FROM quantpf_research_seminar_artifact WHERE task_id=? AND oss_id IS NOT NULL",
            Long.class, task);
        jdbc.update("DELETE FROM quantpf_research_seminar_artifact WHERE task_id=?", task);
        for (Long ossId : ossIds) {
            jdbc.update("DELETE FROM sys_oss WHERE oss_id=?", ossId);
        }
        jdbc.update("DELETE FROM quantpf_research_integration_outbox WHERE task_id=?", task);
        jdbc.update("DELETE FROM quantpf_research_seminar_ta_batch WHERE task_id=?", task);
        jdbc.update("DELETE FROM quantpf_research_seminar_subject WHERE task_id=?", task);
        jdbc.update("DELETE FROM quantpf_research_seminar_snapshot WHERE task_id=?", task);
        jdbc.update("DELETE FROM quantpf_research_seminar_task WHERE pk_id=?", task);
    }

    private static int count(JdbcTemplate jdbc, long batch) {
        Integer n = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE ta_batch_id=?", Integer.class, batch);
        return n == null ? 0 : n;
    }

    private static ReportForm form(String pcode, String tas, String symbol, String sha) {
        return new ReportForm(pcode, tas, symbol, "a_share", "RPT-" + tas, "report-" + symbol, "1", sha,
            ReportForm.SCHEMA);
    }

    private static String pcode(long seed) {
        return PC_PREFIX + String.format("%09d", seed % 1_000_000_000L);
    }

    private static String taskCode(long seed) {
        return String.format("%019d", seed % 1_000_000_000_000_000_000L);
    }

    private static final String RUN = Long.toString(System.nanoTime() % 3_000_000L, 36);

    private static String tasCode(int n) {
        return "T" + RUN + "-" + n;
    }

    private static final class PrivateSuffix {
        static String of(String key) {
            int dot = key.lastIndexOf('.');
            return dot < 0 ? ".md" : key.substring(dot);
        }
    }

    private static String rootCause(Throwable ex) {
        Throwable cur = ex;
        while (cur.getCause() != null) {
            cur = cur.getCause();
        }
        if (cur instanceof SQLException sql && sql.getMessage() != null) {
            return sql.getMessage();
        }
        return String.valueOf(cur.getMessage());
    }
}