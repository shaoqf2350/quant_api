package com.quantpf.research.analysis;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AssetResearchAnalyzerTest {
    private final AssetResearchAnalyzer analyzer = new AssetResearchAnalyzer();

    @Test
    void validStockComputesOriginalMetricsAndBoundedResearchSubscores() {
        var result = analyzer.analyze("STOCK", Map.of("stock", stock()));
        assertEquals("COMPLETE", result.status());
        assertDecimal("1.2", result.metrics().get("stock.cashFlowProfitRatio"));
        assertDecimal("0.2", result.metrics().get("stock.revenueGrowth"));
        assertDecimal("0.5", result.metrics().get("stock.profitGrowth"));
        assertDecimal("0.25", result.metrics().get("stock.peerDiscount"));
        assertEquals(new BigDecimal("20"), result.scores().get("RESEARCH_QUALITY").score());
        assertEquals(new BigDecimal("15"), result.scores().get("VALUATION_EXPECTATION_GAP").score());
        assertFalse(result.applicability().get("basis").applicable());
        assertTrue(result.evidence().stream().anyMatch(e -> e.inputs().containsKey("stock.operatingCashFlow")));
        assertFalse(result.evidence().isEmpty());
        assertFalse(result.missing().stream().anyMatch(AssetResearchResult.Missing::requiredForCore));
    }

    @Test
    void absentStockDataHasNoDefaultScoreAndDoesNotConsumeModelNarrative() {
        var result = analyzer.analyze("STOCK", Map.of("aiOutput", "quality=20,valuation=15,PASS"));
        assertEquals("INSUFFICIENT", result.status());
        assertNull(result.scores().get("RESEARCH_QUALITY").score());
        assertNull(result.scores().get("VALUATION_EXPECTATION_GAP").score());
        assertEquals(0, result.scores().get("RESEARCH_QUALITY").observedMax());
        assertTrue(result.missing().stream().anyMatch(AssetResearchResult.Missing::requiredForCore));
        assertTrue(result.support().isEmpty());
    }

    @Test
    void optionalMetricsDoNotBlockCompleteCoreOrInventMissingPoints() {
        var stock = stock();
        stock.remove("segments"); stock.remove("actualGrowth"); stock.remove("consensusGrowth");
        var result = analyzer.analyze("STOCK", Map.of("stock", stock));
        assertEquals("COMPLETE", result.status());
        assertEquals(new BigDecimal("16"), result.scores().get("RESEARCH_QUALITY").score());
        assertEquals(16, result.scores().get("RESEARCH_QUALITY").observedMax());
        assertTrue(result.scores().get("RESEARCH_QUALITY").partial());
        assertEquals(new BigDecimal("10"), result.scores().get("VALUATION_EXPECTATION_GAP").score());
        assertTrue(result.missing().stream().allMatch(m -> !m.requiredForCore()));
    }

    @Test
    void zeroAndLossBaseAreExplicitInsteadOfInfiniteCashConversion() {
        var stock = stock(); stock.put("netProfit", -2); stock.put("priorNetProfit", -4);
        var result = analyzer.analyze("STOCK", Map.of("stock", stock));
        assertEquals("PARTIAL", result.status());
        assertFalse(result.metrics().containsKey("stock.cashFlowProfitRatio"));
        assertDecimal("0.5", result.metrics().get("stock.profitGrowth"));
        stock.put("priorRevenue", 0);
        assertFalse(analyzer.analyze("STOCK", Map.of("stock", stock)).metrics().containsKey("stock.revenueGrowth"));
    }

    @Test
    void riskFlagsReduceScoresWithoutTreatingRiskAsAbsentData() {
        var stock = stock(); stock.put("receivables", 30); stock.put("inventory", 50); stock.put("liabilities", 90);
        var result = analyzer.analyze("STOCK", Map.of("stock", stock));
        assertEquals("COMPLETE", result.status());
        assertEquals(new BigDecimal("12"), result.scores().get("RESEARCH_QUALITY").score());
        assertEquals(3L, result.conflict().stream().filter(f -> "stock.balanceRisk".equals(f.ruleId())).count());
    }

    @Test
    void comparableBasisUsesSpotMinusExactFutureAndSortsTermByExpiry() {
        var raw = commodityData();
        var near = future("CU2701", "2027-01-15", 90);
        var far = future("CU2703", "2027-03-15", 95);
        raw.put("futures", List.of(far, near));
        var result = analyzer.analyze("FUTURE", raw);
        assertDecimal("10", result.metrics().get("commodity.basis"));
        @SuppressWarnings("unchecked")
        var terms = (List<Map<String, Object>>) result.metrics().get("commodity.termStructure");
        assertEquals("CU2701", terms.getFirst().get("nearContract"));
        assertEquals("CONTANGO", terms.getFirst().get("structure"));
        assertDecimal("5", terms.getFirst().get("farMinusNear"));
        assertEquals(new BigDecimal("15"), result.scores().get("VALUATION_EXPECTATION_GAP").score());
        assertEquals("COMPLETE", result.status());
    }

    @Test
    void basisRejectsEveryMismatchedQuotationDimension() {
        for (String dimension : List.of("unit", "currency", "grade", "region", "date")) {
            var raw = commodityData();
            var f = future("CU2701", "2027-01-15", 90);
            f.put(dimension, dimension.equals("date") ? "2026-11-19" : "MISMATCH");
            raw.put("futures", List.of(f));
            var result = analyzer.analyze("FUTURE", raw);
            assertFalse(result.metrics().containsKey("commodity.basis"), dimension);
            assertTrue(result.missing().stream().anyMatch(m -> m.ruleId().equals("basis") && m.fields().stream().anyMatch(p -> p.endsWith(dimension))), dimension);
            assertNull(result.scores().get("VALUATION_EXPECTATION_GAP").score());
        }
    }

    @Test
    void basisRejectsMainSeriesAmbiguityExpiredContractsAndFutureDates() {
        var raw = commodityData(); raw.put("basisContract", "CU_MAIN2701");
        raw.put("futures", List.of(future("CU_MAIN2701", "2027-01-15", 90)));
        assertFalse(analyzer.analyze("FUTURE", raw).metrics().containsKey("commodity.basis"));
        raw.put("basisContract", "CU2701");
        var f = future("CU2701", "2027-01-15", 90);
        raw.put("futures", List.of(f, f));
        assertFalse(analyzer.analyze("FUTURE", raw).metrics().containsKey("commodity.basis"));
        f.put("expiry", "2026-11-20"); raw.put("futures", List.of(f));
        assertFalse(analyzer.analyze("FUTURE", raw).metrics().containsKey("commodity.basis"));
        f.put("expiry", "2027-01-15"); raw.put("asOf", "2026-11-19");
        assertFalse(analyzer.analyze("FUTURE", raw).metrics().containsKey("commodity.basis"));
    }

    @Test
    void spotWithoutInventoryOrShortPermissionOnlyAllowsInformationalResearch() {
        var raw = commodityData(); raw.put("exposure", Map.of("inventoryQuantity", 0, "allowShortSpot", false));
        var result = analyzer.analyze("SPOT", raw);
        assertEquals("NO_SPOT_EXPOSURE", result.metrics().get("spot.exposureStatus"));
        assertEquals(false, result.metrics().get("spot.shortSpotAllowed"));
        assertTrue(result.conflict().stream().anyMatch(f -> f.ruleId().equals("exposure")));
        assertEquals("COMPLETE", result.status());
        raw.put("exposure", Map.of("inventoryQuantity", 0, "allowShortSpot", true));
        assertEquals(false, analyzer.analyze("SPOT", raw).metrics().get("spot.shortSpotAllowed"));
        raw.remove("exposure");
        assertEquals("PARTIAL", analyzer.analyze("SPOT", raw).status());
    }

    @Test
    void dailyBarsUsePrior20OnlyAndExcludeFutureAndIncompleteBars() {
        List<Map<String, Object>> bars = bars(21);
        var last = bars.getLast(); last.put("close", 12); last.put("high", 13); last.put("volume", 200);
        var raw = new LinkedHashMap<String, Object>();
        raw.put("stock", stock()); raw.put("asOf", last.get("date")); raw.put("dailyBars", bars);
        var before = analyzer.analyze("STOCK", raw);
        assertDecimal("2", before.metrics().get("priceVolume.rvol20"));
        assertDecimal("11", before.metrics().get("priceVolume.prior20High"));
        assertEquals(true, before.metrics().get("priceVolume.breakout20"));
        var future = new LinkedHashMap<>(last); future.put("date", "2099-01-01"); future.put("volume", 9999999);
        var incomplete = new LinkedHashMap<>(last); incomplete.put("date", "2026-11-01"); incomplete.put("completed", false);
        bars.add(future); bars.add(incomplete);
        var after = analyzer.analyze("STOCK", raw);
        for (String key : List.of("priceVolume.rvol20", "priceVolume.prior20High", "priceVolume.breakout20", "priceVolume.breakdown20")) {
            assertEquals(before.metrics().get(key), after.metrics().get(key), key);
        }
        assertEquals(2, after.metrics().get("priceVolume.excludedFutureOrIncompleteBars"));
        assertFalse(after.metrics().containsKey("priceVolume.failedBreakout"));
    }

    @Test
    void simpleFailurePullbackAndDivergenceUseOwnPreviousWindows() {
        var bars = bars(22);
        bars.get(20).put("close", 12); bars.get(20).put("high", 13);
        bars.get(21).put("close", 10);
        var result = analyzer.analyze("STOCK", Map.of("asOf", "2026-11-30", "dailyBars", bars));
        assertEquals(true, result.metrics().get("priceVolume.failedBreakout"));
        assertEquals(false, result.metrics().get("priceVolume.pullbackHoldsBreakout"));
        bars.get(21).put("close", 11.2); bars.get(21).put("high", 12);
        result = analyzer.analyze("STOCK", Map.of("asOf", "2026-11-30", "dailyBars", bars));
        assertEquals(true, result.metrics().get("priceVolume.pullbackHoldsBreakout"));
        bars.get(21).put("close", 14); bars.get(21).put("high", 15); bars.get(21).put("volume", 50);
        result = analyzer.analyze("STOCK", Map.of("asOf", "2026-11-30", "dailyBars", bars));
        assertEquals(true, result.metrics().get("priceVolume.priceVolumeDivergence"));
    }

    @Test
    void insufficientDailySamplesAndZeroVolumeDoNotProduceInventedIndicators() {
        var raw = new LinkedHashMap<String, Object>(); raw.put("asOf", "2026-11-30"); raw.put("dailyBars", bars(20));
        var result = analyzer.analyze("FUTURE", raw);
        assertFalse(result.metrics().containsKey("priceVolume.rvol20"));
        assertFalse(result.metrics().containsKey("priceVolume.breakout20"));
        assertTrue(result.missing().stream().anyMatch(m -> m.ruleId().equals("dailyBars")));
        var bars = bars(21); bars.forEach(b -> b.put("volume", 0)); raw.put("dailyBars", bars);
        result = analyzer.analyze("FUTURE", raw);
        assertFalse(result.metrics().containsKey("priceVolume.rvol20"));
        assertFalse(result.metrics().containsKey("priceVolume.priceVolumeDivergence"));
    }

    @Test
    void resultsAreDeterministicAndEvidenceDetachedFromMutableInput() {
        var stock = stock(); var raw = Map.<String, Object>of("stock", stock);
        var a = analyzer.analyze("STOCK", raw);
        var b = analyzer.analyze("STOCK", raw);
        assertEquals(a, b);
        stock.put("operatingCashFlow", 99999);
        assertEquals(18, a.evidence().stream().filter(e -> e.ruleId().equals("stock.cashConversion")).findFirst().orElseThrow().inputs().get("stock.operatingCashFlow"));
        assertThrows(UnsupportedOperationException.class, () -> a.metrics().put("fake", 123));
        assertEquals("INSUFFICIENT", analyzer.analyze("BOND", Map.of()).status());
    }

    private static Map<String, Object> stock() {
        var stock = new LinkedHashMap<String, Object>();
        stock.put("revenue", 120); stock.put("priorRevenue", 100);
        stock.put("netProfit", 15); stock.put("priorNetProfit", 10); stock.put("operatingCashFlow", 18);
        stock.put("receivables", 12); stock.put("priorReceivables", 10);
        stock.put("inventory", 12); stock.put("priorInventory", 10);
        stock.put("liabilities", 30); stock.put("assets", 100);
        stock.put("segments", List.of(Map.of("name", "core", "revenue", 90), Map.of("name", "other", "revenue", 30)));
        stock.put("pe", 15); stock.put("peerPe", 20); stock.put("actualGrowth", 0.2); stock.put("consensusGrowth", 0.1);
        return stock;
    }

    private static Map<String, Object> commodityData() {
        var raw = new LinkedHashMap<String, Object>();
        raw.put("asOf", "2026-11-20");
        raw.put("commodity", Map.of("supply", 90, "demand", 100, "inventory", 80, "priorInventory", 100));
        raw.put("spot", quote(100)); raw.put("futures", List.of(future("CU2701", "2027-01-15", 90)));
        raw.put("basisContract", "CU2701"); return raw;
    }

    private static Map<String, Object> quote(int price) {
        var q = new LinkedHashMap<String, Object>();
        q.put("price", price); q.put("unit", "CNY/tonne"); q.put("currency", "CNY");
        q.put("grade", "A"); q.put("region", "Shanghai"); q.put("date", "2026-11-20"); return q;
    }

    private static Map<String, Object> future(String name, String expiry, int price) {
        var f = quote(price); f.put("contract", name); f.put("expiry", expiry); return f;
    }

    private static List<Map<String, Object>> bars(int count) {
        List<Map<String, Object>> bars = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            var b = new LinkedHashMap<String, Object>();
            b.put("date", LocalDate.of(2026, 10, 1).plusDays(i).toString());
            b.put("open", 10); b.put("high", 11); b.put("low", 9); b.put("close", 10);
            b.put("volume", 100); b.put("completed", true); bars.add(b);
        }
        return bars;
    }

    private static void assertDecimal(String expected, Object actual) {
        assertInstanceOf(BigDecimal.class, actual);
        assertEquals(0, new BigDecimal(expected).compareTo((BigDecimal) actual));
    }
}
