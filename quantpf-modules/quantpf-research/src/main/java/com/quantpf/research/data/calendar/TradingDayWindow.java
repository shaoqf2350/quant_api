package com.quantpf.research.data.calendar;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.List;

/**
 * 交易日窗口（详设 §5.6.4 ①）：探针与采集共用同一实现，禁止两处各写一套。
 *
 * <p>窗口 = 最近 N 个交易日（{@code calendar_code='CN_A_SHARE' AND is_open=1}，按
 * {@code market_local_date} 倒序取 N 个），N 与采集端同键
 * {@code quantpf.research.data.collector.backfill-days}（默认 5）。</p>
 *
 * <p>日历缺失或不足 N 天时退回自然日窗口并 WARN，不静默退化。</p>
 */
public final class TradingDayWindow {

    private static final Logger LOG = LoggerFactory.getLogger(TradingDayWindow.class);

    public static final String CALENDAR_CODE = "CN_A_SHARE";

    private TradingDayWindow() {
    }

    /**
     * 窗口描述。
     *
     * @param from            起日（第 N 个交易日）
     * @param to              止日（analysisDate）
     * @param tradingDayBased true 表示按交易日推算，false 表示退回自然日
     */
    public record Window(LocalDate from, LocalDate to, boolean tradingDayBased) {
    }

    /**
     * 倒序取截至 {@code asOf} 的最近 N 个交易日。
     *
     * @param jdbc         连接（可为 null，返回空表）
     * @param calendarCode 日历代码
     * @param n            交易日数
     * @param asOf         截至日（含）
     * @return 日期列表（从近到远）
     */
    public static List<LocalDate> lastN(JdbcTemplate jdbc, String calendarCode, int n, LocalDate asOf) {
        if (jdbc == null || n <= 0 || asOf == null) {
            return List.of();
        }
        try {
            return jdbc.query("""
                SELECT d.market_local_date FROM quantpf_calendar_day d
                JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
                WHERE f.calendar_code=? AND d.is_open=1 AND d.market_local_date<=?
                ORDER BY d.market_local_date DESC LIMIT ?
                """, (rs, i) -> rs.getDate(1).toLocalDate(), calendarCode, asOf, n);
        } catch (RuntimeException ex) {
            LOG.warn("取最近 {} 个交易日失败（calendar_code={}）：{}", n, calendarCode, ex.getMessage());
            return List.of();
        }
    }

    /**
     * 计算截至 {@code analysisDate} 的窗口；不足 N 天退回自然日并 WARN。
     *
     * @param jdbc         连接
     * @param n            交易日数（与 backfill-days 同键）
     * @param analysisDate 分析日（窗口止日）
     * @return 窗口
     */
    public static Window of(JdbcTemplate jdbc, int n, LocalDate analysisDate) {
        int size = Math.max(1, n);
        List<LocalDate> days = lastN(jdbc, CALENDAR_CODE, size, analysisDate);
        if (days.size() == size) {
            return new Window(days.get(size - 1), analysisDate, true);
        }
        LOG.warn("日历不足 {} 个交易日（实际 {} 个，analysisDate={}），退回自然日窗口",
            size, days.size(), analysisDate);
        return new Window(analysisDate.minusDays(size), analysisDate, false);
    }
}
