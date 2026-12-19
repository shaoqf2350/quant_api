package com.quantpf.web.controller;

import com.quantpf.research.context.ResearchContextCredentialService;
import com.quantpf.research.data.provider.NewsAnnouncementsProvider;
import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataGenericRequest;
import com.quantpf.research.data.spi.AgentDataQueryService;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.ResearchContext;
import com.quantpf.research.message.cninfo.CninfoPilotProperties;
import com.quantpf.research.message.cninfo.MessageSourcePolicyService;
import com.quantpf.web.integration.IntegrationErrorWriter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D7 四跳之第 ④ 跳：真实 HTTP 控制器 + 真实库 + 真实凭证服务（不连 Dify/TA，不走 HMAC）。
 *
 * <p>依赖 {@code QPF_RESEARCH_ACCEPTANCE_JDBC}；未设置跳过。</p>
 */
class NewsAnnouncementsD7IntegrationTest {

    private static final String AS_OF = "2026-12-15T07:00:00Z";
    private static final String SECRET = "it-secret-0123456789abcdef";

    private JdbcTemplate jdbc() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未设置 QPF_RESEARCH_ACCEPTANCE_JDBC，跳过");
        return new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
    }

    @Test
    void d7ReturnsAnnouncementsWhenEgressEnabledAndTokenValid() {
        JdbcTemplate jdbc = jdbc();
        CninfoPilotProperties pilot = new CninfoPilotProperties();
        pilot.setResearchEgressEnabled(true);
        pilot.setDisplayEnabled(true);
        NewsAnnouncementsProvider provider =
            new NewsAnnouncementsProvider(jdbc, 5, pilot, new MessageSourcePolicyService(jdbc));
        var controller = new AgentDataV1DatasetController(
            new AgentDataQueryService(new DatasetProviderRegistry(List.of(provider))),
            new AgentDataAuditService(jdbc), new IntegrationErrorWriter(), jdbc,
            new ResearchContextCredentialService(SECRET, "quantpf-agent-data", 30));

        var request = new MockHttpServletRequest();
        request.setAttribute("qpf.integration.verified", "ok");
        // 无凭证：D7 只能返回人工消息，绝不能出现来源公告（docId 为已知来源 msg_code 时判失败）
        var without = controller.newsAnnouncements(generic(), request);
        assertEquals(200, without.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> legacyData = (Map<String, Object>) without.getBody().get("data");
        if (legacyData != null) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> legacyItems = (List<Map<String, Object>>) legacyData.get("items");
            if (legacyItems != null) {
                assertTrue(legacyItems.stream().noneMatch(i -> "2026121501037961344".equals(i.get("docId"))
                        || "2026121501035826048".equals(i.get("docId"))),
                    "无凭证时不应返回来源公告：" + legacyItems);
            }
        }

        // 带有效凭证：返回真实公告 docId
        var service = new ResearchContextCredentialService(SECRET, "quantpf-agent-data", 30);
        String token = service.issue("PCODE-IT", "grant-it", "TEST", AS_OF, "2026-12-15").token();
        request.addHeader(ResearchContext.HEADER, token);
        var with = controller.newsAnnouncements(generic(), request);
        assertEquals(200, with.getStatusCode().value());
        assertEquals("READY", with.getBody().get("dataStatus"), String.valueOf(with.getBody()));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) with.getBody().get("data");
        assertTrue(((Number) data.get("total")).intValue() > 0, "应返回真实公告");

        // 篡改凭证 → 403
        var tampered = new MockHttpServletRequest();
        tampered.setAttribute("qpf.integration.verified", "ok");
        tampered.addHeader(ResearchContext.HEADER, token.substring(0, token.length() - 2) + "XX");
        assertEquals(403, controller.newsAnnouncements(generic(), tampered).getStatusCode().value());
    }

    private static AgentDataGenericRequest generic() {
        var request = new AgentDataGenericRequest();
        request.setMarket("a_share");
        request.setSymbol("600519");
        request.setAsOf(AS_OF);
        request.setAnalysisDate("2026-12-15");
        return request;
    }
}
