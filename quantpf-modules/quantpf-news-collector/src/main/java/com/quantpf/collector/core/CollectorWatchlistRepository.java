package com.quantpf.collector.core;

import com.quantpf.collector.model.WatchlistEntry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;

/**
 * A 股自选池（quantpf_collector_watchlist）：管理员维护，漏采风险接受；期货全市场不用本表。
 */
@Repository
public class CollectorWatchlistRepository {

    private static final RowMapper<WatchlistEntry> ROW = (rs, rowNum) -> new WatchlistEntry(
        rs.getString("market_code"),
        rs.getString("symbol"),
        rs.getInt("enabled") == 1,
        rs.getObject("added_by") == null ? null : rs.getLong("added_by"),
        toTime(rs.getTimestamp("create_time")),
        toTime(rs.getTimestamp("update_time")));

    private final JdbcTemplate jdbc;

    public CollectorWatchlistRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<WatchlistEntry> list() {
        return jdbc.query("SELECT market_code, symbol, enabled, added_by, create_time, update_time "
            + "FROM quantpf_collector_watchlist ORDER BY market_code, symbol", ROW);
    }

    /** 幂等加入/重新启用；返回是否新增（false 表示已存在并已启用）。 */
    public boolean add(String marketCode, String symbol, Long addedBy) {
        int inserted = jdbc.update("""
            INSERT INTO quantpf_collector_watchlist(market_code, symbol, enabled, added_by)
            VALUES (?, ?, 1, ?)
            ON DUPLICATE KEY UPDATE enabled=1, update_time=UTC_TIMESTAMP(3)
            """, marketCode, symbol, addedBy);
        return inserted == 1;
    }

    public boolean remove(String marketCode, String symbol) {
        return jdbc.update("DELETE FROM quantpf_collector_watchlist WHERE market_code=? AND symbol=?",
            marketCode, symbol) > 0;
    }

    private static java.time.LocalDateTime toTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
