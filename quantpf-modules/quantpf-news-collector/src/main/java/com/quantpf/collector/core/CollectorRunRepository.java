package com.quantpf.collector.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 采集运行相关留证/日志/告警/游标仓储（独立表 quantpf_collector_*）。
 */
@Repository
public class CollectorRunRepository {

    private final JdbcTemplate jdbc;

    public CollectorRunRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 记录原始响应体（文本）；返回内容哈希便于对账。不记录任何凭证。 */
    public String insertRaw(String sourceCode, String requestUrl, int httpStatus, String contentType,
                            String rawBody, LocalDateTime fetchedAtUtc) {
        byte[] bytes = rawBody == null ? new byte[0] : rawBody.getBytes(StandardCharsets.UTF_8);
        String hash = sha256Hex(bytes);
        jdbc.update("""
            INSERT INTO quantpf_collector_raw
              (source_code, request_url, http_status, content_type, content_hash, body, byte_size, fetched_at)
            VALUES (?,?,?,?,?,?,?,?)
            """, sourceCode, requestUrl, httpStatus, contentType, hash, rawBody, bytes.length, fetchedAtUtc);
        return hash;
    }

    public void insertRun(String sourceCode, LocalDateTime startedAtUtc, LocalDateTime finishedAtUtc,
                          String status, int fetched, int created, int duplicates, int failed,
                          int attempts, String errorCode, String errorMessage) {
        jdbc.update("""
            INSERT INTO quantpf_collector_run_log
              (source_code, started_at, finished_at, status, fetched_count, created_count,
               duplicate_count, failed_count, attempts, error_code, error_message)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """, sourceCode, startedAtUtc, finishedAtUtc, status, fetched, created, duplicates, failed,
            attempts, truncate(errorCode, 64), truncate(errorMessage, 500));
    }

    public void insertAlert(String alertKey, String sourceCode, String event, String alertType,
                            String healthStatus, String message, boolean published,
                            LocalDateTime createTimeUtc, LocalDateTime resolvedAtUtc) {
        jdbc.update("""
            INSERT INTO quantpf_collector_alert
              (alert_key, source_code, event, alert_type, health_status, message, published,
               resolved_at, create_time)
            VALUES (?,?,?,?,?,?,?,?,?)
            """, alertKey, sourceCode, event, alertType, healthStatus, truncate(message, 1000),
            published ? 1 : 0, resolvedAtUtc, createTimeUtc);
    }

    /** 关闭该源所有未解决的 ALERT；返回关闭条数。 */
    public int resolveOpenAlerts(String sourceCode, LocalDateTime resolvedAtUtc) {
        return jdbc.update("""
            UPDATE quantpf_collector_alert SET resolved_at=?
             WHERE source_code=? AND event='ALERT' AND resolved_at IS NULL
            """, resolvedAtUtc, sourceCode);
    }

    public void upsertCursor(String sourceCode, String scopeKey, String lastExternalId,
                             LocalDateTime lastItemTimeUtc) {
        jdbc.update("""
            INSERT INTO quantpf_collector_cursor
              (source_code, scope_key, last_item_time, last_external_id, update_time)
            VALUES (?,?,?,?,UTC_TIMESTAMP(3))
            ON DUPLICATE KEY UPDATE
              last_item_time=VALUES(last_item_time), last_external_id=VALUES(last_external_id),
              update_time=UTC_TIMESTAMP(3)
            """, sourceCode, scopeKey == null ? "" : scopeKey, lastItemTimeUtc, lastExternalId);
    }

    public List<Map<String, Object>> listAlerts(int limit) {
        return jdbc.queryForList("""
            SELECT alert_id AS alertId, source_code AS sourceCode, event, alert_type AS alertType,
                   health_status AS healthStatus, message, published, resolved_at AS resolvedAt,
                   create_time AS createTime
              FROM quantpf_collector_alert ORDER BY alert_id DESC LIMIT ?
            """, limit);
    }

    public List<Map<String, Object>> listRuns(int limit) {
        return jdbc.queryForList("""
            SELECT run_id AS runId, source_code AS sourceCode, started_at AS startedAt,
                   finished_at AS finishedAt, status, fetched_count AS fetchedCount,
                   created_count AS createdCount, duplicate_count AS duplicateCount,
                   failed_count AS failedCount, attempts, error_code AS errorCode,
                   error_message AS errorMessage
              FROM quantpf_collector_run_log ORDER BY run_id DESC LIMIT ?
            """, limit);
    }

    /** 原始响应时间列兼容（当前未被控制器直接使用）。 */
    static LocalDateTime toUtc(Timestamp ts) {
        return ts == null ? null : LocalDateTime.ofInstant(ts.toInstant(), ZoneOffset.UTC);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
