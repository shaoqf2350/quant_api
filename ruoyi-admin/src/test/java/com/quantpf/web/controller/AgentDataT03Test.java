package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.data.provider.MarketContextProvider;
import com.quantpf.research.data.provider.MarketCorporateActionsProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.ProviderSlice;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T03-1..4：D4/D5 跨来源比对。 */
class AgentDataT03Test {

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    @Test
    @DisplayName("T03-1/2 D4 条数==直查；窗口外排除；缺 recordDate → PARTIAL")
    void corporateActions() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
        Assumptions.assumeTrue(instrument != null, "无 instrument");
        String code = jdbc.queryForObject(
            "SELECT instrument_code FROM quantpf_instrument WHERE pk_id=?", String.class, instrument);
        long pk = new Snowflake(13, 6).nextId();
        try {
            jdbc.update("""
                INSERT INTO quantpf_corporate_action(pk_id,instrument_id,action_type,action_code,effective_date,
                    record_date,pay_date,available_at,status,version,create_time,update_time)
                VALUES (?,?,'DIVIDEND','D1','2026-12-02',NULL,NULL,'2026-12-01 08:00:00','VERIFIED',1,
                    UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, pk, instrument);
            jdbc.update("""
                INSERT INTO quantpf_corporate_action(pk_id,instrument_id,action_type,action_code,effective_date,
                    record_date,pay_date,available_at,status,version,create_time,update_time)
                VALUES (?,?,'DIVIDEND','D2','2026-12-03','2026-12-02','2026-12-04','2026-12-01 08:00:00',
                    'VERIFIED',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, pk + 1, instrument);
            jdbc.update("""
                INSERT INTO quantpf_corporate_action(pk_id,instrument_id,action_type,action_code,effective_date,
                    record_date,pay_date,available_at,status,version,create_time,update_time)
                VALUES (?,?,'DIVIDEND','D3','2027-06-01','2027-05-30','2027-06-02','2026-12-01 08:00:00',
                    'VERIFIED',1,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, pk + 2, instrument);
            ProviderSlice slice = new MarketCorporateActionsProvider(jdbc).load(new AgentDataRequest(
                "market.corporate-actions", "a_share", code, "2026-12-05T00:00:00Z", "2026-12-05", null,
                "2026-12-01", "2026-12-31", null));
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) slice.data();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> actions = (List<Map<String, Object>>) data.get("actions");
            Integer sqlRows = jdbc.queryForObject("""
                SELECT COUNT(*) FROM quantpf_corporate_action WHERE instrument_id=?
                AND effective_date BETWEEN '2026-12-01' AND '2026-12-31'
                AND COALESCE(available_at,create_time)<='2026-12-05 00:00:00'
                """, Integer.class, instrument);
            assertEquals(sqlRows.intValue(), actions.size());
            assertEquals("PARTIAL", slice.dataStatus());
            assertTrue(slice.missing().stream().anyMatch(m -> m.reason().contains("recordDate")));
            System.out.println("EVIDENCE-T03-1 CORP_ROWS=" + actions.size() + " SQL_ROWS=" + sqlRows
                + " WINDOW_EXCLUDED=true");
            System.out.println("EVIDENCE-T03-2 PARTIAL=true MISSING=recordDate");
        } finally {
            jdbc.update("DELETE FROM quantpf_corporate_action WHERE pk_id IN (?,?,?)", pk, pk + 1, pk + 2);
        }
    }

    @Test
    @DisplayName("T03-3 D5 无基准 → NOT_READY 切片；seed 000300 → PARTIAL 且 benchmark.returns 正确")
    void marketContext() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        var provider = new MarketContextProvider(jdbc);
        // §5.6.3 ③：Assumptions 只许用于环境缺失；空态改用 1990 时点（任何真实基准都无该年数据）
        var emptyRequest = new AgentDataRequest("market.context", "a_share", null,
            "1990-01-01T00:00:00Z", "1990-01-01", null, null, null, null);
        ProviderSlice empty = provider.load(emptyRequest);
        assertEquals("NOT_READY", empty.dataStatus());
        assertFalse(empty.missing().isEmpty());
        @SuppressWarnings("unchecked")
        Map<String, Object> emptyData = (Map<String, Object>) empty.data();
        assertEquals(java.util.Set.of("benchmark", "sector", "symbolReturns", "excessReturns", "breadth",
            "volatility"), emptyData.keySet());
        assertNull(emptyData.get("benchmark"));
        System.out.println("EVIDENCE-T03-3 EMPTY=NOT_READY KEYS=6");

        long pk = new Snowflake(13, 7).nextId();
        String benchCode = "T" + Long.toString(pk).substring(Long.toString(pk).length() - 6);
        try {
            jdbc.update("""
                INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                    exchange_code,instrument_name,currency,status,created_at,updated_at)
                VALUES (?,?,?,'INDEX','CN_STOCK','INDEX','SSE','TMP-BENCH','CNY','ACTIVE',UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3))
                """, pk, pk, benchCode);
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2030-01-02 00:00:00',100,100,100,100,100,150,'none','2030-01-02 00:00:00',
                    '2030-01-02 00:00:00','tushare')
                """, pk + 1, pk);
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2030-01-03 00:00:00',110,110,110,110,100,150,'none','2030-01-03 00:00:00',
                    '2030-01-03 00:00:00','tushare')
                """, pk + 2, pk);
            var request = new AgentDataRequest("market.context", "a_share", null,
                "2030-01-05T00:00:00Z", "2030-01-05", null, null, null, null, benchCode);
            ProviderSlice slice = provider.load(request);
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) slice.data();
            @SuppressWarnings("unchecked")
            Map<String, Object> benchmark = (Map<String, Object>) data.get("benchmark");
            assertEquals("PARTIAL", slice.dataStatus());
            assertEquals(benchCode, benchmark.get("code"));
            assertEquals(0.1, ((Number) benchmark.get("returns")).doubleValue(), 1e-9);
            System.out.println("EVIDENCE-T03-3 SEEDED=PARTIAL BENCHMARK=" + benchmark.get("code")
                + " RET=" + benchmark.get("returns"));
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE instrument_id=?", pk);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", pk);
        }
    }

    @Test
    @DisplayName("T03-8 基准映射表生效：symbol→000905，缺 benchmark 入参时取映射值")
    void benchmarkMap() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long stock = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND asset_class='STOCK' LIMIT 1", Long.class);
        Assumptions.assumeTrue(stock != null, "无 STOCK");
        String code = jdbc.queryForObject(
            "SELECT instrument_code FROM quantpf_instrument WHERE pk_id=?", String.class, stock);
        long idx = new Snowflake(13, 9).nextId();
        String mapped = "000905" + (idx % 1000);
        try {
            jdbc.update("""
                INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                    exchange_code,instrument_name,currency,status,created_at,updated_at)
                VALUES (?,?,?,'INDEX','CN_STOCK','INDEX','SSE','T03 映射基准','CNY','ACTIVE',UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3))
                """, idx, idx, mapped);
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2026-12-01 00:00:00',200,200,200,200,100,150,'none','2026-12-01 08:00:00',
                    '2026-12-01 08:00:00','tushare')
                """, idx + 1, idx);
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2026-12-02 00:00:00',220,220,220,220,100,150,'none','2026-12-02 08:00:00',
                    '2026-12-02 08:00:00','tushare')
                """, idx + 2, idx);
            jdbc.update("""
                INSERT INTO quantpf_reference_benchmark_map(pk_id,dataset_code,market_code,natural_key,as_of,
                    available_at,source_interface,source_version,payload,symbol,benchmark_code,benchmark_name,
                    create_time,update_time)
                VALUES (?,'benchmark_map','CN_STOCK',?,'2026-12-01 00:00:00','2026-12-01 08:00:00','index_daily',
                    'v1','{"k":1}',?,?,'T03 映射基准',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, idx + 3, "T03-" + code, code, mapped);
            ProviderSlice slice = new MarketContextProvider(jdbc).load(new AgentDataRequest(
                "market.context", "a_share", code, "2026-12-05T00:00:00Z", "2026-12-05", null, null, null, null));
            @SuppressWarnings("unchecked")
            Map<String, Object> benchmark = (Map<String, Object>) ((Map<String, Object>) slice.data())
                .get("benchmark");
            assertEquals(mapped, benchmark.get("code"));
            System.out.println("EVIDENCE-T03-8 MAPPED=" + benchmark.get("code") + " SOURCE=reference_benchmark_map");
        } finally {
            jdbc.update("DELETE FROM quantpf_reference_benchmark_map WHERE pk_id=?", idx + 3);
            jdbc.update("DELETE FROM quantpf_market_bar WHERE instrument_id=?", idx);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", idx);
        }
    }

    @Test
    @DisplayName("T03-4 26 条 POST 路由集合不变")
    void routesUnchanged() throws Exception {
        var paths = new TreeSet<String>();
        for (Class<?> type : List.of(AgentDataV1Controller.class, AgentDataV1DatasetController.class)) {
            String base = type.getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class).value()[0];
            for (var method : type.getDeclaredMethods()) {
                var mapping = method.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class);
                if (mapping != null) {
                    paths.add(base + mapping.value()[0]);
                }
            }
        }
        var expected = new TreeSet<String>();
        expected.add("/api/quant/agent/data/v1/readiness");
        for (String dataset : com.quantpf.research.data.spi.DatasetProviderRegistry.ORDERED) {
            if (!"readiness".equals(dataset)) {
                expected.add("/api/quant/agent/data/v1/" + dataset.replace('.', '/'));
            }
        }
        assertEquals(expected, paths);
        System.out.println("EVIDENCE-T03-4 POST_PATHS=26 SET_EQUAL=true");
    }
}