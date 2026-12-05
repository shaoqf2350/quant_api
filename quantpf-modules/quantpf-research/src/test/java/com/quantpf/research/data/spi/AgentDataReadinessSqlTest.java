package com.quantpf.research.data.spi;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.data.provider.MarketBarsProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T00-18：D0 三条连库路径（缓存读表 / membership / 审计 JSON）。
 *
 * <p>这三条在 mock jdbc 下永远为绿——{@code row_count} 列名错、{@code source_code} 不在 interface 表，
 * 都只有真实库才暴露。用隔离库正向断言锁死。</p>
 */
class AgentDataReadinessSqlTest {

    @Test
    @DisplayName("T00-18 连库：缓存命中(record_count) + membership 不抛 + 审计 JSON_VALID=1")
    void cacheMembershipAudit() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var ids = new Snowflake(31, 5);
        var registry = new DatasetProviderRegistry(List.of(new MarketBarsProvider()));
        var service = new DatasetReadinessService(registry, jdbc);
        var audit = new AgentDataAuditService(jdbc);

        // 不能包事务：probeOne 在独立虚拟线程取另一条连接，未提交的 seed 对它不可见
        long pk = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_dataset_readiness(pk_id,market_code,scope_type,scope_id,dataset_code,
                as_of,status,coverage_from,coverage_to,record_count,missing_reason,source_id,version)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, pk, "a_share", "MARKET", 0L, "market.bars", LocalDateTime.now(ZoneOffset.UTC).minusMinutes(5),
            "PARTIAL", Date.valueOf("2026-11-01"), Date.valueOf("2026-11-30"), 1234L,
            "缓存行：近 30 日", null, "t1");
        try {
            assertCacheHit(service, audit, jdbc);
        } finally {
            jdbc.update("DELETE FROM quantpf_research_dataset_readiness WHERE pk_id=?", pk);
        }
    }

    private void assertCacheHit(DatasetReadinessService service, AgentDataAuditService audit, JdbcTemplate jdbc) {
        String asOf = Instant.now().toString();
        List<DatasetReadinessService.Item> items = service.checkAll(List.of("market.bars"), "a_share", asOf,
            "2026-12-05");
        assertEquals(1, items.size());
        DatasetReadinessService.Item item = items.getFirst();
        assertEquals("PARTIAL", item.status());
        assertEquals(1234L, item.count());
        assertTrue(item.missingReason().startsWith("缓存行"), item.missingReason());

        String membership = audit.membership(jdbc);
        assertNotNull(membership);

        audit.audit("agent.data.readiness", "OK", Map.of("items", 1, "dataStatus", "PARTIAL"));
        Integer valid = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_audit_record
            WHERE action='agent.data.readiness' AND JSON_VALID(detail)=1
            """, Integer.class);
        assertTrue(valid >= 1, "审计未落库或 detail 非 JSON");

        System.out.println("EVIDENCE-T00-18 CACHED_STATUS=" + item.status() + " CACHED_COUNT=" + item.count()
            + " CACHED_REASON=" + item.missingReason() + " MEMBERSHIP=" + membership
            + " AUDIT_JSON_VALID_ROWS=" + valid);
    }
}
