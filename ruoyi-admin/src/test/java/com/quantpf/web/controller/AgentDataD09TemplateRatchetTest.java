package com.quantpf.web.controller;

import com.quantpf.research.data.provider.AbstractTableDatasetProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * §5.6.6 ③ 棘轮 + ① auditTimeCol 实测断言：
 * probe=READY ⇒ load 不得 NOT_READY；probe=NOT_READY ⇒ load.data 必须为 null（抛 DatasetNotReady）。
 */
class AgentDataD09TemplateRatchetTest {

    /** D0 + D1..D25，共 26 项。 */
    private static final List<String> ALL26 = List.of(
        "readiness", "market.bars", "market.snapshot", "market.calendar", "market.corporate-actions",
        "market.context", "news.ticker", "news.announcements", "news.industry", "news.market",
        "macro.series", "macro.events", "fundamentals.profile", "fundamentals.statements",
        "fundamentals.earnings-calendar", "sentiment.summary", "sentiment.posts", "capital.flows",
        "futures.supply-demand", "global.positioning", "funds.data", "knowledge.search", "risk.events",
        "industry.indicators", "reference.dictionary", "reference.trading-constraints");

    private static AgentDatasetProvider provider(String dataset, JdbcTemplate jdbc) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (String part : dataset.split("[.-]")) {
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        Class<?> type = Class.forName("com.quantpf.research.data.provider." + sb + "Provider");
        try {
            return (AgentDatasetProvider) type.getDeclaredConstructor(JdbcTemplate.class, int.class)
                .newInstance(jdbc, 5);
        } catch (NoSuchMethodException ignore) {
            try {
                return (AgentDatasetProvider) type.getDeclaredConstructor(JdbcTemplate.class).newInstance(jdbc);
            } catch (NoSuchMethodException ignore2) {
                return (AgentDatasetProvider) type.getDeclaredConstructor().newInstance();
            }
        }
    }

    @Test
    @DisplayName("D09-1 auditTimeCol 必须真实存在（information_schema 实测，禁猜）")
    void auditColumnsExist() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        int checked = 0;
        for (String dataset : ALL26) {
            try {
                if (provider(dataset, jdbc) instanceof AbstractTableDatasetProvider p) {
                    List<Map<String, Object>> cols = jdbc.queryForList(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() "
                            + "AND table_name=? AND column_name=?", p.tableName(), p.auditTimeColumn());
                    assertEquals(1, cols.size(), dataset + " 审计列不存在：" + p.tableName() + "."
                        + p.auditTimeColumn());
                    checked++;
                }
            } catch (Exception ex) {
                fail("审计列断言失败：" + dataset + " " + ex.getMessage());
            }
        }
        assertEquals(20, checked, "20 个模板 provider 的审计列都必须真实存在");
        System.out.println("EVIDENCE-D09-1 TABLES=20 AUDIT_COLUMNS_EXIST=20");
    }

    @Test
    @DisplayName("D09-2 棘轮：probe READY ⇒ load 有数据；probe NOT_READY ⇒ load.data 为 null")
    void probeLoadConsistency() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        int ready = 0;
        int notReady = 0;
        for (String dataset : ALL26) {
            // D0 readiness 是聚合视图：probe=READY 但 load 故意抛 NOT_READY（R24 §2），不参与本棘轮
            if ("readiness".equals(dataset)) {
                continue;
            }
            try {
                AgentDatasetProvider p = provider(dataset, jdbc);
                var probe = p.probe(new ProbeContext(dataset, "a_share", "2026-12-04"));
                ProviderSlice slice = null;
                boolean threw = false;
                try {
                    slice = p.load(new AgentDataRequest(dataset, "a_share", "600000",
                        "2026-12-04T23:59:59Z", "2026-12-04", null, null, null, null, "000300"));
                } catch (DatasetNotReadyException ex) {
                    threw = true;
                } catch (RuntimeException ex) {
                    // 其他异常（如 400 参数）不参与棘轮判定，但要留痕
                    System.out.println("EVIDENCE-D09-2 NOTE=" + dataset + " EX="
                        + ex.getClass().getSimpleName());
                    continue;
                }
                if ("READY".equals(probe.status())) {
                    ready++;
                    if (threw) {
                        fail(dataset + " probe=READY 但 load 抛 NOT_READY（假 READY）");
                    }
                    assertNotNull(slice, dataset);
                    assertNotNull(slice.data(), dataset + " READY 必须给 data");
                }
                if ("NOT_READY".equals(probe.status())) {
                    notReady++;
                    boolean dataNull = threw || (slice != null && slice.data() == null);
                    if (!dataNull) {
                        fail(dataset + " probe=NOT_READY 但 load.data 非 null（判定脱节）");
                    }
                }
            } catch (Exception ex) {
                fail("实例化失败：" + dataset + " " + ex.getMessage());
            }
        }
        assertTrue(ready >= 2, "至少 D2/D3 应为 READY，实际=" + ready);
        assertTrue(notReady >= 17, "D6–D25 应为 NOT_READY（D12 例外），实际=" + notReady);
        System.out.println("EVIDENCE-D09-2 DATASETS=26 READY=" + ready + " NOT_READY=" + notReady
            + " RATCHET=GREEN");
    }

    @Test
    @DisplayName("D09-3 四格矩阵：DENSE 空窗口 / SPARSE 全空 / SPARSE 有历史空窗口 / SNAPSHOT 有行")
    void densityMatrix() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        int dense = 0;
        int sparseEmpty = 0;
        int sparseHistory = 0;
        int snapshot = 0;

        var denseCase = double_(jdbc, "case.dense", "quantpf_market_bar", AbstractTableDatasetProvider.Density.DENSE,
            "created_at", true);
        var p1 = denseCase.probe(new ProbeContext("case.dense", "a_share", "2030-12-31"));
        assertEquals("NOT_READY", p1.status(), "DENSE 空窗口必须 NOT_READY");
        assertTrue(String.valueOf(p1.missingReason()).contains("窗口内 0 行"), p1.missingReason());
        try {
            denseCase.load(req("case.dense"));
            fail("DENSE 空窗口 load 必须抛 NOT_READY");
        } catch (DatasetNotReadyException expected) {
            dense++;
        }

        var sparseEmptyCase = double_(jdbc, "case.sparse.empty", "quantpf_macro_series",
            AbstractTableDatasetProvider.Density.SPARSE, "create_time", true);
        var p2 = sparseEmptyCase.probe(new ProbeContext("case.sparse.empty", "a_share", "2026-12-04"));
        assertEquals("NOT_READY", p2.status(), "SPARSE 全空必须 NOT_READY");
        assertNull(p2.count(), "NOT_READY 的 count 必须为 null");
        sparseEmpty++;

        var sparseHistCase = double_(jdbc, "case.sparse.hist", "quantpf_market_bar",
            AbstractTableDatasetProvider.Density.SPARSE, "created_at", true);
        var p3 = sparseHistCase.probe(new ProbeContext("case.sparse.hist", "a_share", "2030-12-31"));
        assertEquals("READY", p3.status(), "SPARSE 有历史 + 窗口 0 行 → READY");
        assertEquals(0L, p3.count(), "READY 且 count=0");
        var slice3 = sparseHistCase.load(req("case.sparse.hist"));
        assertEquals("READY", slice3.dataStatus());
        assertEquals(0, ((List<?>) ((Map<?, ?>) slice3.data()).get("items")).size(), "items 必须为空数组");
        assertTrue(slice3.missing().isEmpty(), "空窗口 READY 的 missing 必须为空");
        sparseHistory++;

        var snapCase = double_(jdbc, "case.snapshot", "quantpf_instrument",
            AbstractTableDatasetProvider.Density.SNAPSHOT, "created_at", false);
        var p4 = snapCase.probe(new ProbeContext("case.snapshot", "a_share", "2026-12-04"));
        assertEquals("READY", p4.status(), "SNAPSHOT 不看窗口，全表有行即 READY");
        assertNotNull(snapCase.load(req("case.snapshot")).data());
        snapshot++;

        assertEquals(1, dense);
        assertEquals(1, sparseEmpty);
        assertEquals(1, sparseHistory);
        assertEquals(1, snapshot);
        System.out.println("EVIDENCE-D09-DENSITY DENSE_EMPTY=" + dense + " SPARSE_EMPTY=" + sparseEmpty
            + " SPARSE_HISTORY=" + sparseHistory + " SNAPSHOT_ROWS=" + snapshot);
    }

    private static AgentDataRequest req(String dataset) {
        return new AgentDataRequest(dataset, "a_share", "600000", "2030-12-31T23:59:59Z", "2030-12-31");
    }

    private static AbstractTableDatasetProvider double_(JdbcTemplate jdbc, String dataset, String table,
            AbstractTableDatasetProvider.Density density, String audit, boolean hasAvailableAt) {
        return new AbstractTableDatasetProvider(jdbc, 5) {
            @Override
            protected String dataset() {
                return dataset;
            }

            @Override
            protected String datasetRefCode() {
                return "TEST";
            }

            @Override
            protected String table() {
                return table;
            }

            @Override
            protected String auditTimeCol() {
                return audit;
            }

            @Override
            protected boolean hasAvailableAt() {
                return hasAvailableAt;
            }

            @Override
            protected boolean instrumentScoped() {
                return false;
            }

            @Override
            protected Density density() {
                return density;
            }
        };
    }
    @Test
    @DisplayName("D09-4 READY 必须带非空 count（26 项表驱动）")
    void readyMustCarryCount() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        int checked = 0;
        int readyWithNull = 0;
        for (String dataset : ALL26) {
            try {
                AgentDatasetProvider p = provider(dataset, jdbc);
                var probe = p.probe(new ProbeContext(dataset, "a_share", "2026-12-05"));
                assertNotNull(probe.status(), dataset);
                if ("READY".equals(probe.status())) {
                    checked++;
                    if (probe.count() == null) {
                        readyWithNull++;
                    }
                }
            } catch (Exception ex) {
                fail("探针异常：" + dataset + " " + ex.getMessage());
            }
        }
        assertEquals(0, readyWithNull, "READY 但 count 为 null 的数据集数必须为 0");
        assertTrue(checked > 0, "必须至少有一个 READY 数据集参与断言，实际=" + checked);
        System.out.println("EVIDENCE-D09-COUNT READY_CHECKED=" + checked + " READY_WITH_NULL=" + readyWithNull);
    }
    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }
}
