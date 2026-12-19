package com.quantpf.collector.core;

import com.quantpf.collector.config.NewsCollectorProperties;
import com.quantpf.collector.model.AlertNotice;
import com.quantpf.collector.model.CollectorMessage;
import com.quantpf.collector.model.CollectorPayload;
import com.quantpf.collector.model.CollectorSource;
import com.quantpf.collector.port.CollectorAlertPublisher;
import com.quantpf.collector.port.CollectorMessageSink;
import com.quantpf.collector.port.CollectorSourceAdapter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 阶段 1 采集引擎契约测试（不连库/不发网络）。
 * 覆盖：默认关闭、成功入库、缺适配器/写入缺失 fail-closed、连续失败达阈值告警且不重复、
 * 恢复关闭告警、可重试状态重试。告警只走系统通知口（测试替身），不含外部渠道。
 */
class CollectorEngineTest {

    private static final Instant NOW = Instant.parse("2026-12-17T02:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SOURCE_CODE = "TEST_SRC";

    private static CollectorSource source(String health, int failures, int maxRetries) {
        return new CollectorSource(
            SOURCE_CODE, "测试源", "CN_STOCK", "ANNOUNCEMENT", "WATCHLIST", "JSON",
            "https://example.test/feed", "{}", 900, 3600, 60, maxRetries,
            "test-parser", "v1", "DIRECT", true, 10, null, health, failures,
            null, null, null, null, null, 0);
    }

    private static NewsCollectorProperties props(boolean enabled) {
        NewsCollectorProperties p = new NewsCollectorProperties();
        p.setEnabled(enabled);
        p.setFailureThreshold(3);
        p.setPauseProbeSeconds(1800L);
        p.setRetryBackoffMs(500L);
        p.setMaxBackoffMs(30_000L);
        return p;
    }

    private static final class StubAdapter implements CollectorSourceAdapter {
        private final Callable<CollectorPayload> call;
        private final List<Long> ignored = new ArrayList<>();
        int calls;

        StubAdapter(Callable<CollectorPayload> call) {
            this.call = call;
        }

        @Override
        public String parserKey() {
            return "test-parser";
        }

        @Override
        public String parserVersion() {
            return "v1";
        }

        @Override
        public CollectorPayload fetch(CollectorSource source) throws Exception {
            calls++;
            return call.call();
        }
    }

    private static final class StubSink implements CollectorMessageSink {
        final Deque<SinkResult> results = new ArrayDeque<>();
        final List<CollectorMessage> published = new ArrayList<>();

        @Override
        public SinkResult publish(CollectorSource source, CollectorMessage message) {
            published.add(message);
            return results.isEmpty() ? SinkResult.CREATED : results.poll();
        }
    }

    private static final class StubPublisher implements CollectorAlertPublisher {
        final List<AlertNotice> notices = new ArrayList<>();

        @Override
        public void publish(AlertNotice notice) {
            notices.add(notice);
        }
    }

    private static CollectorEngine engine(CollectorSourceRepository sources, CollectorRunRepository runs,
                                          NewsCollectorProperties properties, List<CollectorSourceAdapter> adapters,
                                          CollectorMessageSink sink, CollectorAlertPublisher publisher,
                                          List<Long> sleeps) {
        CollectorEngine.Sleeper sleeper = ms -> sleeps.add(ms);
        return new CollectorEngine(sources, runs, properties, adapters, sink, publisher, CLOCK, sleeper);
    }

    @Test
    void disabledEngineDoesNothing() {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        CollectorEngine engine = engine(sources, runs, props(false), List.of(), null, null, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(0, summary.processed());
        verifyNoInteractions(sources);
        verifyNoInteractions(runs);
    }

    @Test
    void successfulRunPublishesMessagesRecordsRawAndMarksActive() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("ACTIVE", 0, 2)));
        when(runs.resolveOpenAlerts(eq(SOURCE_CODE), any())).thenReturn(0);
        CollectorMessage m1 = new CollectorMessage("e1", "公告一", "摘要", "正文", "https://example.test/a",
            LocalDateTime.parse("2026-12-16T10:00:00"));
        CollectorMessage m2 = new CollectorMessage("e2", "公告二", null, null, "https://example.test/b",
            LocalDateTime.parse("2026-12-17T01:00:00"));
        StubAdapter adapter = new StubAdapter(() -> new CollectorPayload(200, "application/json", "raw-body",
            List.of(m1, m2)));
        StubSink sink = new StubSink();
        sink.results.add(CollectorMessageSink.SinkResult.CREATED);
        sink.results.add(CollectorMessageSink.SinkResult.DUPLICATE);
        StubPublisher publisher = new StubPublisher();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), sink, publisher, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(1, summary.processed());
        assertEquals(1, summary.created());
        assertEquals(0, summary.failed());
        assertEquals(2, sink.published.size());
        assertEquals(1, adapter.calls);
        verify(runs).insertRaw(eq(SOURCE_CODE), eq("https://example.test/feed"), eq(200),
            eq("application/json"), eq("raw-body"), any());
        verify(runs).insertRun(eq(SOURCE_CODE), any(), any(), eq("SUCCESS"), eq(2), eq(1), eq(1), eq(0),
            eq(1), isNull(), isNull());
        verify(sources).markSuccess(eq(SOURCE_CODE), eq(LocalDateTime.parse("2026-12-17T02:00:00")),
            eq(LocalDateTime.parse("2026-12-17T02:15:00")), eq(LocalDateTime.parse("2026-12-17T01:00:00")));
        verify(runs).upsertCursor(eq(SOURCE_CODE), eq(""), eq("e2"),
            eq(LocalDateTime.parse("2026-12-17T01:00:00")));
        assertTrue(publisher.notices.isEmpty());
    }

    @Test
    void missingAdapterFailsClosedAndDegradesWithoutAlertBeforeThreshold() {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("ACTIVE", 0, 2)));
        StubPublisher publisher = new StubPublisher();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(), null, publisher, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(1, summary.failed());
        verify(sources).markFailure(eq(SOURCE_CODE), any(), any(), eq("DEGRADED"), eq(1),
            eq("NO_ADAPTER"), any());
        verify(runs).insertRun(eq(SOURCE_CODE), any(), any(), eq("FAILED"), eq(0), eq(0), eq(0), eq(0),
            eq(1), eq("NO_ADAPTER"), any());
        verify(runs, never()).insertAlert(any(), any(), any(), any(), any(), any(), eq(true), any(), any());
        assertTrue(publisher.notices.isEmpty());
    }

    @Test
    void thirdFailurePausesAndPublishesSystemAlert() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("DEGRADED", 2, 0)));
        StubAdapter adapter = new StubAdapter(() -> {
            throw new IllegalStateException("boom");
        });
        StubPublisher publisher = new StubPublisher();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), null, publisher, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(1, summary.failed());
        verify(sources).markFailure(eq(SOURCE_CODE), any(), eq(LocalDateTime.parse("2026-12-17T02:30:00")),
            eq("PAUSED"), eq(3), eq("ILLEGALSTATEEXCEPTION"), any());
        assertEquals(1, publisher.notices.size());
        AlertNotice notice = publisher.notices.get(0);
        assertEquals("ALERT", notice.event());
        assertEquals("CONSECUTIVE_FAILURES", notice.alertType());
        assertTrue(notice.message().contains("【采集告警】"));
        verify(runs).insertAlert(any(), eq(SOURCE_CODE), eq("ALERT"), eq("CONSECUTIVE_FAILURES"),
            eq("PAUSED"), contains("连续失败 3 次"), eq(true), any(), isNull());
    }

    @Test
    void alreadyPausedSourceDoesNotRaiseDuplicateAlert() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("PAUSED", 3, 0)));
        StubAdapter adapter = new StubAdapter(() -> {
            throw new IllegalStateException("still down");
        });
        StubPublisher publisher = new StubPublisher();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), null, publisher, new ArrayList<>());

        engine.dispatchDueSources();

        verify(sources).markFailure(eq(SOURCE_CODE), any(), any(), eq("PAUSED"), eq(4), any(), any());
        assertTrue(publisher.notices.isEmpty());
        verify(runs, never()).insertAlert(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void successAfterPausedClosesOpenAlertsAndPublishesRecovery() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("PAUSED", 3, 0)));
        when(runs.resolveOpenAlerts(eq(SOURCE_CODE), any())).thenReturn(1);
        StubAdapter adapter = new StubAdapter(() -> new CollectorPayload(200, "application/json", "ok", List.of()));
        StubPublisher publisher = new StubPublisher();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), null, publisher, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(0, summary.failed());
        verify(sources).markSuccess(eq(SOURCE_CODE), any(), any(), isNull());
        verify(runs).resolveOpenAlerts(eq(SOURCE_CODE), any());
        assertEquals(1, publisher.notices.size());
        AlertNotice notice = publisher.notices.get(0);
        assertEquals("RECOVERED", notice.event());
        assertTrue(notice.message().contains("【采集恢复】"));
        verify(runs).insertAlert(any(), eq(SOURCE_CODE), eq("RECOVERED"), eq("RECOVERED"), eq("ACTIVE"),
            contains("【采集恢复】"), eq(true), any(), any());
    }

    @Test
    void retriesServerErrorWithExponentialBackoffThenSucceeds() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("ACTIVE", 0, 2)));
        StubSink sink = new StubSink();
        StubAdapter adapter = new StubAdapter(new Callable<>() {
            int n;

            @Override
            public CollectorPayload call() {
                n++;
                return n == 1
                    ? new CollectorPayload(503, "text/plain", "busy", List.of())
                    : new CollectorPayload(200, "application/json", "ok", List.of());
            }
        });
        List<Long> sleeps = new ArrayList<>();
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), sink, null, sleeps);

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(0, summary.failed());
        assertEquals(2, adapter.calls);
        assertEquals(List.of(500L), sleeps);
        verify(runs).insertRun(eq(SOURCE_CODE), any(), any(), eq("SUCCESS"), eq(0), eq(0), eq(0), eq(0),
            eq(2), isNull(), isNull());
    }

    @Test
    void blankExternalIdOrMissingSinkCountsAsFailure() throws Exception {
        CollectorSourceRepository sources = mock(CollectorSourceRepository.class);
        CollectorRunRepository runs = mock(CollectorRunRepository.class);
        when(sources.findDue(any(), anyInt())).thenReturn(List.of(source("ACTIVE", 0, 0)));
        CollectorMessage missingId = new CollectorMessage("", "标题", null, null, null, null);
        StubAdapter adapter = new StubAdapter(() -> new CollectorPayload(200, "application/json", "x",
            List.of(missingId)));
        CollectorEngine engine = engine(sources, runs, props(true), List.of(adapter), null, null, new ArrayList<>());

        CollectorEngine.DispatchSummary summary = engine.dispatchDueSources();

        assertEquals(1, summary.failed());
        verify(runs).insertRun(eq(SOURCE_CODE), any(), any(), eq("FAILED"), eq(1), eq(0), eq(0), eq(1),
            eq(1), eq("INVALID_MESSAGE"), contains("externalId"));
    }
}
