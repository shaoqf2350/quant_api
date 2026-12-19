package com.quantpf.collector.model;

import java.time.LocalDateTime;

/** A 股自选池条目（对应 quantpf_collector_watchlist）。 */
public record WatchlistEntry(
    String marketCode,
    String symbol,
    boolean enabled,
    Long addedBy,
    LocalDateTime createTime,
    LocalDateTime updateTime) {
}
