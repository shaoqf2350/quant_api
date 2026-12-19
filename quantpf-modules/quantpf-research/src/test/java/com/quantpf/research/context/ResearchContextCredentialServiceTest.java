package com.quantpf.research.context;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 研讨取数短期凭证测试（设计 §4.3）。纯内存，无网络/无库。
 */
class ResearchContextCredentialServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-13T15:00:00Z");
    private static final String SECRET = "test-only-secret-0123456789";

    private ResearchContextCredentialService serviceAt(Instant instant) {
        return new ResearchContextCredentialService(SECRET, "quantpf-agent-data",
            Duration.ofMinutes(30), Clock.fixed(instant, ZoneOffset.UTC));
    }

    @Test
    void issueThenVerifyKeepsBindingFields() {
        ResearchContextCredentialService service = serviceAt(NOW);
        var issued = service.issue("PCODE-20261213-001", "grant-1", "TEST",
            "2026-12-13T07:00:00Z", "2026-12-13");
        assertEquals(NOW.plus(Duration.ofMinutes(30)), issued.expiresAt());
        var verified = service.verify(issued.token());
        assertEquals("PCODE-20261213-001", verified.pCode());
        assertEquals("grant-1", verified.grantId());
        assertEquals("TEST", verified.environment());
        assertEquals("2026-12-13T07:00:00Z", verified.asOf());
        assertEquals("2026-12-13", verified.analysisDate());
    }

    @Test
    void tamperedPayloadOrSignatureIsRejected() {
        ResearchContextCredentialService service = serviceAt(NOW);
        String token = service.issue("P", "g", "TEST", "2026-12-13T07:00:00Z", "2026-12-13").token();
        int dot = token.lastIndexOf('.');
        String tamperedPayload = token.substring(0, 1) + token.substring(2);
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> service.verify(tamperedPayload));
        String tamperedSig = token.substring(0, dot + 1) + "AAAA" + token.substring(dot + 5);
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> service.verify(tamperedSig));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class, () -> service.verify(""));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class, () -> service.verify("a.b"));
    }

    @Test
    void expiredTokenIsRejected() {
        ResearchContextCredentialService issuer = serviceAt(NOW);
        String token = issuer.issue("P", "g", "TEST", "2026-12-13T07:00:00Z", "2026-12-13").token();
        ResearchContextCredentialService later = serviceAt(NOW.plus(Duration.ofMinutes(31)));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class, () -> later.verify(token));
    }

    @Test
    void wrongAudienceIsRejected() {
        ResearchContextCredentialService issuer = serviceAt(NOW);
        String token = issuer.issue("P", "g", "TEST", "2026-12-13T07:00:00Z", "2026-12-13").token();
        ResearchContextCredentialService other = new ResearchContextCredentialService(SECRET,
            "someone-else", Duration.ofMinutes(30), Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> other.verify(token));
    }

    @Test
    void missingSecretFailsClosed() {
        ResearchContextCredentialService none = new ResearchContextCredentialService("", "quantpf-agent-data",
            Duration.ofMinutes(30), Clock.fixed(NOW, ZoneOffset.UTC));
        assertFalse(none.enabled());
        assertThrows(IllegalStateException.class,
            () -> none.issue("P", "g", "TEST", "2026-12-13T07:00:00Z", "2026-12-13"));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class, () -> none.verify("a.b"));
    }

    private ResearchContextCredentialService fixedService(String fixedEnv, Clock clock) {
        return new ResearchContextCredentialService(SECRET, "quantpf-agent-data", Duration.ofMinutes(30), clock,
            null, "fixed-token-test-1", "fixed-token-prod-1", fixedEnv, "STATIC-PILOT", "STATIC-PILOT");
    }

    @Test
    void fixedTokenIsAcceptedWithoutAsOfBindingOrExpiry() {
        ResearchContextCredentialService service = fixedService("TEST", Clock.fixed(NOW, ZoneOffset.UTC));
        var verified = service.verify("fixed-token-test-1");
        assertEquals("STATIC-PILOT", verified.pCode());
        assertEquals("STATIC-PILOT", verified.grantId());
        assertEquals("TEST", verified.environment());
        assertEquals("", verified.asOf());
        assertEquals("", verified.analysisDate());
        assertEquals(null, verified.expiresAt());
        // 固定凭证不参与续签（续签面向绑定时点/授权的动态凭证）
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> service.verifyForRenew("fixed-token-test-1"));
    }

    @Test
    void onlyCurrentEnvironmentFixedTokenIsAccepted() {
        ResearchContextCredentialService testEnv = fixedService("TEST", Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> testEnv.verify("fixed-token-prod-1"));
        ResearchContextCredentialService prodEnv = fixedService("PROD", Clock.fixed(NOW, ZoneOffset.UTC));
        var verified = prodEnv.verify("fixed-token-prod-1");
        assertEquals("PROD", verified.environment());
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> prodEnv.verify("fixed-token-test-1"));
    }
}
