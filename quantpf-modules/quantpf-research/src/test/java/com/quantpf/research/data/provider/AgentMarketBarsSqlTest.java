package com.quantpf.research.data.provider;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T01-2 连库：D1 必须按 period→timeframe 映射、按 available_at 做点时过滤、
 * amount 取 turnover、turnoverRate 取 turnover_rate（而不是恒 null）。
 */
class AgentMarketBarsSqlTest {

    @Test
    @DisplayName("T01-2 D1 连库：period 1d→DAY、available_at 点时过滤、amount=turnover、turnoverRate 取列值")
    void d1ReadsRealBars() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var ids = new Snowflake(31, 6);
        var provider = new MarketBarsProvider(jdbc);

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            long instrumentPk = ids.nextId();
            seedInstrument(jdbc, ids.nextId(), instrumentPk, "T01-2-SYMBOL");
            // bar1：可用，含 turnover_rate
            seedBar(jdbc, ids.nextId(), instrumentPk, "2026-11-27", new BigDecimal("10.10"), new BigDecimal("10.40"),
                new BigDecimal("9.90"), new BigDecimal("10.20"), new BigDecimal("1000"), new BigDecimal("10200"),
                new BigDecimal("1.23"), "none", now().minusDays(2));
            // bar2：可用，turnover_rate 为 NULL（须进 missing）
            seedBar(jdbc, ids.nextId(), instrumentPk, "2026-11-28", new BigDecimal("10.20"), new BigDecimal("10.50"),
                new BigDecimal("10.10"), new BigDecimal("10.40"), new BigDecimal("2000"), new BigDecimal("20800"),
                null, "none", now().minusDays(1));
            // bar3：available_at 在未来（须被点时过滤排除）
            seedBar(jdbc, ids.nextId(), instrumentPk, "2026-11-29", new BigDecimal("10.40"), new BigDecimal("10.60"),
                new BigDecimal("10.30"), new BigDecimal("10.50"), new BigDecimal("3000"), new BigDecimal("31500"),
                new BigDecimal("2.00"), "none", now().plusDays(1));
            // bar4：时间区间外（startDate 过滤用）
            seedBar(jdbc, ids.nextId(), instrumentPk, "2026-10-01", new BigDecimal("9.00"), new BigDecimal("9.20"),
                new BigDecimal("8.90"), new BigDecimal("9.10"), new BigDecimal("500"), new BigDecimal("4550"),
                new BigDecimal("0.80"), "none", now().minusDays(30));

            var slice = provider.load(req("T01-2-SYMBOL", "1d", null, null, Instant.now().toString()));
            assertEquals("PARTIAL", slice.dataStatus(), "turnoverRate 缺值应降为 PARTIAL");
            assertTrue(slice.missing().stream().anyMatch(m -> m.reason().contains("turnoverRate")),
                "缺 turnoverRate 必须进 missing");

            var data = (java.util.Map<?, ?>) slice.data();
            var bars = (java.util.List<?>) data.get("bars");
            assertEquals(3, bars.size(), "应返回 available_at<=asOf 的 3 根（bar1/bar2/bar4）");
            assertTrue(bars.stream().noneMatch(b -> "2026-11-29".equals(((java.util.Map<?, ?>) b).get("tradeDate"))),
                "available_at 在未来的 bar 必须被点时过滤排除");

            var bar1127 = (java.util.Map<?, ?>) bars.stream()
                .filter(b -> "2026-11-27".equals(((java.util.Map<?, ?>) b).get("tradeDate"))).findFirst().orElseThrow();
            assertEquals(0, new BigDecimal("10200").compareTo(new BigDecimal(String.valueOf(bar1127.get("amount")))),
                "amount 必须等于 turnover");
            assertEquals(0, new BigDecimal("1.23").compareTo(new BigDecimal(String.valueOf(bar1127.get("turnoverRate")))),
                "turnoverRate 必须取 turnover_rate 列值");

            var bar1128 = (java.util.Map<?, ?>) bars.stream()
                .filter(b -> "2026-11-28".equals(((java.util.Map<?, ?>) b).get("tradeDate"))).findFirst().orElseThrow();
            assertNull(bar1128.get("turnoverRate"), "列值为 NULL 时输出 null，不填 0");

            // startDate 过滤：只看 11-28 这一天
            var ranged = provider.load(req("T01-2-SYMBOL", "1d", "2026-11-28", "2026-11-28", Instant.now().toString()));
            var rangedBars = (java.util.List<?>) ((java.util.Map<?, ?>) ranged.data()).get("bars");
            assertEquals(1, rangedBars.size(), "startDate/endDate 必须生效");
            assertEquals("2026-11-28", ((java.util.Map<?, ?>) rangedBars.get(0)).get("tradeDate"));

            // period 不合法 → INVALID_PARAM
            assertThrows(com.quantpf.research.data.spi.DatasetInvalidParamException.class,
                () -> provider.load(req("T01-2-SYMBOL", "5m", null, null, Instant.now().toString())));
            // 标的不存在 → NOT_READY
            assertThrows(com.quantpf.research.data.spi.DatasetNotReadyException.class,
                () -> provider.load(req("NO-SUCH-SYMBOL", "1d", null, null, Instant.now().toString())));

            System.out.println("EVIDENCE-T01-2 BARS=3 FUTURE_EXCLUDED=true AMOUNT_EQ_TURNOVER=true "
                + "TURNOVER_RATE=1.23/ NULL SECOND=null RANGE_BARS=1 STATUS=PARTIAL TIME_ENTITY=1d→DAY");
        });
    }

    private static com.quantpf.research.data.spi.AgentDataRequest req(String symbol, String period, String start,
                                                                     String end, String asOf) {
        return new com.quantpf.research.data.spi.AgentDataRequest("market.bars", "a_share", symbol, asOf,
            "2026-11-28", period, start, end, "none");
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).withNano(0);
    }

    private static void seedInstrument(JdbcTemplate jdbc, long id, long pkId, String code) {
        jdbc.update("""
            INSERT INTO quantpf_instrument(id,pk_id,instrument_code,product_type,exchange_code,instrument_name,
                currency,tick_size,lot_size,status,listed_date,created_at,updated_at)
            VALUES (?,?,?,'STOCK','SSE',?,'CNY',0.01,100,'ACTIVE','2020-01-02',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
            """, id, pkId, code, "T01-2 " + code);
    }

    private static void seedBar(JdbcTemplate jdbc, long id, long instrumentPk, String tradeDate, BigDecimal open,
                                BigDecimal high, BigDecimal low, BigDecimal close, BigDecimal volume,
                                BigDecimal turnover, BigDecimal turnoverRate, String adjustFlag,
                                LocalDateTime availableAt) {
        jdbc.update("""
            INSERT INTO quantpf_market_bar(id,pk_id,instrument_id,timeframe,bar_time,open_price,high_price,low_price,
                close_price,volume,turnover,turnover_rate,adjust_flag,source,created_at,available_at)
            VALUES (?,?,?,'DAY',?,?,?,?,?,?,?,?,?,'tushare',UTC_TIMESTAMP(6),?)
            """, id, id, instrumentPk, tradeDate + " 07:00:00", open, high, low, close, volume,
            turnover, turnoverRate, adjustFlag, fmt(availableAt));
    }

    /** DATETIME 列按 UTC 字面量写，避免 JDBC 以 JVM 默认时区 +08 换算导致 8 小时漂移。 */
    private static String fmt(LocalDateTime utc) {
        return utc.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
