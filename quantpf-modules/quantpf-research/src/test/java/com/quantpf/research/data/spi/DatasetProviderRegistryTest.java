package com.quantpf.research.data.spi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T00-1/2/3/4/9：注册表三条校验 + 26 项命名空间逐字比对。
 */
class DatasetProviderRegistryTest {

    @Test
    @DisplayName("T00-1 注册 26 个 bean → registry.size()=26")
    void registersAll26() throws Exception {
        DatasetProviderRegistry registry = new DatasetProviderRegistry(all26());
        assertEquals(26, registry.size());
        assertEquals(26, registry.registeredCount());
        System.out.println("EVIDENCE-T00-1 REGISTERED=" + registry.registeredCount() + "/26 SIZE=" + registry.size());
    }

    @Test
    @DisplayName("T00-2 非法 datasetName → 启动失败且 message 含类名")
    void rejectsIllegalName() {
        var error = assertThrows(IllegalStateException.class,
            () -> new DatasetProviderRegistry(List.of(new IllegalProvider())));
        assertTrue(error.getMessage().contains("IllegalProvider"), error.getMessage());
        assertTrue(error.getMessage().contains("foo.bar"), error.getMessage());
        System.out.println("EVIDENCE-T00-2 MSG=" + error.getMessage());
    }

    @Test
    @DisplayName("T00-3 同名两个 bean → 启动失败且 message 含两个类名")
    void rejectsDuplicate() {
        var error = assertThrows(IllegalStateException.class,
            () -> new DatasetProviderRegistry(List.of(new DupA(), new DupB())));
        assertTrue(error.getMessage().contains("DupA") && error.getMessage().contains("DupB"),
            error.getMessage());
        System.out.println("EVIDENCE-T00-3 MSG=" + error.getMessage());
    }

    @Test
    @DisplayName("T00-4 只注册 25 → WARN 不阻断，缺失项被 NOT_READY 占位（count=null）")
    void placeholderForMissing() throws Exception {
        List<AgentDatasetProvider> beans = all26();
        AgentDatasetProvider removed = beans.removeLast();
        DatasetProviderRegistry registry = new DatasetProviderRegistry(beans);
        assertEquals(26, registry.size());
        assertEquals(25, registry.registeredCount());
        AgentDatasetProvider placeholder = registry.get(removed.datasetName());
        ReadinessProbe probe = placeholder.probe(new ProbeContext(removed.datasetName(), null, null));
        assertEquals("NOT_READY", probe.status());
        assertNull(probe.count());
        assertTrue(probe.missingReason().contains(removed.datasetName()));
        System.out.println("EVIDENCE-T00-4 SIZE=26 REGISTERED=25 PLACEHOLDER=" + probe.missingReason());
    }

    @Test
    @DisplayName("T00-9 26 个 datasetName 与 §8.6 清单 Set 相等")
    void namespaceSetEquals() throws Exception {
        DatasetProviderRegistry registry = new DatasetProviderRegistry(all26());
        Set<String> expected = new TreeSet<>(Set.of(
            "readiness", "market.bars", "market.snapshot", "market.calendar", "market.corporate-actions",
            "market.context", "news.ticker", "news.announcements", "news.industry", "news.market", "macro.series",
            "macro.events", "fundamentals.profile", "fundamentals.statements",
            "fundamentals.earnings-calendar", "sentiment.summary", "sentiment.posts", "capital.flows",
            "futures.supply-demand", "global.positioning", "funds.data", "knowledge.search", "risk.events",
            "industry.indicators", "reference.dictionary", "reference.trading-constraints"));
        assertEquals(expected, new TreeSet<>(registry.names()));
        assertEquals(DatasetProviderRegistry.ORDERED, List.copyOf(registry.names()));
        System.out.println("EVIDENCE-T00-9 SIZE=" + expected.size() + " ORDERED_EQUAL=true");
    }

    private static List<AgentDatasetProvider> all26() throws Exception {
        List<AgentDatasetProvider> beans = new ArrayList<>();
        for (String dataset : new TreeSet<>(DatasetProviderRegistry.NAMESPACES)) {
            beans.add((AgentDatasetProvider) Class.forName("com.quantpf.research.data.provider." + className(dataset))
                .getDeclaredConstructor().newInstance());
        }
        return beans;
    }

    private static String className(String dataset) {
        StringBuilder sb = new StringBuilder();
        for (String part : dataset.split("[.-]")) {
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.append("Provider").toString();
    }

    /** 非法名。 */
    static class IllegalProvider implements AgentDatasetProvider {
        public String datasetName() {
            return "foo.bar";
        }

        public String datasetRef() {
            return "x";
        }

        public Set<String> supportedMarkets() {
            return Set.of("a_share");
        }

        public ReadinessProbe probe(ProbeContext context) {
            return ReadinessProbe.notReady("x");
        }

        public ProviderSlice load(AgentDataRequest request) {
            throw new DatasetNotReadyException("foo.bar", "x");
        }
    }

    /** 重复 A。 */
    static class DupA implements AgentDatasetProvider {
        public String datasetName() {
            return "readiness";
        }

        public String datasetRef() {
            return "a";
        }

        public Set<String> supportedMarkets() {
            return Set.of();
        }

        public ReadinessProbe probe(ProbeContext context) {
            return ReadinessProbe.notReady("a");
        }

        public ProviderSlice load(AgentDataRequest request) {
            throw new DatasetNotReadyException("readiness", "a");
        }
    }

    /** 重复 B。 */
    static class DupB extends DupA {
        @Override
        public String datasetRef() {
            return "b";
        }
    }
}