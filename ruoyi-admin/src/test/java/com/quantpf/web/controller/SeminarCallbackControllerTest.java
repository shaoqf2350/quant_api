package com.quantpf.web.controller;

import com.quantpf.research.seminar.SeminarCallbackInbox;
import com.quantpf.research.seminar.SeminarResultPayload;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SeminarCallbackControllerTest {
    @Test
    void validatesRawJsonBeforePersistingAndNeverWritesOnBadSignature() throws Exception {
        var inbox = mock(SeminarCallbackInbox.class);
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        var controller = new SeminarCallbackController(inbox, "test-key", Base64.getEncoder().encodeToString(key),
            "sandbox", "dify", "test-principal", "127.0.0.1");
        var request = new MockHttpServletRequest("POST", SeminarCallbackSignature.PATH);
        request.setRemoteAddr("127.0.0.1");
        request.setContentType("application/json;charset=UTF-8");
        byte[] bytes = "{\"content\":\"研究草稿\"}".getBytes(StandardCharsets.UTF_8);
        request.setContent(bytes);
        request.addHeader("X-Key-Id", "test-key");
        var now = Instant.now();
        var ts = Long.toString(now.getEpochSecond());
        String nonce = "synthetic-nonce-0123456789";
        request.addHeader("X-Timestamp", ts);
        request.addHeader("X-Nonce", nonce);
        request.addHeader("X-Request-Id", "synthetic-1");
        String signed = "POST\n" + SeminarCallbackSignature.PATH + '\n' + ts + '\n' + nonce + '\n' + SeminarResultPayload.hash(bytes);
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        request.addHeader("X-Signature", HexFormat.of().formatHex(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8))));
        assertThrows(SecurityException.class, () -> SeminarCallbackSignature.check(request, Clock.fixed(now.plusSeconds(301), ZoneOffset.UTC), "test-key", key, bytes));
        request.setAttribute(SeminarCallbackFilterConfig.RAW_BYTES, "{}".getBytes(StandardCharsets.UTF_8));
        request.setAttribute(SeminarCallbackFilterConfig.JSON_TYPE, "application/json");
        assertEquals(401, controller.receive(request).getStatusCode().value());
        verifyNoInteractions(inbox);
        when(inbox.receive(any(), any())).thenReturn(Map.of("receiptId", "123", "status", "PENDING"));
        var filter = new SeminarCallbackFilterConfig().seminarCallbackBodyFilter().getFilter();
        filter.doFilter(request, new MockHttpServletResponse(), (wrapped, response) -> {
            assertEquals("application/octet-stream", wrapped.getContentType());
            var receipt = controller.receive((jakarta.servlet.http.HttpServletRequest) wrapped);
            assertEquals(202, receipt.getStatusCode().value());
            assertEquals("123", receipt.getBody().get("receiptId"));
        });
        verify(inbox).receive(argThat(c -> SeminarResultPayload.hash(bytes).equals(c.rawHash())), aryEq(bytes));
    }

    @Test
    void rejectsOversizedBodyBeforeGeneralRequestFilters() throws Exception {
        var request = new MockHttpServletRequest("POST", SeminarCallbackSignature.PATH);
        request.setContent(new byte[SeminarResultPayload.MAX_EVENT_BYTES + 1]);
        var response = new MockHttpServletResponse();
        new SeminarCallbackFilterConfig().seminarCallbackBodyFilter().getFilter().doFilter(request, response,
            (req, res) -> fail("callback should not enter downstream filters"));
        assertEquals(413, response.getStatus());
    }
}
