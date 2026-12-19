package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D3 market.calendar：只读适配 V1_11_0 活表（calendar_def / calendar_day / calendar_session）。
 * 严禁引用 V1_17_0 标注的死表。
 */
@Component
public class MarketCalendarProvider implements AgentDatasetProvider {

    private final JdbcTemplate jdbc;

    /** 兼容反射实例化测试；生产用下方注入构造器。 */
    public MarketCalendarProvider() {
        this.jdbc = null;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MarketCalendarProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String datasetName() {
        return "market.calendar";
    }

    @Override
    public String datasetRef() {
        return "D3";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT COUNT(*) c, MIN(d.market_local_date) mn, MAX(d.market_local_date) mx
                FROM quantpf_calendar_day d
                JOIN quantpf_calendar_def f ON f.pk_id = d.calendar_id
                WHERE f.status='ACTIVE' AND f.calendar_code='CN_A_SHARE'
                """);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                return ReadinessProbe.notReady("本地无 ACTIVE 的 A 股日历数据（0 行）");
            }
            return ReadinessProbe.ready(asLocalDate(row.get("mn")), asLocalDate(row.get("mx")), count, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("日历探针失败：" + ex.getClass().getSimpleName());
        }
    }

    private static LocalDate asLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.time.LocalDate ld) {
            return ld;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        List<Map<String, Object>> calendars = jdbc.queryForList("""
            SELECT cd.pk_id,cd.timezone FROM quantpf_calendar_def cd
            WHERE cd.status='ACTIVE' AND cd.calendar_code='CN_A_SHARE'
            """);
        if (calendars.isEmpty()) {
            throw new DatasetNotReadyException("market.calendar", "未初始化 A 股日历",
                MissingReasonCode.NOT_READY);
        }
        Object calendarId = calendars.getFirst().get("pk_id");
        String timezone = String.valueOf(calendars.getFirst().get("timezone"));
        LocalDate anchor = request.analysisDate() == null ? LocalDate.now() : LocalDate.parse(request.analysisDate());
        LocalDate from = request.startDate() == null ? anchor.minusDays(7) : LocalDate.parse(request.startDate());
        LocalDate to = request.endDate() == null ? anchor.plusDays(7) : LocalDate.parse(request.endDate());
        List<Map<String, Object>> days = jdbc.queryForList("""
            SELECT market_local_date,is_open,day_status,previous_trade_date,next_trade_date
            FROM quantpf_calendar_day
            WHERE calendar_id=? AND market_local_date BETWEEN ? AND ?
            ORDER BY market_local_date
            """, calendarId, from.toString(), to.toString());
        if (days.isEmpty()) {
            throw new DatasetNotReadyException("market.calendar", "本地无该区间日历：" + from + "~" + to,
                MissingReasonCode.EMPTY);
        }
        List<Map<String, Object>> sessions = jdbc.queryForList("""
            SELECT sequence_no,session_type,start_local_time,end_local_time,crosses_midnight
            FROM quantpf_calendar_session WHERE calendar_id=? AND is_tradable=1 ORDER BY sequence_no
            """, calendarId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> day : days) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradeDate", String.valueOf(day.get("market_local_date")));
            row.put("isOpen", day.get("is_open"));
            row.put("dayStatus", day.get("day_status"));
            row.put("previousTradeDate", day.get("previous_trade_date") == null ? null
                : String.valueOf(day.get("previous_trade_date")));
            row.put("nextTradeDate", day.get("next_trade_date") == null ? null
                : String.valueOf(day.get("next_trade_date")));
            out.add(row);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("market", request.market());
        data.put("timezone", timezone);
        data.put("from", from.toString());
        data.put("to", to.toString());
        data.put("days", out);
        data.put("sessions", sessions);
        List<MissingItem> missing = new ArrayList<>();
        if (sessions.isEmpty()) {
            missing.add(MissingItem.of("market.calendar", "sessions", MissingReasonCode.EMPTY,
                "本地无交易时段配置"));
        }
        return new ProviderSlice(missing.isEmpty() ? "READY" : "PARTIAL", data, new SourceInfo(null, "tushare"),
            missing, List.of(), Instant.now());
    }
}