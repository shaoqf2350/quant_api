package com.quantpf.collector.adapter.shfe;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 上期所 adapter 的本地限速器。
 *
 * <p>不依赖网络探测：默认 120 秒/次、30 次/小时、100 次/日，全部可配置。
 * {@link #reserve(Instant)} 返回需要等待的毫秒数；返回 0 表示本次已记入窗口。</p>
 */
public final class ShfeRateLimiter {

    private final long minIntervalMillis;
    private final int maxPerHour;
    private final int maxPerDay;
    private final Clock clock;

    private final Deque<Instant> hour = new ArrayDeque<>();
    private final Deque<Instant> day = new ArrayDeque<>();
    private Instant last;

    public ShfeRateLimiter(ShfeProperties properties, Clock clock) {
        this.minIntervalMillis = properties.getMinIntervalMillis();
        this.maxPerHour = properties.getMaxPerHour();
        this.maxPerDay = properties.getMaxPerDay();
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** 需要等待的毫秒数；0 表示本次请求已登记。 */
    public synchronized long reserve(Instant now) {
        Instant at = now == null ? clock.instant() : now;
        prune(at);
        long wait = 0L;
        if (last != null) {
            wait = Math.max(wait, last.plusMillis(minIntervalMillis).toEpochMilli() - at.toEpochMilli());
        }
        if (hour.size() >= maxPerHour) {
            wait = Math.max(wait, hour.peekFirst().plus(Duration.ofHours(1)).toEpochMilli() - at.toEpochMilli());
        }
        if (day.size() >= maxPerDay) {
            wait = Math.max(wait, day.peekFirst().plus(Duration.ofDays(1)).toEpochMilli() - at.toEpochMilli());
        }
        if (wait > 0) {
            return wait;
        }
        last = at;
        hour.addLast(at);
        day.addLast(at);
        return 0L;
    }

    private void prune(Instant now) {
        while (!hour.isEmpty() && !hour.peekFirst().isAfter(now.minus(Duration.ofHours(1)))) {
            hour.removeFirst();
        }
        while (!day.isEmpty() && !day.peekFirst().isAfter(now.minus(Duration.ofDays(1)))) {
            day.removeFirst();
        }
    }
}
