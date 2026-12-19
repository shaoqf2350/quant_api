package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D2 market.snapshot：读 quantpf_market_snapshot，点时过滤 COALESCE(available_at, created_at) <= asOf。
 */
@Component
public class MarketSnapshotProvider implements AgentDatasetProvider {

    private final JdbcTemplate jdbc;
    private final int windowDays;

    /** 兼容反射实例化测试；生产用下方注入构造器。 */
    public MarketSnapshotProvider() {
        this(null, 5);
    }

    public MarketSnapshotProvider(JdbcTemplate jdbc) {
        this(jdbc, 5);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MarketSnapshotProvider(JdbcTemplate jdbc,
                                  @org.springframework.beans.factory.annotation.Value(
                                      "${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        this.jdbc = jdbc;
        this.windowDays = Math.max(1, windowDays);
    }

    @Override
    public String datasetName() {
        return "market.snapshot";
    }

    @Override
    public String datasetRef() {
        return "D2";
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
            String lower = day == null ? "1970-01-01 00:00:00"
                : com.quantpf.research.data.calendar.TradingDayWindow.of(jdbc, windowDays, day).from()
                    + " 00:00:00";
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT COUNT(*) c, MIN(b.trade_date) mn, MAX(b.trade_date) mx,
                       SUM(CASE WHEN b.turnover_rate IS NULL AND i.asset_class='STOCK' THEN 1 ELSE 0 END) miss_tr,
                       SUM(CASE WHEN b.volume_ratio IS NULL AND i.asset_class='STOCK' THEN 1 ELSE 0 END) miss_vr,
                       SUM(CASE WHEN i.asset_class<>'STOCK' THEN 1 ELSE 0 END) non_stock
                FROM quantpf_market_snapshot b LEFT JOIN quantpf_instrument i ON i.pk_id=b.instrument_id
                WHERE COALESCE(b.available_at,b.create_time) BETWEEN ? AND ?
                """, lower, upper);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                return ReadinessProbe.notReady("无数据源：quantpf_market_snapshot 0 行（daily_basic 未采集）");
            }
            java.time.LocalDate from = dateOf(row.get("mn"));
            java.time.LocalDate to = dateOf(row.get("mx"));
            long missingTr = row.get("missing_tr") == null ? 0L : ((Number) row.get("missing_tr")).longValue();
            long missingVr = row.get("miss_vr") == null ? 0L : ((Number) row.get("miss_vr")).longValue();
            long nonStock = row.get("non_stock") == null ? 0L : ((Number) row.get("non_stock")).longValue();
            return (missingTr > 0 || missingVr > 0)
                ? ReadinessProbe.partial(from, to, count, "个股换手率缺 " + missingTr + " 行、量比缺 "
                    + missingVr + " 行；指数 " + nonStock + " 行不计", null)
                : ReadinessProbe.ready(from, to, count, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("快照探针失败：" + ex.getClass().getSimpleName());
        }
    }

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
        List<Map<String, Object>> instruments = jdbc.queryForList("""
            SELECT pk_id FROM quantpf_instrument WHERE instrument_code=? AND status='ACTIVE' LIMIT 1
            """, request.symbol());
        if (instruments.isEmpty()) {
            throw new DatasetNotReadyException("market.snapshot", "本地无该标的：" + request.symbol());
        }
        String asOf = request.asOf() == null ? "9999-12-31 23:59:59" : request.asOf().replace('T', ' ')
            .replace("Z", "");
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT last_price,change_pct,open_price,high_price,low_price,close_price,volume,amount,turnover_rate,
                   volume_ratio,trade_date,data_time
            FROM quantpf_market_snapshot
            WHERE instrument_id=? AND COALESCE(available_at,create_time)<=?
            ORDER BY COALESCE(available_at,create_time) DESC LIMIT 1
            """, instruments.getFirst().get("pk_id"), asOf);
        if (rows.isEmpty()) {
            throw new DatasetNotReadyException("market.snapshot", "本地无该标的快照：" + request.symbol());
        }
        Map<String, Object> row = rows.getFirst();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("symbol", request.symbol());
        data.put("tradeDate", row.get("trade_date") == null ? null : String.valueOf(row.get("trade_date")));
        data.put("last", row.get("last_price"));
        data.put("changePct", row.get("change_pct"));
        data.put("open", row.get("open_price"));
        data.put("high", row.get("high_price"));
        data.put("low", row.get("low_price"));
        data.put("close", row.get("close_price"));
        data.put("volume", row.get("volume"));
        data.put("amount", row.get("amount"));
        data.put("turnoverRate", row.get("turnover_rate"));
        data.put("volumeRatio", row.get("volume_ratio"));
        List<MissingItem> missing = new ArrayList<>();
        if (row.get("turnover_rate") == null) {
            missing.add(MissingItem.of("market.snapshot", "turnoverRate", MissingReasonCode.EMPTY,
                "turnoverRate 本地为空"));
        }
        return new ProviderSlice(missing.isEmpty() ? "READY" : "PARTIAL", data, new SourceInfo(null, "tushare"),
            missing, List.of(), Instant.now());
    }
}