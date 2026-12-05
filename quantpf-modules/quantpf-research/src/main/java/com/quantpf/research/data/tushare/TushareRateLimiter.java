package com.quantpf.research.data.tushare;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tushare 按接口限流（排队等待，不抛错）。index_daily 硬性 1 次/分钟。
 *
 * <p>R7-5/R8-S4：读上次槽位、算等待、写新槽位必须发生在同一临界区
 * （{@link ConcurrentHashMap#compute} 内一次算完），禁止 {@code get → 判断 → put}，
 * 否则并发下两个线程会同时看到旧槽位，间隔被打穿到 60 秒以内。</p>
 */
@Component
public class TushareRateLimiter {

    /**
     * 每接口最小间隔（秒，2026-12-05 实测）：
     * trade_cal / daily_basic 每小时 1 次；index_daily 每分钟 1 次；daily 高频可用；
     * stock_basic / adj_factor 可用。stk_limit / moneyflow 为 40203 无权限，不登记（不试错）。
     */
    public static final Map<String, Long> MIN_INTERVAL_SECONDS = Map.of(
        "trade_cal", 3600L,
        "daily_basic", 3600L,
        "index_daily", 60L,
        "daily", 1L,
        "stock_basic", 1L,
        "adj_factor", 1L);

    private final Map<String, Instant> lastCall = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Sleeper sleeper;

    public TushareRateLimiter() {
        this(Clock.systemUTC(), seconds -> {
            try {
                Thread.sleep(seconds * 1000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** 可注入时钟/睡眠，供单测证明等待时长。 */
    public TushareRateLimiter(Clock clock, Sleeper sleeper) {
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * 获取该接口的调用许可。
     *
     * <p>{@code lastCall} 存的是「已排到的槽位时刻」，不是调用时刻：等待结束后实际调用
     * 就落在槽位上，因此两两间隔天然 ≥ {@code MIN_INTERVAL_SECONDS}。</p>
     *
     * @param api 接口名
     * @return 实际等待秒数
     */
    public long acquire(String api) {
        long min = MIN_INTERVAL_SECONDS.getOrDefault(api, 1L);
        Instant now = clock.instant();
        long[] wait = {0};
        // 单键原子：compute 内完成「读旧槽位 → 算等待 → 写新槽位」，并发线程串行进入
        lastCall.compute(api, (key, slot) -> {
            long gap = 0;
            if (slot != null) {
                long elapsed = Duration.between(slot, now).getSeconds();
                gap = Math.max(0, min - elapsed);
            }
            wait[0] = gap;
            return now.plusSeconds(gap);
        });
        if (wait[0] > 0) {
            sleeper.sleep(wait[0]);
        }
        return wait[0];
    }

    /**
     * 非阻塞取许可：同一最小间隔内重复调用返回 {@code empty}。
     *
     * <p>用于「同一小时重复调用必须本地短路、不得打网络换 40203」的入口
     * （如 daily_basic 每小时 1 次且失败也计数）。被拒时不改槽位。</p>
     *
     * @param api 接口名
     * @return 允许时为 0 秒等待；仍处最小间隔内为 {@code empty}
     */
    public java.util.OptionalLong tryAcquire(String api) {
        long min = MIN_INTERVAL_SECONDS.getOrDefault(api, 1L);
        Instant now = clock.instant();
        boolean[] granted = {false};
        lastCall.compute(api, (key, slot) -> {
            if (slot != null && Duration.between(slot, now).getSeconds() < min) {
                return slot;
            }
            granted[0] = true;
            return now;
        });
        return granted[0] ? java.util.OptionalLong.of(0L) : java.util.OptionalLong.empty();
    }

    /** 等待函数（便于单测注入）。 */
    @FunctionalInterface
    public interface Sleeper {
        void sleep(long seconds);
    }
}
