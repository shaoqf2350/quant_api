package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.ExchangeDailyAdapter;
import com.quantpf.marketdata.collect.ExchangeDailyAdapter.ContractQuote;
import com.quantpf.marketdata.collect.WeightedIndexCalculator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加权合成算法单测：持仓量加权公式、排除规则、量额加总、校验容差。
 *
 * <p>手算基准用例（便于人工复核）：三个合约持仓 100/200/300（合计 600），
 * 收盘 10/20/30 → 加权收盘 = (10×100+20×200+30×300)/600 = (1000+4000+9000)/600 = 14000/600 ≈ 23.33333333。</p>
 */
class WeightedIndexCalculatorTest {

    private final WeightedIndexCalculator calc = new WeightedIndexCalculator();

    private ContractQuote q(String contract, double open, double high, double low, double close,
                            double oi, double vol, Double turn) {
        return new ContractQuote("RB", contract, ExchangeDailyAdapter.Venue.SHFE,
            bd(open), bd(high), bd(low), bd(close), bd(close), bd(vol), bd(oi),
            turn == null ? null : BigDecimal.valueOf(turn));
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }

    @Test
    @DisplayName("持仓量加权：手算基准 14000/600 ≈ 23.33333333")
    void weightsByOpenInterest() {
        List<ContractQuote> quotes = List.of(
            q("RB2701", 10, 11, 9, 10, 100, 1000, 100.0),
            q("RB2705", 20, 21, 19, 20, 200, 2000, 200.0),
            q("RB2710", 30, 31, 29, 30, 300, 3000, 300.0));
        WeightedIndexCalculator.WeightedQuote w = calc.compute("RB", quotes);
        assertNotNull(w);
        assertEquals(0, new BigDecimal("23.33333333").compareTo(w.close()), "加权收盘");
        assertEquals(0, new BigDecimal("23.33333333").compareTo(w.open()));
        assertEquals(0, new BigDecimal("24.33333333").compareTo(w.high()), "(11×100+21×200+31×300)/600=14600/600=24.3333");
        assertEquals(0, new BigDecimal("22.33333333").compareTo(w.low()), "(9×100+19×200+29×300)/600=13400/600=22.3333");
        assertEquals(0, new BigDecimal("600").compareTo(w.openInterest()), "持仓量线性加总");
        assertEquals(0, new BigDecimal("6000").compareTo(w.volume()), "成交量线性加总");
        assertEquals(0, new BigDecimal("600").compareTo(w.turnover()), "成交额线性加总");
        assertEquals(3, w.usedCount());
        assertEquals(0, w.excludedCount());
        assertEquals("RB2701", w.minContract());
        assertEquals("RB2710", w.maxContract());
    }

    @Test
    @DisplayName("持仓量为 0 的合约被排除并计数（但成交量仍不加它）")
    void excludesZeroOpenInterest() {
        List<ContractQuote> quotes = List.of(
            q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0),
            q("RB2702", 99, 99, 99, 99, 0, 5000, 50.0));
        WeightedIndexCalculator.WeightedQuote w = calc.compute("RB", quotes);
        assertNotNull(w);
        assertEquals(1, w.usedCount());
        assertEquals(1, w.excludedCount());
        assertEquals(0, new BigDecimal("10").compareTo(w.close()), "只剩 RB2701 参与");
        assertEquals(0, new BigDecimal("1000").compareTo(w.volume()), "被排除合约的量不得计入");
    }

    @Test
    @DisplayName("价格缺失的合约被排除（不用昨收或0代替）")
    void excludesMissingPrice() {
        ContractQuote bad = new ContractQuote("RB", "RB2702", ExchangeDailyAdapter.Venue.SHFE,
            null, bd(11), bd(9), bd(10), bd(10), bd(100), bd(100), bd(10));
        WeightedIndexCalculator.WeightedQuote w = calc.compute("RB", List.of(
            q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0), bad));
        assertNotNull(w);
        assertEquals(1, w.usedCount());
        assertEquals(1, w.excludedCount());
    }

    @Test
    @DisplayName("空输入或无有效合约：返回 null，不返回 0 冒充")
    void returnsNullWhenNoValidContract() {
        assertNull(calc.compute("RB", List.of()));
        assertNull(calc.compute("RB", null));
        assertNull(calc.compute("RB", List.of(q("RB2701", 10, 11, 9, 10, 0, 100, 1.0))));
    }

    @Test
    @DisplayName("单合约：加权价即该合约价")
    void singleContract() {
        WeightedIndexCalculator.WeightedQuote w = calc.compute("RB",
            List.of(q("RB2701", 100, 110, 90, 105, 500, 1000, 10.0)));
        assertNotNull(w);
        assertEquals(0, new BigDecimal("105").compareTo(w.close()));
    }

    @Test
    @DisplayName("校验：一致时 consistent=true，误差 0")
    void verifyConsistent() {
        WeightedIndexCalculator.WeightedQuote a = calc.compute("RB",
            List.of(q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0)));
        WeightedIndexCalculator.VerifyResult r = calc.verify(a, a, null);
        assertTrue(r.consistent());
        assertEquals(0, BigDecimal.ZERO.compareTo(r.maxRelativeError()));
    }

    @Test
    @DisplayName("校验：误差超容差判不一致，并指出最大误差字段")
    void verifyInconsistentBeyondTolerance() {
        WeightedIndexCalculator.WeightedQuote base = calc.compute("RB",
            List.of(q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0)));
        // 收盘偏 1%（10 → 10.1），超过默认 1e-4 容差
        WeightedIndexCalculator.WeightedQuote drift = new WeightedIndexCalculator.WeightedQuote(
            "RB", base.open(), base.high(), base.low(), new BigDecimal("10.10000000"),
            base.volume(), base.openInterest(), base.turnover(), 1, 0, "RB2701", "RB2701");
        WeightedIndexCalculator.VerifyResult r = calc.verify(base, drift, null);
        assertFalse(r.consistent());
        assertTrue(r.detail().contains("close"), r.detail());
    }

    @Test
    @DisplayName("校验：容差内视为一致（万分之一）")
    void verifyWithinTolerance() {
        WeightedIndexCalculator.WeightedQuote base = calc.compute("RB",
            List.of(q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0)));
        WeightedIndexCalculator.WeightedQuote tiny = new WeightedIndexCalculator.WeightedQuote(
            "RB", base.open(), base.high(), base.low(), new BigDecimal("10.00005000"),
            base.volume(), base.openInterest(), base.turnover(), 1, 0, "RB2701", "RB2701");
        WeightedIndexCalculator.VerifyResult r = calc.verify(base, tiny, new BigDecimal("0.0001"));
        assertTrue(r.consistent(), r.detail());
    }

    @Test
    @DisplayName("校验：任一为 null 判不一致")
    void verifyNulls() {
        assertFalse(calc.verify(null, null, null).consistent());
        WeightedIndexCalculator.WeightedQuote a = calc.compute("RB",
            List.of(q("RB2701", 10, 11, 9, 10, 100, 1000, 10.0)));
        assertFalse(calc.verify(a, null, null).consistent());
    }

    @Test
    @DisplayName("算法标识固定，变更必须递增（防止历史派生数据无法溯源）")
    void versionIsStable() {
        assertEquals("weighted-oi-v1", WeightedIndexCalculator.VERSION);
        assertEquals("DERIVED_WEIGHTED", WeightedIndexCalculator.SOURCE);
    }
}
