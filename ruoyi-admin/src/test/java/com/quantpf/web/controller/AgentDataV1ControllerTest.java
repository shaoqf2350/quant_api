package com.quantpf.web.controller;

import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataReadinessRequest;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.DatasetReadinessService;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T00-5/9/11/13/14/15/16/17：D0 契约形态。 */
class AgentDataV1ControllerTest {

    private static final String ASOF = "2026-12-05T02:00:00Z";

    private static List<AgentDatasetProvider> all26(java.util.function.Function<String,
        AgentDatasetProvider> override) throws Exception {
        List<AgentDatasetProvider> beans = new ArrayList<>();
        for (String dataset : DatasetProviderRegistry.ORDERED) {
            if (override != null) {
                AgentDatasetProvider custom = override.apply(dataset);
                if (custom != null) {
                    beans.add(custom);
                    continue;
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String part : dataset.split("[.-]")) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
            beans.add((AgentDatasetProvider) Class.forName("com.quantpf.research.data.provider." + sb + "Provider")
                .getDeclaredConstructor().newInstance());
        }
        return beans;
    }

    private static AgentDataV1Controller controller(List<AgentDatasetProvider> beans) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.RowMapper.class),
            org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(List.of());
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.any(org.springframework.jdbc.core.RowMapper.class),
            org.mockito.ArgumentMatchers.any(Object[].class), org.mockito.ArgumentMatchers.any(Object[].class)))
            .thenReturn(List.of());
        var service = new DatasetReadinessService(new DatasetProviderRegistry(beans), jdbc);
        return new AgentDataV1Controller(service, new AgentDataResponseFactory(), new AgentDataAuditService(jdbc),
            new com.quantpf.web.integration.IntegrationErrorWriter(), jdbc, new com.quantpf.research.context.ResearchContextCredentialService("", "quantpf-agent-data", 30));
    }

    private static MockHttpServletRequest signed() {
        var request = new MockHttpServletRequest();
        request.setAttribute("qpf.integration.verified", "ok");
        return request;
    }

    @Test
    @DisplayName("T00-5 POST 26 项、键集合恰好 5 个、无 sourceId、count 全 0")
    void readinessContract() throws Exception {
        var controller = controller(all26(null));
        var response = controller.readiness(new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", null),
            signed());
        assertEquals(200, response.getStatusCode().value());
        Map<String, Object> body = response.getBody();
        assertEquals("qpf.agent.data.v1", body.get("schemaVersion"));
        assertEquals(Boolean.TRUE, body.get("ok"));
        // R24：D0 自条目改为 READY（count=25），其余全空 → 整体为 PARTIAL（不再是 NOT_READY）
        assertEquals("PARTIAL", body.get("dataStatus"));
        assertEquals(ASOF, body.get("asOf"));
        assertEquals("Asia/Shanghai", body.get("marketTimezone"));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) body.get("data");
        assertEquals(Boolean.FALSE, data.get("ready"));
        List<Map<String, Object>> datasets = (List<Map<String, Object>>) data.get("datasets");
        assertEquals(26, datasets.size());
        for (Map<String, Object> item : datasets) {
            assertEquals(Set.of("name", "status", "coverage", "count", "missingReason"), item.keySet());
            // R24：D0 自条目 count=25（覆盖 D1–D25），其余空表为 0
            assertEquals("readiness".equals(item.get("name")) ? 25L : 0L, item.get("count"));
            assertEquals("readiness".equals(item.get("name")) ? "READY" : "NOT_READY", item.get("status"));
            Map<String, Object> coverage = (Map<String, Object>) item.get("coverage");
            assertNull(coverage.get("from"));
            assertTrue("readiness".equals(item.get("name")) || item.get("missingReason") != null);
        }
        System.out.println("EVIDENCE-T00-5 ITEMS=" + datasets.size() + " KEYS=" + datasets.getFirst().keySet());
    }

    @Test
    @DisplayName("T00-11 无验签属性 → 401 ok=false，失败体与成功体同形")
    void unauthorized() throws Exception {
        var response = controller(all26(null))
            .readiness(new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", null),
                new MockHttpServletRequest());
        assertEquals(401, response.getStatusCode().value());
        Map<String, Object> body = response.getBody();
        assertEquals("qpf.agent.data.v1", body.get("schemaVersion"));
        assertEquals(Boolean.FALSE, body.get("ok"));
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) body.get("error");
        assertEquals("UNAUTHORIZED", error.get("code"));
        assertEquals(Set.of("code", "message", "retryable", "requestId"), error.keySet());
        assertEquals(Boolean.FALSE, error.get("retryable"));
        System.out.println("EVIDENCE-T00-11 STATUS=401 OK=false ERROR_KEYS=" + error.keySet());
    }

    @Test
    @DisplayName("T00-20 参数缺失 → 400 INVALID_PARAM，同一 envelope")
    void invalidParam() throws Exception {
        var response = controller(all26(null)).readiness(
            new AgentDataReadinessRequest(null, null, null, null), signed());
        assertEquals(400, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) response.getBody().get("error");
        assertEquals("INVALID_PARAM", error.get("code"));
        assertEquals(Set.of("code", "message", "retryable", "requestId"), error.keySet());
        System.out.println("EVIDENCE-T00-20 STATUS=400 CODE=INVALID_PARAM KEYS=" + error.keySet());
    }

    @Test
    @DisplayName("T00-13 datasets 顺序：news.ticker, market.bars")
    void datasetOrder() throws Exception {
        var response = controller(all26(null)).readiness(
            new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", List.of("news.ticker", "market.bars")),
            signed());
        List<Map<String, Object>> datasets = (List<Map<String, Object>>)
            ((Map<String, Object>) response.getBody().get("data")).get("datasets");
        assertEquals(List.of("news.ticker", "market.bars"), datasets.stream().map(d -> d.get("name")).toList());
        System.out.println("EVIDENCE-T00-13 ORDER=" + datasets.stream().map(d -> d.get("name")).toList());
    }

    @Test
    @DisplayName("T00-14 未知 datasets → 空数组、200、ok=true")
    void unknownDataset() throws Exception {
        var response = controller(all26(null)).readiness(
            new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", List.of("foo.bar")), signed());
        assertEquals(200, response.getStatusCode().value());
        assertEquals(Boolean.TRUE, response.getBody().get("ok"));
        List<Map<String, Object>> datasets = (List<Map<String, Object>>)
            ((Map<String, Object>) response.getBody().get("data")).get("datasets");
        assertEquals(0, datasets.size());
        System.out.println("EVIDENCE-T00-14 ITEMS=0 STATUS=200");
    }

    @Test
    @DisplayName("T00-15 某项 probe 抛异常 → 该项 源头不可用，其余照常，200")
    void probeExceptionIsolated() throws Exception {
        var controller = controller(all26(dataset -> "news.ticker".equals(dataset) ? new BoomProvider() : null));
        var response = controller.readiness(new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", null),
            signed());
        List<Map<String, Object>> datasets = (List<Map<String, Object>>)
            ((Map<String, Object>) response.getBody().get("data")).get("datasets");
        assertEquals(26, datasets.size());
        Map<String, Object> boom = datasets.stream().filter(d -> "news.ticker".equals(d.get("name"))).findFirst()
            .orElseThrow();
        assertTrue(String.valueOf(boom.get("missingReason")).startsWith("源头不可用："));
        System.out.println("EVIDENCE-T00-15 REASON=" + boom.get("missingReason") + " ITEMS=26");
    }

    @Test
    @DisplayName("T00-16 某项 sleep 500ms → 超时且总耗时 <800ms")
    void slowProbeTimesOut() throws Exception {
        var controller = controller(all26(dataset -> "news.ticker".equals(dataset) ? new SlowProvider() : null));
        long start = System.nanoTime();
        var response = controller.readiness(new AgentDataReadinessRequest("a_share", ASOF, "2026-12-05", null),
            signed());
        long ms = (System.nanoTime() - start) / 1_000_000;
        List<Map<String, Object>> datasets = (List<Map<String, Object>>)
            ((Map<String, Object>) response.getBody().get("data")).get("datasets");
        Map<String, Object> slow = datasets.stream().filter(d -> "news.ticker".equals(d.get("name"))).findFirst()
            .orElseThrow();
        assertTrue(String.valueOf(slow.get("missingReason")).contains("超时"));
        assertTrue(ms < 800, "耗时 " + ms + "ms");
        System.out.println("EVIDENCE-T00-16 ELAPSED_MS=" + ms + " REASON=" + slow.get("missingReason"));
    }

    @Test
    @DisplayName("T00-17 GET /health → 200 ok=true version=V1.3.3")
    void health() throws Exception {
        var controller = controller(all26(null));
        Map<String, Object> body = controller.health();
        assertEquals(Boolean.TRUE, body.get("ok"));
        assertEquals("quantpf-agent-data", body.get("service"));
        assertEquals("V1.3.3", body.get("version"));
        System.out.println("EVIDENCE-T00-17 HEALTH=" + body.get("service") + " VERSION=" + body.get("version"));
    }

    static class BoomProvider implements AgentDatasetProvider {
        public String datasetName() {
            return "news.ticker";
        }

        public String datasetRef() {
            return "D6";
        }

        public Set<String> supportedMarkets() {
            return Set.of("a_share");
        }

        public ReadinessProbe probe(ProbeContext context) {
            throw new IllegalStateException("boom");
        }

        public ProviderSlice load(AgentDataRequest request) {
            throw new DatasetNotReadyException("news.ticker", "boom");
        }
    }

    static class SlowProvider extends BoomProvider {
        @Override
        public ReadinessProbe probe(ProbeContext context) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return ReadinessProbe.notReady("slow");
        }
    }
}