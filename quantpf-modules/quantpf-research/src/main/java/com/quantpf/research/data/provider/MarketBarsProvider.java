package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D1 market.bars：唯一接真实本地表的实现（{@code quantpf_market_bar}）。
 *
 * <p>口径（详设 §3.4 / §5.10.1 D1）：
 * <ul>
 *   <li>点时过滤用 {@code COALESCE(available_at, created_at) <= asOf}——{@code available_at} 由
 *       {@code V1_39_0} 新增、语义为"首次可用时间"，历史行可能为 NULL，故回落 {@code created_at}；</li>
 *   <li>{@code amount} 取 {@code turnover}（成交额），不新增重复列；</li>
 *   <li>{@code turnoverRate} 取 {@code turnover_rate}（{@code V1_39_0} 已加列），无值才置 {@code null} 并进 {@code missing}；</li>
 *   <li>契约 {@code period} 取 {@code 1d/1w/1M/30m}，落库 {@code timeframe} 为
 *       {@code DAY/WEEK/MONTH/30M}，二者必须映射，不得直传。</li>
 * </ul>
 */
@Component
public class MarketBarsProvider implements AgentDatasetProvider {

    /** 契约 period → 落库 timeframe。 */
    private static final Map<String, String> PERIOD_TO_TIMEFRAME = Map.of(
        "1d", "DAY",
        "1w", "WEEK",
        "1M", "MONTH",
        "30m", "30M");

    private final JdbcTemplate jdbc;
    private final int windowDays;

    /** 兼容既有连库测试（只测 probe）；生产用下方注入构造器。 */
    public MarketBarsProvider() {
        this(null, 5);
    }

    public MarketBarsProvider(JdbcTemplate jdbc) {
        this(jdbc, 5);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MarketBarsProvider(JdbcTemplate jdbc,
                              @org.springframework.beans.factory.annotation.Value(
                                  "${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        this.jdbc = jdbc;
        this.windowDays = Math.max(1, windowDays);
    }

    @Override
    public String datasetName() {
        return "market.bars";
    }

    @Override
    public String datasetRef() {
        return "D1";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            java.time.LocalDate day = context == null || context.analysisDate() == null
                || context.analysisDate().isBlank() ? null : java.time.LocalDate.parse(context.analysisDate());
            String upper = day == null ? "9999-12-31 23:59:59" : day + " 23:59:59";
            String lower;
            if (day == null) {
                lower = "1970-01-01 00:00:00";
            } else {
                // §5.6.4 ①：窗口按最近 N 个交易日（与采集端同键同实现），不是自然日
                lower = com.quantpf.research.data.calendar.TradingDayWindow.of(jdbc, windowDays, day).from()
                    + " 00:00:00";
            }
            // §5.6.4 ②：缺值只统计 asset_class='STOCK'（指数本无 turnover_rate），指数行单列展示
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT COUNT(*) c, MIN(b.bar_time) mn, MAX(b.bar_time) mx,
                       SUM(CASE WHEN b.turnover_rate IS NULL AND i.asset_class='STOCK' THEN 1 ELSE 0 END) miss_tr,
                       SUM(CASE WHEN i.asset_class<>'STOCK' THEN 1 ELSE 0 END) non_stock
                FROM quantpf_market_bar b LEFT JOIN quantpf_instrument i ON i.pk_id=b.instrument_id
                WHERE COALESCE(b.available_at,b.created_at) BETWEEN ? AND ?
                """, lower, upper);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                return ReadinessProbe.notReady("无数据源：quantpf_market_bar 0 行（未采集）");
            }
            java.time.LocalDate from = dateOf(row.get("mn"));
            java.time.LocalDate to = dateOf(row.get("mx"));
            long missTr = row.get("miss_tr") == null ? 0L : ((Number) row.get("miss_tr")).longValue();
            long nonStock = row.get("non_stock") == null ? 0L : ((Number) row.get("non_stock")).longValue();
            return missTr > 0
                ? ReadinessProbe.partial(from, to, count, "个股换手率缺 " + missTr + " 行；指数 " + nonStock
                    + " 行不计（指数无 turnover_rate）", null)
                : ReadinessProbe.ready(from, to, count, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("行情探针失败：" + ex.getClass().getSimpleName());
        }
    }

    /** 探针窗口长度取自 {@code backfill-days}，与采集端同键（§5.6.4 ①）。 */

    private static java.time.LocalDate dateOf(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toLocalDate();
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        if (value instanceof java.time.LocalDate ld) {
            return ld;
        }
        return java.time.LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        if (request.symbol() == null || request.symbol().isBlank()) {
            throw new DatasetInvalidParamException("symbol 不能为空");
        }
        String period = request.period() == null || request.period().isBlank() ? "1d" : request.period();
        String timeframe = PERIOD_TO_TIMEFRAME.get(period);
        if (timeframe == null) {
            throw new DatasetInvalidParamException("period 只允许 1d/1w/1M/30m");
        }
        LocalDateTime asOf = parseAsOf(request.asOf());
        LocalDate start = parseDate(request.startDate(), "startDate");
        LocalDate end = parseDate(request.endDate(), "endDate");
        if (start != null && end != null && end.isBefore(start)) {
            throw new DatasetInvalidParamException("endDate 早于 startDate");
        }
        String adjust = request.adjust() == null || request.adjust().isBlank() ? "none" : request.adjust();
        if (!Set.of("none", "qfq", "hfq").contains(adjust)) {
            throw new DatasetInvalidParamException("adjust 只允许 none/qfq/hfq");
        }

        List<Map<String, Object>> instruments = jdbc.queryForList("""
            SELECT pk_id,currency FROM quantpf_instrument
            WHERE instrument_code=? AND status='ACTIVE' ORDER BY pk_id LIMIT 1
            """, request.symbol());
        if (instruments.isEmpty()) {
            throw new DatasetNotReadyException("market.bars", "本地无该标的：" + request.symbol());
        }
        Map<String, Object> instrument = instruments.getFirst();
        Object currency = instrument.get("currency");

        StringBuilder sql = new StringBuilder("""
            SELECT DATE_FORMAT(bar_time,'%Y-%m-%d') AS trade_date,open_price,high_price,low_price,close_price,
                   volume,turnover,turnover_rate,adjust_flag
            FROM quantpf_market_bar
            WHERE instrument_id=? AND timeframe=? AND COALESCE(available_at,created_at)<=?
            """);
        List<Object> args = new ArrayList<>();
        args.add(instrument.get("pk_id"));
        args.add(timeframe);
        // DATETIME 无时区：统一按 UTC 字面量绑定，避免 JDBC 以 JVM 默认时区换算造成 8 小时漂移
        args.add(fmt(asOf));
        if (start != null) {
            sql.append(" AND bar_time>=?");
            args.add(fmt(start.atStartOfDay()));
        }
        if (end != null) {
            sql.append(" AND bar_time<?");
            args.add(fmt(end.plusDays(1).atStartOfDay()));
        }
        // 复权口径：adjust_flag 为 NULL 的历史行按"未标注"放行，但要在 missing 里说明，不伪造。
        sql.append(" AND (adjust_flag IS NULL OR adjust_flag=?)");
        args.add(adjust);
        sql.append(" ORDER BY bar_time");
        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), args.toArray());

        if (rows.isEmpty()) {
            throw new DatasetNotReadyException("market.bars",
                "本地无该标的区间数据：" + request.symbol() + "（period=" + period + "，adjust=" + adjust + "）");
        }

        boolean turnoverRateMissing = false;
        boolean adjustMissing = false;
        List<Map<String, Object>> bars = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object turnoverRate = row.get("turnover_rate");
            if (turnoverRate == null) {
                turnoverRateMissing = true;
            }
            if (row.get("adjust_flag") == null) {
                adjustMissing = true;
            }
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("tradeDate", row.get("trade_date"));
            bar.put("open", row.get("open_price"));
            bar.put("high", row.get("high_price"));
            bar.put("low", row.get("low_price"));
            bar.put("close", row.get("close_price"));
            bar.put("volume", row.get("volume"));
            bar.put("amount", row.get("turnover"));
            bar.put("turnoverRate", turnoverRate);
            bars.add(bar);
        }

        List<MissingItem> missing = new ArrayList<>();
        if (turnoverRateMissing) {
            missing.add(new MissingItem("market.bars", "turnoverRate 本地缺值（market_bar.turnover_rate 为 NULL）"));
        }
        if (adjustMissing) {
            missing.add(new MissingItem("market.bars", "adjust_flag 未采集，adjust 无法严格保证"));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("symbol", request.symbol());
        data.put("period", period);
        data.put("adjust", adjust);
        data.put("currency", currency == null ? "CNY" : String.valueOf(currency));
        data.put("bars", bars);
        return new ProviderSlice(missing.isEmpty() ? "READY" : "PARTIAL", data, new SourceInfo(null, "tushare"),
            missing, List.of(), Instant.now());
    }

    /**
     * 解析 {@code asOf}（ISO-8601，带 Z 或偏移）为 UTC {@link LocalDateTime}。
     *
     * @param asOf 请求值
     * @return UTC 本地时间
     */
    static LocalDateTime parseAsOf(String asOf) {
        if (asOf == null || asOf.isBlank()) {
            throw new DatasetInvalidParamException("asOf 不能为空");
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(asOf), ZoneOffset.UTC);
        } catch (DateTimeParseException ex) {
            throw new DatasetInvalidParamException("asOf 不是合法的 ISO-8601 UTC 时刻：" + asOf);
        }
    }

    /** 绑定 DATETIME 用的 UTC 字面量（列无时区，必须与库里存值同尺度）。 */
    static String fmt(LocalDateTime utc) {
        return utc.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static LocalDate parseDate(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw new DatasetInvalidParamException(field + " 不是 yyyy-MM-dd：" + value);
        }
    }
}
