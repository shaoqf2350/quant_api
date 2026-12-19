package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TA 回写状态自愈（详设《TA回写状态自愈与回填口径》§5.1）单元测试。
 *
 * <p>覆盖：AC1 缺快照补录后自愈研讨中、AC2 未全覆盖不收口、AC3 全覆盖收口待审、
 * AC4 作废标的排除、AC5 终态不回退（由 CAS WHERE 条件保证，断言 SQL 前置条件）。</p>
 */
class TaSeminarStateHealTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Snowflake ids = new Snowflake(1L, 1L);

    /** 保持生产方法 private，通过反射测试。 */
    private void promote(long batchId, long taskId) throws Exception {
        TaSeminarIngestion ingestion = new TaSeminarIngestion(jdbc, new TaWorkflowProperties(), ids);
        Method m = TaSeminarIngestion.class.getDeclaredMethod("promoteTaskState", long.class, long.class);
        m.setAccessible(true);
        m.invoke(ingestion, batchId, taskId);
    }

    /** 按 SQL 分流的查询桩：current_snapshot_id / MAX(snapshot_no) / 未满足计数（两参）。 */
    private void stubQueries(Long snapshotIdResult, Long snapshotNo, Long unsatisfied) {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.startsWith("SELECT current_snapshot_id")) {
                return snapshotIdResult;
            }
            if (sql.contains("MAX(snapshot_no)")) {
                return snapshotNo;
            }
            return unsatisfied;
        });
    }

    @Test
    @DisplayName("AC5 前置条件：自愈仅作用于 PREPARING，收口仅作用于 DISCUSSING（终态不回退）")
    void casPreconditionsArePinned() throws Exception {
        // 有快照(1L) + 全覆盖(0L) → 自愈 + 收口
        stubQueries(1L, null, 0L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        promote(1L, 2L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(2)).update(sql.capture(), any(Object[].class));
        List<String> all = sql.getAllValues();
        assertTrue(all.stream().anyMatch(s -> s.contains("status='DISCUSSING'") && s.contains("WHERE pk_id=? AND status='PREPARING'")
                && s.contains("preparation_started_at=COALESCE")),
            "自愈 SQL 必须是 PREPARING→DISCUSSING 的 CAS 且补 preparation_started_at（ck_rst_prepare_times）：" + all);
        assertTrue(all.stream().anyMatch(s -> s.contains("SET status='PENDING'") && s.contains("status='DISCUSSING' AND del_flag=0")),
            "收口 SQL 必须是 DISCUSSING→PENDING 的 CAS：" + all);
    }

    @Test
    @DisplayName("AC1 缺快照：先补直回调快照再自愈（INSERT snapshot + 挂引用 + 自愈）")
    void missingSnapshotIsBackfilledBeforeHeal() throws Exception {
        // 缺快照(null) → snapshotNo(1L) → [INSERT+挂引用] → 自愈 → 未满足(1L) 不收口
        stubQueries(null, 1L, 1L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        promote(1L, 2L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(3)).update(sql.capture(), any(Object[].class));
        List<String> all = sql.getAllValues();
        assertTrue(all.stream().anyMatch(s -> s.contains("INSERT INTO quantpf_research_seminar_snapshot")
                && s.contains("ta-direct-callback-snapshot") && s.contains("frozen_input_hash IS NOT NULL")),
            "必须以冻结输入补录直回调快照：" + all);
        assertTrue(all.stream().anyMatch(s -> s.contains("SET current_snapshot_id=?") && s.contains("current_snapshot_id IS NULL")),
            "快照引用必须幂等挂接：" + all);
    }

    @Test
    @DisplayName("AC3 全覆盖（未满足计数=0）→ 收口待审")
    void coveredSubjectsPromoteToPending() throws Exception {
        stubQueries(1L, null, 0L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        promote(1L, 2L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("SET status='PENDING'")),
            "全覆盖必须收口 PENDING：" + sql.getAllValues());
    }

    @Test
    @DisplayName("AC2/AC4 未全覆盖不收口；判定 SQL 排除作废标的且仅计需回写标的")
    void uncoveredOrVoidedSubjectsAreHandled() throws Exception {
        stubQueries(1L, null, 2L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        promote(1L, 2L);

        ArgumentCaptor<String> updateSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).update(updateSql.capture(), any(Object[].class));
        assertTrue(updateSql.getAllValues().stream().noneMatch(s -> s.contains("SET status='PENDING'")),
            "未全覆盖不得收口：" + updateSql.getAllValues());

        ArgumentCaptor<String> querySql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).queryForObject(querySql.capture(), eq(Long.class), any(Object[].class));
        assertTrue(querySql.getAllValues().stream().anyMatch(s ->
                s.contains("s.tas_code IS NOT NULL") && s.contains("s.ta_status NOT IN ('FAILED','TIMED_OUT')")),
            "判定必须仅计需回写且排除作废标的：" + querySql.getAllValues());
    }

    @Test
    @DisplayName("AC5 已有快照任务不重复补录快照")
    void existingSnapshotIsNotDuplicated() throws Exception {
        stubQueries(7L, null, 1L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        promote(1L, 2L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(0)).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getAllValues().stream().noneMatch(s -> s.contains("INSERT INTO quantpf_research_seminar_snapshot")),
            "已有快照不得重复补录");
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }
}
