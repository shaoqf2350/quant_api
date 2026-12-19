package com.quantpf.web.controller;

import com.quantpf.marketdata.snapshot.MarketDailySnapshotService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P9 日频快照的编码映射单测（纯函数）。
 *
 * <p>为什么只测映射：真正的落库依赖 JdbcTemplate 与库内日线，属集成测试范畴；
 * 而{@code market_code} 与 {@code natural_key} 是唯一键的组成部分——
 * 一旦映射写错，同一标的会被当成不同标的、幂等即失效，这是最该被单测锁死的部分。</p>
 */
@DisplayName("P9 日频快照映射")
class MarketDailySnapshotTest {

    @Test
    @DisplayName("产品类型 → 市场编码")
    void marketCodeMapping() {
        assertEquals("a_share", MarketDailySnapshotService.marketCodeOf("STOCK"));
        assertEquals("a_share", MarketDailySnapshotService.marketCodeOf("stock"));
        assertEquals("a_share", MarketDailySnapshotService.marketCodeOf("FUND"));
        assertEquals("a_share", MarketDailySnapshotService.marketCodeOf("ETF"));
        assertEquals("index", MarketDailySnapshotService.marketCodeOf("INDEX"));
        assertEquals("futures", MarketDailySnapshotService.marketCodeOf("FUTURE"));
        assertEquals("futures", MarketDailySnapshotService.marketCodeOf("FUTURES"));
        assertEquals("other", MarketDailySnapshotService.marketCodeOf(null));
        assertEquals("other", MarketDailySnapshotService.marketCodeOf("BOND"));
    }

    @Test
    @DisplayName("交易所 → 2 位缩写（决定 natural_key 后半段，写错会破坏幂等）")
    void exchangeAbbrMapping() {
        assertEquals("SH", MarketDailySnapshotService.exchangeAbbr("SSE"));
        assertEquals("SZ", MarketDailySnapshotService.exchangeAbbr("SZSE"));
        assertEquals("BJ", MarketDailySnapshotService.exchangeAbbr("BSE"));
        assertEquals("SH", MarketDailySnapshotService.exchangeAbbr("sse"), "大小写不敏感");
        assertEquals("DCE", MarketDailySnapshotService.exchangeAbbr("DCE"), "未映射的原样返回");
        assertEquals("XX", MarketDailySnapshotService.exchangeAbbr(null), "缺失时用占位，避免 NPE");
    }
}
