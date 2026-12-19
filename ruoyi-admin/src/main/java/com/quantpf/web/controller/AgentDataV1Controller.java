package com.quantpf.web.controller;

import com.quantpf.research.data.spi.AgentDataAuditService;
import com.quantpf.research.data.spi.AgentDataReadinessRequest;
import com.quantpf.research.data.spi.AgentDataResponseFactory;
import com.quantpf.research.data.spi.DatasetReadinessService;
import com.quantpf.web.integration.AgentDataPaths;
import com.quantpf.web.integration.IntegrationErrorWriter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * D0 数据就绪（{@code POST /readiness}、{@code GET /health}）。
 *
 * <p>契约形态：不用本系统通用 {@code R{code,msg,data}}，成功体带 {@code schemaVersion=qpf.agent.data.v1}，
 * 失败体同形（{@code {schemaVersion, ok:false, error:{code,message,retryable,requestId}}}）。</p>
 *
 * <p>鉴权由 {@code IntegrationIpGuardFilter} + {@code IntegrationHmacFilter} 完成；本节只做兜底：
 * 取不到验签属性即 401，防止过滤器漏注册时端点裸奔。</p>
 *
 * @author QuantPF
 */
@RestController
@RequestMapping(AgentDataPaths.BASE)
public class AgentDataV1Controller {

    private static final String VERSION = "V1.3.3";

    private final DatasetReadinessService service;
    private final AgentDataResponseFactory factory;
    private final AgentDataAuditService audit;
    private final IntegrationErrorWriter errors;
    private final JdbcTemplate jdbc;
    private final com.quantpf.research.context.ResearchContextCredentialService credentials;

    public AgentDataV1Controller(DatasetReadinessService service, AgentDataResponseFactory factory,
                                 AgentDataAuditService audit, IntegrationErrorWriter errors, JdbcTemplate jdbc,
                                 com.quantpf.research.context.ResearchContextCredentialService credentials) {
        this.service = service;
        this.factory = factory;
        this.audit = audit;
        this.errors = errors;
        this.jdbc = jdbc;
        this.credentials = credentials;
    }

    /**
     * 26 项就绪视图。
     *
     * @param body    请求体（market/asOf/analysisDate 必填，datasets 可选）
     * @param request 取验签属性与 {@code X-Request-Id}
     * @return 200 + 公共壳；参数缺失 400 {@code INVALID_PARAM}；未验签 401 {@code UNAUTHORIZED}
     */
    @PostMapping("/readiness")
    public ResponseEntity<Map<String, Object>> readiness(@RequestBody(required = false) AgentDataReadinessRequest body,
                                                         jakarta.servlet.http.HttpServletRequest request) {
        String requestId = request.getHeader("X-Request-Id");
        if (request.getAttribute(AgentDataPaths.VERIFIED_ATTRIBUTE) == null) {
            return errors.write(HttpStatus.UNAUTHORIZED.value(), AgentDataPaths.SCHEMA_VERSION, "UNAUTHORIZED",
                "缺少有效验签上下文", false, requestId);
        }
        if (body == null || blank(body.market()) || blank(body.asOf()) || blank(body.analysisDate())) {
            return errors.write(HttpStatus.BAD_REQUEST.value(), AgentDataPaths.SCHEMA_VERSION, "INVALID_PARAM",
                "market / asOf / analysisDate 均为必填", false, requestId);
        }
        long start = System.nanoTime();
        com.quantpf.research.data.spi.ResearchContext context = null;
        String credential = request.getHeader(com.quantpf.research.data.spi.ResearchContext.HEADER);
        if (credential != null && !credential.isBlank()) {
            try {
                var verified = credentials.verify(credential);
                context = new com.quantpf.research.data.spi.ResearchContext(verified.pCode(), verified.grantId(),
                    verified.environment(), verified.asOf(), verified.analysisDate(), verified.expiresAt());
            } catch (com.quantpf.research.context.ResearchContextCredentialService.InvalidContextException ex) {
                return errors.write(403, AgentDataPaths.SCHEMA_VERSION, "INVALID_RESEARCH_CONTEXT",
                    ex.getMessage(), false, requestId);
            }
        }
        List<DatasetReadinessService.Item> items = service.checkAll(body.datasets(), body.market(), body.asOf(),
            body.analysisDate(), context);
        Instant fetchedAt = Instant.now();
        Map<String, Object> response = factory.readiness(body.asOf(), body.analysisDate(),
            audit.membership(jdbc), items, fetchedAt);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("market", body.market());
        detail.put("asOf", body.asOf());
        detail.put("items", items.size());
        detail.put("dataStatus", response.get("dataStatus"));
        detail.put("elapsedMs", (System.nanoTime() - start) / 1_000_000);
        audit.audit("agent.data.readiness", "OK", detail);
        return ResponseEntity.ok(response);
    }

    /**
     * 健康检查（只收 GET，豁免 HMAC 但不过 IP 白名单）。
     *
     * <p>方法错（如 {@code POST /health}）由 {@code AgentDataMethodGuardFilter} 在进入本方法前拦成
     * 405 契约 envelope，不依赖 handler 级 advice。</p>
     *
     * @return {@code {ok, service, time, version}}
     */
    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("service", "quantpf-agent-data");
        body.put("time", Instant.now().toString());
        body.put("version", VERSION);
        return body;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
