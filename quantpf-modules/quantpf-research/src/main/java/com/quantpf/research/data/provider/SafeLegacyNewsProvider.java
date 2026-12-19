package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.MissingItem;
import com.quantpf.research.data.spi.MissingReasonCode;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;
import com.quantpf.research.data.spi.SourceInfo;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * D6–D9 的 fail-closed 基类（设计 §4.3 / §5.5）。
 *
 * <p>自动采集的来源消息（{@code origin_type='SOURCE'}）在受控取数通道未接通前，
 * 一律不进入研究取数，也不会被计入就绪判定；避免“采集成功即外发”的隐式扩权。
 * 人工（{@code MANUAL}）与 AI 草稿的历史行为保持不变。</p>
 */
public abstract class SafeLegacyNewsProvider extends AbstractTableDatasetProvider {

    /** 来源类消息排除条件：单一事实源，禁止各子类各写一份。 */
    protected static final String EXCLUDE_SOURCE = " AND origin_type <> 'SOURCE' ";

    private static final int LOAD_LIMIT = 200;

    protected SafeLegacyNewsProvider(JdbcTemplate jdbc, int windowDays) {
        super(jdbc, windowDays);
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            LocalDate day = context == null || context.analysisDate() == null || context.analysisDate().isBlank()
                ? null : LocalDate.parse(context.analysisDate());
            String expr = availableAtExpr();
            String upper = day == null ? "9999-12-31 23:59:59" : day + " 23:59:59";
            String lower = day == null ? "1970-01-01 00:00:00" : "1970-01-01 00:00:00";
            Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table() + " WHERE " + expr + " BETWEEN ? AND ?" + EXCLUDE_SOURCE,
                Long.class, lower, upper);
            long rows = count == null ? 0L : count;
            if (rows == 0) {
                return ReadinessProbe.notReady("无可研究消息（来源类消息尚未开放研究取数）：" + dataset());
            }
            return ReadinessProbe.ready(null, null, rows, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("探针失败：" + ex.getClass().getSimpleName());
        }
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        LocalDate day = request == null || request.asOf() == null || request.asOf().isBlank() ? null
            : LocalDate.parse(request.asOf().length() >= 10 ? request.asOf().substring(0, 10) : request.asOf());
        String expr = availableAtExpr();
        String upper = day == null ? "9999-12-31 23:59:59" : day + " 23:59:59";
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT * FROM " + table() + " WHERE " + expr + " <= ?" + EXCLUDE_SOURCE
                + " ORDER BY " + expr + " DESC LIMIT " + LOAD_LIMIT, upper);
        } catch (RuntimeException ex) {
            throw new DatasetNotReadyException(dataset(), "读取失败：" + table(),
                MissingReasonCode.UPSTREAM_ERROR);
        }
        if (rows.isEmpty()) {
            throw new DatasetNotReadyException(dataset(), "无可研究消息（来源类消息尚未开放研究取数）",
                MissingReasonCode.EMPTY);
        }
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        List<MissingItem> missing = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.containsKey("pk_id") ? row.get("pk_id") : row.get("id"));
            item.put("time", String.valueOf(row.containsKey("available_at") ? row.get("available_at")
                : row.get(auditTimeCol())));
            item.put("key", row.containsKey("natural_key") ? row.get("natural_key") : row.get("symbol"));
            item.put("value", row.containsKey("numeric_value") ? row.get("numeric_value") : row.get("payload"));
            item.put("source", row.get("source"));
            items.add(item);
            for (String col : requiredColumns()) {
                if (row.get(col) == null) {
                    missing.add(MissingItem.of(dataset(), col, MissingReasonCode.EMPTY,
                        "字段 " + col + " 为空（id=" + item.get("id") + "）"));
                    break;
                }
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        data.put("total", items.size());
        return new ProviderSlice(missing.isEmpty() ? "READY" : "PARTIAL", data,
            new SourceInfo(null, "quantpf"), missing, List.of(), Instant.now());
    }
}
