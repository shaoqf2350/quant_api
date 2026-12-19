package com.quantpf.web.controller;

import com.quantpf.domain.enums.MarketDomain;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 所属市场域映射表驱动测试（《2026-12-08-K线列表展示与查询增强-详细设计》§4：市场优先、资产类别兜底）。
 */
class MarketDomainTest {

    @Test
    void resolveIsMarketFirstThenAssetClass() {
        // 市场优先：美股股票归「美股」而非「股票」（设计 §4 优先级 1）
        assertEquals(MarketDomain.US_STOCK, MarketDomain.resolve("US_STOCK", "STOCK", "STOCK"));
        // 资产类别（优先级 2-5）
        assertEquals(MarketDomain.CRYPTO, MarketDomain.resolve(null, "CRYPTO", "CRYPTO"));
        assertEquals(MarketDomain.STOCK, MarketDomain.resolve("CN_STOCK", "STOCK", "STOCK"));
        assertEquals(MarketDomain.FUTURES, MarketDomain.resolve("CN_FUTURES", "FUTURES", "FUTURE"));
        assertEquals(MarketDomain.FOREX, MarketDomain.resolve("FOREX", "FOREX", "FOREX"));
        // 兜底（优先级 6）
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve("CN_STOCK", "INDEX", "INDEX"));
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve("CN_STOCK", "FUND", "FUND"));
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve("CN_STOCK", "OPTION", "OPTION"));
    }

    @Test
    void resolveFallsBackToProductTypeWhenAssetClassMissing() {
        // asset_class 为 NULL/空白时按 product_type 词汇归一兜底（设计 §4 兜底表）
        assertEquals(MarketDomain.STOCK, MarketDomain.resolve("CN_STOCK", null, "STOCK"));
        assertEquals(MarketDomain.STOCK, MarketDomain.resolve("CN_STOCK", "  ", "STOCK"));
        assertEquals(MarketDomain.FUTURES, MarketDomain.resolve(null, null, "FUTURE"));
        assertEquals(MarketDomain.FUTURES, MarketDomain.resolve(null, null, "FUTURES"));
        assertEquals(MarketDomain.FOREX, MarketDomain.resolve(null, null, "FOREX"));
        assertEquals(MarketDomain.CRYPTO, MarketDomain.resolve(null, null, "CRYPTO"));
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve(null, null, "INDEX"));
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve(null, null, "OTHER"));
        assertEquals(MarketDomain.INDEX_OTHER, MarketDomain.resolve(null, null, null));
    }

    @Test
    void dictContractIsStable() {
        // 字典 value = 枚举名（前后端契约稳定），展示与筛选共用 getDesc
        assertEquals("US_STOCK", MarketDomain.US_STOCK.value());
        assertEquals("INDEX_OTHER", MarketDomain.INDEX_OTHER.value());
        assertEquals("股票", MarketDomain.STOCK.getDesc());
        assertEquals("指数/其他", MarketDomain.INDEX_OTHER.getDesc());
        assertEquals(6, MarketDomain.values().length);
    }
}
