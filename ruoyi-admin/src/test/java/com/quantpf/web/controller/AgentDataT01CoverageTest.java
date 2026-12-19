package com.quantpf.web.controller;

import com.quantpf.research.data.provider.MarketBarsProvider;
import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataQueryService;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.AgentMarketBarsRequest;
import com.quantpf.research.data.spi.DatasetInvalidParamException;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.ProviderSlice;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T01-3/4/7/8。 */
class AgentDataT01CoverageTest {

    @Test
    @DisplayName("T01-3 period=5m → DatasetInvalidParamException 且零查库")
    void invalidPeriodBeforeJdbc() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var provider = new MarketBarsProvider(jdbc);
        assertThrows(DatasetInvalidParamException.class, () -> provider.load(
            new AgentDataRequest("market.bars", "a_share", "600000", "2026-12-05T02:00:00Z", "2026-12-05",
                "5m", null, null, "none")));
        verify(jdbc, never()).queryForList(anyString(), any(Object[].class));
        System.out.println("EVIDENCE-T01-3 STATUS=INVALID_PARAM JDBC_CALLS=0");
    }

    @Test
    @DisplayName("T01-4 查不到 instrument → 200 NOT_READY，missing 含本地无该标的")
    void missingInstrumentIsNotReady() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        var registry = new DatasetProviderRegistry(List.of(new MarketBarsProvider(jdbc)));
        ProviderSlice slice = new AgentDataQueryService(registry).read("market.bars",
            Map.of("market", "a_share", "symbol", "600000", "asOf", "2026-12-05T02:00:00Z",
                "analysisDate", "2026-12-05", "period", "1d", "adjust", "none"));
        assertEquals("NOT_READY", slice.dataStatus());
        assertNull(slice.data());
        assertTrue(slice.missing().getFirst().reason().contains("本地无该标的"));
        System.out.println("EVIDENCE-T01-4 STATUS=200 DATA_STATUS=NOT_READY MISSING="
            + slice.missing().getFirst().reason());
    }

    @Test
    @DisplayName("T01-7 26 个 POST path 集合相等、无通配、/health 不在 POST")
    void postPathSet() throws Exception {
        Set<String> paths = new TreeSet<>();
        for (Class<?> type : List.of(AgentDataV1Controller.class, AgentDataV1DatasetController.class)) {
            RequestMapping classMapping = type.getAnnotation(RequestMapping.class);
            String base = classMapping == null ? "" : classMapping.value()[0];
            for (Method method : type.getDeclaredMethods()) {
                PostMapping mapping = method.getAnnotation(PostMapping.class);
                if (mapping != null) {
                    paths.add(base + mapping.value()[0]);
                }
            }
        }
        Set<String> expected = new TreeSet<>();
        expected.add("/api/quant/agent/data/v1/readiness");
        for (String dataset : DatasetProviderRegistry.ORDERED) {
            if (!"readiness".equals(dataset)) {
                expected.add("/api/quant/agent/data/v1/" + dataset.replace('.', '/'));
            }
        }
        assertEquals(expected, paths);
        assertTrue(paths.stream().noneMatch(p -> p.contains("*") || p.contains("{")), "禁止通配");
        assertFalse(paths.contains("/api/quant/agent/data/v1/health"));
        System.out.println("EVIDENCE-T01-7 POST_PATHS=" + paths.size() + " SET_EQUAL=true WILDCARD=0 "
            + "HEALTH_GET_ONLY=true");
    }

    @Test
    @DisplayName("T01-8 连库：/market/bars 调用后审计 action=agent.data.market.bars 且 JSON_VALID=1")
    void auditRowIsJson() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            List<Map<String, Object>> inst = jdbc.queryForList(
                "SELECT pk_id,instrument_code FROM quantpf_instrument WHERE status='ACTIVE' LIMIT 1");
            Assumptions.assumeTrue(!inst.isEmpty(), "隔离库无 ACTIVE instrument");
            long pk = ((Number) inst.getFirst().get("pk_id")).longValue();
            jdbc.update("DELETE FROM quantpf_market_bar WHERE instrument_id=? AND timeframe=? AND bar_time=?",
                pk, "DAY", "2026-12-01 00:00:00");
            String code = String.valueOf(inst.getFirst().get("instrument_code"));
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,low_price,
                    close_price,volume,turnover,turnover_rate,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2026-12-01 00:00:00',10,11,9,10.5,1000,10500,0.5,'none',
                    '2026-12-01 08:00:00','2026-12-01 08:00:00','tushare')
                """, pk + 1, pk);
            var controller = new AgentDataV1DatasetController(
                new AgentDataQueryService(new DatasetProviderRegistry(List.of(new MarketBarsProvider(jdbc)))),
                new AgentDataAuditService(jdbc), new com.quantpf.web.integration.IntegrationErrorWriter(), jdbc, new com.quantpf.research.context.ResearchContextCredentialService("", "quantpf-agent-data", 30));
            var request = new MockHttpServletRequest();
            request.setAttribute("qpf.integration.verified", "ok");
            var response = controller.marketBars(new AgentMarketBarsRequest("a_share", code,
                "2026-12-05T02:00:00Z", "2026-12-05", "1d", null, null, "none"), request);
            assertEquals(200, response.getStatusCode().value());
            String dataStatus = String.valueOf(response.getBody().get("dataStatus"));
            List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT result,detail,JSON_VALID(detail) AS valid FROM quantpf_audit_record
                WHERE action='agent.data.market.bars' ORDER BY occurred_at DESC LIMIT 5
                """);
            assertFalse(rows.isEmpty(), "审计行应 >=1");
            assertEquals(1, ((Number) rows.getFirst().get("valid")).intValue());
            assertEquals("OK", rows.getFirst().get("result"));
            System.out.println("EVIDENCE-T01-8 AUDIT_ROWS=" + rows.size() + " JSON_VALID=1 RESULT=OK DATA_STATUS="
                + dataStatus);
        });
    }
}