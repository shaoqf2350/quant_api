package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.KlineResumePlanner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3 断点续跑窗口计算单测（纯函数，不连库、不联网）。
 *
 * <p>核心场景来自用户要求：「模拟前 100 天成功、后 50 天失败，续跑只请求后 50 天」。
 * 其余用例覆盖 coverage 缺失/为空、已覆盖完、结束日超今天、symbol 推导等边界。</p>
 */
@DisplayName("P3 断点续跑窗口")
class KlineResumePlannerTest {

    private static final LocalDate TODAY = LocalDate.of(2024, 6, 30);

    @Test
    @DisplayName("★ 前 100 天成功、后 50 天失败 → 续跑只请求后 50 天")
    void resumeOnlyTailAfterPartialFailure() {
        // 请求窗口 2024-01-01 ~ 2024-05-29（含）共 150 天
        // 前 100 天成功：2024-01-01 ~ 2024-04-09
        String reqBeg = "20240101";
        String reqEnd = "20240529";
        String successScope = "inserted=100;skipped=0;invalid=0;coverage=2024-01-01..2024-04-09";

        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(successScope, reqBeg, reqEnd, TODAY);

        assertTrue(plan.needResume(), "还有未完成区间，应需要续跑");
        assertEquals("20240410", plan.begDate(), "应从已成功最后一天（04-09）的次日开始");
        assertEquals("20240529", plan.endDate(), "结束日应保持原窗口结束日");
        // 校验「只请求后 50 天」
        LocalDate beg = LocalDate.parse("2024-04-10");
        LocalDate end = LocalDate.parse("2024-05-29");
        long days = java.time.temporal.ChronoUnit.DAYS.between(beg, end) + 1;
        assertEquals(50L, days, "续跑窗口应正好是后 50 天");
        assertTrue(plan.reason().contains("2024-04-09"), "原因里应写明锚点日期，便于排障");
    }

    @Test
    @DisplayName("coverage 已覆盖到结束日 → 无需续跑")
    void alreadyCovered() {
        String successScope = "inserted=150;coverage=2024-01-01..2024-05-29";
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(successScope, "20240101", "20240529", TODAY);
        assertFalse(plan.needResume(), "已覆盖完不应再续跑");
        assertNull(plan.begDate());
        assertTrue(plan.reason().contains("无需续跑"));
    }

    @Test
    @DisplayName("coverage 超过结束日 → 同样无需续跑")
    void coveredBeyondEnd() {
        String successScope = "coverage=2024-01-01..2024-06-20";
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(successScope, "20240101", "20240529", TODAY);
        assertFalse(plan.needResume());
    }

    @Test
    @DisplayName("coverage=EMPTY（窗口内无有效行）→ 从原始起始日重跑")
    void coverageEmpty() {
        String successScope = "inserted=0;skipped=0;invalid=0;coverage=EMPTY";
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(successScope, "20240101", "20240529", TODAY);
        assertTrue(plan.needResume());
        assertEquals("20240101", plan.begDate(), "没有锚点只能从头再来");
        assertEquals("20240529", plan.endDate());
    }

    @Test
    @DisplayName("success_scope 为 null（历史任务失败未记录）→ 从原始起始日重跑")
    void nullScope() {
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(null, "20240101", "20240529", TODAY);
        assertTrue(plan.needResume());
        assertEquals("20240101", plan.begDate());
    }

    @Test
    @DisplayName("结束日超过今天 → 截断到今天，不采集未来窗口")
    void endCappedByToday() {
        // 请求到 2024-12-31，但今天是 2024-06-30
        String successScope = "coverage=2024-06-01..2024-06-10";
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(successScope, "20240601", "20241231", TODAY);
        assertTrue(plan.needResume());
        assertEquals("20240611", plan.begDate());
        assertEquals("20240630", plan.endDate(), "结束日应被截断到今天");
    }

    @Test
    @DisplayName("原始请求日期非法 → 不续跑并说明原因")
    void invalidRequestDates() {
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute("coverage=2024-01-01..2024-02-01",
            "abc", "20240529", TODAY);
        assertFalse(plan.needResume());
        assertTrue(plan.reason().contains("缺失或非法"));
    }

    @Test
    @DisplayName("coverage 右端支持 yyyyMMdd 写法")
    void coverageCompactFormat() {
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(
            "coverage=20240101..20240409", "20240101", "20240529", TODAY);
        assertTrue(plan.needResume());
        assertEquals("20240410", plan.begDate());
    }

    @Test
    @DisplayName("success_scope 里 coverage 字段顺序无关（前面还有别的字段）")
    void coverageAnyPosition() {
        String scope = "unit=A股股(不换算);coverage=2024-01-01..2024-03-01;vendorSymbol=sz000001";
        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(scope, "20240101", "20240529", TODAY);
        assertTrue(plan.needResume());
        assertEquals("20240302", plan.begDate());
    }

    // -------------------------------------------------- symbol / secid 推导

    @Test
    @DisplayName("symbol 推导：SZSE→sz、SSE→sh、期货原样")
    void deriveSymbol() {
        assertEquals("sz000001", KlineResumePlanner.deriveSymbol("000001", "SZSE"));
        assertEquals("sh600000", KlineResumePlanner.deriveSymbol("600000", "SSE"));
        assertEquals("sh000300", KlineResumePlanner.deriveSymbol("000300", "SSE"));
        assertEquals("RB0", KlineResumePlanner.deriveSymbol("RB0", "SHFE"));
        assertEquals("RB0", KlineResumePlanner.deriveSymbol("RB0", null));
        assertNull(KlineResumePlanner.deriveSymbol(null, "SSE"));
    }

    @Test
    @DisplayName("secid 推导：沪市 1.x、深市 0.x、期货推导不出返回 null")
    void deriveSecid() {
        assertEquals("1.600000", KlineResumePlanner.deriveSecid("600000", "SSE"));
        assertEquals("0.000001", KlineResumePlanner.deriveSecid("000001", "SZSE"));
        assertNull(KlineResumePlanner.deriveSecid("RB0", "SHFE"), "期货推导不出 secid，必须显式传");
    }
}
