package com.quantpf.collector.model;

import java.time.LocalDateTime;

/**
 * 采集源配置 + 当前健康快照（对应 quantpf_collector_source，一源一行）。
 * 时间均按 UTC LocalDateTime 存取。
 */
public record CollectorSource(
    String sourceCode,
    String displayName,
    String marketCode,
    String contentKind,
    String scopeType,
    String routeTier,
    String endpointTemplate,
    String paramsJson,
    int scheduleIntervalSec,
    int staleAfterSec,
    int rateLimitPerMin,
    int maxRetries,
    String parserKey,
    String parserVersion,
    String egressProfile,
    boolean enabled,
    int priority,
    LocalDateTime nextDueAt,
    String healthStatus,
    int consecutiveFailures,
    LocalDateTime lastSuccessAt,
    LocalDateTime lastItemAt,
    LocalDateTime lastErrorAt,
    LocalDateTime muteUntil,
    String lastErrorCode,
    int rowVersion) {
}
