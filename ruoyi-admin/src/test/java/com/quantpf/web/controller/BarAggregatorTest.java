package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.AggregatedBars;
import com.quantpf.marketdata.collect.BarAggregator;
import com.quantpf.marketdata.collect.EastmoneyKlineAdapter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 日线 → 周/月线聚合器单测（P6/P8）：OHLC 首开末收、高低极值、量额累加、
 * 持仓量取期末、换手率全有才平均、缺失不补 0、跨月周、派生标识。
 */
class BarAggregatorTest {

    private final BarAggregator aggregator = new BarAggregator();

    /** 缺失用 NaN 表示，避免包装类型装箱歧义。 */
    private EastmoneyKlineAdapter.CanonicalBar b(String d, double o, double h, double l, double c,
                                                 double vol, double amt, double tr) {
        return new EastmoneyKlineAdapter.CanonicalBar(LocalDate.parse(d),
            bd(o), bd(c), bd(h), bd(l), bd(vol), bd(amt), bd(tr));
    }

    private static BigDecimal bd(double v) {
        return Double.isNaN(v) ? null : BigDecimal.valueOf(v);
    }

    @Test
    @DisplayName("周线：同周 3 天合并为 1 根，开=首日开、收=末日收、高/低取极值、量额累加、换手率平均")
    void aggregatesOneWeek() {
        // 2026-12-07 是周一
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-07", 10, 11, 9, 10.5, 100, 1000, 1.0),
            b("2026-12-08", 10.5, 12, 10.2, 11.8, 200, 2000, 2.0),
            b("2026-12-09", 11.8, 11.9, 10.0, 10.3, 300, 3000, 3.0));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.WEEK);

        assertEquals(1, agg.bars().size());
        EastmoneyKlineAdapter.CanonicalBar w = agg.bars().get(0);
        assertEquals(LocalDate.parse("2026-12-09"), w.tradeDate(), "barTime 取组内最后交易日");
        assertEquals(0, BigDecimal.valueOf(10).compareTo(w.open()), "开=首日开");
        assertEquals(0, BigDecimal.valueOf(10.3).compareTo(w.close()), "收=末日收");
        assertEquals(0, BigDecimal.valueOf(12).compareTo(w.high()), "高=极值");
        assertEquals(0, BigDecimal.valueOf(9).compareTo(w.low()), "低=极值");
        assertEquals(0, BigDecimal.valueOf(600).compareTo(w.volume()), "量=累加");
        assertEquals(0, BigDecimal.valueOf(6000).compareTo(w.amount()), "额=累加");
        assertEquals(0, BigDecimal.valueOf(2.0).compareTo(w.turnoverRate()), "换手率=算术平均");
        assertEquals(AggregatedBars.METHOD, agg.method());
        assertEquals("WEEK", agg.timeframe());
        assertEquals("DAY", agg.sourceTimeframe());
        assertEquals(3, agg.inputBarCount());
    }

    @Test
    @DisplayName("跨周分组：两个 ISO 周产出 2 根")
    void aggregatesTwoWeeks() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-03", 10, 10.5, 9.8, 10.2, 100, 1000, Double.NaN),
            b("2026-12-04", 10.2, 10.8, 10.1, 10.6, 110, 1100, Double.NaN),
            b("2026-12-07", 10.6, 11.0, 10.5, 10.9, 120, 1200, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.WEEK);
        assertEquals(2, agg.bars().size());
        assertEquals(LocalDate.parse("2026-12-04"), agg.bars().get(0).tradeDate());
        assertEquals(LocalDate.parse("2026-12-07"), agg.bars().get(1).tradeDate());
    }

    @Test
    @DisplayName("月线：跨月分组，2026-11 与 2026-12 各 1 根")
    void aggregatesMonths() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-11-27", 100, 110, 95, 105, 1000, 10000, Double.NaN),
            b("2026-11-30", 105, 112, 104, 111, 1100, 11000, Double.NaN),
            b("2026-12-01", 111, 115, 108, 109, 1200, 12000, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.MONTH);
        assertEquals(2, agg.bars().size());
        EastmoneyKlineAdapter.CanonicalBar nov = agg.bars().get(0);
        assertEquals(LocalDate.parse("2026-11-30"), nov.tradeDate());
        assertEquals(0, BigDecimal.valueOf(100).compareTo(nov.open()));
        assertEquals(0, BigDecimal.valueOf(111).compareTo(nov.close()));
        assertEquals(0, BigDecimal.valueOf(2100).compareTo(nov.volume()));
    }

    @Test
    @DisplayName("期货持仓量：取组内最后一个交易日的值（不是累加）")
    void takesPeriodEndOpenInterest() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-07", 10, 11, 9, 10.5, 100, 1000, Double.NaN),
            b("2026-12-08", 10.5, 12, 10, 11.8, 200, 2000, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily,
            List.of(BigDecimal.valueOf(5000), BigDecimal.valueOf(5300)), BarAggregator.Period.WEEK);
        assertEquals(1, agg.openInterestEnd().size());
        assertEquals(0, BigDecimal.valueOf(5300).compareTo(agg.openInterestEnd().get(0)));
    }

    @Test
    @DisplayName("换手率部分缺失：不做部分平均，输出 null")
    void partialTurnoverRateBecomesNull() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-07", 10, 11, 9, 10.5, 100, 1000, 1.0),
            b("2026-12-08", 10.5, 12, 10, 11.8, 200, 2000, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.WEEK);
        assertNull(agg.bars().get(0).turnoverRate());
    }

    @Test
    @DisplayName("缺失成交额：输出 null，不用 0 代替；成交量仍累加")
    void missingAmountBecomesNull() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-07", 10, 11, 9, 10.5, 100, Double.NaN, Double.NaN),
            b("2026-12-08", 10.5, 12, 10, 11.8, 200, Double.NaN, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.WEEK);
        assertNull(agg.bars().get(0).amount());
        assertEquals(0, BigDecimal.valueOf(300).compareTo(agg.bars().get(0).volume()));
    }

    @Test
    @DisplayName("空输入：返回空结果而非异常")
    void emptyInput() {
        AggregatedBars agg = aggregator.aggregate(List.of(), List.of(), BarAggregator.Period.WEEK);
        assertTrue(agg.bars().isEmpty());
        assertEquals(0, agg.inputBarCount());
    }

    @Test
    @DisplayName("相邻周不串组：周五与下周一必须分属不同周")
    void fridayAndNextMondaySplit() {
        List<EastmoneyKlineAdapter.CanonicalBar> daily = List.of(
            b("2026-12-11", 10, 11, 9, 10.5, 100, 1000, Double.NaN),
            b("2026-12-14", 10.5, 12, 10, 11.8, 200, 2000, Double.NaN));
        AggregatedBars agg = aggregator.aggregate(daily, List.of(), BarAggregator.Period.WEEK);
        assertEquals(2, agg.bars().size());
    }
}
