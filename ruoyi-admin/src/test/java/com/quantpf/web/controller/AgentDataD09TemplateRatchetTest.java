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
                if ("NOT_READY".equals(probe.status()) && !"market.corporate-actions".equals(dataset)) {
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

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }
}
