package com.quantpf.web.controller;

import com.quantpf.research.context.ContextTokenLedger;
import com.quantpf.research.context.ResearchContextCredentialService;
import com.quantpf.research.data.spi.ResearchContext;
import com.quantpf.web.integration.AgentDataPaths;
import com.quantpf.web.integration.IntegrationErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 研讨取数凭证“按 PCode 同绑定续签”（设计 §6，2026-12-15 落地）。
 *
 * <p>规则（与设计文档、TA 侧交付说明一致）：</p>
 * <ol>
 *   <li>仅当 {@code quantpf.research.context.renew-enabled=true} 时可用（默认关闭）；</li>
 *   <li>必须携带旧凭证 {@code X-QPF-Research-Context}（允许已过期，但签名/受众有效且未被作废）；</li>
 *   <li><b>只允许同绑定续签</b>：pCode/grantId/environment/asOf/analysisDate 必须与旧凭证完全一致；</li>
 *   <li>同一 PCode <b>24 小时内最多续签 3 次</b>；</li>
 *   <li>续签成功立即作废该 PCode 下全部旧 jti，新凭证有效期 6 小时（默认 TTL 360 分钟）。</li>
 * </ol>
 *
 * <p>机器鉴权：沿用 `/api/quant/agent/data/v1/**` 的 TA_PS HMAC + IP 白名单过滤器。</p>
 */
@RestController
@RequestMapping(AgentDataPaths.BASE + "/research-context")
public class ResearchContextRenewController {

    private static final String CODE_RENEW_DISABLED = "RENEW_DISABLED";
    private static final String CODE_INVALID_CONTEXT = "INVALID_RESEARCH_CONTEXT";
    private static final String CODE_RENEW_LIMIT = "RENEW_LIMIT_EXCEEDED";
    private static final String CODE_INVALID_PARAM = "INVALID_PARAM";
    private static final int MAX_RENEWALS_PER_24H = 3;
    private static final Duration WINDOW = Duration.ofHours(24);

    private final ResearchContextCredentialService credentials;
    private final ContextTokenLedger ledger;
    private final IntegrationErrorWriter errors;
    private final boolean renewEnabled;

    public ResearchContextRenewController(ResearchContextCredentialService credentials,
                                          ContextTokenLedger ledger,
                                          IntegrationErrorWriter errors,
                                          @Value("${quantpf.research.context.renew-enabled:false}")
                                          boolean renewEnabled) {
        this.credentials = credentials;
        this.ledger = ledger;
        this.errors = errors;
        this.renewEnabled = renewEnabled;
    }

    /** 续签请求体（与首签参数一一对应，不允许换绑定）。 */
    public record RenewRequest(String pCode, String grantId, String environment, String asOf,
                               String analysisDate) {
    }

    @PostMapping("/renew")
    public ResponseEntity<Map<String, Object>> renew(@RequestBody(required = false) RenewRequest body,
                                                     HttpServletRequest request) {
        String requestId = request.getHeader("X-Request-Id");
        if (request.getAttribute(AgentDataPaths.VERIFIED_ATTRIBUTE) == null) {
            return errors.write(401, AgentDataPaths.SCHEMA_VERSION, "UNAUTHORIZED", "缺少验签结果", false, requestId);
        }
        if (!renewEnabled || !credentials.enabled()) {
            return errors.write(403, AgentDataPaths.SCHEMA_VERSION, CODE_RENEW_DISABLED,
                "续签未启用或凭证密钥未配置", false, requestId);
        }
        String oldToken = request.getHeader(ResearchContext.HEADER);
        if (oldToken == null || oldToken.isBlank()) {
            return errors.write(400, AgentDataPaths.SCHEMA_VERSION, CODE_INVALID_PARAM,
                "续签必须携带旧凭证请求头 " + ResearchContext.HEADER, false, requestId);
        }
        ResearchContextCredentialService.VerifiedContext old;
        try {
            old = credentials.verifyForRenew(oldToken);
        } catch (ResearchContextCredentialService.InvalidContextException ex) {
            return errors.write(403, AgentDataPaths.SCHEMA_VERSION, CODE_INVALID_CONTEXT, ex.getMessage(),
                false, requestId);
        }
        if (body == null || blank(body.pCode()) || blank(body.grantId()) || blank(body.asOf())
            || blank(body.analysisDate())) {
            return errors.write(400, AgentDataPaths.SCHEMA_VERSION, CODE_INVALID_PARAM,
                "pCode/grantId/asOf/analysisDate 必填", false, requestId);
        }
        // 环境不写死 TEST：缺省沿用旧凭证的环境（正式/UAT/PROD 同理），填写时必须与旧凭证一致。
        String environment = blank(body.environment()) ? old.environment() : body.environment().trim();
        if (!old.pCode().equals(body.pCode().trim())
            || !old.grantId().equals(body.grantId().trim())
            || !old.environment().equals(environment)
            || !old.asOf().equals(body.asOf().trim())
            || !old.analysisDate().equals(body.analysisDate().trim())) {
            return errors.write(400, AgentDataPaths.SCHEMA_VERSION, CODE_INVALID_PARAM,
                "续签只允许同绑定：不得更换 pCode/grantId/environment/asOf/analysisDate", false, requestId);
        }
        int used = ledger.countRenewals(body.pCode().trim(), Instant.now().minus(WINDOW));
        if (used >= MAX_RENEWALS_PER_24H) {
            return errors.write(429, AgentDataPaths.SCHEMA_VERSION, CODE_RENEW_LIMIT,
                "同一 PCode 24 小时内最多续签 " + MAX_RENEWALS_PER_24H + " 次", false, requestId);
        }
        // 先作废旧 jti（含同 PCode 全部历史），再签发新凭证；两步都在同一请求内完成。
        ledger.revokeAll(body.pCode().trim());
        var issued = credentials.renew(body.pCode().trim(), body.grantId().trim(), environment,
            body.asOf().trim(), body.analysisDate().trim());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("header", ResearchContext.HEADER);
        data.put("token", issued.token());
        data.put("expiresAt", issued.expiresAt().toString());
        data.put("tokenLength", issued.token().length());
        data.put("renewalsUsed", used + 1);
        data.put("renewalsLimit", MAX_RENEWALS_PER_24H);
        return ResponseEntity.ok(Map.of("schemaVersion", AgentDataPaths.SCHEMA_VERSION, "ok", true, "data", data));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
