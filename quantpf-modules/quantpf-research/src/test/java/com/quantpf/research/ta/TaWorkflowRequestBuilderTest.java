package com.quantpf.research.ta;

import com.quantpf.research.seminar.TaContentHashService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TA-1 请求体与外壳装配测试（详设 §5.1；spec §5.1）。
 *
 * <p>{@code ta_content_hash} 期望值来自《TA 侧开发实施手册》§4.8，已由独立实现复算。
 * <b>不允许修改期望值迁就实现</b>。</p>
 */
class TaWorkflowRequestBuilderTest {

    private static final String PCODE = "2026120402000000001";
    private static final String EXPECTED_HASH = "82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33";

    private final TaWorkflowRequestBuilder builder =
        new TaWorkflowRequestBuilder(new TaContentHashService());

    private static TaSubmitCommand command() {
        return new TaSubmitCommand(1761400000000028001L, null, PCODE, "a_share", "2026-12-04",
            Instant.parse("2026-12-04T01:00:00Z"), "grant-20261204-001",
            List.of(new TaContentHashService.Asset("600000", "SSE", "STOCK", "1761400000000028111")));
    }

    @Test
    @DisplayName("contentHash 等于契约向量")
    void contentHashMatchesVector() {
        assertEquals(EXPECTED_HASH, builder.contentHash(command()));
    }

    @Test
    @DisplayName("业务体含齐 8 个契约字段且键按字典序")
    void taskBodyFields() {
        Map<String, Object> body = builder.taskBody(command());
        assertEquals(List.of("PCode", "analysisDate", "asOf", "assets", "contentHash", "grantId", "market", "schemaVersion"),
            List.copyOf(body.keySet()));
        assertEquals("qpf.ta.task.v1", body.get("schemaVersion"));
        assertEquals(PCODE, body.get("PCode"));
        assertEquals(EXPECTED_HASH, body.get("contentHash"));
        assertEquals("grant-20261204-001", body.get("grantId"));
        assertEquals("a_share", body.get("market"));
        assertEquals("2026-12-04", body.get("analysisDate"));
        assertEquals("2026-12-04T01:00:00Z", body.get("asOf"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> assets = (List<Map<String, Object>>) body.get("assets");
        assertEquals(1, assets.size());
        assertEquals(List.of("assetClass", "instrumentRef", "symbol", "venue"), List.copyOf(assets.getFirst().keySet()));
        assertEquals("600000", assets.getFirst().get("symbol"));
        assertEquals("SSE", assets.getFirst().get("venue"));
        assertEquals("STOCK", assets.getFirst().get("assetClass"));
        assertEquals("1761400000000028111", assets.getFirst().get("instrumentRef"));
    }

    @Test
    @DisplayName("Dify 外壳固定 blocking 且 user=qpf-{PCode}")
    void envelope() {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        String envelope = builder.envelopeJson(mapper.readTree(builder.bodyJson(command())), PCODE);
        var node = mapper.readTree(envelope);
        assertEquals("blocking", node.path("response_mode").asText());
        assertEquals("qpf-" + PCODE, node.path("user").asText());
        assertTrue(node.path("inputs").path("request_json").asText().contains("\"schemaVersion\":\"qpf.ta.task.v1\""));
        assertTrue(node.path("inputs").path("request_json").asText().contains("\"contentHash\":\"" + EXPECTED_HASH + "\""));
    }
}