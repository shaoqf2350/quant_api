package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * TA-2 轮询调度器（详设 §5.4：每 5 分钟扫非终态 batch，同 batch 串行）。
 *
 * <p>串行：一轮只取 {@code LIMIT 20} 条，逐条查询；不加并发，避免对 TA 形成突发。
 * 开关复用 {@code quantpf.research.seminar.ta.ops.enabled}。TA-2 只写 TA 字段。</p>
 */
@Component
public class SeminarTaReconcileScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaReconcileScheduler.class);

    private final TaOpsProperties properties;
    private final JdbcTemplate jdbc;
    private final TaQueryClient client;
    private final TaStatusMapper mapper;

    public SeminarTaReconcileScheduler(TaOpsProperties properties, JdbcTemplate jdbc, TaQueryClient client,
                                       TaStatusMapper mapper) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.client = client;
        this.mapper = mapper;
    }

    /** 每 5 分钟一次，初始延迟 30 秒。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 30_000)
    void queryNonTerminal() {
        if (!properties.isEnabled()) {
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT b.pk_id AS batch_id,s.tas_code AS tas_code,b.pcode AS pcode
            FROM quantpf_research_seminar_ta_batch b
            JOIN quantpf_research_seminar_subject s ON s.task_id=b.task_id
            WHERE b.status NOT IN ('DONE','PARTIAL_FAILED','FAILED','TIMED_OUT','CANCELLED')
              AND s.tas_code IS NOT NULL
            ORDER BY b.pk_id,s.tas_code LIMIT 20
            """);
        for (Map<String, Object> row : rows) {
            long batchId = ((Number) row.get("batch_id")).longValue();
            String tasCode = String.valueOf(row.get("tas_code"));
            try {
                queryOne(batchId, String.valueOf(row.get("pcode")), tasCode);
            } catch (TaOpsException ex) {
                LOG.warn("TA-2 轮询失败：batchId={}，tasCode={}，code={}", batchId, tasCode, ex.code());
            }
        }
    }

    /**
     * 查询单个 (batch, tasCode) 并映射。
     *
     * @param batchId 批次
     * @param pcode   PCode
     * @param tasCode 标的
     * @return TA 响应
     */
    public TaQueryResponse queryOne(long batchId, String pcode, String tasCode) {
        long start = System.nanoTime();
        TaQueryResponse response = client.query(new TaQueryCommand(pcode, tasCode, false));
        mapper.applyTaFields(batchId, tasCode, response);
        client.audit(Long.toString(batchId), "OK", Map.of("tasCode", tasCode, "externalStatus",
            String.valueOf(response.externalStatus()), "artifactStatus", String.valueOf(response.artifactStatus())));
        LOG.info("TA-2 完成：batchId={}，tasCode={}，durationMs={}", batchId, tasCode,
            (System.nanoTime() - start) / 1_000_000);
        return response;
    }
}