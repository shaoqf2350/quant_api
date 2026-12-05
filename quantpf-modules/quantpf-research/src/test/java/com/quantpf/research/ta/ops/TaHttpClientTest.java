package com.quantpf.research.ta.ops;

import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.integration.security.IntegrationKeyService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * X1–X5：出站签名、超时/状态分类、响应上限、fail-closed。
 */
class TaHttpClientTest {

    private static final byte[] KEY = new byte[32];
    private static final byte[] BODY = "{\"PCode\":\"2026120402000000001\",\"TASCode\":\"TDL-1\","
        .concat("\"includeReport\":true}").getBytes(StandardCharsets.UTF_8);

    private final IntegrationKeyService keys = mock(IntegrationKeyService.class);
    private final IntegrationHmacService hmac = mock(IntegrationHmacService.class);
    private final HttpClient http = mock(HttpClient.class);

    private TaHttpClient client(boolean usable) {
        var props = new TaOpsProperties();
        props.setEnabled(true);
        props.setBaseUrl(usable ? "https://ta.example.com" : "");
        props.setKeyId(usable ? "ta-ops-key" : "");
        when(keys.require(any(), any())).thenReturn(new IntegrationKeyService.KeyMaterial("ta-ops-key",
            IntegrationChannel.PS_TA, "test", "tradingagents", "quantpf", KEY,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z")));
        when(hmac.signOutbound(any(), any(), any(), any(), any(), any())).thenReturn("b".repeat(64));
        return new TaHttpClient(props, keys, hmac, http);
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<byte[]> response(int status, byte[] body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    @Test
    @DisplayName("X1 签名正确：独立手算 canonical+HMAC 与发出的 X-Signature 一致")
    void signatureIsIndependentVerifiable() throws Exception {
        var props = new TaOpsProperties();
        props.setEnabled(true);
        props.setBaseUrl("https://ta.example.com");
        props.setKeyId("ta-ops-key");
        when(keys.require(any(), any())).thenReturn(new IntegrationKeyService.KeyMaterial("ta-ops-key",
            IntegrationChannel.PS_TA, "test", "tradingagents", "quantpf", KEY,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z")));
        when(hmac.signOutbound(any(), any(), any(), any(), any(), any())).thenCallRealMethod();
        doReturn(response(200, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8))).when(http).send(any(), any());
        var client = new TaHttpClient(props, keys, hmac, http);
        client.post(TaHttpClient.PATH_QUERY, BODY, "req-x1");

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(captor.capture(), any());
        HttpRequest sent = captor.getValue();
        String ts = sent.headers().firstValue("X-Timestamp").orElseThrow();
        String nonce = sent.headers().firstValue("X-Nonce").orElseThrow();
        String expected = hmac(KEY, "POST\n" + TaHttpClient.PATH_QUERY + '\n' + ts + '\n' + nonce + '\n'
            + sha256(BODY));
        assertEquals(expected, sent.headers().firstValue("X-Signature").orElseThrow());
        System.out.println("EVIDENCE-X1 CANONICAL_SIGNATURE=" + expected);
    }

    @Test
    @DisplayName("X1b X-Nonce 32 位、匹配 [A-Za-z0-9_-]{22,128}，连跑 200 次长度均 >=22")
    void nonceFormat() throws Exception {
        doReturn(response(200, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8))).when(http).send(any(), any());
        var client = client(true);
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < 200; i++) {
            client.post(TaHttpClient.PATH_QUERY, BODY, "req-n" + i);
        }
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, org.mockito.Mockito.atLeast(200)).send(captor.capture(), any());
        for (HttpRequest sent : captor.getAllValues()) {
            String nonce = sent.headers().firstValue("X-Nonce").orElseThrow();
            assertTrue(nonce.matches("[A-Za-z0-9_-]{22,128}"), "nonce=" + nonce);
            min = Math.min(min, nonce.length());
        }
        assertTrue(min >= 22, "最短 nonce 长度=" + min);
        System.out.println("EVIDENCE-X1B NONCE_MIN_LEN=" + min + " RUNS=200");
    }

    @Test
    @DisplayName("X1c TA-2 显式传 15 秒超时（HttpRequest.timeout）")
    void queryUsesFifteenSecondTimeout() throws Exception {
        doReturn(response(200, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8))).when(http).send(any(), any());
        client(true).post(TaHttpClient.PATH_QUERY, BODY, "req-t1", java.time.Duration.ofSeconds(15));
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(captor.capture(), any());
        assertEquals(15, captor.getValue().timeout().orElseThrow().getSeconds());
        System.out.println("EVIDENCE-X1C TIMEOUT_SECONDS=15");
    }

    @Test
    @DisplayName("X2 超时 → UNAVAILABLE(retryable=true)")
    void timeoutMapsToUnavailable() throws Exception {
        doThrow(new java.net.http.HttpTimeoutException("timeout")).when(http).send(any(), any());
        TaOpsException ex = assertThrows(TaOpsException.class,
            () -> client(true).post(TaHttpClient.PATH_QUERY, BODY, "req-x2"));
        assertEquals("UNAVAILABLE", ex.code());
        assertEquals(503, ex.status());
        assertEquals(true, ex.retryable());
    }

    @Test
    @DisplayName("X3 400/401/404/409/5xx 分类")
    void statusClassification() throws Exception {
        for (int status : new int[] {400, 401, 404, 409, 500}) {
            doReturn(response(status, new byte[0])).when(http).send(any(), any());
            TaOpsException ex = assertThrows(TaOpsException.class,
                () -> client(true).post(TaHttpClient.PATH_QUERY, BODY, "req-x3"));
            String expected = switch (status) {
                case 400 -> "INVALID_PARAM";
                case 401 -> "UNAUTHORIZED";
                case 404 -> "PCODE_NOT_FOUND";
                case 409 -> "SYMBOL_NOT_IN_TASK";
                default -> "UNAVAILABLE";
            };
            assertEquals(expected, ex.code(), "status " + status);
        }
    }

    @Test
    @DisplayName("X4 响应 300 KiB → UNAVAILABLE，不解析")
    void oversizeResponseRejected() throws Exception {
        doReturn(response(200, new byte[300 * 1024])).when(http).send(any(), any());
        TaOpsException ex = assertThrows(TaOpsException.class,
            () -> client(true).post(TaHttpClient.PATH_QUERY, BODY, "req-x4"));
        assertEquals("UNAVAILABLE", ex.code());
        System.out.println("EVIDENCE-X4 OVERSIZE_REJECTED=true");
    }

    @Test
    @DisplayName("X5 baseUrl/keyId 为空 → UNAVAILABLE 且一次 HTTP 都不发")
    void failClosedWithoutCalling() throws Exception {
        TaOpsException ex = assertThrows(TaOpsException.class,
            () -> client(false).post(TaHttpClient.PATH_QUERY, BODY, "req-x5"));
        assertEquals("UNAVAILABLE", ex.code());
        verify(http, never()).send(any(), any());
    }

    private static String hmac(byte[] key, String canonical) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}