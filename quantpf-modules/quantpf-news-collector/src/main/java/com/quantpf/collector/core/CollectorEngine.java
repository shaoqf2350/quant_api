package com.quantpf.collector.core;

import com.quantpf.collector.config.NewsCollectorProperties;
import com.quantpf.collector.model.AlertNotice;
import com.quantpf.collector.model.CollectorMessage;
import com.quantpf.collector.model.CollectorPayload;
import com.quantpf.collector.model.CollectorSource;
import com.quantpf.collector.port.CollectorAlertPublisher;
import com.quantpf.collector.port.CollectorMessageSink;
import com.quantpf.collector.port.CollectorSourceAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 临时多源采集引擎（阶段 1 框架）。
 *
 * <p>边界与约定：</p>
 * <ul>
 *   <li>默认关闭（{@code quantpf.collector.enabled=false}）；关闭时 {@link #dispatchDueSources()} 不做任何事。</li>
 *   <li>单源失败隔离：每个源独立 try/catch、独立健康状态、独立 next_due；单源异常不打断同批其他源。</li>
 *   <li>重试：适配器抛异常或返回 429/5xx 时指数退避重试（最多 source.maxRetries 次）；4xx 不重试。</li>
 *   <li>健康：连续失败达到阈值→PAUSED（慢探活 next_due=now+pauseProbe），首次达阈值时发布一次
 *       {@code ALERT} 系统消息与告警记录；恢复成功时关闭未解决告警并发布 {@code RECOVERED}。</li>
 *   <li>消息写入只通过 {@link CollectorMessageSink}；未装配时 fail-closed（有消息即失败，不静默丢弃）。
 *       通知只通过 {@link CollectorAlertPublisher}（内部系统消息，不接外部渠道、不推 TA）。</li>
 *   <li>不记录任何凭证/代理密钥/原始 Cookie 到日志或告警文本。</li>
 * </ul>
 */
@Service
public class CollectorEngine {

    private static final Logger log = LoggerFactory.getLogger(CollectorEngine.class);
    private static final String ACTIVE = "ACTIVE";
    private static final String DEGRADED = "DEGRADED";
    private static final String PAUSED = "PAUSED";

    private final CollectorSourceRepository sourceRepository;
    private final CollectorRunRepository runRepository;
    private final NewsCollectorProperties properties;
    private final Map<String, CollectorSourceAdapter> adapters;
    private final CollectorMessageSink sink;
    private final CollectorAlertPublisher alertPublisher;
    private final Clock clock;
    private final Sleeper sleeper;

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @Autowired
    public CollectorEngine(CollectorSourceRepository sourceRepository,
                           CollectorRunRepository runRepository,
                           NewsCollectorProperties properties,
                           List<CollectorSourceAdapter> adapters,
                           ObjectProvider<CollectorMessageSink> sinkProvider,
                           ObjectProvider<CollectorAlertPublisher> alertPublisherProvider) {
        this(sourceRepository, runRepository, properties, adapters,
            sinkProvider.getIfAvailable(), alertPublisherProvider.getIfAvailable(),
            Clock.systemUTC(), Thread::sleep);
    }

    /** 测试/装配用构造：允许直接传入 sink、publisher、clock、sleeper。 */
    public CollectorEngine(CollectorSourceRepository sourceRepository,
                           CollectorRunRepository runRepository,
                           NewsCollectorProperties properties,
                           List<CollectorSourceAdapter> adapters,
                           CollectorMessageSink sink,
                           CollectorAlertPublisher alertPublisher,
                           Clock clock,
                           Sleeper sleeper) {
        this.sourceRepository = sourceRepository;
        this.runRepository = runRepository;
        this.properties = properties == null ? new NewsCollectorProperties() : properties;
        this.adapters = indexAdapters(adapters);
        this.sink = sink;
        this.alertPublisher = alertPublisher;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.sleeper = sleeper == null ? Thread::sleep : sleeper;
    }

    /** 调度一批到期源；返回汇总（供 XXL-JOB 日志）。 */
    public DispatchSummary dispatchDueSources() {
        if (!properties.isEnabled()) {
            return new DispatchSummary(0, 0, 0);
        }
        Instant now = clock.instant();
        List<CollectorSource> due = sourceRepository.findDue(now, properties.getDispatchBatchSize());
        int processed = 0;
        int created = 0;
        int failed = 0;
        for (CollectorSource source : due) {
            processed++;
            try {
                SourceOutcome outcome = runSource(source, now);
                created += outcome.created();
                if (!outcome.success()) {
                    failed++;
                }
            } catch (RuntimeException ex) {
                failed++;
                // 只记录类型，不输出可能含请求参数/密钥的异常消息。
                log.error("collector run unexpected failure source={} errorType={}",
                    source.sourceCode(), ex.getClass().getSimpleName());
            }
        }
        if (processed > 0) {
            log.info("collector dispatch finished processed={} created={} failed={}", processed, created, failed);
        }
        return new DispatchSummary(processed, created, failed);
    }

    /** 处理单个源（包级可见便于测试；每次调用独立事务边界由仓储各自执行）。 */
    SourceOutcome runSource(CollectorSource source, Instant now) {
        LocalDateTime startedUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        CollectorSourceAdapter adapter = adapterFor(source);
        if (adapter == null) {
            return fail(source, startedUtc, 0, 0, 0, 0, 1, "NO_ADAPTER",
                "未装配解析器：" + source.parserKey() + "@" + source.parserVersion());
        }
        int maxAttempts = 1 + Math.max(0, source.maxRetries());
        CollectorPayload payload = null;
        String lastErrorCode = null;
        String lastErrorMessage = null;
        int attempts = 0;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            attempts = attempt;
            try {
                CollectorPayload fetched = adapter.fetch(source);
                if (fetched == null) {
                    throw new IllegalStateException("适配器返回空结果");
                }
                if (fetched.httpStatus() == 429 || fetched.httpStatus() >= 500) {
                    lastErrorCode = "HTTP_" + fetched.httpStatus();
                    lastErrorMessage = "上游返回可重试状态码 " + fetched.httpStatus();
                    if (attempt < maxAttempts && backoff(attempt)) {
                        continue;
                    }
                    payload = null;
                    break;
                }
                payload = fetched;
                break;
            } catch (Exception ex) {
                lastErrorCode = classify(ex);
                lastErrorMessage = safeMessage(ex);
                if (attempt < maxAttempts) {
                    if (!backoff(attempt)) {
                        lastErrorCode = "INTERRUPTED";
                        break;
                    }
                }
            }
        }
        if (payload == null) {
            return fail(source, startedUtc, 0, 0, 0, 0, attempts,
                lastErrorCode == null ? "FETCH_FAILED" : lastErrorCode,
                lastErrorMessage == null ? "采集失败" : lastErrorMessage);
        }

        runRepository.insertRaw(source.sourceCode(), source.endpointTemplate(), payload.httpStatus(),
            payload.contentType(), payload.rawBody(), startedUtc);
        if (payload.httpStatus() >= 400) {
            return fail(source, startedUtc, payload.messages().size(), 0, 0, 0, attempts,
                "HTTP_" + payload.httpStatus(), "上游返回状态码 " + payload.httpStatus());
        }

        int created = 0;
        int duplicates = 0;
        int failed = 0;
        String sinkErrorCode = null;
        String sinkErrorMessage = null;
        for (CollectorMessage message : payload.messages()) {
            if (message == null || isBlank(message.externalId()) || isBlank(message.title())) {
                failed++;
                if (sinkErrorCode == null) {
                    sinkErrorCode = "INVALID_MESSAGE";
                    sinkErrorMessage = "条目缺少 externalId 或 title";
                }
                continue;
            }
            if (sink == null) {
                failed++;
                sinkErrorCode = "SINK_UNCONFIGURED";
                sinkErrorMessage = "未装配 CollectorMessageSink（fail-closed，未写入）";
                continue;
            }
            try {
                CollectorMessageSink.SinkResult result = sink.publish(source, message);
                if (result == CollectorMessageSink.SinkResult.CREATED) {
                    created++;
                } else {
                    duplicates++;
                }
            } catch (Exception ex) {
                failed++;
                sinkErrorCode = classify(ex);
                sinkErrorMessage = safeMessage(ex);
            }
        }
        if (failed > 0) {
            return fail(source, startedUtc, payload.messages().size(), created, duplicates, failed, attempts,
                sinkErrorCode == null ? "SINK_FAILED" : sinkErrorCode,
                sinkErrorMessage == null ? "采集写入失败" : sinkErrorMessage);
        }

        LocalDateTime finishedUtc = nowUtc();
        LocalDateTime lastItem = source.lastItemAt();
        String lastExternalId = null;
        for (CollectorMessage message : payload.messages()) {
            LocalDateTime published = message.publishedAtUtc();
            if (published != null && (lastItem == null || published.isAfter(lastItem))) {
                lastItem = published;
                lastExternalId = message.externalId();
            }
        }
        sourceRepository.markSuccess(source.sourceCode(), finishedUtc,
            finishedUtc.plusSeconds(source.scheduleIntervalSec()), lastItem);
        runRepository.upsertCursor(source.sourceCode(), "", lastExternalId, lastItem);
        runRepository.insertRun(source.sourceCode(), startedUtc, finishedUtc, "SUCCESS",
            payload.messages().size(), created, duplicates, 0, attempts, null, null);
        int resolved = runRepository.resolveOpenAlerts(source.sourceCode(), finishedUtc);
        if (resolved > 0) {
            publishRecovered(source, finishedUtc, resolved);
        }
        return new SourceOutcome(true, created, duplicates, failed);
    }

    private SourceOutcome fail(CollectorSource source, LocalDateTime startedUtc, int fetched, int created,
                               int duplicates, int failed, int attempts, String errorCode, String errorMessage) {
        LocalDateTime finishedUtc = nowUtc();
        int failures = source.consecutiveFailures() + 1;
        int threshold = Math.max(1, properties.getFailureThreshold());
        boolean paused = failures >= threshold;
        String health = paused ? PAUSED : DEGRADED;
        long delaySeconds = paused ? properties.getPauseProbeSeconds() : Math.max(1, source.scheduleIntervalSec());
        LocalDateTime nextDue = finishedUtc.plusSeconds(delaySeconds);
        sourceRepository.markFailure(source.sourceCode(), finishedUtc, nextDue, health, failures,
            truncate(errorCode, 64), finishedUtc);
        runRepository.insertRun(source.sourceCode(), startedUtc, finishedUtc, "FAILED", fetched, created,
            duplicates, failed, attempts, errorCode, errorMessage);

        boolean transitionToPaused = paused && !PAUSED.equals(source.healthStatus());
        if (transitionToPaused) {
            String text = "【采集告警】源「" + display(source) + "」(" + source.sourceCode() + ")"
                + " 连续失败 " + failures + " 次，已暂停自动采集（慢探活，间隔 " + delaySeconds + " 秒）。"
                + "原因：" + errorCode + "；影响：该源数据暂缺，消费侧将按等口径标 missing；"
                + "状态：" + health + "；时间：" + finishedUtc + "Z";
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("sourceCode", source.sourceCode());
            data.put("event", "ALERT");
            data.put("alertType", "CONSECUTIVE_FAILURES");
            data.put("healthStatus", health);
            data.put("consecutiveFailures", failures);
            AlertNotice notice = new AlertNotice(source.sourceCode(), "ALERT", "CONSECUTIVE_FAILURES",
                text, data);
            boolean published = publish(notice);
            String resolvedAtKey = "alert:" + source.sourceCode() + ":" + UUID.randomUUID();
            runRepository.insertAlert(resolvedAtKey, source.sourceCode(), "ALERT", "CONSECUTIVE_FAILURES",
                health, text, published, finishedUtc, null);
        }
        log.warn("collector source failed source={} errorCode={} failures={} health={}",
            source.sourceCode(), errorCode, failures, health);
        return new SourceOutcome(false, created, duplicates, failed);
    }

    private void publishRecovered(CollectorSource source, LocalDateTime finishedUtc, int resolvedCount) {
        String text = "【采集恢复】源「" + display(source) + "」(" + source.sourceCode() + ")"
            + " 已恢复正常采集（关闭未解决告警 " + resolvedCount + " 条）；时间：" + finishedUtc + "Z";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sourceCode", source.sourceCode());
        data.put("event", "RECOVERED");
        data.put("alertType", "RECOVERED");
        data.put("healthStatus", ACTIVE);
        AlertNotice notice = new AlertNotice(source.sourceCode(), "RECOVERED", "RECOVERED", text, data);
        boolean published = publish(notice);
        runRepository.insertAlert("recovered:" + source.sourceCode() + ":" + UUID.randomUUID(),
            source.sourceCode(), "RECOVERED", "RECOVERED", ACTIVE, text, published, finishedUtc, finishedUtc);
    }

    private boolean publish(AlertNotice notice) {
        if (alertPublisher == null) {
            log.warn("collector alert publisher not configured; notice recorded only source={} event={}",
                notice.sourceCode(), notice.event());
            return false;
        }
        try {
            alertPublisher.publish(notice);
            return true;
        } catch (RuntimeException ex) {
            log.error("collector alert publish failed source={} event={} errorType={}",
                notice.sourceCode(), notice.event(), ex.getClass().getSimpleName());
            return false;
        }
    }

    private boolean backoff(int attempt) {
        long base = Math.max(0L, properties.getRetryBackoffMs());
        long max = Math.max(base, properties.getMaxBackoffMs());
        long delay = base == 0 ? 0 : Math.min(max, base * (1L << Math.min(20, attempt - 1)));
        if (delay <= 0) {
            return true;
        }
        try {
            sleeper.sleep(delay);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private CollectorSourceAdapter adapterFor(CollectorSource source) {
        return adapters.get(key(source.parserKey(), source.parserVersion()));
    }

    private static Map<String, CollectorSourceAdapter> indexAdapters(List<CollectorSourceAdapter> list) {
        Map<String, CollectorSourceAdapter> map = new LinkedHashMap<>();
        if (list == null) {
            return map;
        }
        for (CollectorSourceAdapter adapter : list) {
            if (adapter == null) {
                continue;
            }
            String key = key(adapter.parserKey(), adapter.parserVersion());
            CollectorSourceAdapter previous = map.putIfAbsent(key, adapter);
            if (previous != null) {
                throw new IllegalStateException("重复的采集适配器 key=" + key
                    + " classes=" + previous.getClass().getName() + "," + adapter.getClass().getName());
            }
        }
        return map;
    }

    private static String key(String parserKey, String parserVersion) {
        return String.valueOf(parserKey) + "@" + String.valueOf(parserVersion);
    }

    private static String classify(Exception ex) {
        if (ex instanceof InterruptedException) {
            return "INTERRUPTED";
        }
        return ex.getClass().getSimpleName().toUpperCase().replaceAll("[^A-Z0-9_]", "_");
    }

    private static String safeMessage(Exception ex) {
        String message = ex.getMessage();
        return truncate(ex.getClass().getSimpleName() + (message == null ? "" : ": " + message), 480);
    }

    private static String display(CollectorSource source) {
        return isBlank(source.displayName()) ? source.sourceCode() : source.displayName();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 调度汇总。 */
    public record DispatchSummary(int processed, int created, int failed) {
    }

    /** 单源运行结果（供测试/日志）。 */
    record SourceOutcome(boolean success, int created, int duplicates, int failed) {
    }
}
