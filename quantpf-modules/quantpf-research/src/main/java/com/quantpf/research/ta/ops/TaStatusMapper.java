package com.quantpf.research.ta.ops;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 TA-2 响应写回 TA 字段（详设 §5.4 状态映射 + IMPL-2.10）。
 *
 * <p>边界（<b>不得越线</b>）：只写 {@code subject.ta_status/ta_updated_at} 与
 * {@code ta_batch.status/raw_status/accepted_at}；<b>不写</b>
 * {@code artifact.state}、{@code artifact.validation_state}、{@code task.status}、
 * {@code last_reconciled_at}、{@code subject.last_event_sequence}。
 * {@code externalStatus=UNKNOWN} 只写 subject，不参与批次汇总。</p>
 */
@Service
public class TaStatusMapper {

    private static final Logger LOG = LoggerFactory.getLogger(TaStatusMapper.class);

    private static final Set<String> SUBJECT_STATES =
        Set.of("QUEUED", "RUNNING", "DONE", "FAILED", "TIMED_OUT", "UNKNOWN");
    private static final Set<String> BATCH_TERMINAL =
        Set.of("DONE", "PARTIAL_FAILED", "FAILED", "TIMED_OUT", "CANCELLED");

    private final JdbcTemplate jdbc;
    private final TaOpsProperties properties;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .build();

    public TaStatusMapper(JdbcTemplate jdbc, TaOpsProperties properties, Snowflake ids) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.ids = ids;
    }

    /**
     * 应用 TA 字段。
     *
     * @param batchId  批次
     * @param tasCode  标的
     * @param response TA-2 响应
     */
    public void applyTaFields(long batchId, String tasCode, TaQueryResponse response) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT pk_id,task_id,status,content_hash FROM quantpf_research_seminar_ta_batch WHERE pk_id=?
            """, batchId);
        if (rows.isEmpty()) {
            LOG.warn("TA-2 映射跳过：批次不存在 batchId={}", batchId);
            return;
        }
        Map<String, Object> batch = rows.getFirst();
        String localHash = batch.get("content_hash") == null ? null : String.valueOf(batch.get("content_hash"));
        String remoteHash = response.contentHash();
        writeRawStatus(batchId, response);
        if (remoteHash != null && localHash != null && !remoteHash.equals(localHash)) {
            LOG.warn("TA-2 contentHash 漂移：batchId={}，local={}，remote={}，不覆盖、不推进",
                batchId, head(localHash), head(remoteHash));
            anomaly(batchId, tasCode, "STATUS_MISMATCH",
                Map.of("kind", "CONTENT_HASH", "local", localHash, "remote", remoteHash));
            return;
        }
        String external = response.externalStatus();
        if (external != null && SUBJECT_STATES.contains(external)) {
            String before = beforeStatus((Long) batch.get("task_id"), tasCode);
            jdbc.update("""
                UPDATE quantpf_research_seminar_subject
                SET tas_code=COALESCE(tas_code,?),ta_provider=COALESCE(ta_provider,?),
                    ta_environment=COALESCE(ta_environment,?),ta_status=?,ta_updated_at=UTC_TIMESTAMP(3),
                    update_time=UTC_TIMESTAMP(3)
                WHERE task_id=? AND tas_code=?
                """, tasCode, properties.getProvider(), properties.getEnvironment(), external,
                batch.get("task_id"), tasCode);
            LOG.info("TA-2 subject 映射：batchId={}，tasCode={}，{} -> {}", batchId, tasCode, before, external);
            if (!"UNKNOWN".equals(external)) {
                rollupBatch(batchId, (Long) batch.get("task_id"), String.valueOf(batch.get("status")));
            }
        }
        if ("AVAILABLE".equals(response.artifactStatus()) && !localAvailable(batchId, tasCode)) {
            LOG.warn("TA-2 报 AVAILABLE 但本地无可用产物：batchId={}，tasCode={}（只记异常，不改 artifact）",
                batchId, tasCode);
            anomaly(batchId, tasCode, "ARTIFACT_MISSING", Map.of("kind", "ARTIFACT", "credential", "TA"));
        }
    }

    private void rollupBatch(long batchId, long taskId, String currentStatus) {
        List<Map<String, Object>> counts = jdbc.queryForList("""
            SELECT ta_status,COUNT(*) AS n FROM quantpf_research_seminar_subject
            WHERE task_id=? GROUP BY ta_status
            """, taskId);
        long queued = 0;
        long running = 0;
        long done = 0;
        long failed = 0;
        long timedOut = 0;
        long other = 0;
        for (Map<String, Object> row : counts) {
            String status = row.get("ta_status") == null ? "NULL" : String.valueOf(row.get("ta_status"));
            long n = ((Number) row.get("n")).longValue();
            switch (status) {
                case "QUEUED" -> queued += n;
                case "RUNNING" -> running += n;
                case "DONE" -> done += n;
                case "FAILED" -> failed += n;
                case "TIMED_OUT" -> timedOut += n;
                default -> other += n;
            }
        }
        String target = null;
        if (other == 0) {
            if (running > 0) {
                target = "RUNNING";
            } else if (queued > 0) {
                target = "ACCEPTED";
            } else if (done > 0 && (failed + timedOut) > 0) {
                target = "PARTIAL_FAILED";
            } else if (done > 0) {
                target = "DONE";
            } else if (timedOut > 0 && failed == 0) {
                target = "TIMED_OUT";
            } else if (failed > 0) {
                target = "FAILED";
            }
        }
        if (target == null) {
            return;
        }
        if (BATCH_TERMINAL.contains(currentStatus) && !BATCH_TERMINAL.contains(target)) {
            LOG.info("TA-2 终态护栏：batchId={}，保持 {}，忽略 {}", batchId, currentStatus, target);
            return;
        }
        jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch
            SET status=?,accepted_at=COALESCE(accepted_at,IF(?='ACCEPTED',UTC_TIMESTAMP(3),NULL)),
                update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, target, target, batchId);
        LOG.info("TA-2 batch 映射：batchId={}，{} -> {}", batchId, currentStatus, target);
    }

    private void writeRawStatus(long batchId, TaQueryResponse response) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("externalStatus", response.externalStatus());
        summary.put("artifactStatus", response.artifactStatus());
        summary.put("attempts", response.attempts());
        summary.put("updatedAt", response.updatedAt());
        summary.put("contentHash", head(response.contentHash()));
        try {
            jdbc.update("UPDATE quantpf_research_seminar_ta_batch SET raw_status=?,update_time=UTC_TIMESTAMP(3) "
                + "WHERE pk_id=?", json.writeValueAsString(summary), batchId);
        } catch (RuntimeException ex) {
            LOG.warn("TA-2 raw_status 写入失败：batchId={}，error={}", batchId, ex.getClass().getSimpleName());
        }
    }

    private String beforeStatus(Long taskId, String tasCode) {
        List<String> rows = jdbc.query(
            "SELECT ta_status FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?",
            (r, n) -> r.getString(1), taskId, tasCode);
        return rows.isEmpty() ? "(none)" : String.valueOf(rows.getFirst());
    }

    private boolean localAvailable(long batchId, String tasCode) {
        Long n = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' AND state='AVAILABLE'
            """, Long.class, batchId, tasCode);
        return n != null && n > 0;
    }

    private void anomaly(long batchId, String tasCode, String type, Map<String, String> detail) {
        try {
            jdbc.update("""
                INSERT INTO quantpf_research_ta_anomaly(pk_id,ta_batch_id,tas_code,anomaly_type,detail,status,
                    detected_at,create_time)
                VALUES (?,?,?,?,?,'OPEN',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, ids.nextId(), batchId, tasCode, type, json.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("TA-2 异常写入失败：batchId={}，type={}，error={}", batchId, type,
                ex.getClass().getSimpleName());
        }
    }

    private static String head(String value) {
        return value == null || value.length() <= 16 ? value : value.substring(0, 16);
    }
}