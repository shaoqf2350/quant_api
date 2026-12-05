package com.quantpf.research.ta.ops;

import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.integration.security.IntegrationKeyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * TA-2 查询客户端（详设 §5.4）。只读远端，不写本地。
 */
@Service
public class TaQueryClient {

    private static final Logger LOG = LoggerFactory.getLogger(TaQueryClient.class);

    private final TaOpsProperties properties;
    private final TaHttpClient http;
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaQueryClient(TaOpsProperties properties, TaHttpClient http, JdbcTemplate jdbc) {
        this.properties = properties;
        this.http = http;
        this.jdbc = jdbc;
    }

    /**
     * 查询单个标的的 TA 侧状态。
     *
     * @param command 入参
     * @return 出参
     */
    public TaQueryResponse query(TaQueryCommand command) {
        String requestId = UUID.randomUUID().toString();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("PCode", command.pcode());
        body.put("TASCode", command.tasCode());
        body.put("includeReport", command.includeReport());
        byte[] bytes;
        try {
            bytes = json.writeValueAsBytes(body);
        } catch (RuntimeException ex) {
            throw TaOpsException.invalidParam();
        }
        long start = System.nanoTime();
        try {
            JsonNode root = http.post(TaHttpClient.PATH_QUERY, bytes, requestId, java.time.Duration.ofSeconds(15));
            TaQueryResponse response = TaQueryResponse.parse(root);
            LOG.info("TA-2 响应：requestId={}，PCode={}，TASCode={}，externalStatus={}，artifactStatus={}，"
                    + "attempts={}，durationMs={}", requestId, command.pcode(), command.tasCode(),
                response.externalStatus(), response.artifactStatus(), response.attempts(),
                (System.nanoTime() - start) / 1_000_000);
            return response;
        } catch (TaOpsException ex) {
            LOG.warn("TA-2 失败：requestId={}，PCode={}，TASCode={}，code={}，durationMs={}", requestId,
                command.pcode(), command.tasCode(), ex.code(), (System.nanoTime() - start) / 1_000_000);
            audit(null, "FAILED", Map.of("tasCode", String.valueOf(command.tasCode()), "code",
                String.valueOf(ex.code())));
            throw ex;
        }
    }

    /**
     * 审计（OK/FAILED 双路径，best-effort）。
     *
     * @param batchId 批次（失败可用 null）
     * @param result  {@code OK} / {@code FAILED}
     * @param detail  白名单摘要（不含签名/密钥）；序列化为 JSON 对象，detail 列是 JSON 类型
     */
    void audit(String batchId, String result, Map<String, Object> detail) {
        try {
            jdbc.update("""
                INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,
                    occurred_at)
                VALUES (?, '0','seminar.ta.query','SEMINAR_TA_BATCH',?,?,?,UTC_TIMESTAMP(6))
                """, UUID.randomUUID().toString(), batchId == null ? "-" : batchId, result,
                json.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("TA-2 审计写入失败（best-effort）：{}", ex.getClass().getSimpleName());
        }
    }
}