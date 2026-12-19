package com.quantpf.research.factor;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DailyFactorCalculatorTest {

    @Test
    void insufficientWindowReturnsNullNotZero() {
        List<DailyFactorCalculator.BarInput> bars = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 10; i++) {
            BigDecimal close = BigDecimal.valueOf(10 + i);
            bars.add(new DailyFactorCalculator.BarInput(start.plusDays(i), close.add(BigDecimal.ONE), close.subtract(BigDecimal.ONE), close));
        }
        List<DailyFactorCalculator.FactorOutput> out = DailyFactorCalculator.calculate(bars);
        assertEquals(10, out.size());
        // 第 4 天（索引 3）不足 5 天，MA5/MA10/MA20/MA60/MACD/KDJ 必须全为 null
        assertNull(out.get(3).ma5());
        assertNull(out.get(3).macdDif());
        assertNull(out.get(3).kdjK());
        // 第 5 天（索引 4）MA5 有值：(10+11+12+13+14)/5 = 12
        assertEquals(0, BigDecimal.valueOf(12).compareTo(out.get(4).ma5()));
        assertNull(out.get(4).ma10());
        // 第 10 天（索引 9）MA10 和 KDJ 有值，MA20/MA60/MACD 仍为 null
        assertNotNull(out.get(9).ma10());
        assertNotNull(out.get(9).kdjK());
        assertNull(out.get(9).ma20());
        assertNull(out.get(9).ma60());
        assertNull(out.get(9).macdDif());
    }

    @Test
    void sixtyDaysComputesAllFactors() {
        List<DailyFactorCalculator.BarInput> bars = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 60; i++) {
            BigDecimal close = BigDecimal.valueOf(100 + i);
            bars.add(new DailyFactorCalculator.BarInput(start.plusDays(i), close.add(BigDecimal.TWO), close.subtract(BigDecimal.TWO), close));
        }
        List<DailyFactorCalculator.FactorOutput> out = DailyFactorCalculator.calculate(bars);
        DailyFactorCalculator.FactorOutput last = out.get(59);
        assertNotNull(last.ma5());
        assertNotNull(last.ma10());
        assertNotNull(last.ma20());
        assertNotNull(last.ma60());
        assertNotNull(last.macdDif());
        assertNotNull(last.macdDea());
        assertNotNull(last.macdHist());
        assertNotNull(last.kdjK());
        assertNotNull(last.kdjD());
        assertNotNull(last.kdjJ());
    }
}
