package com.quantpf.web.controller;

import com.quantpf.research.data.provider.MarketBarsProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetReadinessService;
import com.quantpf.research.data.spi.ProviderSlice;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DATA-06 batch3 验收（口径 §5.10.0.1）：
 * ① 20 个空 provider 返回 NOT_READY：data 必须 null，missing 逐字段、三类归因、文案不统一；
 * ② D0 四组合：全 READY→READY、MIXED→PARTIAL、无 READY 只有 PARTIAL→PARTIAL、全 NOT_READY→NOT_READY；
 * ③ 反向要求：PARTIAL 才要求键位齐全、缺值为 null 且同时进 missing（用 D1 turnover_rate 缺值验证）。
 */
class AgentDataD06NotReadyShapeTest {

    private static final List<String> EMPTY_DATASETS = List.of(
        "news.ticker", "news.announcements", "news.industry", "news.market",
        "macro.series", "macro.events", "fundamentals.profile", "fundamentals.statements",
        "fundamentals.earnings-calendar", "sentiment.summary", "sentiment.posts",
        "capital.flows", "futures.supply-demand", "global.positioning", "funds.data",
        "knowledge.search", "risk.events", "industry.indicators", "reference.dictionary",
        "reference.trading-constraints");

    private static AgentDatasetProvider newProvider(String dataset) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String part : dataset.split("[.-]")) {
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return (AgentDatasetProvider) Class.forName("com.quantpf.research.data.provider." + sb + "Provider")
            .getDeclaredConstructor().newInstance();
    }

    @Test
    @DisplayName("D06-1 20 个空 provider：data=null、missing 逐字段、原因分三类且互不相同")
    void twentyEmptyProvidersHaveNullData() throws Exception {
        int datasets = 0;
        int totalMissing = 0;
        Set<String> categories = new LinkedHashSet<>();
        Set<String> reasons = new LinkedHashSet<>();
        Set<String> fields = new LinkedHashSet<>();
        for (String dataset : EMPTY_DATASETS) {
            AgentDatasetProvider provider = newProvider(dataset);
            ProviderSlice slice = provider.load(new AgentDataRequest(dataset, "a_share", "600000",
                "2026-12-01T07:00:00Z", "2026-12-01"));
            assertEquals("NOT_READY", slice.dataStatus(), dataset);
            assertNull(slice.data(), dataset + " NOT_READY 的 data 必须是 null（§5.10.0.1 ①）");
            assertFalse(slice.missing().isEmpty(), dataset + " missing 必须非空");
            for (var missing : slice.missing()) {
                assertEquals(dataset, missing.dataset());
                assertTrue(missing.reason().contains("缺字段="), dataset + " missing 必须点名字段");
                fields.add(dataset + "#" + missing.reason().substring(missing.reason().lastIndexOf("缺字段=") + 4));
                totalMissing++;
            }
            String reason = provider.probe(new com.quantpf.research.data.spi.ProbeContext(dataset, "a_share", null))
                .missingReason();
            assertNotNull(reason, dataset + " probe 原因不得为空");
            String category = reason.substring(0, reason.indexOf('：') < 0 ? reason.length() : reason.indexOf('：'));
            categories.add(category);
            assertTrue(reasons.add(reason), dataset + " 原因文案不得与其它数据集重复");
            datasets++;
        }
        assertEquals(20, datasets);
        assertEquals(81, totalMissing, "20 个数据集逐字段 missing 总数（§5.10.0.1 ② 实测 81）");
        assertEquals(81, fields.size(), "每个缺的键只能在 missing 里出现一次");
        assertTrue(categories.containsAll(Set.of("无数据源", "待会员", "待接入")), "分类必须齐全：" + categories);
        assertEquals(3, categories.size(), "分类只能三类：" + categories);
        System.out.println("EVIDENCE-D06-1 DATASETS=" + datasets + " NOT_READY=20 DATA=null MISSING_TOTAL="
            + totalMissing + " CATEGORIES=" + categories.size());
    }

    @Test
    @DisplayName("D06-2 D0 四组合：ALL_READY/MIXED/NONE_READY_ONLY_PARTIAL/ALL_NOT_READY")
    void readinessStatusFourCombinations() {
        var factory = new AgentDataResponseFactory();
        assertEquals("READY", statusOf(factory, List.of(
            item("market.bars", "READY", 10L, null), item("market.calendar", "READY", 365L, null))));

        assertEquals("PARTIAL", statusOf(factory, List.of(
            item("market.bars", "READY", 10L, null), item("news.ticker", "NOT_READY", 0L, "待接入：无新闻"))));

        // 易错点：没有 READY、只有 PARTIAL，必须 PARTIAL（§5.10.0.1 ③ 第三行）
        assertEquals("PARTIAL", statusOf(factory, List.of(
            item("market.bars", "PARTIAL", 5L, "turnoverRate 本地缺值"),
            item("market.context", "PARTIAL", 3L, "波动率窗口不足"))));

        assertEquals("NOT_READY", statusOf(factory, List.of(
            item("news.ticker", "NOT_READY", 0L, "待接入：无新闻"),
            item("sentiment.summary", "NOT_READY", 0L, "无数据源：无权限"))));

        System.out.println("EVIDENCE-D06-2 ALL_READY=READY MIXED=PARTIAL NONE_READY_ONLY_PARTIAL=PARTIAL"
            + " ALL_NOT_READY=NOT_READY");
    }

    @Test
    @DisplayName("D06-3 PARTIAL 才要求键位齐全：D1 缺 turnover_rate → PARTIAL + 键位 null + missing")
    void partialKeepsCompleteKeys() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument "
            + "WHERE instrument_code='600000' AND exchange_code='SSE' AND status='ACTIVE'", Long.class);
        Assumptions.assumeTrue(instrument != null, "缺少 600000 标的");
        long pk = new cn.hutool.core.lang.Snowflake(31, 11).nextId();
        try {
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,turnover_rate,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2030-01-02 00:00:00',10,11,9,10.5,100000,1050000,NULL,'none',
                    '2030-01-02 08:00:00','2030-01-02 08:00:00','tushare')
                """, pk, instrument);
            ProviderSlice slice = new MarketBarsProvider(jdbc).load(new AgentDataRequest("market.bars",
                "a_share", "600000", "2030-01-05T00:00:00Z", "2030-01-05", null, "2030-01-02", "2030-01-02",
                null));
            assertEquals("PARTIAL", slice.dataStatus(), "缺 turnoverRate 必须 PARTIAL（不得 READY/NOT_READY）");
            Map<?, ?> data = (Map<?, ?>) slice.data();
            assertNotNull(data, "PARTIAL 必须给完整结构");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> bars = (List<Map<String, Object>>) data.get("bars");
            assertEquals(1, bars.size());
            assertTrue(bars.get(0).containsKey("turnoverRate"), "PARTIAL 键位必须齐全");
            assertNull(bars.get(0).get("turnoverRate"), "缺值必须 null，不得填 0");
            assertTrue(slice.missing().stream().anyMatch(m -> m.reason().contains("turnoverRate")),
                "缺的字段必须同时进 missing");
            var probe = new MarketBarsProvider(jdbc)
                .probe(new com.quantpf.research.data.spi.ProbeContext("market.bars", "a_share", "2030-01-05"));
            assertNotNull(probe.count(), "D0 探针必须给出 count");
            assertTrue(probe.count() > 0, "D0 探针 count 必须 > 0");
            assertNotNull(probe.coverageFrom(), "D0 探针 coverage.from 不得为 null");
            assertNotNull(probe.coverageTo(), "D0 探针 coverage.to 不得为 null");
            System.out.println("EVIDENCE-D06-3 STATUS=PARTIAL KEYS=" + bars.get(0).size()
                + " TURNOVER_RATE=null IN_MISSING=true");
            System.out.println("EVIDENCE-D06-4 D0_D1_COUNT=" + probe.count() + " COVERAGE="
                + probe.coverageFrom() + "~" + probe.coverageTo() + " PROBE_STATUS=" + probe.status());
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id=?", pk);
        }
    }

    private static String statusOf(AgentDataResponseFactory factory, List<DatasetReadinessService.Item> items) {
        return String.valueOf(factory.readiness("2026-12-01T07:00:00Z", "2026-12-01", "INACTIVE", items,
            Instant.parse("2026-12-01T07:00:01Z")).get("dataStatus"));
    }

    private static DatasetReadinessService.Item item(String name, String status, Long count, String reason) {
        return new DatasetReadinessService.Item(name, status, LocalDate.of(2026, 12, 1),
            LocalDate.of(2026, 12, 1), count, reason);
    }

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }
}
