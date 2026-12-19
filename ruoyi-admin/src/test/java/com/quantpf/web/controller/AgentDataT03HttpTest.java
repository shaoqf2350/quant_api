package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataQueryService;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.provider.MarketContextProvider;
import com.quantpf.research.data.provider.MarketCorporateActionsProvider;
import com.quantpf.web.integration.IntegrationErrorWriter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T03-5/6/7：HTTP 层窗口透传、D5 六键、未知基准 400。 */
class AgentDataT03HttpTest {

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    private static MockMvc mvc(DataSource ds) {
        var jdbc = new JdbcTemplate(ds);
        var controller = new AgentDataV1DatasetController(
            new AgentDataQueryService(new DatasetProviderRegistry(List.of(new MarketContextProvider(jdbc),
                new MarketCorporateActionsProvider(jdbc)))), new AgentDataAuditService(jdbc),
            new IntegrationErrorWriter(), jdbc, new com.quantpf.research.context.ResearchContextCredentialService("", "quantpf-agent-data", 30));
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("T03-5 HTTP 窗口透传：startDate/endDate 到 provider，只返 1 条")
    void windowPassthrough() throws Exception {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
        Assumptions.assumeTrue(instrument != null, "无 instrument");
        String code = jdbc.queryForObject(
            "SELECT instrument_code FROM quantpf_instrument WHERE pk_id=?", String.class, instrument);
        long pk = new Snowflake(14, 6).nextId();
        try {
            for (int i = 0; i < 2; i++) {
                jdbc.update("""
                    INSERT INTO quantpf_corporate_action(pk_id,instrument_id,action_type,action_code,effective_date,
                        record_date,pay_date,available_at,status,version,create_time,update_time)
                    VALUES (?,?,'DIVIDEND',?,?,'2026-06-01','2026-06-10','2026-06-01 08:00:00','VERIFIED',1,
                        UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """, pk + i, instrument, "T" + i, i == 0 ? "2026-06-01" : "2027-06-01");
            }
            mvc(ds).perform(post("/api/quant/agent/data/v1/market/corporate-actions")
                    .requestAttr("qpf.integration.verified", "ok")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"market\":\"a_share\",\"symbol\":\"" + code
                        + "\",\"asOf\":\"2026-12-05T00:00:00Z\",\"analysisDate\":\"2026-12-05\","
                        + "\"startDate\":\"2026-01-01\",\"endDate\":\"2026-12-31\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actions.length()").value(1));
            System.out.println("EVIDENCE-T03-5 WINDOW_FROM=2026-01-01 ROWS=1 PROOF=HTTP");
        } finally {
            jdbc.update("DELETE FROM quantpf_corporate_action WHERE pk_id IN (?,?)", pk, pk + 1);
        }
    }

    @Test
    @DisplayName("T03-6 D5 六键 + benchmark 对象")
    void contextKeys() throws Exception {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long idx = new Snowflake(14, 7).nextId();
        long stock = idx + 10;
        String stockCode = "99900" + (stock % 1000);
        var idxRows = jdbc.queryForList("SELECT pk_id FROM quantpf_instrument WHERE instrument_code='000300' "
            + "AND exchange_code='SSE' AND asset_class='INDEX' AND status='ACTIVE' LIMIT 1");
        Long existingIdx = idxRows.isEmpty() ? null : ((Number) idxRows.getFirst().get("pk_id")).longValue();
        long benchmarkPk = existingIdx != null ? existingIdx : idx;
        try {
            jdbc.update("""
                INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                    exchange_code,instrument_name,currency,status,created_at,updated_at)
                VALUES (?,?,?,'STOCK','CN_STOCK','STOCK','SSE','T03个股','CNY','ACTIVE',UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3))
                """, stock, stock, stockCode);
            if (existingIdx == null) {
                jdbc.update("""
                    INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                        exchange_code,instrument_name,currency,status,created_at,updated_at)
                    VALUES (?,?,'000300','INDEX','CN_STOCK','INDEX','SSE','沪深300','CNY','ACTIVE',UTC_TIMESTAMP(3),
                        UTC_TIMESTAMP(3))
                    """, idx, idx);
            }
            insertBar(jdbc, idx + 1, benchmarkPk, "2030-01-02", "100");
            insertBar(jdbc, idx + 2, benchmarkPk, "2030-01-03", "110");
            insertBar(jdbc, idx + 3, stock, "2030-01-02", "10");
            insertBar(jdbc, idx + 4, stock, "2030-01-03", "11");
            mvc(ds).perform(post("/api/quant/agent/data/v1/market/context")
                    .requestAttr("qpf.integration.verified", "ok")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"market\":\"a_share\",\"symbol\":\"" + stockCode
                        + "\",\"asOf\":\"2030-01-05T00:00:00Z\",\"analysisDate\":\"2030-01-05\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.keys()").value(org.hamcrest.Matchers.containsInAnyOrder(
                    "benchmark", "sector", "symbolReturns", "excessReturns", "breadth", "volatility")))
                .andExpect(jsonPath("$.data.benchmark.code").value("000300"))
                .andExpect(jsonPath("$.data.benchmark.returns").isNumber());
            System.out.println("EVIDENCE-T03-6 KEYS=6 BENCHMARK_IS_OBJECT=true");
        } finally {
            // 只删本次插入的 4 根 bar，禁止按 instrument_id 批量删（会抹掉库里既有样本）
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id IN (?,?,?,?)", idx + 1, idx + 2, idx + 3, idx + 4);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", stock);
            if (existingIdx == null) {
                jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", idx);
            }
        }
    }

    @Test
    @DisplayName("T03-7 benchmark=999999 本地无 → 400 INVALID_PARAM")
    void unknownBenchmark() throws Exception {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long stock = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' LIMIT 1",
            Long.class);
        String stockCode = jdbc.queryForObject(
            "SELECT instrument_code FROM quantpf_instrument WHERE pk_id=?", String.class, stock);
        mvc(ds).perform(post("/api/quant/agent/data/v1/market/context")
                .requestAttr("qpf.integration.verified", "ok")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"market\":\"a_share\",\"symbol\":\"" + stockCode
                    + "\",\"asOf\":\"2026-12-05T00:00:00Z\",\"analysisDate\":\"2026-12-05\","
                    + "\"benchmark\":\"999999\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("INVALID_PARAM"));
        System.out.println("EVIDENCE-T03-7 HTTP=400 CODE=INVALID_PARAM");
    }

    private static void insertBar(JdbcTemplate jdbc, long pk, long instrument, String date, String close) {
        jdbc.update("""
            INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,low_price,
                close_price,volume,turnover,adjust_flag,available_at,created_at,source)
            VALUES (?,?,'DAY',?,?,?,?,?,100,150,'none',?,?,'tushare')
            """, pk, instrument, date + " 00:00:00", close, close, close, close,
            date + " 08:00:00", date + " 08:00:00");
    }
}