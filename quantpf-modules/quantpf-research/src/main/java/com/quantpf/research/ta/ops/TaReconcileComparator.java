package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TA-3 差异比较（详设 §5.5 / IMPL-2.12）。
 *
 * <p>只产出三类异常：{@code STATUS_MISMATCH}（含批次级 contentHash 漂移）、
 * {@code ARTIFACT_MISSING}、{@code PUSH_MISSING}。<b>永不产 SEQUENCE_GAP</b>
 * （TA-3 的 items[] 没有 eventSequence）。{@code pushStatus} 只判 {@code PUSHED}，不做枚举校验。</p>
 */
@Service
public class TaReconcileComparator {

    private static final Logger LOG = LoggerFactory.getLogger(TaReconcileComparator.class);

    private final JdbcTemplate jdbc;
    private final TaAnomalyService anomalies;

    public TaReconcileComparator(JdbcTemplate jdbc, TaAnomalyService anomalies) {
        this.jdbc = jdbc;
        this.anomalies = anomalies;
    }

    /**
     * 比较一页任务。
     *
     * @param batchId 批次
     * @param tasks   TA 返回任务
     * @return 本次新插入的异常数
     */
    public int compare(long batchId, List<TaReconcileResponse.Task> tasks) {
        int inserted = 0;
        for (TaReconcileResponse.Task task : tasks) {
            inserted += compareBatchHash(batchId, task);
            for (TaReconcileResponse.Item item : task.items()) {
                inserted += compareItem(batchId, item);
            }
        }
        return inserted;
    }

    /** 批次级：contentHash 逐字节不等 → STATUS_MISMATCH(kind=CONTENT_HASH)，不改 content_hash。 */
    private int compareBatchHash(long batchId, TaReconcileResponse.Task task) {
        if (task.contentHash() == null) {
            return 0;
        }

        List<String> local = jdbc.query("SELECT content_hash FROM quantpf_research_seminar_ta_batch WHERE pk_id=?",
            (r, n) -> r.getString(1), batchId);
        String localHash = local.isEmpty() ? null : local.getFirst();
        if (localHash != null && !localHash.equals(task.contentHash())) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("kind", "CONTENT_HASH");
            detail.put("local", localHash);
            detail.put("remote", task.contentHash());
            LOG.warn("TA-3 contentHash 漂移：batchId={}，local={}，remote={}", batchId, head(localHash),
                head(task.contentHash()));
            return anomalies.record(batchId, null, "STATUS_MISMATCH", detail) ? 1 : 0;
        }
        return 0;
    }

    private int compareItem(long batchId, TaReconcileResponse.Item item) {
        if (item.tasCode() == null) {
            return 0;
        }
        int inserted = 0;
        String localStatus = jdbc.query("""
            SELECT ta_status FROM quantpf_research_seminar_subject
            WHERE task_id=(SELECT task_id FROM quantpf_research_seminar_ta_batch WHERE pk_id=?) AND tas_code=?
            """, rs -> rs.next() ? rs.getString(1) : null, batchId, item.tasCode());
        if (item.status() != null && !item.status().equals(localStatus)) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("kind", "STATUS");
            detail.put("local", localStatus == null ? "" : localStatus);
            detail.put("remote", item.status());
            inserted += anomalies.record(batchId, item.tasCode(), "STATUS_MISMATCH", detail) ? 1 : 0;
            LOG.warn("TA-3 状态不一致：batchId={}，tasCode={}，local={}，remote={}", batchId, item.tasCode(),
                localStatus, item.status());
        }
        if ("AVAILABLE".equals(item.artifactStatus()) && !localAvailable(batchId, item.tasCode())) {
            inserted += anomalies.record(batchId, item.tasCode(), "ARTIFACT_MISSING",
                Map.of("kind", "ARTIFACT", "remote", "AVAILABLE")) ? 1 : 0;
        }
        if ("PUSHED".equals(item.pushStatus()) && !localInbox(batchId, item.tasCode())) {
            inserted += anomalies.record(batchId, item.tasCode(), "PUSH_MISSING",
                Map.of("kind", "PUSH", "remote", "PUSHED")) ? 1 : 0;
        }
        return inserted;
    }

    private boolean localAvailable(long batchId, String tasCode) {
        Long n = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' AND state='AVAILABLE'
            """, Long.class, batchId, tasCode);
        return n != null && n > 0;
    }

    private boolean localInbox(long batchId, String tasCode) {
        Long n = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_integration_inbox WHERE ta_batch_id=? AND tas_code=?
            """, Long.class, batchId, tasCode);
        return n != null && n > 0;
    }

    private static String head(String value) {
        return value == null || value.length() <= 16 ? value : value.substring(0, 16);
    }
}