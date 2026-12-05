package com.quantpf.research.ta.ops;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Q1–Q3：TA-2 出参解析（13 字段、未知字段忽略、failureReason 可缺）。
 */
class TaQueryClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String FULL = """
        {"ok":true,"PCode":"2026120402000000001","TASCode":"TDL-1","market":"a_share","symbol":"600000",
         "externalStatus":"DONE","artifactStatus":"AVAILABLE",
         "report":{"externalReportId":"RPT-1","externalArtifactKey":"report-1","artifactVersion":"1",
                   "objectKey":"quant/x.md","sha256":"aabb","sizeBytes":9,"mime":"text/markdown"},
         "failureReason":null,"attempts":2,"updatedAt":"2026-12-04T09:00:00Z",
         "lastReconciledAt":"2026-12-04T09:05:00Z","contentHash":"%s"}
        """.formatted("c".repeat(64));

    @Test
    @DisplayName("Q1 完整响应解析 13 字段")
    void parsesAllFields() {
        TaQueryResponse response = TaQueryResponse.parse(JSON.readTree(FULL));
        assertTrue(response.ok());
        assertEquals("2026120402000000001", response.pcode());
        assertEquals("TDL-1", response.tasCode());
        assertEquals("a_share", response.market());
        assertEquals("600000", response.symbol());
        assertEquals("DONE", response.externalStatus());
        assertEquals("AVAILABLE", response.artifactStatus());
        assertEquals("RPT-1", response.report().externalReportId());
        assertEquals(9L, response.report().sizeBytes());
        assertEquals(2, response.attempts());
        assertEquals("2026-12-04T09:00:00Z", response.updatedAt());
        assertEquals("2026-12-04T09:05:00Z", response.lastReconciledAt());
        assertEquals("c".repeat(64), response.contentHash());
        assertNull(response.failureReason());
    }

    @Test
    @DisplayName("Q2 多出未知字段 → 不抛异常（前向兼容）")
    void ignoresUnknownFields() {
        String withExtra = FULL.replace("\"ok\":true", "\"ok\":true,\"newField\":{\"x\":1},\"tags\":[\"a\"]");
        TaQueryResponse response = TaQueryResponse.parse(JSON.readTree(withExtra));
        assertEquals("DONE", response.externalStatus());
    }

    @Test
    @DisplayName("Q4 TaQueryClient 显式传 15 秒超时")
    void passesFifteenSecondTimeout() {
        var http = org.mockito.Mockito.mock(TaHttpClient.class);
        var jdbc = org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var props = new TaOpsProperties();
        org.mockito.Mockito.when(http.post(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any()))
            .thenReturn(JSON.readTree(FULL));
        var client = new TaQueryClient(props, http, jdbc);
        client.query(new TaQueryCommand("2026120402000000001", "TDL-1", true));
        org.mockito.Mockito.verify(http).post(org.mockito.ArgumentMatchers.eq(TaHttpClient.PATH_QUERY),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(java.time.Duration.ofSeconds(15)));
        System.out.println("EVIDENCE-Q4 TIMEOUT_SECONDS=15");
    }

    @Test
    @DisplayName("Q3 failureReason 缺失（DONE）→ 允许")
    void failureReasonOptional() {
        String without = FULL.replace(",\"failureReason\":null", "");
        TaQueryResponse response = TaQueryResponse.parse(JSON.readTree(without));
        assertNull(response.failureReason());
    }

    @Test
    @DisplayName("R12 TA-2 审计 detail 必须是合法 JSON（detail 列类型为 JSON）")
    void auditWritesValidJson() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var client = new TaQueryClient(new TaOpsProperties(), null, jdbc);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            client.audit(null, "FAILED", Map.of("tasCode", "TDL-R12", "code", "UNAUTHORIZED"));
            Integer valid = jdbc.queryForObject(
                "SELECT JSON_VALID(detail) FROM quantpf_audit_record WHERE action='seminar.ta.query' "
                    + "AND aggregate_id='-' ORDER BY id DESC LIMIT 1", Integer.class);
            assertEquals(1, valid);
            System.out.println("EVIDENCE-R12 JSON_VALID=" + valid + " DETAIL="
                + jdbc.queryForObject("SELECT detail FROM quantpf_audit_record WHERE action='seminar.ta.query' "
                + "AND aggregate_id='-' ORDER BY id DESC LIMIT 1", String.class));
        });
    }
}