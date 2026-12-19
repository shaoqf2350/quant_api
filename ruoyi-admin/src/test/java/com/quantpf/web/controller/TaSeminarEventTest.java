package com.quantpf.web.controller;

import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.integration.security.IntegrationKeyService;
import com.quantpf.research.seminar.TaSeminarEvent;
import com.quantpf.research.seminar.TaSeminarEventInbox;
import com.quantpf.research.ta.TaSeminarEventProperties;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 4C-1 PS-2 入口（离网）：三态、幂等、字段校验、405/413、401、开关互斥。
 *
 * <p>「业务表 0 变更」的证据：捕获 {@code jdbc.update} 的全部调用，断言只有一条
 * {@code INSERT INTO quantpf_research_integration_inbox}，没有对
 * subject/execution/artifact/task 的任何写。</p>
 */
class TaSeminarEventTest {

    private static final String PCODE = "2026120402000000001";
    private static final String TAS = "TDL-1";
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final IntegrationInboundVerifier verifier = mock(IntegrationInboundVerifier.class);
    private final IntegrationErrorWriter errors = new IntegrationErrorWriter();
    private final TaSeminarEventInbox inbox = new TaSeminarEventInbox(jdbc,
        new cn.hutool.core.lang.Snowflake(3, 3));
    private TaSeminarEventController controller;
    private List<Map<String, Object>> previousRows = List.of();

    @BeforeEach
    void setUp() {
        controller = new TaSeminarEventController(verifier, errors, inbox);
        lenient().when(verifier.verifyJson(any(), any())).thenReturn(verified());
        lenient().when(jdbc.queryForObject(anyString(), eq(LocalDateTime.class)))
            .thenReturn(LocalDateTime.parse("2026-12-04T10:00:00"));
        lenient().when(jdbc.queryForObject(anyString(), eq(LocalDateTime.class)))
            .thenReturn(LocalDateTime.parse("2026-12-04T10:00:00"));
        lenient().when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> previousRows);
        lenient().when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
    }

    private static IntegrationHmacService.Verified verified() {
        return new IntegrationHmacService.Verified(new IntegrationKeyService.KeyMaterial("ta-ps-key",
            IntegrationChannel.TA_PS, "TEST", "tradingagents", "dify-ta-workflow", new byte[32],
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z")),
            Instant.now(), "nonce-abcdefghijklmnop", "req-1", false);
    }

    private static String doneBody(String eventId, int sequence) {
        return """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"%s","eventSequence":%d,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"DONE","decision":"BULLISH","summary":"看多",
             "attempt":1,"completedAt":"2026-12-04T09:00:00Z","warnings":[],
             "report":{"externalReportId":"RPT-1","externalArtifactKey":"report-600000-1","artifactVersion":"1",
                       "objectKey":"quant/research/test/a.md","sha256":"%s","sizeBytes":24,"mime":"text/markdown"}}
            """.formatted(eventId, sequence, PCODE, TAS, "a".repeat(64));
    }

    private static byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequest request(byte[] raw, boolean withHeaders) {
        var request = new MockHttpServletRequest("POST", SeminarCallbackSignature.PATH);
        request.setRemoteAddr("127.0.0.1");
        request.setAttribute(TaSeminarEventFilterConfig.RAW_BYTES, raw);
        request.setAttribute(TaSeminarEventFilterConfig.JSON_TYPE, "application/json");
        request.addHeader("X-Request-Id", "req-1");
        if (withHeaders) {
            request.addHeader("X-Key-Id", "ta-ps-key");
            request.addHeader("X-Signature", "b".repeat(64));
        }
        return request;
    }

    @SuppressWarnings("unchecked")
    private void givenScope(boolean deleted, String taskStatus, Long subjectId, Long lastSequence) {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            lenient().when(rs.getLong(1)).thenReturn(9L);
            lenient().when(rs.getLong(2)).thenReturn(7L);
            lenient().when(rs.getBoolean(3)).thenReturn(deleted);
            lenient().when(rs.getString(4)).thenReturn(taskStatus);
            lenient().when(rs.getObject(5, Long.class)).thenReturn(subjectId);
            lenient().when(rs.getObject(6, Long.class)).thenReturn(lastSequence);
            lenient().when(rs.getString(7)).thenReturn("tradingagents");
            lenient().when(rs.getString(8)).thenReturn("TEST");
            return List.of(mapper.mapRow(rs, 0));
        });
    }

    private static Map<String, Object> previous(String bodyHash, String receiptBody) {
        return Map.of("body_hash", bodyHash, "receipt_body", receiptBody);
    }

    private static String bodyHash(byte[] raw) {
        var event = TaSeminarEvent.parse(raw, JSON);
        return HmacCanonical.sha256Hex(event.normalized().getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ T1..T6

    @Test
    @DisplayName("T1 完整 DONE → 202 ACCEPTED，只写 inbox，业务表零写")
    void acceptedWritesInboxOnly() {
        givenScope(false, "DISCUSSING", 11L, 0L);
        var response = controller.receive(request(bytes(doneBody("evt-1", 1)), true));
        assertEquals(202, response.getStatusCode().value());
        assertEquals("ACCEPTED", ((Map<?, ?>) response.getBody()).get("status"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(Object[].class));
        List<String> writes = sql.getAllValues();
        assertEquals(1, writes.size(), "只允许一条写语句");
        assertTrue(writes.getFirst().contains("INSERT INTO quantpf_research_integration_inbox"));
        for (String statement : writes) {
            for (String table : List.of("quantpf_research_seminar_subject", "quantpf_research_seminar_execution",
                "quantpf_research_seminar_artifact", "quantpf_research_seminar_task", "quantpf_research_seminar_ta_batch")) {
                assertFalse(statement.contains("UPDATE " + table) || statement.contains("INSERT INTO " + table),
                    "4C-1 不得写业务表：" + table);
            }
        }
        System.out.println("EVIDENCE-T1 WRITE_STATEMENTS=" + writes.size() + " TARGET=integration_inbox_only");
    }

    @Test
    @DisplayName("T2 同 eventId 同 body → 原 receiptId，不新增行")
    void replayReturnsOriginalReceipt() {
        givenScope(false, "DISCUSSING", 11L, 0L);
        byte[] raw = bytes(doneBody("evt-2", 2));
        previousRows = List.of(previous(bodyHash(raw), "{\"receiptId\":\"900001\",\"status\":\"ACCEPTED\"}"));
        var response = controller.receive(request(raw, true));
        assertEquals(202, response.getStatusCode().value());
        assertEquals("900001", ((Map<?, ?>) response.getBody()).get("receiptId"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("T3 同 eventId 异 body → 409 EVENT_CONTENT_CONFLICT")
    void conflictMapsTo409() {
        givenScope(false, "DISCUSSING", 11L, 0L);
        byte[] raw = bytes(doneBody("evt-3", 3));
        previousRows = List.of(previous("f".repeat(64), "{\"receiptId\":\"900002\",\"status\":\"ACCEPTED\"}"));
        var response = controller.receive(request(raw, true));
        assertEquals(409, response.getStatusCode().value());
        assertTrue(String.valueOf(response.getBody()).contains("EVENT_CONTENT_CONFLICT"));
    }

    @Test
    @DisplayName("T4 eventSequence 倒退 → 202 IGNORED_STALE")
    void staleSequence() {
        givenScope(false, "DISCUSSING", 11L, 5L);
        var response = controller.receive(request(bytes(doneBody("evt-4", 3)), true));
        assertEquals(202, response.getStatusCode().value());
        assertEquals("IGNORED_STALE", ((Map<?, ?>) response.getBody()).get("status"));
    }

    @Test
    @DisplayName("T5 未知 PCode/TASCode → 202 QUARANTINED，业务表零写")
    void unknownScopeQuarantined() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any())).thenReturn(List.of());
        var response = controller.receive(request(bytes(doneBody("evt-5", 1)), true));
        assertEquals(202, response.getStatusCode().value());
        assertEquals("QUARANTINED", ((Map<?, ?>) response.getBody()).get("status"));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).update(sql.capture(), any(Object[].class));
        assertEquals(1, sql.getAllValues().size());
        assertTrue(sql.getValue().contains("integration_inbox"));
    }

    @Test
    @DisplayName("T6 task.del_flag=1 → 202 QUARANTINED")
    void deletedTaskQuarantined() {
        givenScope(true, "DISCUSSING", 11L, 0L);
        var response = controller.receive(request(bytes(doneBody("evt-6", 1)), true));
        assertEquals("QUARANTINED", ((Map<?, ?>) response.getBody()).get("status"));
    }

    // ------------------------------------------------------------------ T7..T10

    @Test
    @DisplayName("T7 超过 2 MiB → 413 且响应体是契约 envelope")
    void oversizeRejectedWithEnvelope() throws Exception {
        var filter = new TaSeminarEventFilterConfig(errors).taSeminarEventBodyFilter().getFilter();
        var request = new MockHttpServletRequest("POST", SeminarCallbackSignature.PATH);
        request.setContent(new byte[2 * 1024 * 1024 + 1]);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            throw new AssertionError("超限请求不得进入下游");
        });
        assertEquals(413, response.getStatus());
        String body = response.getContentAsString();
        assertTrue(body.contains("\"ok\":false"));
        assertTrue(body.contains("PAYLOAD_TOO_LARGE"));
        assertFalse(body.isBlank());
    }

    @Test
    @DisplayName("T7b 非 POST → 405 契约 envelope")
    void wrongMethodRejected() throws Exception {
        var filter = new TaSeminarEventFilterConfig(errors).taSeminarEventBodyFilter().getFilter();
        var request = new MockHttpServletRequest("GET", SeminarCallbackSignature.PATH);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {
            throw new AssertionError("非 POST 不得进入下游");
        });
        assertEquals(405, response.getStatus());
        assertTrue(response.getContentAsString().contains("METHOD_NOT_ALLOWED"));
    }

    @Test
    @DisplayName("T8 验签失败 → 401 UNAUTHORIZED，inbox 一行不写")
    void authFailureWritesNothing() {
        when(verifier.verifyJson(any(), any())).thenThrow(IntegrationAuthException.signatureInvalid());
        var response = controller.receive(request(bytes(doneBody("evt-8", 1)), true));
        assertEquals(401, response.getStatusCode().value());
        assertTrue(String.valueOf(response.getBody()).contains("UNAUTHORIZED"));
        assertFalse(String.valueOf(response.getBody()).contains("AUTH_SIGNATURE_INVALID"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("T9 report 缺字段 / report+reportPending=true → 400 INVALID_SCHEMA")
    void schemaViolations() {
        givenScope(false, "DISCUSSING", 11L, 0L);
        String missing = doneBody("evt-9", 1).replace(",\"sizeBytes\":24", "");
        var first = controller.receive(request(bytes(missing), true));
        assertEquals(400, first.getStatusCode().value());
        assertTrue(String.valueOf(first.getBody()).contains("INVALID_SCHEMA"));

        String both = doneBody("evt-10", 1).replace("\"report\":", "\"reportPending\":true,\"report\":");
        var second = controller.receive(request(bytes(both), true));
        assertEquals(400, second.getStatusCode().value());
        assertTrue(String.valueOf(second.getBody()).contains("INVALID_SCHEMA"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("T10 两个开关同时为 true → 启动 fail-fast")
    void mutuallyExclusiveSwitches() {
        var error = assertThrows(IllegalStateException.class,
            () -> TaSeminarEventProperties.assertOnlyOneEnabled(true, true));
        assertTrue(error.getMessage().contains("共用同一 path"));
        TaSeminarEventProperties.assertOnlyOneEnabled(true, false);
        TaSeminarEventProperties.assertOnlyOneEnabled(false, true);
        assertNotNull(errors.write(202, "X", "y", false, "z"));
    }

    @Test
    @DisplayName("T10b Parse 直接抛 Invalid（字段级）")
    void parseRejectsBadIdentifier() {
        var invalid = assertThrows(TaSeminarEvent.Invalid.class, () -> TaSeminarEvent.parse(
            bytes(doneBody("bad-id", 1)), JSON));
        assertEquals("INVALID_IDENTIFIER", invalid.code());
        assertEquals("eventId", invalid.field());
        assertThrows(ServiceException.class, () -> {
            throw new ServiceException("x", 409);
        });
    }

    @Test
    @DisplayName("T10c FAILED 缺 failureReason.category 时 field 用点路径（P3-4）")
    void parseReportsNestedFailureField() {
        String body = """
            {"schemaVersion":"qpf.ta.event.v1","eventId":"evt-verify-field","eventSequence":1,"PCode":"%s","TASCode":"%s",
             "market":"a_share","symbol":"600000","status":"FAILED","attempt":1,
             "completedAt":"2026-12-07T00:00:00Z","failureReason":{"message":"行情源在窗口内无数据"}}
            """.formatted(PCODE, TAS);
        var invalid = assertThrows(TaSeminarEvent.Invalid.class, () -> TaSeminarEvent.parse(bytes(body), JSON));
        assertEquals("INVALID_SCHEMA", invalid.code());
        assertEquals("failureReason.category", invalid.field());
    }
}