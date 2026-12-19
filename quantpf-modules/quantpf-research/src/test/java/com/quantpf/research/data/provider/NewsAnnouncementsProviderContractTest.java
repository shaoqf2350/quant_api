package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.DatasetInvalidParamException;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;
import com.quantpf.research.data.spi.ResearchContext;
import com.quantpf.research.message.cninfo.CninfoPilotProperties;
import com.quantpf.research.message.cninfo.MessageSourcePolicyService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D7 受控取数契约测试（设计 §4.3）。
 *
 * <p>不发网络、不连库：用可控 JdbcTemplate 子类与策略桩验证五条判定。</p>
 */
class NewsAnnouncementsProviderContractTest {

    private static final String AS_OF = "2026-12-13T07:00:00Z";
    private static final ResearchContext CONTEXT =
        new ResearchContext("PCODE-1", "grant-1", "TEST", AS_OF, "2026-12-13", Instant.parse("2026-12-13T07:30:00Z"));

    /** 只按 SQL 语义返回：映射查询 → 来源 ID；来源公告查询 → 行；其余 → 空。 */
    private static final class FakeJdbc extends JdbcTemplate {
        private final boolean hasSource;
        private final List<Map<String, Object>> sourceRows;
        String loadSql;
        List<Object> loadArgs = List.of();
        String probeSql;
        List<Object> probeArgs = List.of();

        FakeJdbc(boolean hasSource, List<Map<String, Object>> sourceRows) {
            this.hasSource = hasSource;
            this.sourceRows = sourceRows;
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            if (requiredType == Long.class && sql != null && sql.contains("COUNT(*)")
                    && sql.contains("origin_type='SOURCE'")) {
                probeSql = sql;
                probeArgs = Arrays.asList(args);
                return requiredType.cast((long) sourceRows.size());
            }
            return requiredType == Integer.class ? requiredType.cast(1) : null;
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType) {
            if (!hasSource) {
                return List.of();
            }
            return List.of(elementType.cast(9001L));
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
            // 5.1 测试夹具：provider 现在用带 source_code 参数的查询，桩需覆盖 3 参重载。
            if (sql != null && sql.contains("source_code")) {
                return hasSource ? List.of(elementType.cast(9001L)) : List.of();
            }
            return List.of();
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql, Object... args) {
            if (sql != null && sql.contains("origin_type='SOURCE'") && sql.contains("ticker")) {
                loadSql = sql;
                loadArgs = Arrays.asList(args);
                return sourceRows;
            }
            return List.of();
        }
    }

    /** 策略桩：不读库，直接给结论。 */
    private static final class FakePolicy extends MessageSourcePolicyService {
        private final boolean allowed;

        FakePolicy(boolean allowed) {
            super(null);
            this.allowed = allowed;
        }

        @Override
        public Optional<Policy> active(long sourceId) {
            return Optional.of(new Policy(1L, sourceId, "hisAnnouncement", true, true, true, allowed,
                0, null, "v1", "TEST-001", 1L));
        }

        @Override
        public boolean canResearch(Optional<Policy> policy) {
            return allowed;
        }
    }

    private static NewsAnnouncementsProvider provider(boolean egress, boolean hasSource,
                                                      List<Map<String, Object>> rows, boolean allowed) {
        CninfoPilotProperties pilot = new CninfoPilotProperties();
        pilot.setResearchEgressEnabled(egress);
        FakeJdbc jdbc = new FakeJdbc(hasSource, rows);
        NewsAnnouncementsProvider p = new NewsAnnouncementsProvider(jdbc, 5, pilot, new FakePolicy(allowed));
        return p;
    }

    private static AgentDataRequest request(ResearchContext ctx) {
        return new AgentDataRequest("news.announcements", "a_share", "600519", AS_OF, "2026-12-13",
            null, null, null, null, null, ctx);
    }

    private static Map<String, Object> row(String code, String title) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("msg_code", code);
        row.put("title", title);
        row.put("source_url", "https://www.cninfo.com.cn/new/disclosure/detail?stockCode=600519");
        row.put("published_at", LocalDateTime.of(2026, 12, 12, 16, 0));
        row.put("available_at", LocalDateTime.of(2026, 12, 13, 1, 0));
        row.put("version_no", 1);
        row.put("pk_id", 123L);
        return row;
    }

    @Test
    void legacyCallerWithoutCredentialNeverSeesSourceMessages() {
        NewsAnnouncementsProvider p = provider(true, true, List.of(row("2026121300000000001", "公告")), true);
        DatasetNotReadyException ex = assertThrows(DatasetNotReadyException.class,
            () -> p.load(request(null)));
        assertTrue(ex.getMessage().contains("无可研究消息"), ex.getMessage());
    }

    @Test
    void egressSwitchOffReturnsNotReady() {
        NewsAnnouncementsProvider p = provider(false, true, new ArrayList<>(), true);
        DatasetNotReadyException ex = assertThrows(DatasetNotReadyException.class,
            () -> p.load(request(CONTEXT)));
        assertTrue(ex.getMessage().contains("开关关闭"), ex.getMessage());
    }

    @Test
    void mismatchedAsOfIsRejected() {
        NewsAnnouncementsProvider p = provider(true, true, new ArrayList<>(), true);
        AgentDataRequest wrong = new AgentDataRequest("news.announcements", "a_share", "600519",
            "2026-12-12T07:00:00Z", "2026-12-13", null, null, null, null, null, CONTEXT);
        DatasetInvalidParamException ex = assertThrows(DatasetInvalidParamException.class, () -> p.load(wrong));
        assertTrue(ex.getMessage().contains("asOf"), ex.getMessage());
    }

    @Test
    void missingResearchPermissionReturnsNotReady() {
        NewsAnnouncementsProvider p = provider(true, true, List.of(row("X", "公告")), false);
        DatasetNotReadyException ex = assertThrows(DatasetNotReadyException.class,
            () -> p.load(request(CONTEXT)));
        assertTrue(ex.getMessage().contains("许可"), ex.getMessage());
    }

    @Test
    void permittedRequestReturnsSameDocId() {
        NewsAnnouncementsProvider p = provider(true, true, List.of(row("2026121300000000001", "贵州茅台公告")), true);
        ProviderSlice slice = p.load(request(CONTEXT));
        assertEquals("READY", slice.dataStatus());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) slice.data();
        assertEquals(1, data.get("total"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        assertEquals("2026121300000000001", items.get(0).get("docId"));
        assertEquals("贵州茅台公告", items.get(0).get("title"));
        assertEquals("quantpf", items.get(0).get("source"));
    }

    @Test
    void sourceQueriesAreScopedToCninfoSourceId() {
        FakeJdbc jdbc = new FakeJdbc(true, List.of(row("2026121300000000001", "公告")));
        CninfoPilotProperties pilot = new CninfoPilotProperties();
        pilot.setResearchEgressEnabled(true);
        NewsAnnouncementsProvider p = new NewsAnnouncementsProvider(jdbc, 5, pilot, new FakePolicy(true));

        p.load(request(CONTEXT));
        assertTrue(jdbc.loadSql.contains("m.source_id = ?"), "D7 公告查询必须限定来源为 CNINFO");
        assertEquals(9001L, jdbc.loadArgs.get(0));

        ReadinessProbe probe = p.probe(new ProbeContext("news.announcements", "a_share", "2026-12-13", CONTEXT));
        assertEquals("READY", probe.status());
        assertTrue(jdbc.probeSql.contains("m.source_id = ?"), "D7 探针计数必须限定来源为 CNINFO");
        assertEquals(9001L, jdbc.probeArgs.get(0));
    }
}
