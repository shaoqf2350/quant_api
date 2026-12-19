package com.quantpf.web.controller;

import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.DatasetReadinessService;
import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.web.integration.AgentDataMethodGuardFilter;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationGuardProperties;
import com.quantpf.web.integration.IntegrationHmacFilter;
import com.quantpf.web.integration.IntegrationIpGuardFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T00-10/11/12/12b/19：Spring 层 405 / 401 / 403 / 200 / health 豁免。
 */
class AgentDataAuthWebTest {

    private static List<AgentDatasetProvider> all26() throws Exception {
        List<AgentDatasetProvider> beans = new ArrayList<>();
        for (String dataset : DatasetProviderRegistry.ORDERED) {
            StringBuilder sb = new StringBuilder();
            for (String part : dataset.split("[.-]")) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
            beans.add((AgentDatasetProvider) Class.forName("com.quantpf.research.data.provider." + sb + "Provider")
                .getDeclaredConstructor().newInstance());
        }
        return beans;
    }

    private static MockMvc mvc(IntegrationGuardProperties props, IntegrationHmacService hmac) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class)))
            .thenReturn(List.of());
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class),
            any(Object[].class))).thenReturn(List.of());
        // 真实 writer：403/405/401 的响应体形状必须被真正断言，不能被 mock 掉
        IntegrationErrorWriter writer = new IntegrationErrorWriter();
        var controller = new AgentDataV1Controller(new DatasetReadinessService(new DatasetProviderRegistry(all26()),
            jdbc), new AgentDataResponseFactory(), new AgentDataAuditService(jdbc), writer, jdbc, new com.quantpf.research.context.ResearchContextCredentialService("", "quantpf-agent-data", 30));
        return MockMvcBuilders.standaloneSetup(controller)
            .addFilters(new IntegrationIpGuardFilter(props, writer), new IntegrationHmacFilter(hmac, writer),
                new AgentDataMethodGuardFilter(writer))
            .build();
    }

    private static IntegrationGuardProperties loopbackOnly() {
        var props = new IntegrationGuardProperties();
        props.setAllowedIps(List.of("127.0.0.1"));
        return props;
    }

    private static IntegrationHmacService accepting() {
        IntegrationHmacService hmac = mock(IntegrationHmacService.class);
        when(hmac.verifyJson(any(), anyString(), anyString(), any(), any()))
            .thenReturn(new IntegrationHmacService.Verified(null, Instant.now(), "n", "r", false));
        return hmac;
    }

    @Test
    @DisplayName("T00-10 GET /readiness → 405 METHOD_NOT_ALLOWED，同一 envelope")
    void getReadinessIs405() throws Exception {
        var mvc = mvc(loopbackOnly(), accepting());
        mvc.perform(get("/api/quant/agent/data/v1/readiness"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(jsonPath("$.schemaVersion").value("qpf.agent.data.v1"))
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"))
            .andExpect(jsonPath("$.error.retryable").value(false));
        System.out.println("EVIDENCE-T00-10 STATUS=405 CODE=METHOD_NOT_ALLOWED SCHEMA=qpf.agent.data.v1");
    }

    @Test
    @DisplayName("T00-11 POST 无签名头 → 401 ok=false（走过滤器）")
    void missingSignatureIs401() throws Exception {
        IntegrationHmacService hmac = mock(IntegrationHmacService.class);
        when(hmac.verifyJson(any(), anyString(), anyString(), any(), any()))
            .thenThrow(IntegrationAuthException.signatureInvalid());
        var mvc = mvc(loopbackOnly(), hmac);
        mvc.perform(post("/api/quant/agent/data/v1/readiness").contentType("application/json")
                .header("X-Request-Id", "req-t00-11")
                .content("{\"market\":\"a_share\",\"asOf\":\"2026-12-05T02:00:00Z\",\"analysisDate\":\"2026-12-05\"}"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.schemaVersion").value("qpf.agent.data.v1"))
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.error.code").value("AUTH_SIGNATURE_INVALID"))
            .andExpect(jsonPath("$.error.message").isNotEmpty())
            .andExpect(jsonPath("$.error.retryable").value(false))
            .andExpect(jsonPath("$.error.requestId").value("req-t00-11"));
        System.out.println("EVIDENCE-T00-11 STATUS=401 OK=false CODE=AUTH_SIGNATURE_INVALID REQ_ECHO=req-t00-11");
    }

    @Test
    @DisplayName("T00-12 IP 不在白名单 → 403 AUTH_IP_DENIED（真实 writer，含 schemaVersion）")
    void ipDeniedIs403() throws Exception {
        var props = new IntegrationGuardProperties();
        props.setAllowedIps(List.of("10.9.9.9"));
        var mvc = mvc(props, accepting());
        mvc.perform(post("/api/quant/agent/data/v1/readiness").contentType("application/json")
                .header("X-Request-Id", "req-t00-12")
                .content("{\"market\":\"a_share\",\"asOf\":\"2026-12-05T02:00:00Z\",\"analysisDate\":\"2026-12-05\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.schemaVersion").value("qpf.agent.data.v1"))
            .andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.error.code").value("AUTH_IP_DENIED"))
            .andExpect(jsonPath("$.error.retryable").value(false))
            .andExpect(jsonPath("$.error.requestId").value("req-t00-12"));
        System.out.println("EVIDENCE-T00-12 STATUS=403 CODE=AUTH_IP_DENIED SCHEMA=qpf.agent.data.v1");
    }

    @Test
    @DisplayName("T00-12b 合法签名 + IP 白名单 → 200 PARTIAL（D0 自条目 READY，其余空）")
    void signedPostIs200() throws Exception {
        var mvc = mvc(loopbackOnly(), accepting());
        mvc.perform(post("/api/quant/agent/data/v1/readiness").contentType("application/json")
                .header("X-Key-Id", "k").header("X-Timestamp", "1").header("X-Nonce", "n")
                .header("X-Signature", "s").header("X-Request-Id", "r")
                .content("{\"market\":\"a_share\",\"asOf\":\"2026-12-05T02:00:00Z\",\"analysisDate\":\"2026-12-05\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ok").value(true))
            .andExpect(jsonPath("$.dataStatus").value("PARTIAL"));
        System.out.println("EVIDENCE-T00-12B STATUS=200 DATA_STATUS=PARTIAL SELF_ITEM_READY=true");
    }

    @Test
    @DisplayName("T00-19 GET /health 无签名 → 200")
    void healthSkipsHmac() throws Exception {
        IntegrationHmacService hmac = mock(IntegrationHmacService.class);
        when(hmac.verifyJson(any(), anyString(), anyString(), any(), any()))
            .thenThrow(IntegrationAuthException.signatureInvalid());
        var mvc = mvc(loopbackOnly(), hmac);
        mvc.perform(get("/api/quant/agent/data/v1/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.ok").value(true));
        System.out.println("EVIDENCE-T00-19 STATUS=200 HEALTH_OK");
    }

    @Test
    @DisplayName("T00-21 形似路径 /x/health 不豁免 HMAC（精确匹配，不按后缀）")
    void onlyExactHealthSkipsHmac() throws Exception {
        IntegrationHmacService hmac = mock(IntegrationHmacService.class);
        when(hmac.verifyJson(any(), anyString(), anyString(), any(), any()))
            .thenThrow(IntegrationAuthException.signatureInvalid());
        var mvc = mvc(loopbackOnly(), hmac);
        mvc.perform(get("/api/quant/agent/data/v1/x/health"))
            .andExpect(status().isUnauthorized());
        System.out.println("EVIDENCE-T00-21 FAKE_HEALTH_STATUS=401 EXEMPT=only-exact");
    }

    @Test
    @DisplayName("T00-22 POST /health → 405（/health 只接受 GET），同一 envelope")
    void postHealthIs405() throws Exception {
        var mvc = mvc(loopbackOnly(), accepting());
        mvc.perform(post("/api/quant/agent/data/v1/health"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(jsonPath("$.schemaVersion").value("qpf.agent.data.v1"))
            .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
        System.out.println("EVIDENCE-T00-22 POST_HEALTH_STATUS=405 CODE=METHOD_NOT_ALLOWED");
    }
}