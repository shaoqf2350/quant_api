package com.quantpf.research.data.spi;

import java.time.LocalDate;

/**
 * 就绪探测结果（详设 §8.1.1 五态矩阵）。notReady 的 count 必须为 null。
 *
 * @param status        状态
 * @param coverageFrom  覆盖起日
 * @param coverageTo    覆盖止日
 * @param count         行数（未就绪必须 null）
 * @param missingReason 缺失原因
 * @param sourceId      来源 ID
 */
public record ReadinessProbe(String status, LocalDate coverageFrom, LocalDate coverageTo, Long count,
                             String missingReason, Long sourceId) {

    public static ReadinessProbe notReady(String reason) {
        return new ReadinessProbe("NOT_READY", null, null, null, reason, null);
    }

    public static ReadinessProbe ready(LocalDate from, LocalDate to, Long count, Long sourceId) {
        return new ReadinessProbe("READY", from, to, count, null, sourceId);
    }

    public static ReadinessProbe partial(LocalDate from, LocalDate to, Long count, String reason, Long sourceId) {
        return new ReadinessProbe("PARTIAL", from, to, count, reason, sourceId);
    }
}