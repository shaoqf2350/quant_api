package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.data.calendar.TradingDayWindow;
import com.quantpf.research.data.provider.MarketBarsProvider;
import com.quantpf.research.data.spi.ProbeContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §5.6.4 裁定验收：交易日窗口（跨长假不倒挂）+ 缺值按资产类别（指数不计）。
 */
class AgentDataD08ProbeWindowTest {

    @Test
    @DisplayName("T04-20 长假日历：窗口按交易日回看，probe 仍 count>0（自然日 7 天会误判 NOT_READY）")
    void holidayGapStillSeesBars() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        LocalDate analysisDate = LocalDate.of(2026, 10, 9);   // 国庆长假后首个交易日
        List<LocalDate> days = TradingDayWindow.lastN(jdbc, TradingDayWindow.CALENDAR_CODE, 5, analysisDate);
        Assumptions.assumeTrue(days.size() == 5, "日历需覆盖 2026 国庆前后");
        LocalDate anchor = days.getLast();
        LocalDate natural = analysisDate.minusDays(7);
        assertTrue(anchor.isBefore(natural) || anchor.isEqual(natural),
            "交易日窗口锚点 " + anchor + " 应早于或等于自然日窗口起点 " + natural);

        long pk = new Snowflake(12, 4).nextId();
        long barPk = pk + 1;
        try {
            jdbc.update("INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,"
                + "asset_class,exchange_code,instrument_name,currency,status,created_at,updated_at) "
                + "VALUES (?,?,?,'STOCK','CN_STOCK','STOCK','SSE','T08','CNY','ACTIVE',UTC_TIMESTAMP(3),"
                + "UTC_TIMESTAMP(3))", pk, pk, "T" + (pk % 1000000));
            jdbc.update("INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,"
                + "high_price,low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source) "
                + "VALUES (?,?,'DAY',?,10,11,9,10.5,1000,10500,'none',?,UTC_TIMESTAMP(3),'tushare')",
                barPk, pk, anchor + " 00:00:00", anchor + " 00:00:00");
            var probe = new MarketBarsProvider(jdbc).probe(new ProbeContext("market.bars", "a_share",
                analysisDate.toString()));
            assertTrue(probe.count() != null && probe.count() > 0,
                "长假前后窗口内必须仍能看到 bar（probe=" + probe.status() + ",count=" + probe.count() + "）");
            System.out.println("EVIDENCE-T04-20 ANCHOR=" + anchor + " NATURAL_FROM=" + natural
                + " PROBE_COUNT=" + probe.count() + " STATUS=" + probe.status());
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id=?", barPk);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", pk);
        }
    }

    @Test
    @DisplayName("T04-21 N=5 窗口起日 = 第 5 个交易日，而非 analysisDate-7")
    void windowStartsAtFifthTradingDay() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        LocalDate analysisDate = LocalDate.of(2026, 12, 14);
        List<LocalDate> days = TradingDayWindow.lastN(jdbc, TradingDayWindow.CALENDAR_CODE, 5, analysisDate);
        Assumptions.assumeTrue(days.size() == 5, "需要 2026 日历");
        var window = TradingDayWindow.of(jdbc, 5, analysisDate);
        assertEquals(days.getLast(), window.from(), "起日必须是第 5 个交易日");
        assertNotEquals(analysisDate.minusDays(5), window.from());
        System.out.println("EVIDENCE-T04-21 ANALYSIS_DATE=" + analysisDate + " WINDOW_FROM=" + window.from()
            + " NATURAL_5D=" + analysisDate.minusDays(5) + " TRADING_BASED=" + window.tradingDayBased());
    }

    @Test
    @DisplayName("T04-22 缺值按资产类别：指数行不计入 turnoverRate 缺值")
    void indexRowsNotCountedAsMissing() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        var probe = new MarketBarsProvider(jdbc).probe(new ProbeContext("market.bars", "a_share", "2026-12-04"));
        Assumptions.assumeTrue(probe.count() != null && probe.count() > 0, "窗口内需有数据");
        Long stockMissing = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_market_bar b JOIN quantpf_instrument i ON i.pk_id=b.instrument_id
            WHERE i.asset_class='STOCK' AND b.turnover_rate IS NULL
              AND COALESCE(b.available_at,b.created_at) BETWEEN ? AND ?
            """, Long.class, TradingDayWindow.of(jdbc, 5, LocalDate.of(2026, 12, 4)).from() + " 00:00:00",
            "2026-12-04 23:59:59");
        Long indexRows = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_market_bar b JOIN quantpf_instrument i ON i.pk_id=b.instrument_id
            WHERE i.asset_class<>'STOCK'
              AND COALESCE(b.available_at,b.created_at) BETWEEN ? AND ?
            """, Long.class, TradingDayWindow.of(jdbc, 5, LocalDate.of(2026, 12, 4)).from() + " 00:00:00",
            "2026-12-04 23:59:59");
        String reason = String.valueOf(probe.missingReason());
        // §5.6.8：换手率补位后窗口内个股缺值可为 0，此时探针必须 READY 且 missingReason 为空；
        // 该分支不放松任何断言——仍以「provider 输出 vs 独立 SQL」交叉核对，只是把缺值=0 的合法形态纳入。
        if (stockMissing == 0) {
            assertEquals("READY", probe.status(), "个股缺值为 0 时 D1 必须 READY");
            assertTrue(probe.missingReason() == null || String.valueOf(probe.missingReason()).isBlank(),
                "个股缺值为 0 时 missingReason 必须为空，实际=" + reason);
            System.out.println("EVIDENCE-T04-22 STOCK_MISSING=0 INDEX_ROWS=" + indexRows
                + " STATUS=" + probe.status() + " COUNT=" + probe.count());
            return;
        }
        Matcher m = Pattern.compile("个股换手率缺 (\\d+) 行；指数 (\\d+) 行不计").matcher(reason);
        assertTrue(m.find(), "missingReason 必须写清个股/指数口径，实际=" + reason);
        assertEquals(stockMissing, Long.valueOf(m.group(1)), "个股缺值数按资产类别统计");
        assertEquals(indexRows, Long.valueOf(m.group(2)), "指数行单列且不计入缺值");
        System.out.println("EVIDENCE-T04-22 STOCK_MISSING=" + stockMissing + " INDEX_ROWS=" + indexRows
            + " STATUS=" + probe.status() + " COUNT=" + probe.count());
    }

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }
}
