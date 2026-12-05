package com.quantpf.research.data.tushare;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * R7-1 补充验收：tsCode → instrument 解析必须带交易所与 asset_class，
 * 否则 000001.SH（上证指数）会命中 000001 的 SZSE 个股，行情被写到错标的上。
 */
class CollectorJobResolveTest {

    private static JdbcTemplate jdbc() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
    }

    @Test
    @DisplayName("R7-1 解析按 exchange + asset_class 精确匹配；同码不同所不得串号")
    void resolveByExchange() {
        JdbcTemplate jdbc = jdbc();
        CollectorJob job = new CollectorJob(new CollectorProperties(), null, null, null, null, jdbc, null);

        Long sse = job.resolveInstrument("600000.SH");
        assertNotNull(sse, "600000.SH 应命中 SSE 个股");
        assertEquals("SSE", jdbc.queryForObject(
            "SELECT exchange_code FROM quantpf_instrument WHERE pk_id=?", String.class, sse));

        assertNull(job.resolveInstrument("000001.SH"), "000001.SH 是上证指数，库中无 SSE 个股，不得落到 SZSE");
        assertNull(job.resolveInstrument("999999.SH"), "不存在标的应返回 null");
        assertNull(job.resolveInstrument(null), "空入参返回 null");

        Long sz = job.resolveInstrument("000001.SZ");
        assertNotNull(sz, "000001.SZ 应命中 SZSE 个股");
        assertEquals("SZSE", jdbc.queryForObject(
            "SELECT exchange_code FROM quantpf_instrument WHERE pk_id=?", String.class, sz));

        System.out.println("EVIDENCE-T04-9 000001.SZ=HIT 000001.SH=null 999999.SH=null PK=" + sz);
        System.out.println("EVIDENCE-R7-1 SSE_PK=" + sse + " COLLISION_BLOCKED=true"
            + " EXCHANGE=" + CollectorJob.exchangeOf("000001.SH"));
    }
}
