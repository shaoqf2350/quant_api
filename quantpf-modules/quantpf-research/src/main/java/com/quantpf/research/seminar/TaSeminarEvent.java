package com.quantpf.research.seminar;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PS-2（TA 结果回调）报文（详设 §5.9 入参字段表、IMPL-2.6）。
 *
 * <p>解析即校验：任何字段不合格都抛 {@link Invalid}，由入口映射成契约
 * 400 {@code INVALID_SCHEMA} / {@code INVALID_IDENTIFIER}。<b>不做"尽量解析"</b>。</p>
 *
 * @param normalized 规范化 JSON（键排序、无多余空白），用于 {@code body_hash}
 */
public record TaSeminarEvent(String schemaVersion, String eventId, Long eventSequence, String pcode, String tasCode,
                             String market, String symbol, String status, String decision, String summary,
                             Report report, Boolean reportPending, Failure failureReason, Integer attempt,
                             Instant completedAt, List<String> warnings, String normalized) {

    /** 契约 8 值市场码。 */
    public static final Set<String> MARKETS = Set.of("a_share", "futures_cn", "futures_global", "forex",
        "gold", "fund_etf", "fund_otc", "us_stock");
    /** DONE 的决策枚举。 */
    public static final Set<String> DECISIONS = Set.of("BULLISH", "BEARISH", "NEUTRAL", "UNKNOWN");
    /** 允许的报告 MIME。 */
    public static final Set<String> REPORT_MIME = Set.of("text/markdown", "text/plain", "application/json");

    static final String SCHEMA = "qpf.ta.event.v1";
    private static final Pattern EVENT_ID = Pattern.compile("evt-[A-Za-z0-9._:-]{1,120}");
    private static final Pattern PCODE = Pattern.compile("[0-9]{19}");
    private static final Pattern TAS_CODE = Pattern.compile("[A-Za-z0-9_-]{1,24}");
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final int MAX_TEXT = 2000;
    private static final int MAX_WARNINGS = 20;

    /**
     * 报告描述（7 字段齐全才收）。
     *
     * @param externalReportId    外部报告 ID
     * @param externalArtifactKey 外部产物键
     * @param artifactVersion     版本
     * @param objectKey           TA 侧对象键
     * @param sha256              文件 SHA-256
     * @param sizeBytes           字节数
     * @param mime                MIME
     */
    public record Report(String externalReportId, String externalArtifactKey, String artifactVersion,
                         String objectKey, String sha256, Long sizeBytes, String mime) {
    }

    /**
     * 失败原因。
     *
     * @param category 分类
     * @param message  说明
     */
    public record Failure(String category, String message) {
    }

    /** 字段级校验失败（400）。 */
    public static final class Invalid extends RuntimeException {
        private final String code;
        private final String field;

        Invalid(String code, String field, String message) {
            super(message);
            this.code = code;
            this.field = field;
        }

        public String code() {
            return code;
        }

        public String field() {
            return field;
        }
    }

    /**
     * 解析并校验回调正文。
     *
     * @param raw  原始请求字节（验签通过后的同一份字节）
     * @param json 严格校验重复键的 JsonMapper
     * @return 事件
     */
    public static TaSeminarEvent parse(byte[] raw, JsonMapper json) {
        JsonNode root;
        try {
            root = json.readTree(new String(raw, StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            throw new Invalid("INVALID_SCHEMA", "body", "请求体不是合法 JSON");
        }
        if (root == null || !root.isObject()) {
            throw new Invalid("INVALID_SCHEMA", "body", "请求体必须是 JSON 对象");
        }
        text(root, "schemaVersion", true, 32);
        if (!SCHEMA.equals(root.path("schemaVersion").asString(""))) {
            throw new Invalid("INVALID_SCHEMA", "schemaVersion", "schemaVersion 必须为 " + SCHEMA);
        }
        String eventId = text(root, "eventId", true, 128);
        if (!EVENT_ID.matcher(eventId).matches()) {
            throw new Invalid("INVALID_IDENTIFIER", "eventId", "eventId 格式不合法");
        }
        long sequence = number(root, "eventSequence", true, 1, Long.MAX_VALUE);
        String pcode = text(root, "PCode", true, 19);
        if (!PCODE.matcher(pcode).matches()) {
            throw new Invalid("INVALID_IDENTIFIER", "PCode", "PCode 必须为 19 位数字");
        }
        String tasCode = text(root, "TASCode", true, 24);
        if (!TAS_CODE.matcher(tasCode).matches()) {
            throw new Invalid("INVALID_IDENTIFIER", "TASCode", "TASCode 格式不合法");
        }
        String market = text(root, "market", true, 16);
        if (!MARKETS.contains(market)) {
            throw new Invalid("INVALID_SCHEMA", "market", "market 不在契约 8 值内");
        }
        String symbol = text(root, "symbol", true, 64);
        String status = text(root, "status", true, 16);
        if (!"DONE".equals(status) && !"FAILED".equals(status)) {
            throw new Invalid("INVALID_SCHEMA", "status", "status 只能是 DONE 或 FAILED");
        }
        if (!root.path("attempt").isIntegralNumber() || root.path("attempt").asInt() < 1) {
            throw new Invalid("INVALID_SCHEMA", "attempt", "attempt 必须是 >=1 的整数");
        }
        int attempt = root.path("attempt").asInt();
        Instant completedAt;
        try {
            String value = text(root, "completedAt", true, 64);
            completedAt = Instant.parse(value);
        } catch (DateTimeParseException ex) {
            throw new Invalid("INVALID_SCHEMA", "completedAt", "completedAt 必须是 ISO-8601");
        }
        List<String> warnings = warnings(root);

        String decision = null;
        String summary = null;
        Report report = null;
        Boolean reportPending = null;
        Failure failure = null;
        if ("DONE".equals(status)) {
            decision = text(root, "decision", true, 16);
            if (!DECISIONS.contains(decision)) {
                throw new Invalid("INVALID_SCHEMA", "decision", "decision 不在契约枚举内");
            }
            summary = text(root, "summary", true, MAX_TEXT);
            JsonNode pendingNode = root.path("reportPending");
            reportPending = pendingNode.isBoolean() ? pendingNode.asBoolean() : Boolean.FALSE;
            JsonNode reportNode = root.path("report");
            if (reportPending) {
                if (reportNode != null && !reportNode.isMissingNode() && !reportNode.isNull()) {
                    throw new Invalid("INVALID_SCHEMA", "report", "reportPending=true 时不得同时给 report");
                }
            } else {
                report = report(reportNode);
            }
        } else {
            JsonNode failureNode = root.path("failureReason");
            if (failureNode == null || !failureNode.isObject()) {
                throw new Invalid("INVALID_SCHEMA", "failureReason", "FAILED 必须给 failureReason");
            }
            // 嵌套字段用点路径回报，便于对方自检时精确定位（原来是裸 "category"/"message"）。
            try {
                failure = new Failure(text(failureNode, "category", true, 64),
                    text(failureNode, "message", true, MAX_TEXT));
            } catch (Invalid ex) {
                String field = ex.field();
                throw new Invalid(ex.code(), "category".equals(field) || "message".equals(field)
                    ? "failureReason." + field : field, ex.getMessage());
            }
            JsonNode reportNode = root.path("report");
            if (reportNode != null && !reportNode.isMissingNode() && !reportNode.isNull()) {
                throw new Invalid("INVALID_SCHEMA", "report", "FAILED 不得携带 report");
            }
        }
        String normalized;
        try {
            normalized = json.writeValueAsString(root);
        } catch (RuntimeException ex) {
            throw new Invalid("INVALID_SCHEMA", "body", "请求体无法规范化");
        }
        return new TaSeminarEvent(SCHEMA, eventId, sequence, pcode, tasCode, market, symbol, status, decision,
            summary, report, reportPending, failure, attempt, completedAt, warnings, normalized);
    }

    private static Report report(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new Invalid("INVALID_SCHEMA", "report", "reportPending!=true 时必须给 report");
        }
        String externalReportId = text(node, "externalReportId", true, 128);
        String externalArtifactKey = text(node, "externalArtifactKey", true, 128);
        String artifactVersion = text(node, "artifactVersion", true, 64);
        String objectKey = text(node, "objectKey", true, 512);
        String sha256 = text(node, "sha256", true, 64);
        if (!SHA256.matcher(sha256).matches()) {
            throw new Invalid("INVALID_SCHEMA", "report.sha256", "sha256 必须是 64 位小写 hex");
        }
        long size = number(node, "sizeBytes", true, 1, Integer.MAX_VALUE);
        String mime = text(node, "mime", true, 64);
        if (!REPORT_MIME.contains(mime)) {
            throw new Invalid("INVALID_SCHEMA", "report.mime", "mime 不在允许范围");
        }
        return new Report(externalReportId, externalArtifactKey, artifactVersion, objectKey, sha256, size, mime);
    }

    private static List<String> warnings(JsonNode root) {
        JsonNode node = root.path("warnings");
        if (node == null || node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new Invalid("INVALID_SCHEMA", "warnings", "warnings 必须是数组");
        }
        if (node.size() > MAX_WARNINGS) {
            throw new Invalid("INVALID_SCHEMA", "warnings", "warnings 最多 " + MAX_WARNINGS + " 条");
        }
        List<String> values = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            if (!item.isString() || item.asString().length() > 500) {
                throw new Invalid("INVALID_SCHEMA", "warnings", "warnings 元素必须是字符串");
            }
            values.add(item.asString());
        }
        return List.copyOf(values);
    }

    private static String text(JsonNode node, String field, boolean required, int max) {
        JsonNode value = node.path(field);
        if (value == null || value.isMissingNode() || value.isNull() || !value.isString()) {
            if (required) {
                throw new Invalid("INVALID_SCHEMA", field, field + " 缺失或非字符串");
            }
            return null;
        }
        String text = value.asString();
        if (required && text.isBlank()) {
            throw new Invalid("INVALID_SCHEMA", field, field + " 不能为空");
        }
        if (text.length() > max) {
            throw new Invalid("INVALID_SCHEMA", field, field + " 超过长度上限 " + max);
        }
        return text;
    }

    private static long number(JsonNode node, String field, boolean required, long min, long max) {
        JsonNode value = node.path(field);
        if (value == null || value.isMissingNode() || value.isNull() || !value.isIntegralNumber()) {
            throw new Invalid("INVALID_SCHEMA", field, field + " 必须是整数");
        }
        long number = value.asLong();
        if (number < min || number > max) {
            throw new Invalid("INVALID_SCHEMA", field, field + " 超出范围");
        }
        return number;
    }
}