package com.quantpf.research.ta.ops;

import tools.jackson.databind.JsonNode;

/**
 * TA-4 修复出参（详设 §5.6）。
 *
 * @param ok      受理标志
 * @param pcode   PCode
 * @param tasCode TASCode
 * @param action  动作
 * @param status  ACCEPTED / QUEUED / IGNORED / REJECTED
 * @param message 说明
 */
public record TaRepairResponse(boolean ok, String pcode, String tasCode, String action, String status,
                               String message) {

    /**
     * 宽松解析（未知字段忽略）。
     *
     * @param root JSON 根
     * @return 响应
     */
    public static TaRepairResponse parse(JsonNode root) {
        return new TaRepairResponse(root.path("ok").asBoolean(false), text(root, "PCode"),
            text(root, "TASCode"), text(root, "action"), text(root, "status"), text(root, "message"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? null : value.asString();
    }
}