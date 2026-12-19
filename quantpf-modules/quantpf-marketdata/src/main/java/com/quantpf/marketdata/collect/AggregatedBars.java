package com.quantpf.marketdata.collect;

import java.util.List;

/**
 * 周期聚合结果（P6/P8，《过渡期免费数据源接入方案_详细设计》§3.6）。
 *
 * @param timeframe     派生周期：WEEK / MONTH
 * @param sourceTimeframe 输入源周期（当前固定 DAY）
 * @param method        聚合方法标识（写入 source 或 pit_version 用于区分 native/derived）
 * @param aggregatorVersion 聚合器版本
 * @param bars          聚合后的 K 线（复用 CanonicalBar 结构）
 * @param inputBarCount 参与聚合的日线条数
 * @param partialWeeks  输入日线不足以覆盖完整周期的分组数（缺口周/月）
 * @param minInputDate  输入日线最早日期
 * @param maxInputDate  输入日线最晚日期
 * @param openInterestEnd 每根派生 bar 的期末持仓量（期货；与 bars 同序，股票为空）
 */
public record AggregatedBars(
    String timeframe,
    String sourceTimeframe,
    String method,
    String aggregatorVersion,
    List<EastmoneyKlineAdapter.CanonicalBar> bars,
    int inputBarCount,
    int partialPeriods,
    String minInputDate,
    String maxInputDate,
    List<java.math.BigDecimal> openInterestEnd) {

    /** 聚合方法固定标识（写入 source 字段后缀与 pit_version，用于区分原生/派生）。 */
    public static final String METHOD = "DERIVED_FROM_DAILY";

    /** 聚合器版本（算法变更时递增，历史派生数据可据此复算）。 */
    public static final String VERSION = "ohlcv-calendar-v1";
}
