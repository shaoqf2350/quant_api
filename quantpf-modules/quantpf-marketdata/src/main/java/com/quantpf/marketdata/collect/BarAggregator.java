package com.quantpf.marketdata.collect;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 日线 → 周线/月线聚合器（P6/P8，《过渡期免费数据源接入方案_详细设计》§3.6）。
 *
 * <p>规则（确定性，可复算）：</p>
 * <ul>
 *   <li>周：按 ISO 周（周一为起点）分组；月：按自然月分组。</li>
 *   <li>OHLC：开 = 组内首个交易日的开；高 = 组内最高；低 = 组内最低；收 = 组内最后一个交易日的收。</li>
 *   <li>成交量/成交额：组内累加（源单位保持，不做换算）。</li>
 *   <li>持仓量：取组内最后一个交易日的值（期货期末持仓，不是累加）。</li>
 *   <li>换手率：组内算术平均（仅当全部输入非空时给出，否则 null——不部分填充）。</li>
 *   <li>分组以「该组内实际存在的交易日」为准；停牌/缺失日不补价、不补量。</li>
 *   <li>每条派生 bar 的 barTime 统一取「组内最后一个交易日」的 00:00，
 *       与既有日线口径一致（日线也用当日 00:00），便于按时间键幂等。</li>
 * </ul>
 *
 * <p>本聚合器只做确定性算术，不做任何推断或用模型补数。</p>
 */
@Component
public class BarAggregator {

    /** 聚合周期。 */
    public enum Period { WEEK, MONTH }

    /**
     * 把日线序列聚合为周线或月线。
     *
     * @param daily 已按 tradeDate 升序排列的日线（调用方保证顺序；本方法内部再排序一次）
     */
    public AggregatedBars aggregate(List<EastmoneyKlineAdapter.CanonicalBar> daily,
                                    List<BigDecimal> dailyOpenInterest,
                                    Period period) {
        if (daily == null || daily.isEmpty()) {
            return new AggregatedBars(period.name(), "DAY", AggregatedBars.METHOD, AggregatedBars.VERSION,
                List.of(), 0, 0, null, null, List.of());
        }
        // 按日期升序，保证「首开/末收」语义
        TreeMap<LocalDate, Integer> order = new TreeMap<>();
        for (int i = 0; i < daily.size(); i++) {
            order.putIfAbsent(daily.get(i).tradeDate(), i);
        }
        // 按周期键分组，保持时间升序
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (Map.Entry<LocalDate, Integer> e : order.entrySet()) {
            groups.computeIfAbsent(periodKey(e.getKey(), period), k -> new ArrayList<>()).add(e.getValue());
        }

        List<EastmoneyKlineAdapter.CanonicalBar> out = new ArrayList<>();
        List<BigDecimal> oiOut = new ArrayList<>();
        int partial = 0;
        for (Map.Entry<String, List<Integer>> g : groups.entrySet()) {
            List<Integer> idx = g.getValue();
            EastmoneyKlineAdapter.CanonicalBar first = null;
            BigDecimal high = null;
            BigDecimal low = null;
            EastmoneyKlineAdapter.CanonicalBar last = null;
            BigDecimal volSum = BigDecimal.ZERO;
            BigDecimal amtSum = BigDecimal.ZERO;
            boolean hasVol = false;
            boolean hasAmt = false;
            BigDecimal trSum = BigDecimal.ZERO;
            int trCount = 0;
            boolean trAllPresent = true;
            BigDecimal lastOi = null;
            int usable = 0;

            for (Integer i : idx) {
                EastmoneyKlineAdapter.CanonicalBar b = daily.get(i);
                if (b.open() == null || b.high() == null || b.low() == null || b.close() == null) {
                    partial++;
                    continue;
                }
                usable++;
                if (first == null || b.tradeDate().isBefore(first.tradeDate())) {
                    first = b;
                }
                if (last == null || b.tradeDate().isAfter(last.tradeDate())) {
                    last = b;
                }
                high = (high == null || b.high().compareTo(high) > 0) ? b.high() : high;
                low = (low == null || b.low().compareTo(low) < 0) ? b.low() : low;
                if (b.volume() != null) {
                    volSum = volSum.add(b.volume());
                    hasVol = true;
                }
                if (b.amount() != null) {
                    amtSum = amtSum.add(b.amount());
                    hasAmt = true;
                }
                if (b.turnoverRate() != null) {
                    trSum = trSum.add(b.turnoverRate());
                    trCount++;
                } else {
                    trAllPresent = false;
                }
                if (dailyOpenInterest != null && i < dailyOpenInterest.size()
                    && dailyOpenInterest.get(i) != null) {
                    lastOi = dailyOpenInterest.get(i);
                }
            }
            if (usable == 0 || first == null || last == null) {
                partial++;
                continue;
            }
            BigDecimal tr = (trAllPresent && trCount > 0)
                ? trSum.divide(BigDecimal.valueOf(trCount), 8, java.math.RoundingMode.HALF_UP)
                : null;
            out.add(new EastmoneyKlineAdapter.CanonicalBar(
                last.tradeDate(),
                first.open(),
                last.close(),
                high,
                low,
                hasVol ? volSum : null,
                hasAmt ? amtSum : null,
                tr));
            oiOut.add(lastOi);
        }
        String minIn = daily.stream().map(EastmoneyKlineAdapter.CanonicalBar::tradeDate)
            .min(LocalDate::compareTo).map(LocalDate::toString).orElse(null);
        String maxIn = daily.stream().map(EastmoneyKlineAdapter.CanonicalBar::tradeDate)
            .max(LocalDate::compareTo).map(LocalDate::toString).orElse(null);
        return new AggregatedBars(period.name(), "DAY", AggregatedBars.METHOD, AggregatedBars.VERSION,
            out, daily.size(), partial, minIn, maxIn, oiOut);
    }

    /** 周期分组键：周用 ISO 周（周一 ISO 字符串），月用 yyyy-MM。 */
    static String periodKey(LocalDate date, Period period) {
        if (period == Period.MONTH) {
            return String.format("%d-%02d", date.getYear(), date.getMonthValue());
        }
        LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return monday.toString();
    }
}
