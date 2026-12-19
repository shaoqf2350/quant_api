package com.quantpf.marketdata.collect;

/**
 * K 线采集结果（薄链路，《过渡期免费数据源接入方案_详细设计》§3.2）。
 *
 * <p>{@code repaired} 为 REPAIR 语义计数：命中已存在行（同标的+周期+时间）时，
 * 只把空缺的持仓量/结算价等字段补上，不改写既有 OHLC 与成交量。</p>
 */
public record KlineCollectResult(
    Long taskId,
    String taskCode,
    String status,
    String instrumentCode,
    String exchangeCode,
    String vendSymbol,
    String timeframe,
    int adjust,
    String begDate,
    String endDate,
    long fetched,
    long inserted,
    long repaired,
    long skippedDuplicates,
    long invalidRejected,
    long futureRejected,
    String minBarDate,
    String maxBarDate,
    String unitPolicy,
    Long snapshotId,
    boolean snapshotSkipped,
    String note) {
}
