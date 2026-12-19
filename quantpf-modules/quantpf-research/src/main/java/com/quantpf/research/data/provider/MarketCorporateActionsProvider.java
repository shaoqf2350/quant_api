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
import java.util.TreeSet;

/**
 * D4 market.corporate-actions：读 quantpf_corporate_action。
 * 空窗口 = READY + actions:[]（无行动是事实）；仅"标的不存在"才 NOT_READY。
 */
@Component
public class MarketCorporateActionsProvider implements AgentDatasetProvider {

    private final JdbcTemplate jdbc;
    private final tools.jackson.databind.json.JsonMapper json = tools.jackson.databind.json.JsonMapper.builder()
        .build();

    public MarketCorporateActionsProvider() {
        this.jdbc = null;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MarketCorporateActionsProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String datasetName() {
        return "market.corporate-actions";
    }

    @Override
    public String datasetRef() {
        return "D4";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            String asOf = context == null || context.analysisDate() == null || context.analysisDate().isBlank()
                ? "9999-12-31 23:59:59" : context.analysisDate() + " 23:59:59";
            // §5.6.7 ②：probe 与 load 用同一前置判据（全表是否 ≥1 行）
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT COUNT(*) c, MIN(effective_date) mn, MAX(effective_date) mx
                FROM quantpf_corporate_action
                WHERE COALESCE(available_at,create_time) <= ?
                """, asOf);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                return ReadinessProbe.notReady("无数据源：quantpf_corporate_action 0 行（未采集）");
            }
            return ReadinessProbe.ready(asLocalDate(row.get("mn")), asLocalDate(row.get("mx")), count, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("公司行动探针失败：" + ex.getClass().getSimpleName());
        }
    }

    private static java.time.LocalDate asLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.time.LocalDate ld) {
            return ld;
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toLocalDate();
        }
        return java.time.LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        if (jdbc.queryForList("SELECT 1 FROM quantpf_corporate_action LIMIT 1").isEmpty()) {
            throw new DatasetNotReadyException("market.corporate-actions",
                "无数据源：quantpf_corporate_action 0 行（未采集）", MissingReasonCode.EMPTY);
        }
        List<Map<String, Object>> instruments = jdbc.queryForList("""
            SELECT pk_id FROM quantpf_instrument WHERE instrument_code=? AND status='ACTIVE' LIMIT 1
            """, request.symbol());
        if (instruments.isEmpty()) {
            throw new DatasetNotReadyException("market.corporate-actions", "本地无该标的：" + request.symbol(),
                MissingReasonCode.EMPTY);
        }
        java.time.LocalDate anchor = request.analysisDate() == null ? java.time.LocalDate.now()
            : java.time.LocalDate.parse(request.analysisDate());
        String from = request.startDate() == null ? anchor.minusDays(90).toString() : request.startDate();
        String to = request.endDate() == null ? anchor.plusDays(90).toString() : request.endDate();
        String asOf = request.asOf() == null ? "9999-12-31 23:59:59"
            : request.asOf().replace('T', ' ').replace("Z", "");
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT action_type,effective_date,record_date,pay_date,detail
            FROM quantpf_corporate_action
            WHERE instrument_id=? AND effective_date BETWEEN ? AND ? AND COALESCE(available_at,create_time)<=?
            ORDER BY effective_date
            """, instruments.getFirst().get("pk_id"), from, to, asOf);
        List<Map<String, Object>> actions = new ArrayList<>();
        Set<String> missing = new TreeSet<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("actionType", row.get("action_type"));
            action.put("exDate", row.get("effective_date") == null ? null : String.valueOf(row.get("effective_date")));
            action.put("recordDate", row.get("record_date") == null ? null : String.valueOf(row.get("record_date")));
            action.put("payDate", row.get("pay_date") == null ? null : String.valueOf(row.get("pay_date")));
            Object detail = row.get("detail");
            if (detail != null && !String.valueOf(detail).isBlank()) {
                try {
                    action.put("detail", json.readTree(String.valueOf(detail)));
                } catch (RuntimeException ex) {
                    missing.add("detail 无法解析");
                }
            } else {
                action.put("detail", null);
            }
            actions.add(action);
            if (row.get("record_date") == null) {
                missing.add("recordDate 本地为空");
            }
            if (row.get("pay_date") == null) {
                missing.add("payDate 本地为空");
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("symbol", request.symbol());
        data.put("from", from);
        data.put("to", to);
        data.put("actions", actions);
        List<MissingItem> items = new ArrayList<>();
        for (String reason : missing) {
            String field = reason.startsWith("recordDate") ? "recordDate"
                : reason.startsWith("payDate") ? "payDate"
                : reason.startsWith("detail") ? "detail" : null;
            MissingReasonCode code = reason.startsWith("detail")
                ? MissingReasonCode.UPSTREAM_ERROR : MissingReasonCode.EMPTY;
            items.add(MissingItem.of("market.corporate-actions", field, code, reason));
        }
        return new ProviderSlice(items.isEmpty() ? "READY" : "PARTIAL", data, new SourceInfo(null, "tushare"),
            items, List.of(), Instant.now());
    }
}