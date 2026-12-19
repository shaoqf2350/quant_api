package com.quantpf.web.controller;

import com.quantpf.research.context.ContextTokenLedger;
import com.quantpf.research.context.ResearchContextCredentialService;
import com.quantpf.research.data.spi.ResearchContext;
import com.quantpf.web.integration.IntegrationErrorWriter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 续签契约测试（门禁 2 §6，2026-12-15）。
 *
 * <p>覆盖：同绑定校验、24h≤3 次上限、续签后旧 jti 立即作废、开关默认关闭、缺旧凭证 400。</p>
 */
class ResearchContextRenewControllerTest {

    private static final String SECRET = "renew-test-secret-0123456789";
    private static final String AUDIENCE = "quantpf-agent-data";
    private static final Instant NOW = Instant.parse("2026-12-15T08:00:00Z");

    /** 内存台账：验证次数统计与作废联动。 */
    static final class FakeLedger implements ContextTokenLedger {
        final Set<String> revoked = new HashSet<>();
        final List<String[]> records = new ArrayList<>();

        @Override
        public boolean isRevoked(String jti) {
            return revoked.contains(jti);
        }

        @Override
        public void record(String pCode, String grantId, String environment, String asOf, String analysisDate,
                           String jti, Instant expiresAt, String kind) {
            records.add(new String[]{pCode, jti, kind});
        }

        @Override
        public int countRenewals(String pCode, Instant since) {
            return (int) records.stream().filter(r -> pCode.equals(r[0]) && "RENEW".equals(r[2])).count();
        }

        @Override
        public int revokeAll(String pCode) {
            int n = 0;
            for (String[] r : records) {
                if (pCode.equals(r[0]) && revoked.add(r[1])) {
                    n++;
                }
            }
            return n;
        }

        void seedRenewals(String pCode, int n) {
            for (int i = 0; i < n; i++) {
                records.add(new String[]{pCode, "old-" + i, "RENEW"});
            }
        }
    }

    private static ResearchContextCredentialService service(FakeLedger ledger) {
        return new ResearchContextCredentialService(SECRET, AUDIENCE, Duration.ofMinutes(360),
            Clock.fixed(NOW, ZoneOffset.UTC), ledger);
    }

    private static MockHttpServletRequest signed(String token) {
        var request = new MockHttpServletRequest();
        request.setAttribute("qpf.integration.verified", "ok");
        if (token != null) {
            request.addHeader(ResearchContext.HEADER, token);
        }
        return request;
    }

    private static ResearchContextRenewController.RenewRequest body(String pCode) {
        return new ResearchContextRenewController.RenewRequest(pCode, "grant-1", "TEST",
            "2026-12-15T07:00:00Z", "2026-12-15");
    }

    @Test
    void renewSucceedsAndRevokesOldJtiImmediately() {
        var ledger = new FakeLedger();
        var credentials = service(ledger);
        var controller = new ResearchContextRenewController(credentials, ledger,
            new IntegrationErrorWriter(), true);
        String oldToken = credentials.issue("PCODE-A", "grant-1", "TEST",
            "2026-12-15T07:00:00Z", "2026-12-15").token();

        var response = controller.renew(body("PCODE-A"), signed(oldToken));
        assertEquals(200, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        var data = (java.util.Map<String, Object>) response.getBody().get("data");
        String newToken = (String) data.get("token");
        assertNotNull(newToken);
        assertEquals(1, data.get("renewalsUsed"));
        assertEquals(3, data.get("renewalsLimit"));
        // 新凭证可用；旧 jti 已被作废
        assertEquals("PCODE-A", credentials.verify(newToken).pCode());
        assertThrows(ResearchContextCredentialService.InvalidContextException.class,
            () -> credentials.verify(oldToken));
    }

    @Test
    void renewWorksForUatAndProdEnvironmentsToo() {
        var ledger = new FakeLedger();
        var credentials = service(ledger);
        var controller = new ResearchContextRenewController(credentials, ledger,
            new IntegrationErrorWriter(), true);
        for (String env : new String[]{"UAT", "PROD"}) {
            String oldToken = credentials.issue("PCODE-" + env, "grant-" + env, env,
                "2026-12-15T07:00:00Z", "2026-12-15").token();
            var req = new ResearchContextRenewController.RenewRequest("PCODE-" + env, "grant-" + env, env,
                "2026-12-15T07:00:00Z", "2026-12-15");
            var response = controller.renew(req, signed(oldToken));
            assertEquals(200, response.getStatusCode().value(), env);
            @SuppressWarnings("unchecked")
            var data = (java.util.Map<String, Object>) response.getBody().get("data");
            String newToken = (String) data.get("token");
            assertEquals(env, credentials.verify(newToken).environment());
            assertThrows(ResearchContextCredentialService.InvalidContextException.class,
                () -> credentials.verify(oldToken));
        }
    }

    @Test
    void renewRejectsBindingChange() {
        var ledger = new FakeLedger();
        var credentials = service(ledger);
        var controller = new ResearchContextRenewController(credentials, ledger,
            new IntegrationErrorWriter(), true);
        String oldToken = credentials.issue("PCODE-A", "grant-1", "TEST",
            "2026-12-15T07:00:00Z", "2026-12-15").token();
        var changed = new ResearchContextRenewController.RenewRequest("PCODE-A", "grant-1", "TEST",
            "2026-12-16T07:00:00Z", "2026-12-15");
        assertEquals(400, controller.renew(changed, signed(oldToken)).getStatusCode().value());
    }

    @Test
    void renewRejectsFourthTimeWithin24h() {
        var ledger = new FakeLedger();
        var credentials = service(ledger);
        var controller = new ResearchContextRenewController(credentials, ledger,
            new IntegrationErrorWriter(), true);
        String oldToken = credentials.issue("PCODE-A", "grant-1", "TEST",
            "2026-12-15T07:00:00Z", "2026-12-15").token();
        ledger.seedRenewals("PCODE-A", 3);
        var response = controller.renew(body("PCODE-A"), signed(oldToken));
        assertEquals(429, response.getStatusCode().value());
        assertTrue(String.valueOf(response.getBody()).contains("RENEW_LIMIT_EXCEEDED"));
    }

    @Test
    void renewDisabledByDefaultAndRequiresOldToken() {
        var ledger = new FakeLedger();
        var credentials = service(ledger);
        var off = new ResearchContextRenewController(credentials, ledger, new IntegrationErrorWriter(), false);
        String token = credentials.issue("PCODE-A", "grant-1", "TEST",
            "2026-12-15T07:00:00Z", "2026-12-15").token();
        var disabled = off.renew(body("PCODE-A"), signed(token));
        assertEquals(403, disabled.getStatusCode().value());
        assertTrue(String.valueOf(disabled.getBody()).contains("RENEW_DISABLED"));

        var on = new ResearchContextRenewController(credentials, ledger, new IntegrationErrorWriter(), true);
        var missing = on.renew(body("PCODE-A"), signed(null));
        assertEquals(400, missing.getStatusCode().value());
        assertFalse(String.valueOf(missing.getBody()).contains("token"));
    }
}
