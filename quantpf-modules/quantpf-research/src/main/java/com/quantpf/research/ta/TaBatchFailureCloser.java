package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;

/**
 * outbox 进入 DEAD/QUARANTINED 时的批次收口（详设 §6.6 主动发现 1）。
 *
 * <p>三步且<b>必须在同一事务内</b>：</p>
 * <ol>
 *   <li>{@code ta_batch} → {@code FAILED} 并写 {@code error_code}；</li>
 *   <li>该批次下仍为 {@code QUEUED} 的 subject 收口为 {@code FAILED}；</li>
 *   <li>写 {@code quantpf_research_ta_anomaly} 异常行。</li>
 * </ol>
 *
 * <p><b>边界</b>：不改 task 终态、不做 TA-2 对账、不重发、不动 execution。</p>
 *
 * <p><b>异常类型取值</b>：{@code V1_49_0} 把 {@code ck_taa_type} 扩为六个值，本类只写
 * {@code OUTBOX_DEAD}/{@code OUTBOX_QUARANTINED}；其余四个值仍归 TA-3，不得混用。</p>
 */
@Component
public class TaBatchFailureCloser {

    private static final Logger LOG = LoggerFactory.getLogger(TaBatchFailureCloser.class);

    /**
     * 本项目写入的两种异常类型（详设 §6.6 第 8 条）。
     *
     * <p>{@code V1_49_0} 已把 {@code ck_taa_type} 扩到六个值；<b>OUTBOX_* 只允许本类写</b>，
     * TA-3 的 {@code STATUS_MISMATCH/ARTIFACT_MISSING/SEQUENCE_GAP} 不得混用。</p>
     */
    static final String ANOMALY_OUTBOX_DEAD = "OUTBOX_DEAD";
    static final String ANOMALY_OUTBOX_QUARANTINED = "OUTBOX_QUARANTINED";

    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaBatchFailureCloser(JdbcTemplate jdbc, Snowflake ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 收口一个已判定失败的批次。
     *
     * @param batchId    批次主键
     * @param taskId     研讨任务
     * @param snapshotId 冻结快照
     * @param reason     {@code OUTBOX_DEAD} 或 {@code OUTBOX_QUARANTINED}
     * @param errorCode  稳定错误分类码
     * @param actor      操作人
     * @return 是否发生状态变更
     */
    public boolean close(long batchId, long taskId, long snapshotId, String reason, String errorCode, long actor) {
        String anomalyType = anomalyType(reason);
        boolean closed = jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch SET status='FAILED',error_code=?,update_by=?,
                update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status IN ('PENDING','SUBMITTED')
            """, errorCode, actor, batchId) == 1;
        int subjects = jdbc.update("""
            UPDATE quantpf_research_seminar_subject SET ta_status='FAILED',ta_updated_at=UTC_TIMESTAMP(3),
                update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE task_id=? AND freeze_snapshot_id=? AND ta_status='QUEUED' AND tas_code IS NOT NULL
            """, actor, taskId, snapshotId);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        detail.put("errorCode", errorCode);
        detail.put("batchId", Long.toString(batchId));
        detail.put("subjectClosed", subjects);
        jdbc.update("""
            INSERT INTO quantpf_research_ta_anomaly(pk_id,ta_batch_id,tas_code,anomaly_type,detail,status,detected_at)
            VALUES (?,?,NULL,?,?,'OPEN',UTC_TIMESTAMP(3))
            """, ids.nextId(), batchId, anomalyType, json.writeValueAsString(detail));
        LOG.warn("TA-1 批次收口：batchId={} reason={} errorCode={} closed={} subjectClosed={}",
            batchId, reason, errorCode, closed, subjects);
        return closed;
    }

    /** 只接受两种 outbox 死信类型，防止误把 TA-3 的类型写进来。 */
    private static String anomalyType(String reason) {
        return switch (reason) {
            case ANOMALY_OUTBOX_DEAD -> ANOMALY_OUTBOX_DEAD;
            case ANOMALY_OUTBOX_QUARANTINED -> ANOMALY_OUTBOX_QUARANTINED;
            default -> throw new IllegalArgumentException("未登记的 outbox 失败类型");
        };
    }
}