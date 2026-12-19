package com.quantpf.research.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 研讨取数短期凭证（设计 §4.3）。只证明“这次取数属于哪个已批准研讨”，不是身份认证，
 * 不能绕过既有机器认证，也不进入模型上下文或业务审计。
 */
@Service
public class ResearchContextCredentialService {

    private static final Logger LOG = LoggerFactory.getLogger(ResearchContextCredentialService.class);
    private static final String HEADER = "X-QPF-Research-Context";
    private static final String ALG = "HmacSHA256";
    private static final int MAX_TOKEN = 2048;

    private final String secret;
    private final String audience;
    private final Duration ttl;
    private final Clock clock;
    /** 签发台账；为 null 时跳过 jti 作废校验（单测/纯签发场景）。 */
    private final ContextTokenLedger ledger;
    /**
     * 环境固定凭证（2026-12-17 简化鉴权）：TEST / PROD 各一张，长期不变，值由 YAML(env) 注入。
     * 只在当前部署环境匹配时生效；联调/试运行可不再依赖 6 小时动态凭证。
     */
    private final String fixedTokenTest;
    private final String fixedTokenProd;
    private final String fixedEnvironment;
    private final String fixedPCode;
    private final String fixedGrantId;

    @Autowired
    public ResearchContextCredentialService(
            @Value("${quantpf.research.context.secret:}") String secret,
            @Value("${quantpf.research.context.audience:quantpf-agent-data}") String audience,
            @Value("${quantpf.research.context.ttl-minutes:360}") int ttlMinutes,
            ContextTokenLedger ledger,
            @Value("${quantpf.research.context.fixed-token-test:}") String fixedTokenTest,
            @Value("${quantpf.research.context.fixed-token-prod:}") String fixedTokenProd,
            @Value("${quantpf.research.context.fixed-environment:TEST}") String fixedEnvironment,
            @Value("${quantpf.research.context.fixed-p-code:STATIC-TA-PILOT}") String fixedPCode,
            @Value("${quantpf.research.context.fixed-grant-id:STATIC-TA-PILOT}") String fixedGrantId) {
        this(secret == null ? "" : secret.trim(), audience, Duration.ofMinutes(Math.max(1, ttlMinutes)),
            Clock.systemUTC(), ledger, fixedTokenTest, fixedTokenProd, fixedEnvironment, fixedPCode, fixedGrantId);
    }

    /** 兼容无台账构造（单测/工具）。 */
    public ResearchContextCredentialService(String secret, String audience, int ttlMinutes) {
        this(secret, audience, Duration.ofMinutes(Math.max(1, ttlMinutes)), Clock.systemUTC(), null,
            null, null, null, null, null);
    }

    ResearchContextCredentialService(String secret, String audience, Duration ttl, Clock clock) {
        this(secret, audience, ttl, clock, null, null, null, null, null, null);
    }

    public ResearchContextCredentialService(String secret, String audience, Duration ttl, Clock clock,
                                            ContextTokenLedger ledger) {
        this(secret, audience, ttl, clock, ledger, null, null, null, null, null);
    }

    /** 完整构造（测试用）：可注入环境固定凭证。 */
    public ResearchContextCredentialService(String secret, String audience, Duration ttl, Clock clock,
                                            ContextTokenLedger ledger, String fixedTokenTest, String fixedTokenProd,
                                            String fixedEnvironment, String fixedPCode, String fixedGrantId) {
        this.secret = secret == null ? "" : secret;
        this.audience = audience == null ? "quantpf-agent-data" : audience;
        this.ttl = ttl;
        this.clock = clock;
        this.ledger = ledger;
        this.fixedTokenTest = fixedTokenTest == null ? "" : fixedTokenTest.trim();
        this.fixedTokenProd = fixedTokenProd == null ? "" : fixedTokenProd.trim();
        this.fixedEnvironment = fixedEnvironment == null ? "TEST" : fixedEnvironment.trim();
        this.fixedPCode = fixedPCode == null || fixedPCode.isBlank() ? "STATIC-TA-PILOT" : fixedPCode.trim();
        this.fixedGrantId = fixedGrantId == null || fixedGrantId.isBlank() ? "STATIC-TA-PILOT" : fixedGrantId.trim();
    }

    /** 请求头名。 */
    public static String headerName() {
        return HEADER;
    }

    /** 是否已配置签发密钥；未配置时一律拒绝签发与校验。 */
    public boolean enabled() {
        return !secret.isBlank();
    }

    /**
     * 签发短期凭证。
     *
     * @throws IllegalStateException 未配置密钥
     */
    public Issued issue(String pCode, String grantId, String environment, String asOf, String analysisDate) {
        return issueToken(pCode, grantId, environment, asOf, analysisDate, "ISSUE");
    }

    /** 续签签发：台账记 RENEW，供“同 PCode 24 小时 ≤3 次”统计。 */
    public Issued renew(String pCode, String grantId, String environment, String asOf, String analysisDate) {
        return issueToken(pCode, grantId, environment, asOf, analysisDate, "RENEW");
    }

    private Issued issueToken(String pCode, String grantId, String environment, String asOf,
                              String analysisDate, String kind) {
        if (secret.isBlank()) {
            throw new IllegalStateException("研讨取数凭证密钥未配置");
        }
        Instant now = clock.instant();
        Instant exp = now.plus(ttl);
        // jti 必须全局唯一：同一秒内重签不能与旧 jti 相同（否则会被“旧作废”误伤）。
        String jti = sha256Hex(pCode + "|" + grantId + "|" + now.getEpochSecond() + "|"
            + java.util.UUID.randomUUID()).substring(0, 32);
        Map<String, String> claims = new LinkedHashMap<>();
        claims.put("v", "1");
        claims.put("aud", audience);
        claims.put("pCode", pCode);
        claims.put("grantId", grantId);
        claims.put("env", environment);
        claims.put("asOf", asOf);
        claims.put("analysisDate", analysisDate);
        claims.put("iat", Long.toString(now.getEpochSecond()));
        claims.put("exp", Long.toString(exp.getEpochSecond()));
        claims.put("jti", jti);
        String payload = payload(claims);
        String token = payload + "." + sign(payload);
        if (ledger != null) {
            ledger.record(pCode, grantId, environment, asOf, analysisDate, jti, exp, kind);
        }
        return new Issued(token, now, exp);
    }

    /**
     * 校验凭证。
     *
     * @throws InvalidContextException 签名、结构、时效或绑定字段不合法
     */
    public VerifiedContext verify(String token) {
        return inspect(token, false);
    }

    /** 续签专用：允许已过期，但签名/受众必须有效，且旧 jti 未被作废。 */
    public VerifiedContext verifyForRenew(String token) {
        return inspect(token, true);
    }

    private VerifiedContext inspect(String token, boolean allowExpired) {
        if (token == null || token.isBlank() || token.length() > MAX_TOKEN) {
            throw new InvalidContextException("凭证缺失或超长");
        }
        // 环境固定凭证优先（仅用于常规取数校验，不用于续签）：按当前部署环境匹配，长期有效。
        if (!allowExpired) {
            VerifiedContext fixed = fixedContext(token);
            if (fixed != null) {
                return fixed;
            }
        }
        if (secret.isBlank()) {
            throw new InvalidContextException("凭证密钥未配置");
        }
        int dot = token.lastIndexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            throw new InvalidContextException("凭证结构非法");
        }
        String payload = token.substring(0, dot);
        String signature = token.substring(dot + 1);
        if (!constantTimeEquals(sign(payload), signature)) {
            throw new InvalidContextException("凭证签名不匹配");
        }
        Map<String, String> claims = claims(payload);
        if (!"1".equals(claims.get("v")) || !audience.equals(claims.get("aud"))) {
            throw new InvalidContextException("凭证受众不符");
        }
        long exp;
        try {
            exp = Long.parseLong(claims.getOrDefault("exp", "0"));
        } catch (NumberFormatException ex) {
            throw new InvalidContextException("凭证时效非法");
        }
        Instant now = clock.instant();
        if (!allowExpired && now.getEpochSecond() >= exp) {
            throw new InvalidContextException("凭证已过期");
        }
        String jti = claims.get("jti");
        if (ledger != null && ledger.isRevoked(jti)) {
            throw new InvalidContextException("凭证已被续签替换（旧 jti 已作废）");
        }
        return new VerifiedContext(claims.get("pCode"), claims.get("grantId"), claims.get("env"),
            claims.get("asOf"), claims.get("analysisDate"), Instant.ofEpochSecond(exp), jti);
    }

    /**
     * 环境固定凭证（2026-12-17）：只有与当前部署环境（fixedEnvironment）对应的那张生效。
     * 返回的上下文不绑定 asOf/analysisDate，长期有效（expiresAt=null），不再需要按小时续签；
     * 动态签发 + QPF-09 续签路径保持不变，供后续真实任务派发使用。
     */
    private VerifiedContext fixedContext(String token) {
        String environment = fixedEnvironment == null ? "" : fixedEnvironment.trim();
        String configured = switch (environment.toUpperCase(Locale.ROOT)) {
            case "TEST" -> fixedTokenTest;
            case "PROD" -> fixedTokenProd;
            default -> "";
        };
        if (configured == null || configured.isBlank() || !constantTimeEquals(token, configured)) {
            return null;
        }
        return new VerifiedContext(fixedPCode, fixedGrantId, environment, "", "", null,
            "fixed-" + environment.toUpperCase(Locale.ROOT));
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(ALG);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALG));
            byte[] raw = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("凭证签名失败", ex);
        }
    }

    private static String payload(Map<String, String> claims) {
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : claims.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append('"').append(entry.getKey()).append("\":\"").append(escape(entry.getValue())).append('"');
        }
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(out.append('}').toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> claims(String payload) {
        String json;
        try {
            json = new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new InvalidContextException("凭证编码非法");
        }
        if (!json.startsWith("{") || !json.endsWith("}")) {
            throw new InvalidContextException("凭证内容非法");
        }
        Map<String, String> claims = new LinkedHashMap<>();
        String body = json.substring(1, json.length() - 1);
        int index = 0;
        while (index < body.length()) {
            int keyStart = body.indexOf('"', index);
            int keyEnd = keyStart < 0 ? -1 : body.indexOf('"', keyStart + 1);
            int colon = keyEnd < 0 ? -1 : body.indexOf(':', keyEnd + 1);
            int valueStart = colon < 0 ? -1 : body.indexOf('"', colon + 1);
            int valueEnd = valueStart < 0 ? -1 : body.indexOf('"', valueStart + 1);
            if (valueEnd < 0) {
                throw new InvalidContextException("凭证字段非法");
            }
            claims.put(body.substring(keyStart + 1, keyEnd), unescape(body.substring(valueStart + 1, valueEnd)));
            index = valueEnd + 1;
            int comma = body.indexOf(',', index);
            if (comma < 0) {
                break;
            }
            index = comma + 1;
        }
        return claims;
    }

    private static boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unescape(String value) {
        return value.replace("\\\"", "\"").replace("\\\\", "\\");
    }

    /** 签发结果。 */
    public record Issued(String token, Instant issuedAt, Instant expiresAt) {
    }

    /** 校验通过后的上下文；调用方仍须复核批次/grant 当前状态和用途许可。 */
    public record VerifiedContext(String pCode, String grantId, String environment, String asOf,
                                  String analysisDate, Instant expiresAt, String jti) {
    }

    /** 凭证不合法。 */
    public static class InvalidContextException extends RuntimeException {
        public InvalidContextException(String message) {
            super(message);
        }
    }
}
