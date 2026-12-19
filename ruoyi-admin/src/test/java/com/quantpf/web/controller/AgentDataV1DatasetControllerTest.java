package com.quantpf.web.controller;

import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataGenericRequest;
import com.quantpf.research.data.spi.AgentDataQueryService;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.web.integration.IntegrationErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** T01-1/5：25 个数据接口直调（占位 → 503；真实空实现 → 200 NOT_READY）。 */
class AgentDataV1DatasetControllerTest {

    private static List<AgentDatasetProvider> all26() throws Exception {
        List<AgentDatasetProvider> beans = new ArrayList<>();
        for (String dataset : DatasetProviderRegistry.ORDERED) {
            StringBuilder sb = new StringBuilder();
            for (String part : dataset.split("[.-]")) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
            Class<?> type = Class.forName("com.quantpf.research.data.provider." + sb + "Provider");
            Object bean;
            try {
                bean = type.getDeclaredConstructor(JdbcTemplate.class).newInstance(mock(JdbcTemplate.class));
            } catch (NoSuchMethodException ex) {
                bean = type.getDeclaredConstructor().newInstance();
            }
            beans.add((AgentDatasetProvider) bean);
        }
        return beans;
    }

    private static AgentDataV1DatasetController controller(List<AgentDatasetProvider> beans) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
            .thenReturn(List.of());
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        return new AgentDataV1DatasetController(new AgentDataQueryService(new DatasetProviderRegistry(beans)),
            new AgentDataAuditService(jdbc), new IntegrationErrorWriter(), jdbc, new com.quantpf.research.context.ResearchContextCredentialService("", "quantpf-agent-data", 30));
    }

    private static MockHttpServletRequest signed() {
        var request = new MockHttpServletRequest();
        request.setAttribute("qpf.integration.verified", "ok");
        request.addHeader("X-Request-Id", "t");
        return request;
    }

    private static AgentDataGenericRequest generic() {
        var body = new AgentDataGenericRequest();
        body.setMarket("a_share");
        body.setSymbol("600000");
        body.setAsOf("2026-12-05T02:00:00Z");
        body.setAnalysisDate("2026-12-05");
        return body;
    }

    @Test
    @DisplayName("T01-1 25 个数据接口 POST 全部 200 + ok=true + NOT_READY（非 404/405/500）")
    void everyDatasetPathIs200() throws Exception {
        var controller = controller(all26());
        var methods = new ArrayList<Method>();
        for (Method method : AgentDataV1DatasetController.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(org.springframework.web.bind.annotation.PostMapping.class)) {
                methods.add(method);
            }
        }
        assertEquals(25, methods.size());
        for (Method method : methods) {
            Object argument = method.getParameterTypes()[0] == com.quantpf.research.data.spi.AgentMarketBarsRequest.class
                ? new com.quantpf.research.data.spi.AgentMarketBarsRequest("a_share", "600000",
                "2026-12-05T02:00:00Z", "2026-12-05", "1d", null, null, "none") : generic();
            ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) method.invoke(
                controller, argument, signed());
            assertEquals(200, response.getStatusCode().value(), method.getName());
            assertEquals(Boolean.TRUE, response.getBody().get("ok"), method.getName());
            assertEquals("NOT_READY", response.getBody().get("dataStatus"), method.getName());
        }
        System.out.println("EVIDENCE-T01-1 PATHS=" + methods.size() + " ALL_200=true");
    }

    @Test
    @DisplayName("T01-5 占位 provider（未注册 bean）→ 503 + retryable=true + 含未实现")
    void placeholderIs503() throws Exception {
        var beans = all26();
        beans.removeIf(bean -> "news.ticker".equals(bean.datasetName()));
        var controller = controller(beans);
        Method method = null;
        for (Method candidate : AgentDataV1DatasetController.class.getDeclaredMethods()) {
            if (candidate.getName().equals("newsTicker")) {
                method = candidate;
            }
        }
        ResponseEntity<Map<String, Object>> response = (ResponseEntity<Map<String, Object>>) method.invoke(
            controller, generic(), signed());
        assertEquals(503, response.getStatusCode().value());
        assertEquals(Boolean.FALSE, response.getBody().get("ok"));
        String message = String.valueOf(((Map<?, ?>) response.getBody().get("error")).get("message"));
        assertTrue(message.contains("未实现"), message);
        assertEquals(true, ((Map<?, ?>) response.getBody().get("error")).get("retryable"));
        System.out.println("EVIDENCE-T01-5 STATUS=503 MSG=" + message);
    }
}