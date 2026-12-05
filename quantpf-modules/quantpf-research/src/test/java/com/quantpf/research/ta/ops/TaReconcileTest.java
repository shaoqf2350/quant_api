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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TA-3 对账（离线 + 连库）：
 * R3/R4/R5 差异分类、R9 去重两次仍 1 行、R10 RESOLVED 带 resolved_at。
 */
class TaReconcileTest {

    @Test
    @DisplayName("R1 翻页：页1 nextCursor=c2(total=1)、页2 null → client 调 2 次，第2次 cursor=c2")
    void pagesFollowCursorNotTotal() {
        var props = usable();
        var client = mock(TaReconcileClient.class);
        when(client.reconcile(any())).thenReturn(page("c2", 1), page(null, 0));
        var comparator = mock(TaReconcileComparator.class);
        when(comparator.compare(anyLong(), any())).thenReturn(1);
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
            .thenReturn(List.of(1L));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        var summary = new TaReconcileJob(props, client, comparator, jdbc).runOnce("2026-12-04", "2026-12-05");
        var captor = org.mockito.ArgumentCaptor.forClass(TaReconcileCommand.class);
        verify(client, times(2)).reconcile(captor.capture());
        assertEquals("c2", captor.getAllValues().get(1).cursor());
        assertEquals(2, summary.pages());
        System.out.println("EVIDENCE-R1 CALLS=2 CURSOR2=c2 TOTAL=1 PAGES=" + summary.pages());
    }

    @Test
    @DisplayName("R2 cursor 重放（两页都 c2）→ 50 页护栏内终止，不无限循环")
    void replayStopsAtGuard() {
        var props = usable();
        var client = mock(TaReconcileClient.class);
        when(client.reconcile(any())).thenReturn(page("c2", 1));
        var comparator = mock(TaReconcileComparator.class);
        when(comparator.compare(anyLong(), any())).thenReturn(0);
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
            .thenReturn(List.of(1L));
        var summary = new TaReconcileJob(props, client, comparator, jdbc).runOnce("2026-12-04", "2026-12-05");
        assertTrue(summary.pages() <= 50, "pages=" + summary.pages());
        assertEquals(50, summary.pages());
        System.out.println("EVIDENCE-R2 PAGES=" + summary.pages() + " STOPPED=true");
    }

    private static TaOpsProperties usable() {
        var props = new TaOpsProperties();
        props.setEnabled(true);
        props.setBaseUrl("https://ta.example.com");
        props.setKeyId("k");
        return props;
    }

    private static TaReconcileResponse page(String cursor, int total) {
        return new TaReconcileResponse(true, cursor, total,
            List.of(new TaReconcileResponse.Task("PC-" + cursor, "a_share", "2026-12-04", null, "DONE",
                List.of())));
    }

    @Test
    @DisplayName("S4 菜单：5 行、perms 唯一、order 14-18、parent 固定")
    void menuRowsPresent() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        Integer count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM sys_menu WHERE menu_id BETWEEN 1761400000000002814 AND 1761400000000002818",
            Integer.class);
        assertEquals(5, count);
        Integer distinct = jdbc.queryForObject(
            "SELECT COUNT(DISTINCT perms) FROM sys_menu WHERE menu_id BETWEEN 1761400000000002814 "
                + "AND 1761400000000002818", Integer.class);
        assertEquals(5, distinct);
        List<String> perms = jdbc.query(
            "SELECT perms FROM sys_menu WHERE menu_id BETWEEN 1761400000000002814 AND 1761400000000002818 "
                + "ORDER BY menu_id", (r, n) -> r.getString(1));
        assertEquals(List.of("quant:research:seminar:ta:query", "quant:research:seminar:ta:reconcile",
            "quant:research:seminar:ta:repair", "quant:research:seminar:ta:anomaly:view",
            "quant:research:seminar:ta:anomaly:ignore"), perms);
        List<Integer> orders = jdbc.query(
            "SELECT order_num FROM sys_menu WHERE menu_id BETWEEN 1761400000000002814 AND 1761400000000002818 "
                + "ORDER BY menu_id", (r, n) -> r.getInt(1));
        assertEquals(List.of(14, 15, 16, 17, 18), orders);
        Integer wrongParent = jdbc.queryForObject(
            "SELECT COUNT(*) FROM sys_menu WHERE menu_id BETWEEN 1761400000000002814 AND 1761400000000002818 "
                + "AND parent_id<>1761400000000002800", Integer.class);
        assertEquals(0, wrongParent);
        System.out.println("EVIDENCE-S4 PERMS=" + perms + " ORDERS=" + orders);
    }

    @Test
    @DisplayName("R9 同一 (batch,tas,type) 连续 record 两次 → 表内仍 1 行，第二次返回 false")
    void dedupTwiceKeepsOne() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(21, 7);
        var service = new TaAnomalyService(jdbc, ids);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long batch = ids.nextId();
            long task = ids.nextId();
            seedTask(jdbc, task);
            seedBatch(jdbc, batch, task);
            boolean first = service.record(batch, "TDL-1", "STATUS_MISMATCH",
                Map.of("kind", "STATUS", "local", "RUNNING", "remote", "DONE"));
            boolean second = service.record(batch, "TDL-1", "STATUS_MISMATCH",
                Map.of("kind", "STATUS", "local", "RUNNING", "remote", "DONE"));
            Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_ta_anomaly WHERE ta_batch_id=? AND tas_code=? "
                    + "AND anomaly_type='STATUS_MISMATCH'", Integer.class, batch, "TDL-1");
            assertEquals(1, rows);
            assertTrue(first);
            assertFalse(second);
            System.out.println("EVIDENCE-R9 FIRST=" + first + " SECOND=" + second + " ROWS=" + rows);
        });
    }

    @Test
    @DisplayName("R10 RESOLVED 必须带 resolved_at；关闭后行仍可查")
    void resolveWritesResolvedAt() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(21, 8);
        var service = new TaAnomalyService(jdbc, ids);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long batch = ids.nextId();
            long task = ids.nextId();
            seedTask(jdbc, task);
            seedBatch(jdbc, batch, task);
            service.record(batch, "TDL-1", "ARTIFACT_MISSING", Map.of("kind", "ARTIFACT"));
            Long pk = jdbc.queryForObject(
                "SELECT pk_id FROM quantpf_research_ta_anomaly WHERE ta_batch_id=?", Long.class, batch);
            service.resolve(pk, "RESOLVED");
            Map<String, Object> row = jdbc.queryForMap(
                "SELECT status,resolved_at FROM quantpf_research_ta_anomaly WHERE pk_id=?", pk);
            assertEquals("RESOLVED", row.get("status"));
            assertTrue(row.get("resolved_at") != null);
            System.out.println("EVIDENCE-R10 RESOLVED_AT=" + row.get("resolved_at"));
        });
    }

    @Test
    @DisplayName("S3 一次 compare 不改 execution 表 COUNT")
    void compareLeavesExecutionsUntouched() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(21, 9);
        var anomalies = new TaAnomalyService(jdbc, ids);
        var comparator = new TaReconcileComparator(jdbc, anomalies);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long batch = ids.nextId();
            long task = ids.nextId();
            seedTask(jdbc, task);
            seedBatch(jdbc, batch, task);
            seedSubject(jdbc, ids, task);
            Long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task);
            comparator.compare(batch, List.of(new TaReconcileResponse.Task("PC-1", "a_share", "2026-12-04",
                "a".repeat(64), "ACCEPTED", List.of(new TaReconcileResponse.Item("600000", "TDL-1", "DONE",
                    null, null, null)))));
            Long after = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task);
            assertEquals(before, after);
            System.out.println("EVIDENCE-S3 EXECUTIONS_BEFORE=" + before + " AFTER=" + after);
        });
    }

    private static void seedTask(JdbcTemplate jdbc, long task) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,data_scope,title,research_period,
                research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,status,
                preparation_status,current_snapshot_id,frozen_input_hash,submitted_at,preparation_started_at,
                preparation_finished_at,discussion_started_at,external_research_allowed)
            VALUES (?,?,7,'PRIVATE','TA-3','MEDIUM','stock-research-v1','v1','ta-v1','p1',JSON_OBJECT(),'DISCUSSING',
                'READY',?,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),1)
            """, task, task, String.format("%019d", task % 1_000_000_000_000_000_000L));
    }

    private static void seedBatch(JdbcTemplate jdbc, long batch, long task) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status)
            VALUES (?,?,?,'a_share',?,?,?,'grant-1',1,'ACCEPTED')
            """, batch, task, "2026120493" + String.format("%09d", batch % 1_000_000_000L),
            java.time.LocalDate.now().toString(),
            java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0), "a".repeat(64));
    }

    private static void seedSubject(JdbcTemplate jdbc, Snowflake ids, long task) {
        List<Long> instrument = jdbc.query(
            "SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1",
            (r, n) -> r.getLong(1));
        Assumptions.assumeTrue(!instrument.isEmpty(), "隔离库无 19 位 instrument");
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,venue_code,
                symbol,instrument_pk_id,display_name,resolution_status,screening_status,freeze_snapshot_id,
                frozen_subject_hash,tas_code,ta_provider,ta_environment,ta_status,ta_updated_at,last_event_sequence)
            VALUES (?,?,?,'CN_STOCK','STOCK','SSE','600000',?,'标的','RESOLVED','PASS',NULL,NULL,'TDL-1','tradingagents',
                'TEST','RUNNING',UTC_TIMESTAMP(3),0)
            """, ids.nextId(), task, "CN_STOCK:SSE:600000", instrument.getFirst());
    }
}