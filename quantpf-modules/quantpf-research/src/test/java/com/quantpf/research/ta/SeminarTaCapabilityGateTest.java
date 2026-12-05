package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 能力门禁 + 外发授权的真实 SQL 验证（阶段 2 收尾 A3）。
 *
 * <p>解决的争议点：{@code external_research_allowed} 默认 0 且仓内无写入方，
 * 意味着这条门禁<b>从未被验证过</b>。本用例用测试造数（不依赖任何现存业务数据）把它跑通：</p>
 * <ol>
 *   <li>任务 {@code external_research_allowed=1} + 授权 {@code AUTHORIZED} 且有效期覆盖今天 → **允许派发**，落 1 行 outbox；</li>
 *   <li>同一任务把授权置 {@code EXPIRED} → **403 CAPABILITY_NOT_ENABLED**，不写 outbox、不调网关；</li>
 *   <li>任务 {@code external_research_allowed=0} + 授权有效 → 仍 **403**，不写 outbox、不调网关。</li>
 * </ol>
 *
 * <p>默认跳过：仅当设置 {@code QPF_RESEARCH_ACCEPTANCE_JDBC} 时执行；未执行时状态为「未验证」。
 * 全部写入在 rollback-only 事务内，跑完回滚。</p>
 */
class SeminarTaCapabilityGateTest {

    private static final String CAPABILITY = "CAPABILITY_NOT_ENABLED";

    private final TaWorkflowGateway gateway = mock(TaWorkflowGateway.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<TaWorkflowGateway> gateways = mock(ObjectProvider.class);

    @Test
    @DisplayName("真实库：能力位+授权有效→允许派发；授权过期/能力位关→403 且不写 outbox 不调网关")
    void capabilityGateAgainstRealDatabase() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        assertEquals("jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC", url);

        var ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tm = new DataSourceTransactionManager(ds);
        var fixture = new TransactionTemplate(tm);
        var ids = new Snowflake(21, 11);

        Optional<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1)).stream().findFirst();
        Assumptions.assumeTrue(instrument.isPresent(), "隔离库无 19 位 instrument，跳过（联调第 1 步必验项）");

        var properties = new TaWorkflowProperties();
        properties.getWorkflow().setUrl("https://dify.invalid/v1");
        properties.getWorkflow().setApiKey("test-only-not-a-secret");
        properties.getThrottle().setMaxNonTerminal(11);
        when(gateways.getIfAvailable()).thenReturn(gateway);
        when(gateway.target()).thenReturn(new TaWorkflowGateway.Target("TEST", "tradingagents", "dify-ta-workflow"));

        var throttle = new SeminarTaThrottle(jdbc, properties);
        var service = new SeminarTaBatchService(jdbc, ids, new TaWorkflowRequestBuilder(
            new com.quantpf.research.seminar.TaContentHashService()), properties, throttle, gateways);

        long allowedTask = ids.nextId();
        long expiredTask = ids.nextId();
        long deniedTask = ids.nextId();

        fixture.executeWithoutResult(status -> {
            status.setRollbackOnly();
            Assumptions.assumeTrue(throttle.nonTerminalCount() < 11, "隔离库非终态批次已满，跳过");

            // ① 能力位=1 + 授权有效 → 允许派发
            seed(jdbc, ids, allowedTask, instrument.get(), true, "AUTHORIZED", false);
            var created = service.createBatch(allowedTask, 7L);
            assertTrue(created.created(), "能力位与授权齐备时必须允许建批次");
            assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_seminar_ta_batch WHERE task_id=?",
                allowedTask), "应落 1 行 ta_batch");
            assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_integration_outbox WHERE task_id=?",
                allowedTask), "应落 1 行 outbox");

            // ② 同一任务授权置 EXPIRED → 403，且不写 outbox、不调网关
            seed(jdbc, ids, expiredTask, instrument.get(), true, "EXPIRED", false);
            assertCapabilityDenied(() -> service.createBatch(expiredTask, 7L));
            assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_seminar_ta_batch WHERE task_id=?",
                expiredTask), "授权过期不得建批次");
            assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_integration_outbox WHERE task_id=?",
                expiredTask), "授权过期不得写 outbox");

            // ③ 能力位=0 + 授权有效 → 403，且不写 outbox、不调网关
            seed(jdbc, ids, deniedTask, instrument.get(), false, "AUTHORIZED", false);
            assertCapabilityDenied(() -> service.createBatch(deniedTask, 7L));
            assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_seminar_ta_batch WHERE task_id=?",
                deniedTask), "能力位关闭不得建批次");
            assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_integration_outbox WHERE task_id=?",
                deniedTask), "能力位关闭不得写 outbox");

            // 全程不得触达网关（派发与发送分离，发送只由 worker 做）
            verify(gateway, never()).submit(any(), any());
        });

        assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_research_seminar_task WHERE pk_id IN (?,?,?)",
            allowedTask, expiredTask, deniedTask), "rollback-only 事务必须回滚");
    }

    private static void assertCapabilityDenied(org.junit.jupiter.api.function.Executable call) {
        ServiceException ex = assertThrows(ServiceException.class, call);
        assertEquals(403, ex.getCode(), "能力/授权不足必须是 403");
        assertTrue(ex.getMessage().startsWith(CAPABILITY), "错误信息必须以 CAPABILITY_NOT_ENABLED 开头，实际：" + ex.getMessage());
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** 造 1 个任务 + 1 个快照 + 1 个标的 + 1 条授权。 */
    private static void seed(JdbcTemplate jdbc, Snowflake ids, long task, long instrument, boolean allowed,
                             String grantStatus, boolean snapshotGrant) {
        long snapshot = ids.nextId();
        long subject = ids.nextId();
        long grant = ids.nextId();
        String code = String.format("%019d", task % 1_000_000_000_000_000L);
        String grantId = "grant-" + Long.toString(task);
        String authorization = snapshotGrant
            ? "{\"externalGrantId\":\"" + grantId + "\"}" : "{}";
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','门禁验证任务','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'PREPARING',
                'READY',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),?)
            """, task, code, snapshot, "a".repeat(64), allowed);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,
                input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT(),?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,?,
                JSON_ARRAY())
            """, snapshot, task, "c".repeat(64), "d".repeat(64), authorization);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'门禁标的','RESOLVED','PASS',?,?)
            """, subject, task, "CN_STOCK:SSE:600000", instrument, snapshot, "b".repeat(64));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_external_grant(pk_id,task_id,snapshot_id,market_code,asset_class,grant_id,
                recipient_environment,recipient_provider,recipient_principal,allowed_uses,status,expires_at,
                reviewed_by,reviewed_at,create_by)
            VALUES (?,?,?,'CN_STOCK','STOCK',?,'TEST','tradingagents','dify-ta-workflow','D0_D25',?,
                UTC_TIMESTAMP(3)+INTERVAL 1 DAY,7,UTC_TIMESTAMP(3),7)
            """, grant, task, snapshot, grantId, grantStatus);
    }
}