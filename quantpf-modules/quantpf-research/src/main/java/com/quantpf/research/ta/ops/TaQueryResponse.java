package com.quantpf.research.ta.ops;

import tools.jackson.databind.JsonNode;

/**
 * TA-2 查询出参（详设 §5.4 出参 13 字段）。
 *
 * <p>TA 只返回它产生的状态；{@code validationStatus/humanReviewStatus/businessStatus}
 * 由 {@link LocalStateMergeService} 本地合并，<b>不在此记录</b>。</p>
 *
 * @param ok                TA 受理标志
 * @param pcode             PCode
 * @param tasCode           TASCode
 * @param market            市场码
 * @param symbol            标的
 * @param externalStatus    QUEUED/RUNNING/DONE/FAILED/TIMED_OUT/UNKNOWN
 * @param artifactStatus    PENDING_UPLOAD/AVAILABLE/FAILED
 * @param report            报告描述（可为空）
 * @param failureReason     失败原因（可为空）
 * @param attempts          尝试次数
 * @param updatedAt          TA 侧更新时间（原样字符串）
 * @param lastReconciledAt  TA 侧对账时间（只读回显）
 * @param contentHash       TA 侧内容哈希
 */
public record TaQueryResponse(boolean ok, String pcode, String tasCode, String market, String symbol,
                              String externalStatus, String artifactStatus, Report report,
                              FailureReason failureReason, Integer attempts, String updatedAt,
                              String lastReconciledAt, String contentHash) {

    /**
     * 报告描述。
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
    public record FailureReason(String category, String message) {
    }

    /**
     * 从 JSON 树解析（未知字段忽略，前向兼容）。
     *
     * @param root 响应根节点
     * @return 响应
     */
    public static TaQueryResponse parse(JsonNode root) {
        JsonNode report = root.path("report");
        JsonNode failure = root.path("failureReason");
        return new TaQueryResponse(root.path("ok").asBoolean(false),
            text(root, "PCode"), text(root, "TASCode"), text(root, "market"), text(root, "symbol"),
            text(root, "externalStatus"), text(root, "artifactStatus"),
            report == null || !report.isObject() ? null : new Report(text(report, "externalReportId"),
                text(report, "externalArtifactKey"), text(report, "artifactVersion"), text(report, "objectKey"),
                text(report, "sha256"), report.path("sizeBytes").isIntegralNumber()
                    ? report.path("sizeBytes").asLong() : null, text(report, "mime")),
            failure == null || !failure.isObject() ? null : new FailureReason(text(failure, "category"),
                text(failure, "message")),
            root.path("attempts").isIntegralNumber() ? root.path("attempts").asInt() : null,
            text(root, "updatedAt"), text(root, "lastReconciledAt"), text(root, "contentHash"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? null : value.asString();
    }
}