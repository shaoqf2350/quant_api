package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import org.dromara.system.api.model.LoginUser;
import org.dromara.common.satoken.utils.LoginHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 待审收口（详设《TA回写状态自愈与回填口径》§4-1，阶段5 查漏补缺）：
 * 可审产物（BRIEF/REPORT）全部审完后任务 PENDING→FINISHED；有驳回 outcome=PARTIAL 并写 missing_reason。
 * 覆盖：APPROVE 全审完→FINISHED、REJECT 亦触发收口检查、仍有待审→不收口。
 */
class SeminarBriefReviewCloseoutTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Snowflake ids = new Snowflake(1L, 1L);

    private void reviewWith(String decision, long pendingCount) {
        LoginUser user = mock(LoginUser.class);
        when(user.getUserId()).thenReturn(1L);
        try (MockedStatic<LoginHelper> login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(user);
            when(jdbc.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(List.of(99L));
            when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
            when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(pendingCount);
            new SeminarBriefReviewService(jdbc, ids).review("123", new SeminarModels.ArtifactReview(decision, "reason"));
        }
    }

    @Test
    @DisplayName("全部可审产物（BRIEF/REPORT）通过后：任务 PENDING→FINISHED（CAS），outcome 区分 SUCCESS/PARTIAL")
    void approveAllClosesToFinished() throws Exception {
        reviewWith("APPROVE", 0L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).update(sql.capture(), any(Object[].class));
        List<String> all = sql.getAllValues();
        assertTrue(all.stream().anyMatch(s -> s.contains("SET status='FINISHED'")
                && s.contains("a.kind IN ('BRIEF','REPORT')") && s.contains("human_review_state='REJECTED'")
                && s.contains("missing_reason=")
                && s.contains("WHERE pk_id=? AND status='PENDING' AND del_flag=0")),
            "收口 SQL 必须是 PENDING→FINISHED 的 CAS，覆盖 BRIEF/REPORT 且 PARTIAL 写 missing_reason：" + all);
    }

    @Test
    @DisplayName("驳回同样触发收口检查（全审完即收口，避免最后一步是驳回时卡死）")
    void rejectAlsoTriggersCloseout() throws Exception {
        reviewWith("REJECT", 0L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getAllValues().stream().anyMatch(s -> s.contains("SET status='FINISHED'")),
            "驳回且无待审时必须收口（outcome=PARTIAL）：" + sql.getAllValues());
    }

    @Test
    @DisplayName("仍有待审产物时不收口（任务保持 PENDING）")
    void approveWithPendingKeepsTaskOpen() throws Exception {
        reviewWith("APPROVE", 1L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeast(1)).update(sql.capture(), any(Object[].class));
        List<String> all = sql.getAllValues();
        assertFalse(all.stream().anyMatch(s -> s.contains("SET status='FINISHED'")),
            "仍有待审不得收口：" + all);
    }
}
