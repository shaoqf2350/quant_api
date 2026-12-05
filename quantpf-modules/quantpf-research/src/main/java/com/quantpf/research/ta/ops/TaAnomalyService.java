package com.quantpf.research.ta.ops;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/**
 * TA-3 异常表写入（详设 §5.5）：幂等去重靠「先查 OPEN/REPAIRING 再更新」，
 * 不依赖唯一键（唯一键含毫秒级 detected_at，永远不冲突）。
 */
@Service
public class TaAnomalyService {

    private static final Logger LOG = LoggerFactory.getLogger(TaAnomalyService.class);

    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaAnomalyService(JdbcTemplate jdbc, Snowflake ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 记录异常（同 batch/tas/type 的 OPEN/REPAIRING 行只更新 detail）。
     *
     * @param batchId 批次
     * @param tasCode 标的（批次级可空）
     * @param type    异常类型
     * @param detail  详情
     */
    public boolean record(long batchId, String tasCode, String type, Map<String, Object> detail) {
        String payload = json.writeValueAsString(detail);
        List<Long> open = jdbc.query("""
            SELECT pk_id FROM quantpf_research_ta_anomaly
            WHERE ta_batch_id=? AND tas_code<=>? AND anomaly_type=? AND status IN ('OPEN','REPAIRING')
            """, (r, n) -> r.getLong(1), batchId, tasCode, type);
        if (!open.isEmpty()) {
            jdbc.update("UPDATE quantpf_research_ta_anomaly SET detail=? "
                + "WHERE pk_id=?", payload, open.getFirst());
            return false;
        }
        jdbc.update("""
            INSERT INTO quantpf_research_ta_anomaly(pk_id,ta_batch_id,tas_code,anomaly_type,detail,status,
                detected_at,create_time)
            VALUES (?,?,?,?,?,'OPEN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, ids.nextId(), batchId, tasCode, type, payload);
        return true;
    }

    /**
     * 关闭异常。
     *
     * @param anomalyId 异常主键
     * @param status    {@code RESOLVED} / {@code IGNORED}
     */
    public void resolve(long anomalyId, String status) {
        jdbc.update("""
            UPDATE quantpf_research_ta_anomaly SET status=?,resolved_at=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, status, anomalyId);
        LOG.info("TA-3 异常关闭：anomalyId={}，status={}", anomalyId, status);
    }
}