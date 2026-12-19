package com.quantpf.research.data.spi;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 缺失项（5.1 兼容扩展）。
 *
 * <p>旧字段 {@code dataset}/{@code reason} 保留且顺序不变；新增 {@code field}、
 * {@code reason_code}、{@code as_of}、{@code expected_ready_at}、{@code alternative_dataset}。
 * 旧调用方忽略新增字段即可。</p>
 *
 * @param dataset             数据集（沿用现有值）
 * @param reason              原有可读原因，不得为空
 * @param field               具体子字段；数据集级缺失为 null
 * @param reasonCode          结构化原因码，不得为空
 * @param asOf                {@code STALE} 时的实际数据截止时点；未知为 null
 * @param expectedReadyAt     仅确切知道时给，未知为 null
 * @param alternativeDataset  确有等价替代时给，没有为 null
 */
public record MissingItem(String dataset, String reason, String field, MissingReasonCode reasonCode,
                          Instant asOf, Instant expectedReadyAt, String alternativeDataset) {

    public MissingItem {
        if (dataset == null || dataset.isBlank()) {
            throw new IllegalArgumentException("dataset 不得为空");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason 不得为空");
        }
        if (reasonCode == null) {
            throw new IllegalArgumentException("reason_code 不得为空");
        }
    }

    /** 数据集级缺失。 */
    public static MissingItem of(String dataset, MissingReasonCode reasonCode, String reason) {
        return new MissingItem(dataset, reason, null, reasonCode, null, null, null);
    }

    /** 字段级缺失。 */
    public static MissingItem of(String dataset, String field, MissingReasonCode reasonCode, String reason) {
        return new MissingItem(dataset, reason, field, reasonCode, null, null, null);
    }

    /** 过期缺失：必须带实际数据截止时点。 */
    public static MissingItem stale(String dataset, String field, String reason, Instant asOf) {
        return new MissingItem(dataset, reason, field, MissingReasonCode.STALE, asOf, null, null);
    }

    /** 转成对外 JSON 形状；旧字段在前，新增字段在后。 */
    public Map<String, Object> toJson() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dataset", dataset);
        row.put("reason", reason);
        row.put("field", field);
        row.put("reason_code", reasonCode.name());
        row.put("as_of", asOf == null ? null : asOf.toString());
        row.put("expected_ready_at", expectedReadyAt == null ? null : expectedReadyAt.toString());
        row.put("alternative_dataset", alternativeDataset);
        return row;
    }
}
