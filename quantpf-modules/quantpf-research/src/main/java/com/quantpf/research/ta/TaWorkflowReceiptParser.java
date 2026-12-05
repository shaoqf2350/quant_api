package com.quantpf.research.ta;

import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * TA-1 受理回执解析与校验（详设 §5.1 出参、§5.2 出参与服务端要点 5–8）。
 *
 * <p><b>整批拒绝而不是部分接受</b>：任何一项校验失败都抛 {@link Rejected}，
 * 调用方必须整批回滚，不得只写一半 TASCode。</p>
 *
 * <p>兼容 Dify 的两种输出形态：{@code data.outputs} 可能是对象，也可能是
 * <b>JSON 字符串</b>（代码节点输出为 text 时），两者都必须解析。</p>
 */
@Service
public class TaWorkflowReceiptParser {

    /** TASCode 允许的字符集与长度（spec §5.2）。 */
    private static final Pattern TAS_CODE = Pattern.compile("[A-Za-z0-9_-]{1,24}");

    /** 校验收到的 {@code acceptedAt} 不得晚于当前时间该秒数以上。 */
    private static final long ACCEPTED_AT_SKEW_SECONDS = 60;

    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * 解析回执。
     *
     * @param response         Dify 响应体根节点
     * @param expectedPcode    请求中的 PCode
     * @param expectedSymbols  请求中的 symbol 列表（顺序不敏感，但集合必须完全一致）
     * @return 已通过全部校验的回执
     * @throws Rejected 任一校验失败
     */
    public TaWorkflowReceipt parse(JsonNode response, String expectedPcode, List<String> expectedSymbols) {
        return parse(response, expectedPcode, expectedSymbols, Instant.now());
    }

    /**
     * 解析回执（时间可注入，便于测试）。
     *
     * @param response        Dify 响应体根节点
     * @param expectedPcode   请求中的 PCode
     * @param expectedSymbols 请求中的 symbol 列表
     * @param now             当前时间，用于 {@code acceptedAt} 上限校验
     * @return 已通过全部校验的回执
     */
    public TaWorkflowReceipt parse(JsonNode response, String expectedPcode, List<String> expectedSymbols, Instant now) {
        if (response == null || !response.isObject()) {
            throw new Rejected("INVALID_RESPONSE", "响应不是 JSON 对象");
        }
        JsonNode data = response.path("data");
        if (!data.isObject() || !"succeeded".equals(data.path("status").asText())) {
            throw new Rejected("WORKFLOW_NOT_SUCCEEDED", "Dify 工作流未成功");
        }
        JsonNode outputs = unwrap(data.path("outputs"));
        if (!outputs.path("ok").asBoolean(false)) {
            throw new Rejected("NOT_OK", "回执 ok 不为 true");
        }
        if (!expectedPcode.equals(outputs.path("PCode").asText(""))) {
            throw new Rejected("PCODE_MISMATCH", "回执 PCode 与请求不一致");
        }
        String action = outputs.path("action").asText("");
        if (!"created".equals(action) && !"exists".equals(action)) {
            throw new Rejected("INVALID_ACTION", "回执 action 非法");
        }
        if (!"ACCEPTED".equals(outputs.path("taskStatus").asText(""))) {
            throw new Rejected("INVALID_TASK_STATUS", "受理回执 taskStatus 必须为 ACCEPTED");
        }
        Instant acceptedAt = parseInstant(outputs.path("acceptedAt").asText(""));
        if (acceptedAt.isAfter(now.plusSeconds(ACCEPTED_AT_SKEW_SECONDS))) {
            throw new Rejected("ACCEPTED_AT_IN_FUTURE", "acceptedAt 超出允许时钟偏差");
        }
        List<TaWorkflowReceipt.Item> items = items(outputs.path("items"), expectedSymbols);
        return new TaWorkflowReceipt(true, expectedPcode, action, "ACCEPTED", acceptedAt,
            difyRunId(response, data), items);
    }

    /** Dify 可能把 outputs 序列化成字符串，这里统一还原成对象。 */
    private JsonNode unwrap(JsonNode outputs) {
        if (outputs == null || outputs.isMissingNode()) {
            throw new Rejected("MISSING_OUTPUTS", "缺少 data.outputs");
        }
        if (outputs.isValueNode()) {
            try {
                return json.readValue(outputs.asText(), JsonNode.class);
            } catch (RuntimeException ex) {
                throw new Rejected("INVALID_OUTPUTS", "data.outputs 字符串不是合法 JSON");
            }
        }
        if (!outputs.isObject()) {
            throw new Rejected("INVALID_OUTPUTS", "data.outputs 不是 JSON 对象");
        }
        return outputs;
    }

    /** items 数量、symbol 集合、TASCode 格式与唯一性。 */
    private List<TaWorkflowReceipt.Item> items(JsonNode items, List<String> expectedSymbols) {
        if (items == null || !items.isArray()) {
            throw new Rejected("MISSING_ITEMS", "缺少 items");
        }
        Set<String> expected = new LinkedHashSet<>(expectedSymbols);
        if (items.size() != expected.size()) {
            throw new Rejected("ITEM_COUNT_MISMATCH", "items 数量与请求标的数不一致");
        }
        Set<String> seenSymbols = new LinkedHashSet<>();
        Set<String> seenCodes = new LinkedHashSet<>();
        List<TaWorkflowReceipt.Item> result = new ArrayList<>(items.size());
        for (JsonNode item : items) {
            if (!item.isObject()) {
                throw new Rejected("INVALID_ITEM", "items 含非对象元素");
            }
            String symbol = item.path("symbol").asText("");
            if (!expected.contains(symbol)) {
                throw new Rejected("UNEXPECTED_SYMBOL", "items 出现请求外的标的");
            }
            if (!seenSymbols.add(symbol)) {
                throw new Rejected("DUPLICATE_SYMBOL", "items 出现重复标的");
            }
            String tasCode = item.path("TASCode").asText("");
            if (!TAS_CODE.matcher(tasCode).matches()) {
                throw new Rejected("INVALID_TAS_CODE", "TASCode 缺失或格式非法");
            }
            if (!seenCodes.add(tasCode)) {
                throw new Rejected("DUPLICATE_TAS_CODE", "items 出现重复 TASCode");
            }
            result.add(new TaWorkflowReceipt.Item(symbol, tasCode, item.path("status").asText("")));
        }
        if (!seenSymbols.containsAll(expected)) {
            throw new Rejected("MISSING_SYMBOL", "items 缺少请求标的");
        }
        return List.copyOf(result);
    }

    private static Instant parseInstant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ex) {
            throw new Rejected("INVALID_ACCEPTED_AT", "acceptedAt 无法解析");
        }
    }

    private static String difyRunId(JsonNode response, JsonNode data) {
        String runId = response.path("workflow_run_id").asText("");
        if (runId.isBlank()) {
            runId = data.path("id").asText("");
        }
        return runId.isBlank() ? null : runId;
    }

    /**
     * 回执不可受理。
     *
     * <p>属于“整批拒绝”语义：调用方不得写入任何 TASCode，也不得把批次置为受理成功。</p>
     */
    public static final class Rejected extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String reasonCode;

        public Rejected(String reasonCode, String message) {
            super(message);
            this.reasonCode = reasonCode;
        }

        /** 稳定的内部原因码，用于日志与错误分类，不对外暴露。 */
        public String reasonCode() {
            return reasonCode;
        }
    }
}