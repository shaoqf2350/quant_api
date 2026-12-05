package com.quantpf.research.data.spi;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** D0 调用审计（JSON detail，best-effort）。 */
@Service
public class AgentDataAuditService {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AgentDataAuditService.class);

    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public AgentDataAuditService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void audit(String action, String result, Map<String, Object> detail) {
        try {
            jdbc.update("""
                INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,
                    occurred_at)
                VALUES (?, '0',?,'AGENT_DATA','-',?,?,UTC_TIMESTAMP(6))
                """, UUID.randomUUID().toString(), action, result, json.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("D0 审计写入失败（best-effort）：{}，action={}", ex.getClass().getSimpleName(), action);
        }
    }

    /** 便捷：读数源授权状态（best-effort，失败不得让 D0 整体 500）。 */
    public String membership(JdbcTemplate jdbc) {
        try {
            List<String> rows = jdbc.query("""
                SELECT i.authorization_status
                FROM quantpf_data_source_interface i
                JOIN quantpf_data_source s ON s.pk_id = i.source_id
                WHERE UPPER(s.source_code) LIKE 'TUSHARE%' AND i.authorization_status IS NOT NULL
                ORDER BY i.pk_id LIMIT 1
                """, (r, n) -> r.getString(1));
            return rows.isEmpty() ? "UNKNOWN" : rows.getFirst();
        } catch (RuntimeException ex) {
            return "UNKNOWN";
        }
    }

    public Map<String, Object> source(String membership) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("provider", "tushare");
        source.put("interface", "readiness");
        source.put("membership", membership);
        source.put("fetchedAt", Instant.now().toString());
        return source;
    }
}