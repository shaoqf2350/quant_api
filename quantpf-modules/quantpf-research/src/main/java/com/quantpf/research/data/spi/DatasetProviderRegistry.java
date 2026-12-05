package com.quantpf.research.data.spi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 数据集提供方注册表（详设 §8.1.1）：D0→D25 固定顺序 + 三条校验。
 */
@Component
public class DatasetProviderRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(DatasetProviderRegistry.class);

    /** §8.6 / §5.10.0：26 项，顺序即输出顺序。 */
    public static final List<String> ORDERED = List.of(
        "readiness", "market.bars", "market.snapshot", "market.calendar", "market.corporate-actions",
        "market.context", "news.ticker", "news.announcements", "news.industry", "news.market", "macro.series",
        "macro.events", "fundamentals.profile", "fundamentals.statements", "fundamentals.earnings-calendar",
        "sentiment.summary", "sentiment.posts", "capital.flows", "futures.supply-demand", "global.positioning",
        "funds.data", "knowledge.search", "risk.events", "industry.indicators", "reference.dictionary",
        "reference.trading-constraints");

    /** 白名单视图。 */
    public static final Set<String> NAMESPACES = Set.copyOf(ORDERED);

    private final Map<String, AgentDatasetProvider> providers = new LinkedHashMap<>();
    private final int registered;

    public DatasetProviderRegistry(List<AgentDatasetProvider> beans) {
        List<String> illegal = new ArrayList<>();
        Map<String, AgentDatasetProvider> byName = new LinkedHashMap<>();
        for (AgentDatasetProvider bean : beans) {
            if (!NAMESPACES.contains(bean.datasetName())) {
                illegal.add(bean.datasetName() + " (" + bean.getClass().getSimpleName() + ")");
                continue;
            }
            AgentDatasetProvider previous = byName.putIfAbsent(bean.datasetName(), bean);
            if (previous != null) {
                throw new IllegalStateException("dataset provider 重复：" + bean.datasetName() + "（"
                    + previous.getClass().getSimpleName() + " / " + bean.getClass().getSimpleName() + "）");
            }
        }
        if (!illegal.isEmpty()) {
            throw new IllegalStateException("dataset provider 非法命名（不在 26 项白名单）：" + illegal);
        }
        registered = byName.size();
        Set<String> missing = new TreeSet<>(NAMESPACES);
        missing.removeAll(byName.keySet());
        for (String name : ORDERED) {
            AgentDatasetProvider bean = byName.get(name);
            providers.put(name, bean == null ? new PlaceholderProvider(name) : bean);
        }
        if (registered != ORDERED.size()) {
            LOG.warn("dataset providers 不完整：{}/{}，缺失 {}", registered, ORDERED.size(), missing);
        }
        LOG.info("dataset providers registered: {}/{}", registered, ORDERED.size());
    }

    public int size() {
        return providers.size();
    }

    public int registeredCount() {
        return registered;
    }

    public boolean contains(String datasetName) {
        return providers.containsKey(datasetName);
    }

    public AgentDatasetProvider get(String datasetName) {
        return providers.get(datasetName);
    }

    public Set<String> names() {
        return new LinkedHashSet<>(providers.keySet());
    }

    public List<AgentDatasetProvider> all() {
        return List.copyOf(providers.values());
    }

    /** 未注册项占位（NOT_READY + count=null）。 */
    static final class PlaceholderProvider implements AgentDatasetProvider {
        private final String dataset;

        PlaceholderProvider(String dataset) {
            this.dataset = dataset;
        }

        @Override
        public String datasetName() {
            return dataset;
        }

        @Override
        public String datasetRef() {
            return dataset + "@v1";
        }

        @Override
        public Set<String> supportedMarkets() {
            return Set.of();
        }

        @Override
        public boolean placeholder() {
            return true;
        }

        @Override
        public ReadinessProbe probe(ProbeContext context) {
            return ReadinessProbe.notReady("数据集提供方未实现：" + dataset);
        }

        @Override
        public ProviderSlice load(AgentDataRequest request) {
            throw new DatasetNotReadyException(dataset, "数据集提供方未实现：" + dataset);
        }
    }
}