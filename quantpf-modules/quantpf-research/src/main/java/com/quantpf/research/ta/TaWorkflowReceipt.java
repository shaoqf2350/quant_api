package com.quantpf.research.ta;

import java.time.Instant;
import java.util.List;

/**
 * TA-1 受理回执（详设 §5.1 出参、§5.2 出参）。
 *
 * <p>只承载 TA 明确返回的内容：{@code taskStatus} 在受理回执中恒为 {@code ACCEPTED}，
 * 其余状态一律经 TA-2 查询，不得由本回执推导。</p>
 *
 * @param ok         必须为 {@code true}
 * @param pcode      必须与请求的 PCode 完全一致
 * @param action     {@code created} 或 {@code exists}
 * @param taskStatus 受理回执中恒为 {@code ACCEPTED}
 * @param acceptedAt TA 受理时间（UTC）
 * @param difyRunId  Dify 运行 ID，可为空（仅用于留痕）
 * @param items      每个标的一条，{@code status} 恒为 {@code QUEUED}
 */
public record TaWorkflowReceipt(boolean ok, String pcode, String action, String taskStatus, Instant acceptedAt,
                                String difyRunId, List<Item> items) {

    /**
     * 单个标的的受理结果。
     *
     * @param symbol  证券代码，与请求中的 {@code symbol} 精确对应
     * @param tasCode TA 生成的标的执行编码，1–24 位
     * @param status  恒为 {@code QUEUED}，只表示“已受理入队”
     */
    public record Item(String symbol, String tasCode, String status) {
    }
}