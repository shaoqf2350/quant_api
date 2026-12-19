package com.quantpf.research.data.provider;

import com.quantpf.research.data.calendar.TradingDayWindow;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.MissingItem;
import com.quantpf.research.data.spi.MissingReasonCode;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;
import com.quantpf.research.data.spi.SourceInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D6–D25 模板基类（详设 §5.6.6，IMPL-2.27）。
 *
 * <p>四个配置点：{@code table / auditTimeCol / availableAtExpr / instrumentScoped}，
 * 外加 {@code requiredColumns} 用于 PARTIAL 判定。子类只填常量，不写 SQL 逻辑。</p>
 *
 * <p>规则：</p>
 * <ul>
 *   <li>{@code auditTimeCol} 必须由 information_schema 实测后写死（{@code created_at} 或 {@code create_time}），
 *       并在测试里断言列存在；禁止猜、禁止 try-catch 兜底；</li>
 *   <li>{@code availableAtExpr} 统一 {@code COALESCE(available_at, auditTimeCol)}，无 available_at 列则退化；</li>
 *   <li>{@code probe} 真计数，窗口复用 {@link TradingDayWindow#of}（与 D1 同一实现），禁止硬编码 NOT_READY；</li>
 *   <li>{@code load} 第一批只做“表 → 5 键 item”直映射（id/time/key/value/source），无聚合、无跨表 join。</li>
 * </ul>
 */
public abstract class AbstractTableDatasetProvider implements AgentDatasetProvider {

    private static final Logger LOG = LoggerFactory.getLogger(AbstractTableDatasetProvider.class);

    /** 零行归因（详设 §5.6.7）：DENSE 窗口必有值；SPARSE 本来可能为空；SNAPSHOT 无时间语义。 */
    public enum Density {
        DENSE, SPARSE, SNAPSHOT
    }

    /** 单次 load 最多返回的行数（防全表拉取）。 */
    private static final int LOAD_LIMIT = 200;

    protected final JdbcTemplate jdbc;

    private final int windowDays;

    protected AbstractTableDatasetProvider(JdbcTemplate jdbc, int windowDays) {
        this.jdbc = jdbc;
        this.windowDays = Math.max(1, windowDays);
    }

    /** 数据集名（如 {@code news.ticker}）。 */
    protected abstract String dataset();

    /** D 代号（如 {@code D6}）。 */
    protected abstract String datasetRefCode();

    /** 落地表名。 */
    protected abstract String table();

    /** 审计时间列：实测后写死 {@code created_at} 或 {@code create_time}。 */
    protected abstract String auditTimeCol();

    /** 该表是否有 {@code available_at} 列。 */
    protected abstract boolean hasAvailableAt();

    /** 是否带 {@code instrument_id}（决定是否接受 symbol）。 */
    protected abstract boolean instrumentScoped();

    /** 缺值判定用的必填列（为空表示不做细粒度缺值判定）。 */
    protected List<String> requiredColumns() {
        return List.of();
    }

    /** 零行归因类别，默认 DENSE。 */
    protected Density density() {
        return Density.DENSE;
    }

    /** 允许暂缺的列（D12 在 profile 落地前显式声明，其余表缺列即 fail-fast）。 */
    protected List<String> deferredColumns() {
        return List.of();
    }

    /** 构造期列校验：缺列即抛 IllegalStateException（deferred 列除外，禁止 try-catch 兜底）。 */
    protected final void verifyColumns() {
        if (jdbc == null) {
            return;
        }
        List<String> required = requiredColumns();
        if (required.isEmpty()) {
            return;
        }
        List<String> allowedMissing = deferredColumns();
        List<String> missingCols = new java.util.ArrayList<>();
        for (String col : required) {
            Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                    + "AND table_name=? AND column_name=?", Integer.class, table(), col);
            if (n == null || n == 0) {
                if (!allowedMissing.contains(col)) {
                    missingCols.add(col);
                }
            }
        }
        if (!missingCols.isEmpty()) {
            throw new IllegalStateException("表 " + table() + " 缺必填列：" + missingCols
                + "（provider=" + dataset() + "）");
        }
    }

    /** 全表是否有任意一行（SPARSE 的空窗口 READY 前置条件）。 */
    protected boolean tableHasAnyRow() {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT 1 FROM " + table() + " LIMIT 1");
        return !rows.isEmpty();
    }

    /** 点时表达式：{@code COALESCE(available_at, auditTimeCol)}，无 available_at 时退化。 */
    protected String availableAtExpr() {
        return hasAvailableAt() ? "COALESCE(available_at," + auditTimeCol() + ")" : auditTimeCol();
    }

    /** 供测试断言配置（表名）。 */
    public String tableName() {
        return table();
    }

    /** 供测试断言配置（审计时间列）。 */
    public String auditTimeColumn() {
        return auditTimeCol();
    }

    @Override
    public String datasetName() {
        return dataset();
    }

    @Override
    public String datasetRef() {
        return datasetRefCode();
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            LocalDate day = context == null || context.analysisDate() == null
                || context.analysisDate().isBlank() ? null : LocalDate.parse(context.analysisDate());
            String upper = day == null ? "9999-12-31 23:59:59" : day + " 23:59:59";
            String lower = day == null || density() == Density.SNAPSHOT ? "1970-01-01 00:00:00"
                : TradingDayWindow.of(jdbc, windowDays, day).from() + " 00:00:00";
            String expr = availableAtExpr();
            StringBuilder sql = new StringBuilder("SELECT COUNT(*) c, MIN(").append(expr).append(") mn, MAX(")
                .append(expr).append(") mx");
            List<String> required = requiredColumns();
            for (int i = 0; i < required.size(); i++) {
                sql.append(", SUM(CASE WHEN ").append(required.get(i))
                    .append(" IS NULL THEN 1 ELSE 0 END) m").append(i);
            }
            sql.append(" FROM ").append(table()).append(" WHERE ").append(expr).append(" BETWEEN ? AND ?");
            Map<String, Object> row = jdbc.queryForMap(sql.toString(), lower, upper);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                if (density() == Density.DENSE) {
                    return ReadinessProbe.notReady("窗口内 0 行，疑似采集中断：" + table());
                }
                if (density() == Density.SPARSE && tableHasAnyRow()) {
                    return ReadinessProbe.ready(null, null, 0L, null);
                }
                return ReadinessProbe.notReady("无数据源：" + table() + " 0 行（未采集）");
            }
            long missing = 0;
            List<String> missingCols = new ArrayList<>();
            for (int i = 0; i < required.size(); i++) {
                Object v = row.get("m" + i);
                long n = v == null ? 0L : ((Number) v).longValue();
                if (n > 0) {
                    missing += n;
                    missingCols.add(required.get(i));
                }
            }
            LocalDate from = dateOf(row.get("mn"));
            LocalDate to = dateOf(row.get("mx"));
            return missing > 0
                ? ReadinessProbe.partial(from, to, count,
                    "字段缺 " + missing + " 行：" + String.join("/", missingCols), null)
                : ReadinessProbe.ready(from, to, count, null);
        } catch (RuntimeException ex) {
            LOG.warn("探针失败：dataset={} table={} {}", dataset(), table(), ex.getMessage());
            return ReadinessProbe.notReady("探针失败：" + ex.getClass().getSimpleName());
        }
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        LocalDate day = request == null || request.asOf() == null || request.asOf().isBlank() ? null
            : LocalDate.parse(request.asOf().length() >= 10 ? request.asOf().substring(0, 10) : request.asOf());
        String upper = day == null ? "9999-12-31 23:59:59" : day + " 23:59:59";
        String lower = day == null || density() == Density.SNAPSHOT ? "1970-01-01 00:00:00"
            : TradingDayWindow.of(jdbc, windowDays, day).from() + " 00:00:00";
        String expr = availableAtExpr();
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT * FROM " + table() + " WHERE " + expr + " BETWEEN ? AND ? ORDER BY "
                + expr + " DESC LIMIT " + LOAD_LIMIT, lower, upper);
        } catch (RuntimeException ex) {
            throw new DatasetNotReadyException(dataset(), "读取失败：" + table(),
                MissingReasonCode.UPSTREAM_ERROR);
        }
        if (rows.isEmpty()) {
            if (density() == Density.SPARSE && tableHasAnyRow()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("items", List.of());
                empty.put("total", 0);
                return new ProviderSlice("READY", empty, new SourceInfo(null, "tushare"), List.of(),
                    List.of(), Instant.now());
            }
            if (density() == Density.DENSE) {
                throw new DatasetNotReadyException(dataset(), "窗口内 0 行，疑似采集中断：" + table(),
                    MissingReasonCode.EMPTY);
            }
            throw new DatasetNotReadyException(dataset(), "无数据源：" + table() + " 0 行（未采集）",
                MissingReasonCode.EMPTY);
        }
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        List<MissingItem> missing = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.containsKey("pk_id") ? row.get("pk_id") : row.get("id"));
            item.put("time", String.valueOf(row.containsKey("available_at") ? row.get("available_at") : row.get(auditTimeCol())));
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
            new SourceInfo(null, "tushare"), missing, List.of(), Instant.now());
    }

    private static LocalDate dateOf(Object value) {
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
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }
}
