package com.quantpf.collector.core;

import com.quantpf.collector.model.CollectorSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 采集源配置/健康快照仓储（独立表 quantpf_collector_source）。
 * 不改现有巨潮采集、消息中心或 D7/D6 逻辑。
 */
@Repository
public class CollectorSourceRepository {

    private static final String COLUMNS = """
        source_code, display_name, market_code, content_kind, scope_type, route_tier,
        endpoint_template, params_json, schedule_interval_sec, stale_after_sec, rate_limit_per_min,
        max_retries, parser_key, parser_version, egress_profile, enabled, priority, next_due_at,
        health_status, consecutive_failures, last_success_at, last_item_at, last_error_at,
        mute_until, last_error_code, row_version
        """;

    private static final RowMapper<CollectorSource> ROW = (rs, rowNum) -> new CollectorSource(
        rs.getString("source_code"),
        rs.getString("display_name"),
        rs.getString("market_code"),
        rs.getString("content_kind"),
        rs.getString("scope_type"),
        rs.getString("route_tier"),
        rs.getString("endpoint_template"),
        rs.getString("params_json"),
        rs.getInt("schedule_interval_sec"),
        rs.getInt("stale_after_sec"),
        rs.getInt("rate_limit_per_min"),
        rs.getInt("max_retries"),
        rs.getString("parser_key"),
        rs.getString("parser_version"),
        rs.getString("egress_profile"),
        rs.getInt("enabled") == 1,
        rs.getInt("priority"),
        time(rs, "next_due_at"),
        rs.getString("health_status"),
        rs.getInt("consecutive_failures"),
        time(rs, "last_success_at"),
        time(rs, "last_item_at"),
        time(rs, "last_error_at"),
        time(rs, "mute_until"),
        rs.getString("last_error_code"),
        rs.getInt("row_version"));

    private final JdbcTemplate jdbc;

    public CollectorSourceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<CollectorSource> listAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM quantpf_collector_source "
            + "ORDER BY priority ASC, source_code ASC", ROW);
    }

    /** 到期的启用源：next_due_at 为空视为首次到期；PAUSED 的慢探活同样靠 next_due_at 控制。 */
    public List<CollectorSource> findDue(Instant now, int limit) {
        LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        return jdbc.query("SELECT " + COLUMNS + " FROM quantpf_collector_source "
            + "WHERE enabled=1 AND (next_due_at IS NULL OR next_due_at <= ?) "
            + "ORDER BY priority ASC, source_code ASC LIMIT ?", ROW, nowUtc, limit);
    }

    public void markSuccess(String sourceCode, LocalDateTime nowUtc, LocalDateTime nextDueUtc,
                            LocalDateTime lastItemAtUtc) {
        jdbc.update("""
            UPDATE quantpf_collector_source
               SET health_status='ACTIVE', consecutive_failures=0,
                   last_success_at=?, last_item_at=?, last_error_code=NULL, last_error_at=NULL,
                   next_due_at=?, update_time=?, row_version=row_version+1
             WHERE source_code=?
            """, nowUtc, lastItemAtUtc, nextDueUtc, nowUtc, sourceCode);
    }

    public void markFailure(String sourceCode, LocalDateTime nowUtc, LocalDateTime nextDueUtc,
                            String healthStatus, int consecutiveFailures, String errorCode,
                            LocalDateTime errorAtUtc) {
        jdbc.update("""
            UPDATE quantpf_collector_source
               SET health_status=?, consecutive_failures=?, next_due_at=?,
                   last_error_code=?, last_error_at=?, update_time=?, row_version=row_version+1
             WHERE source_code=?
            """, healthStatus, consecutiveFailures, nextDueUtc, errorCode, errorAtUtc, nowUtc, sourceCode);
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toLocalDateTime();
    }
}
