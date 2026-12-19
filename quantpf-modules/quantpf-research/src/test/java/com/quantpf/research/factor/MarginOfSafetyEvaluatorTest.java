package com.quantpf.research.factor;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarginOfSafetyEvaluatorTest {

    private static List<BigDecimal> hist(int n, double start, double step) {
        List<BigDecimal> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            list.add(BigDecimal.valueOf(start + i * step));
        }
        return list;
    }

    @Test
    void coversPassRejectAndDeferScenarios() {
        var params = new MarginOfSafetyEvaluator.Params(
            BigDecimal.valueOf(30), BigDecimal.valueOf(3.0), 10, 3
        );
        // 行业 BANK 有 3 只：PE 分别为 5.0 / 8.0 / 12.0 → 行业中位数 = 8.0
        List<MarginOfSafetyEvaluator.CandidateInput> inputs = List.of(
            // 1. PASS: PE=5.0（历史 5..14，分位 10% < 30%），股息率 4.5% > 3%，且 5.0 < 行业中位数 8.0
            new MarginOfSafetyEvaluator.CandidateInput(1L, "600000", "浦发银行",
                BigDecimal.valueOf(5.0), BigDecimal.valueOf(4.5), hist(10, 5.0, 1.0), "SW_BANK", "银行"),
            // 2. REJECT(高于行业中位数): PE=8.0 >= 8.0
            new MarginOfSafetyEvaluator.CandidateInput(2L, "600036", "招商银行",
                BigDecimal.valueOf(8.0), BigDecimal.valueOf(4.0), hist(10, 8.0, 1.0), "SW_BANK", "银行"),
            // 3. REJECT(股息率不足): 股息率 2.0% <= 3%
            new MarginOfSafetyEvaluator.CandidateInput(3L, "000001", "平安银行",
                BigDecimal.valueOf(12.0), BigDecimal.valueOf(2.0), hist(10, 12.0, 1.0), "SW_BANK", "银行"),
            // 4. DEFER(历史样本不足): 仅 3 天 < 10 天
            new MarginOfSafetyEvaluator.CandidateInput(4L, "601398", "工商银行",
                BigDecimal.valueOf(5.0), BigDecimal.valueOf(5.0), hist(3, 5.0, 1.0), "SW_BANK", "银行"),
            // 5. DEFER(同行业样本不足): 行业 SW_TECH 仅 1 只 < 3 只
            new MarginOfSafetyEvaluator.CandidateInput(5L, "300750", "宁德时代",
                BigDecimal.valueOf(10.0), BigDecimal.valueOf(4.0), hist(10, 10.0, 1.0), "SW_TECH", "科技"),
            // 6. REJECT(亏损股): PE=-5
            new MarginOfSafetyEvaluator.CandidateInput(6L, "688001", "亏损股",
                BigDecimal.valueOf(-5.0), BigDecimal.valueOf(4.0), hist(10, 10.0, 1.0), "SW_BANK", "银行")
        );

        List<MarginOfSafetyEvaluator.CandidateResult> res = MarginOfSafetyEvaluator.evaluate(inputs, params);
        assertEquals("PASS", res.get(0).resultType());
        assertEquals("REJECT", res.get(1).resultType());
        assertEquals("REJECT", res.get(2).resultType());
        assertEquals("DEFER", res.get(3).resultType());
        assertTrue(res.get(3).reason().contains("PE历史样本不足"));
        assertEquals("DEFER", res.get(4).resultType());
        assertTrue(res.get(4).reason().contains("同行业有效样本不足"));
        assertEquals("REJECT", res.get(5).resultType());
    }
}
