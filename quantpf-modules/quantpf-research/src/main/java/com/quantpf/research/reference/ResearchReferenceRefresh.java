package com.quantpf.research.reference;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Triggers the same asynchronous refresh pipeline on startup and Beijing midnight. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchReferenceRefresh {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long[] RETRY_SECONDS = {15, 60, 180};

    private final ResearchReferenceCache cache;
    private final ScheduledExecutorService scheduledExecutorService;

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        enqueue("STARTUP", null, 0, 0);
    }

    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Shanghai")
    public void atMidnight() {
        enqueue("MIDNIGHT", LocalDate.now(ZONE), 0, 0);
    }

    /** Future management code must invoke this only after its policy transaction commits. */
    public void afterCommittedChange() {
        enqueue("MANAGEMENT", null, 0, 0);
    }

    private void enqueue(String trigger, LocalDate businessDay, int attempt, long delay) {
        scheduledExecutorService.schedule(() -> {
            if (businessDay != null && !businessDay.equals(LocalDate.now(ZONE))) {
                return;
            }
            if (cache.refresh(trigger, businessDay) != ResearchReferenceCache.RefreshResult.RETRY) {
                return;
            }
            if (attempt < RETRY_SECONDS.length) {
                long seconds = RETRY_SECONDS[attempt];
                log.info("reference refresh retry scheduled trigger={} businessDay={} attempt={} delaySeconds={}",
                    trigger, businessDay, attempt + 2, seconds);
                enqueue(trigger, businessDay, attempt + 1, seconds);
            } else {
                log.warn("reference refresh retries exhausted trigger={} businessDay={} attempts={}",
                    trigger, businessDay, attempt + 1);
            }
        }, delay, TimeUnit.SECONDS);
    }
}
