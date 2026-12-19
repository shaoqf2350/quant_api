package com.quantpf.research.data.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * D0 就绪探测：读缓存表优先，未命中再调 provider；26 项并行、单项 300ms、总预算 ≤800ms。
 */
@Service
public class DatasetReadinessService {

    private static final Logger LOG = LoggerFactory.getLogger(DatasetReadinessService.class);
    private static final ExecutorService POOL = Executors.newVirtualThreadPerTaskExecutor();

    private final DatasetProviderRegistry registry;
    private final JdbcTemplate jdbc;

    public DatasetReadinessService(DatasetProviderRegistry registry, JdbcTemplate jdbc) {
        this.registry = registry;
        this.jdbc = jdbc;
    }

    /**
     * 探测结果集合。
     *
     * @param datasets 过滤（空/ null = 26 项）
     * @param market   市场
     * @param asOf     请求 asOf（ISO-8601）
     * @param analysisDate 市场本地日
     * @return 顺序结果
     */
    public List<Item> checkAll(List<String> datasets, String market, String asOf, String analysisDate) {
        return checkAll(datasets, market, asOf, analysisDate, null);
    }

    /** 带研讨上下文的 D0：只让“有凭证 + 有许可”的来源消息参与计数，旧调用方传 null。 */
    public List<Item> checkAll(List<String> datasets, String market, String asOf, String analysisDate,
                               ResearchContext context) {
        List<String> targets = new ArrayList<>();
        if (datasets == null || datasets.isEmpty()) {
            targets.addAll(DatasetProviderRegistry.ORDERED);
        } else {
            for (String name : datasets) {
                if (registry.contains(name)) {
                    targets.add(name);
                } else {
                    LOG.warn("D0 未知数据集过滤项（忽略）：{}", name);
                }
            }
        }
        LocalDateTime asOfAt = parseAsOf(asOf);
        List<CompletableFuture<Item>> futures = new ArrayList<>();
        for (String name : targets) {
            futures.add(CompletableFuture.supplyAsync(() -> probeOne(name, market, analysisDate, asOfAt, context), POOL)
                .orTimeout(300, TimeUnit.MILLISECONDS)
                .handle((item, error) -> error == null ? item : notReady(name, error)));
        }
        List<Item> items = new ArrayList<>(futures.size());
        for (int i = 0; i < futures.size(); i++) {
            items.add(futures.get(i).join());
        }
        return items;
    }

    private Item probeOne(String name, String market, String analysisDate, LocalDateTime asOf, ResearchContext context) {
        Item cached = readCache(name, market, asOf);
        if (cached != null) {
            return cached;
        }
        AgentDatasetProvider provider = registry.get(name);
        ReadinessProbe probe = provider.probe(new ProbeContext(name, market, analysisDate, context));
        return new Item(name, probe.status(), probe.coverageFrom(), probe.coverageTo(), probe.count(),
            probe.missingReason());
    }

    private Item readCache(String name, String market, LocalDateTime asOf) {
        try {
            List<Item> rows = jdbc.query("""
                SELECT status,coverage_from,coverage_to,record_count,missing_reason
                FROM quantpf_research_dataset_readiness
                WHERE market_code=? AND scope_type='MARKET' AND scope_id=0 AND dataset_code=? AND as_of<=?
                ORDER BY as_of DESC LIMIT 1
                """, (rs, n) -> new Item(name, rs.getString(1),
                rs.getDate(2) == null ? null : rs.getDate(2).toLocalDate(),
                rs.getDate(3) == null ? null : rs.getDate(3).toLocalDate(),
                (Long) rs.getObject(4), rs.getString(5)), market, name,
                asOf == null ? LocalDateTime.now(ZoneOffset.UTC) : asOf);
            return rows.isEmpty() ? null : rows.getFirst();
        } catch (RuntimeException ex) {
            LOG.warn("D0 读 readiness 缓存失败（回退实时探测）：{}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private static Item notReady(String name, Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        String reason = cause instanceof TimeoutException ? "源头不可用（超时）"
            : "源头不可用：" + cause.getClass().getSimpleName();
        return new Item(name, "NOT_READY", null, null, null, reason);
    }

    private static LocalDateTime parseAsOf(String asOf) {
        if (asOf == null || asOf.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(asOf), ZoneOffset.UTC);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 单项结果。 */
    public record Item(String name, String status, LocalDate coverageFrom, LocalDate coverageTo, Long count,
                       String missingReason) {
    }
}