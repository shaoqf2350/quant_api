package com.quantpf.collector.adapter.shfe;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上期所 adapter 的本地限速：120 秒/次、30 次/小时、100 次/日（可配）。 */
class ShfeRateLimiterTest {

    private static final Instant T0 = Instant.parse("2026-12-18T06:00:00Z");

    @Test
    @DisplayName("默认最小间隔 120 秒")
    void defaultMinInterval() {
        var props = new ShfeProperties();
        assertEquals(120_000L, props.getMinIntervalMillis());
        assertEquals(30, props.getMaxPerHour());
        assertEquals(100, props.getMaxPerDay());
        var limiter = new ShfeRateLimiter(props, new MutableClock(T0));

        assertEquals(0, limiter.reserve(T0));
        assertEquals(1_000, limiter.reserve(T0.plusSeconds(119)));
        assertEquals(0, limiter.reserve(T0.plusSeconds(120)));
        System.out.println("EVIDENCE-SHFE-RATE-1 MIN=120s");
    }

    @Test
    @DisplayName("小时上限/日上限独立生效")
    void hourlyAndDailyCaps() {
        var hourly = new ShfeProperties();
        hourly.setMinIntervalMillis(1_000);
        hourly.setMaxPerHour(3);
        hourly.setMaxPerDay(100);
        var h = new ShfeRateLimiter(hourly, new MutableClock(T0));
        assertEquals(0, h.reserve(T0));
        assertEquals(0, h.reserve(T0.plusSeconds(1)));
        assertEquals(0, h.reserve(T0.plusSeconds(2)));
        long hourWait = h.reserve(T0.plusSeconds(3));
        assertTrue(hourWait > 0, "第 4 次必须等小时窗口");

        var daily = new ShfeProperties();
        daily.setMinIntervalMillis(1_000);
        daily.setMaxPerHour(100);
        daily.setMaxPerDay(3);
        var d = new ShfeRateLimiter(daily, new MutableClock(T0));
        assertEquals(0, d.reserve(T0));
        assertEquals(0, d.reserve(T0.plusSeconds(1)));
        assertEquals(0, d.reserve(T0.plusSeconds(2)));
        long dayWait = d.reserve(T0.plusSeconds(3));
        assertTrue(dayWait > hourWait, "日上限等待应大于小时窗口");
        System.out.println("EVIDENCE-SHFE-RATE-2 HOUR_WAIT_MS=" + hourWait
            + " DAY_WAIT_MS=" + dayWait);
    }

    private static final class MutableClock extends Clock {
        private final Instant at;

        private MutableClock(Instant at) {
            this.at = at;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return at;
        }

        @Override
        public String toString() {
            return "MutableClock[" + at + "]";
        }
    }
}
