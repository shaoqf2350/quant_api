package com.quantpf.research.ta;

import com.quantpf.research.seminar.TaContentHashService;

import java.time.Instant;
import java.util.List;

/**
 * 一次 TA-1 派发所需的全部不可变输入（详设 §5.1）。
 *
 * <p>由 {@link SeminarTaBatchService} 在任务事务内从已冻结快照构造，
 * 交给 {@link TaWorkflowRequestBuilder} 生成 {@code qpf.ta.task.v1} 请求体。
 * 这些值一经生成即冻结：重试必须复用同一份，不允许重新取数。</p>
 *
 * @param taskId       研讨任务主键
 * @param batchId      TA 批次主键；创建阶段尚未分配时为 {@code null}
 * @param pcode        PCode，等于 {@code seminar_task.task_code}（19 位数字）
 * @param market       TA 市场编码，本期为 {@code a_share}
 * @param analysisDate 市场本地分析日，{@code YYYY-MM-DD}
 * @param asOf         研究点时（UTC）
 * @param grantId      外发授权 ID，来自外发授权链路，不得在本地新造
 * @param assets       标的列表，1–30 个，{@code symbol} 不带交易所后缀
 */
public record TaSubmitCommand(long taskId, Long batchId, String pcode, String market, String analysisDate,
                              Instant asOf, String grantId, List<TaContentHashService.Asset> assets) {

    /** 标的数量，便捷访问。 */
    public int assetCount() {
        return assets == null ? 0 : assets.size();
    }
}