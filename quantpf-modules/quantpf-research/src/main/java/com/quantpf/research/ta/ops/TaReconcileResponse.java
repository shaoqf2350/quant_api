package com.quantpf.research.ta.ops;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * TA-3 对账出参（详设 §5.5）。
 *
 * <p>TA 只返回它产生的状态；{@code validationStatus/humanReviewStatus/businessStatus}
 * 由本地合并，不在此记录。</p>
 */
public record TaReconcileResponse(boolean ok, String nextCursor, int total, List<Task> tasks) {

    /**
     * 任务行。
     */
    public record Task(String pCode, String market, String analysisDate, String contentHash, String taskStatus,
                       List<Item> items) {
    }

    /**
     * 标的行。
     */
    public record Item(String symbol, String tasCode, String status, String artifactStatus, String pushStatus,
                       FailureReason failureReason) {
    }

    /**
     * 失败原因。
     */
    public record FailureReason(String category, String message) {
    }

    /**
     * 解析响应（未知字段忽略）。
     *
     * @param root JSON 根
     * @return 响应
     */
    public static TaReconcileResponse parse(JsonNode root) {
        List<Task> tasks = new ArrayList<>();
        JsonNode array = root.path("tasks");
        if (array != null && array.isArray()) {
            for (JsonNode node : array) {
                List<Item> items = new ArrayList<>();
                JsonNode itemArray = node.path("items");
                if (itemArray != null && itemArray.isArray()) {
                    for (JsonNode item : itemArray) {
                        JsonNode failure = item.path("failureReason");
                        items.add(new Item(text(item, "symbol"), text(item, "TASCode"), text(item, "status"),
                            text(item, "artifactStatus"), text(item, "pushStatus"),
                            failure == null || !failure.isObject() ? null
                                : new FailureReason(text(failure, "category"), text(failure, "message"))));
                    }
                }
                tasks.add(new Task(text(node, "PCode"), text(node, "market"), text(node, "analysisDate"),
                    text(node, "contentHash"), text(node, "taskStatus"), items));
            }
        }
        return new TaReconcileResponse(root.path("ok").asBoolean(false),
            text(root, "nextCursor"), root.path("total").asInt(0), tasks);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? null : value.asString();
    }
}