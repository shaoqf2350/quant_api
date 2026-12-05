package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.ta.SeminarTaBatchService;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.quantpf.research.seminar.SeminarModels.Subject;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

/**
 * subjects() 投影的**真实 SQL 执行**验证（阶段 2 收尾第 3 项）。
 *
 * <p>合成测试只能证明“列序与记录分量序一致”，证不了“SQL 在真库上跑得通且取值未错位”。
 * 本用例在隔离库 {@code 33317 / qpf_accept_20261126} 造 1 个 task + 2 个 subject，
 * 调一次 {@code subjects()}，断言 12 个旧字段逐字段不变、TA 三列落在 13/14/15 位。</p>
 *
 * <p><b>默认跳过</b>：仅当设置 {@code QPF_RESEARCH_ACCEPTANCE_JDBC} 时执行；
 * 未执行时该验收项状态为「未验证」，不得写成「已通过」。</p>
 *
 * <p>全部写入放在 rollback-only 事务内，跑完自动回滚，不在隔离库留下任何数据。</p>
 */
class SeminarTaSubjectProjectionSqlTest {

    private static final String TASK_CODE = "2026120499999999901";

    @Test
    @DisplayName("真实库：subjects() 前 12 字段不变，TASCode/taStatus/taUpdatedAt 落在 13/14/15 位")
    void projectionAgainstRealDatabase() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        assertEquals("jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC", url);

        var ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tm = new DataSourceTransactionManager(ds);
        var fixture = new TransactionTemplate(tm);
        var ids = new Snowflake(23, 17);

        Optional<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' LIMIT 1", (r, n) -> r.getLong(1))
            .stream().findFirst();
        Assumptions.assumeTrue(instrument.isPresent(), "隔离库无可用 instrument，跳过（联调第 1 步必验项）");

        var service = new SeminarTaskService(jdbc, ids, mock(ResearchReferenceService.class), tm,
            new SeminarLocalMarketData(jdbc, 0), new SeminarFactorEvaluator(),
            mock(SeminarDispatchQueue.class), mock(SeminarTaBatchService.class));
        var account = new LoginUser();
        account.setUserId(7L);
        long task = ids.nextId();
        long subA = ids.nextId(), subB = ids.nextId();
        long snapshot = ids.nextId();
        Instant taUpdated = Instant.parse("2026-12-03T01:02:03Z");

        try (var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(account);
            fixture.executeWithoutResult(status -> {
                status.setRollbackOnly();
                jdbc.update("""
                    INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                        research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,
                        status,preparation_status,current_snapshot_id,frozen_input_hash)
                    VALUES (?,?,7,'PRIVATE','投影验证任务','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),
                        'DRAFT','PENDING',?,?)
                    """, task, TASK_CODE, snapshot, "a".repeat(64));
                jdbc.update("""
                    INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                        input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
                    VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),
                        UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,JSON_OBJECT(),JSON_ARRAY())
                    """, snapshot, task, "c".repeat(64), "d".repeat(64));
                insertSubject(jdbc, subA, task, "600000", "投影标的A", instrument.get(), snapshot, "TASC-A1", "QUEUED", taUpdated);
                insertSubject(jdbc, subB, task, "000001", "投影标的B", instrument.get(), snapshot, "TASC-B2", "RUNNING", taUpdated);

                var page = service.subjects(Long.toString(task), 1, 10);
                assertEquals(2L, page.getTotal());
                Subject a = page.getRows().stream().filter(s -> s.id().equals(Long.toString(subA))).findFirst()
                    .orElseThrow(() -> new AssertionError("未返回 subject A"));
                Subject b = page.getRows().stream().filter(s -> s.id().equals(Long.toString(subB))).findFirst()
                    .orElseThrow(() -> new AssertionError("未返回 subject B"));

                // 前 12 个字段：与入库值逐字段一致（顺序未漂移）
                assertEquals(Long.toString(subA), a.id());
                assertEquals("CN_STOCK", a.market());
                assertEquals("STOCK", a.assetClass());
                assertEquals("SSE", a.venue());
                assertEquals("600000", a.symbol());
                assertEquals(Long.toString(instrument.get()), a.instrumentId());
                assertEquals("投影标的A", a.displayName());
                assertEquals("RESOLVED", a.resolutionStatus());
                assertEquals("解析通过", a.resolutionReason());
                assertEquals("PASS", a.screeningStatus());
                assertEquals("初筛通过", a.screeningReason());
                assertEquals(Long.toString(snapshot), a.freezeSnapshotId());

                // 第 13/14/15 位：TA 三列
                assertEquals("TASC-A1", a.tasCode());
                assertEquals("QUEUED", a.taStatus());
                assertNotNull(a.taUpdatedAt());
                assertEquals(taUpdated.toEpochMilli(), a.taUpdatedAt().toEpochMilli());

                assertEquals("000001", b.symbol());
                assertEquals("投影标的B", b.displayName());
                assertEquals("TASC-B2", b.tasCode());
                assertEquals("RUNNING", b.taStatus());
            });
            assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_task WHERE pk_id=?", Integer.class, task).intValue(),
                "rollback-only 事务必须回滚，隔离库不留数据");
        }
    }

    private static void insertSubject(JdbcTemplate jdbc, long pk, long task, String symbol, String displayName,
                                      long instrument, long snapshot, String tasCode, String taStatus, Instant taUpdated) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,resolution_reason,screening_status,screening_reason,
                freeze_snapshot_id,frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at)
            VALUES (?,?,?,?,'STOCK','SSE',?,?,?,'RESOLVED','解析通过','PASS','初筛通过',?,?,?,'tradingagents','TEST',?,?)
            """, pk, task, "CN_STOCK:SSE:" + symbol, "CN_STOCK", symbol, instrument, displayName, snapshot,
            "b".repeat(64), tasCode, taStatus, LocalDateTime.ofInstant(taUpdated, ZoneOffset.UTC));
    }
}