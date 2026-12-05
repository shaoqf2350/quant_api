package com.quantpf.research.ta;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * TA-1 受理回执解析测试（详设 §5.1 出参、§5.2 服务端要点 5–8）。
 *
 * <p>覆盖：created / exists / 缺 TASCode / 重复 symbol / symbol 多一个 / 少一个 /
 * TASCode 非法字符 / taskStatus≠ACCEPTED / outputs 为 JSON 字符串。</p>
 */
class TaWorkflowReceiptParserTest {

    private static final String PCODE = "2026120402000000001";
    private static final Instant NOW = Instant.parse("2026-12-01T07:00:10Z");

    private final TaWorkflowReceiptParser parser = new TaWorkflowReceiptParser();
    private final JsonMapper json = JsonMapper.builder().build();

    // ---------- 工具 ----------

    private static String item(String symbol, String tasCode) {
        return "{\"symbol\":\"" + symbol + "\",\"TASCode\":\"" + tasCode + "\",\"status\":\"QUEUED\"}";
    }

    private static String outputs(String action, String taskStatus, String acceptedAt, String... items) {
        return "{\"ok\":true,\"PCode\":\"" + PCODE + "\",\"action\":\"" + action + "\",\"taskStatus\":\"" + taskStatus
            + "\",\"acceptedAt\":\"" + acceptedAt + "\",\"items\":[" + String.join(",", items) + "]}";
    }

    private static String response(String outputsJson) {
        return "{\"workflow_run_id\":\"run-ta1-1\",\"data\":{\"status\":\"succeeded\",\"outputs\":" + outputsJson + "}}";
    }

    private static String stringResponse(String outputsJson) {
        String escaped = outputsJson.replace("\\", "\\\\").replace("\"", "\\\"");
        return "{\"workflow_run_id\":\"run-ta1-1\",\"data\":{\"status\":\"succeeded\",\"outputs\":\"" + escaped + "\"}}";
    }

    private TaWorkflowReceipt parse(String body, List<String> symbols) {
        return parser.parse(json.readTree(body), PCODE, symbols, NOW);
    }

    private TaWorkflowReceiptParser.Rejected rejected(String body, List<String> symbols) {
        return org.junit.jupiter.api.Assertions.assertThrows(TaWorkflowReceiptParser.Rejected.class,
            () -> parser.parse(json.readTree(body), PCODE, symbols, NOW));
    }

    // ---------- 用例 ----------

    @Test
    @DisplayName("created 正常受理")
    void created() {
        var receipt = parse(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "2026120120101000018"))), List.of("600000"));
        assertEquals(PCODE, receipt.pcode());
        assertEquals("created", receipt.action());
        assertEquals("ACCEPTED", receipt.taskStatus());
        assertEquals(Instant.parse("2026-12-01T07:00:03Z"), receipt.acceptedAt());
        assertEquals("run-ta1-1", receipt.difyRunId());
        assertEquals(1, receipt.items().size());
        assertEquals("2026120120101000018", receipt.items().getFirst().tasCode());
        assertEquals("QUEUED", receipt.items().getFirst().status());
    }

    @Test
    @DisplayName("exists 重投受理（同 PCode 同 hash）")
    void exists() {
        var receipt = parse(response(outputs("exists", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "2026120120101000018"))), List.of("600000"));
        assertEquals("exists", receipt.action());
        assertEquals("2026120120101000018", receipt.items().getFirst().tasCode());
    }

    @Test
    @DisplayName("缺 TASCode 整批拒绝")
    void missingTasCode() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", ""))), List.of("600000"));
        assertEquals("INVALID_TAS_CODE", ex.reasonCode());
    }

    @Test
    @DisplayName("重复 symbol 整批拒绝")
    void duplicateSymbol() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "T1"), item("600000", "T2"))), List.of("600000", "000001"));
        assertEquals("DUPLICATE_SYMBOL", ex.reasonCode());
    }

    @Test
    @DisplayName("symbol 多一个整批拒绝")
    void extraSymbol() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "T1"), item("000001", "T2"))), List.of("600000"));
        assertEquals("ITEM_COUNT_MISMATCH", ex.reasonCode());
    }

    @Test
    @DisplayName("symbol 少一个整批拒绝")
    void fewerSymbol() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "T1"))), List.of("600000", "000001"));
        assertEquals("ITEM_COUNT_MISMATCH", ex.reasonCode());
    }

    @Test
    @DisplayName("symbol 不在请求内整批拒绝（数量相同）")
    void unexpectedSymbol() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "T1"), item("600519", "T2"))), List.of("600000", "000001"));
        assertEquals("UNEXPECTED_SYMBOL", ex.reasonCode());
    }

    @Test
    @DisplayName("TASCode 含非法字符整批拒绝")
    void invalidTasCode() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "600000.SH"))), List.of("600000"));
        assertEquals("INVALID_TAS_CODE", ex.reasonCode());
    }

    @Test
    @DisplayName("taskStatus≠ACCEPTED 整批拒绝")
    void notAccepted() {
        var ex = rejected(response(outputs("created", "RUNNING", "2026-12-01T07:00:03Z",
            item("600000", "T1"))), List.of("600000"));
        assertEquals("INVALID_TASK_STATUS", ex.reasonCode());
    }

    @Test
    @DisplayName("outputs 为 JSON 字符串时同样可解析")
    void outputsAsString() {
        var receipt = parse(stringResponse(outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z",
            item("600000", "2026120120101000018"))), List.of("600000"));
        assertEquals("2026120120101000018", receipt.items().getFirst().tasCode());
        assertEquals("created", receipt.action());
    }

    @Test
    @DisplayName("acceptedAt 超出 60 秒时钟偏差整批拒绝")
    void acceptedAtInFuture() {
        var ex = rejected(response(outputs("created", "ACCEPTED", "2026-12-01T07:01:11Z",
            item("600000", "T1"))), List.of("600000"));
        assertEquals("ACCEPTED_AT_IN_FUTURE", ex.reasonCode());
    }

    @Test
    @DisplayName("缺少 workflow_run_id 时 difyRunId 为空")
    void noRunId() {
        String body = "{\"data\":{\"status\":\"succeeded\",\"outputs\":"
            + outputs("created", "ACCEPTED", "2026-12-01T07:00:03Z", item("600000", "T1")) + "}}";
        assertNull(parse(body, List.of("600000")).difyRunId());
    }
}