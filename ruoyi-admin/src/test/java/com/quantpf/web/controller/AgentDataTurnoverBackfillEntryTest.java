package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.research.data.tushare.CollectorJob;
import com.quantpf.research.data.tushare.CollectorProperties;
import com.quantpf.research.data.tushare.TushareClient;
import com.quantpf.research.data.tushare.TushareFieldMapper;
import com.quantpf.research.data.tushare.TushareRateLimiter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * IMPL-2.31 换手率回填入口验收：只覆盖已有 STOCK 行、同小时本地短路、覆盖后 pit_version 归 NULL 且 DQ 关闭。
 *
 * <p>全部自造标的与 2030 独立窗口，清理只按 pk_id / issue_code 精确删除，不碰真实样本。</p>
 */
class AgentDataTurnoverBackfillEntryTest {

    private static final LocalDate DAY = LocalDate.of(2030, 1, 2);
    private static final LocalDate LEGACY_DAY = LocalDate.of(2030, 1, 3);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2030-01-02T02:00:00Z"), ZoneOffset.UTC);

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        if (url == null) {
            throw new IllegalStateException("QPF_RESEARCH_ACCEPTANCE_JDBC 未配置");
        }
        return new DriverManagerDataSource(url, "root", "");
    }

    private static long seedStock(JdbcTemplate jdbc, String code, String assetClass) {
        long pk = new Snowflake(3, 4).nextId();
        jdbc.update("INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,"
            + "asset_class,exchange_code,instrument_name,currency,status,created_at,updated_at) "
            + "VALUES (?,?,?,'STOCK','CN_STOCK',?,'SSE','T-BF','CNY','ACTIVE',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
            pk, pk, code, assetClass);
        return pk;
    }

    private static long seedBar(JdbcTemplate jdbc, long instrumentPk, LocalDateTime barTime, String pitVersion) {
        long pk = new Snowflake(3, 4).nextId();
        jdbc.update("INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,"
            + "high_price,low_price,close_price,source,created_at,pit_version) "
            + "VALUES (?,?,'1d',?,10,11,9,10.5,'tushare',UTC_TIMESTAMP(6),?)",
            pk, instrumentPk, barTime, pitVersion);
        return pk;
    }

    private static void seedIssue(JdbcTemplate jdbc, String code, String day) {
        long pk = new Snowflake(3, 4).nextId();
        jdbc.update("INSERT INTO quantpf_data_quality_issue(pk_id,issue_code,subject_type,dimension,"
            + "quality_status,issue_status,severity) VALUES (?,?,'INSTRUMENT','TURNOVER_RATE',"
            + "'PENDING_REVIEW','OPEN','MEDIUM')", pk, "DQ-SYNTH-TR-" + code + "-" + day);
    }

    private static void cleanup(JdbcTemplate jdbc, long instrumentPk, String code) {
        jdbc.update("DELETE FROM quantpf_market_bar WHERE instrument_id=?", instrumentPk);
        jdbc.update("DELETE FROM quantpf_data_quality_issue WHERE issue_code LIKE ?",
            "DQ-SYNTH-TR-" + code + "-%");
        jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", instrumentPk);
    }

    private static JsonNode turnoverJson(String tsCode, double value) {
        return JsonMapper.builder().build().readTree("""
            {"code":0,"data":{"fields":["ts_code","turnover_rate"],"items":[["%s",%s]]}}
            """.formatted(tsCode, value));
    }

    private static CollectorJob job(JdbcTemplate jdbc, TushareClient client, TushareRateLimiter limiter) {
        return new CollectorJob(new CollectorProperties(), client, limiter,
            mock(TushareFieldMapper.class), mock(MarketBarMapper.class), jdbc, new Snowflake(3, 4));
    }

    private static TushareRateLimiter limiter() {
        return new TushareRateLimiter(CLOCK, seconds -> { });
    }

    @Test
    @DisplayName("T04-31 回填只更新 STOCK 当日 15:00 行，INDEX 行不动")
    void backfillUpdatesOnlyStockRows() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long stockPk = seedStock(jdbc, "T31ST", "STOCK");
        String stockCode = "T31ST";
        long indexPk = seedStock(jdbc, "T31IDX", "INDEX");
        seedBar(jdbc, stockPk, DAY.atTime(15, 0), "SYNTH-TR-TEST");
        long indexBarPk = seedBar(jdbc, indexPk, DAY.atTime(15, 0), "SYNTH-TR-TEST");
        seedIssue(jdbc, stockCode, "20300102");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.dailyBasic("20300102")).thenReturn(turnoverJson(stockCode + ".SH", 3.14));
        try {
            int updated = job(jdbc, client, limiter()).backfillTurnover(DAY);
            assertEquals(1, updated, "只更新 1 行 STOCK 日线");
            Map<String, Object> stock = jdbc.queryForMap(
                "SELECT turnover_rate,pit_version FROM quantpf_market_bar WHERE instrument_id=? AND bar_time=?",
                stockPk, DAY.atTime(15, 0));
            assertEquals(3.14, ((Number) stock.get("turnover_rate")).doubleValue(), 1e-9);
            assertNull(stock.get("pit_version"), "覆盖成功后 pit_version 必须归 NULL");
            Map<String, Object> index = jdbc.queryForMap(
                "SELECT turnover_rate,pit_version FROM quantpf_market_bar WHERE pk_id=?", indexBarPk);
            assertNull(index.get("turnover_rate"), "INDEX 行不得写 turnover_rate");
            assertEquals("SYNTH-TR-TEST", index.get("pit_version"), "INDEX 行不得被改");
            System.out.println("EVIDENCE-D1-BACKFILL-1 UPDATED=1 PIT_NULL=true INDEX_UNCHANGED=true");
        } finally {
            cleanup(jdbc, stockPk, stockCode);
            cleanup(jdbc, indexPk, "T31IDX");
        }
    }

    @Test
    @DisplayName("T04-32 同一小时第二次调用本地短路，不发起第二次网络请求")
    void secondCallSameHourIsShortCircuited() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long stockPk = seedStock(jdbc, "T32ST", "STOCK");
        seedBar(jdbc, stockPk, DAY.atTime(15, 0), "SYNTH-TR-TEST");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.dailyBasic(anyString())).thenReturn(turnoverJson("T32ST.SH", 2.5));
        try {
            var job = job(jdbc, client, limiter());
            assertEquals(1, job.backfillTurnover(DAY), "首跑更新 1 行");
            assertEquals(0, job.backfillTurnover(DAY), "同小时第二跑必须本地短路返回 0");
            verify(client, times(1)).dailyBasic(anyString());
            System.out.println("EVIDENCE-D1-BACKFILL-2 SECOND_CALL_ROWS=0 NETWORK_CALLS=1");
        } finally {
            cleanup(jdbc, stockPk, "T32ST");
        }
    }

    @Test
    @DisplayName("T04-33 现存 00:00 口径行也能覆盖，pit_version 归 NULL 且 DQ 置 CLOSED/AVAILABLE")
    void legacyMidnightRowCoveredAndIssueClosed() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long stockPk = seedStock(jdbc, "T33ST", "STOCK");
        seedBar(jdbc, stockPk, LEGACY_DAY.atTime(0, 0), "SYNTH-TR-TEST");
        seedIssue(jdbc, "T33ST", "20300103");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.dailyBasic("20300103")).thenReturn(turnoverJson("T33ST.SH", 1.75));
        try {
            assertEquals(1, job(jdbc, client, limiter()).backfillTurnover(LEGACY_DAY), "00:00 口径行被覆盖");
            Map<String, Object> bar = jdbc.queryForMap(
                "SELECT turnover_rate,pit_version FROM quantpf_market_bar WHERE instrument_id=?",
                stockPk);
            assertEquals(1.75, ((Number) bar.get("turnover_rate")).doubleValue(), 1e-9);
            assertNull(bar.get("pit_version"), "pit_version 必须归 NULL");
            List<Map<String, Object>> issues = jdbc.queryForList(
                "SELECT issue_status,quality_status FROM quantpf_data_quality_issue WHERE issue_code=?",
                "DQ-SYNTH-TR-T33ST-20300103");
            assertEquals(1, issues.size());
            assertEquals("CLOSED", issues.getFirst().get("issue_status"));
            assertEquals("AVAILABLE", issues.getFirst().get("quality_status"));
            System.out.println("EVIDENCE-D1-BACKFILL-3 LEGACY_ROW_UPDATED=1 PIT_NULL=true ISSUE=CLOSED/AVAILABLE");
        } finally {
            cleanup(jdbc, stockPk, "T33ST");
        }
    }

    @Test
    @DisplayName("T04-34 一条 DQ 覆盖两天：补第 1 天仍 OPEN，补第 2 天且无 SYNTH 残留才 CLOSED")
    void issueClosesOnlyWhenNoSynthLeft() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long stockPk = seedStock(jdbc, "T34ST", "STOCK");
        seedBar(jdbc, stockPk, DAY.atTime(15, 0), "SYNTH-TR-TEST");
        seedBar(jdbc, stockPk, LEGACY_DAY.atTime(15, 0), "SYNTH-TR-TEST");
        seedIssue(jdbc, "T34ST", "20300102");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.dailyBasic("20300102")).thenReturn(turnoverJson("T34ST.SH", 3.1));
        when(client.dailyBasic("20300103")).thenReturn(turnoverJson("T34ST.SH", 4.2));
        try {
            assertEquals(1, job(jdbc, client, limiter()).backfillTurnover(DAY), "先补第 1 天");
            assertEquals("OPEN", issueStatus(jdbc, "DQ-SYNTH-TR-T34ST-20300102"),
                "仍有 SYNTH 残留时 DQ 必须保持 OPEN");
            assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_market_bar WHERE instrument_id=? AND pit_version LIKE 'SYNTH-%'",
                Integer.class, stockPk), "此时应剩 1 行合成占位");

            assertEquals(1, job(jdbc, client, limiter()).backfillTurnover(LEGACY_DAY), "再补第 2 天");
            assertEquals("CLOSED", issueStatus(jdbc, "DQ-SYNTH-TR-T34ST-20300102"),
                "无 SYNTH 残留后才允许 CLOSED");
            assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_market_bar WHERE instrument_id=? AND pit_version LIKE 'SYNTH-%'",
                Integer.class, stockPk), "SYNTH 残留必须为 0");
            System.out.println("EVIDENCE-T04-34 DAY1_OPEN=true DAY2_CLOSED=true SYNTH_LEFT=0");
        } finally {
            cleanup(jdbc, stockPk, "T34ST");
        }
    }

    private static String issueStatus(JdbcTemplate jdbc, String issueCode) {
        return jdbc.queryForObject(
            "SELECT issue_status FROM quantpf_data_quality_issue WHERE issue_code=?", String.class, issueCode);
    }
}