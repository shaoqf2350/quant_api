package com.quantpf.research.ta.ops;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 本地三态合并（只读）：{@code validationStatus/humanReviewStatus/businessStatus}
 * 一律从本地 {@code artifact}/{@code task} 读取，<b>绝不由 TA 响应写入</b>（详设 §5.4）。
 */
@Service
public class LocalStateMergeService {

    private final JdbcTemplate jdbc;

    public LocalStateMergeService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 合并结果。
     *
     * @param validationStatus  产物校验态
     * @param humanReviewStatus 人工审核态
     * @param businessStatus    任务业务态
     */
    public record LocalState(String validationStatus, String humanReviewStatus, String businessStatus) {
    }

    /**
     * 读本地三态。
     *
     * @param batchId 批次
     * @param tasCode 标的
     * @return 合并结果
     */
    public LocalState merge(long batchId, String tasCode) {
        String validation = aggregate("""
            SELECT validation_state FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'
            """, batchId, tasCode, "REJECTED", "NEEDS_REVIEW", "PASSED");
        String humanReview = aggregate("""
            SELECT human_review_state FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'
            """, batchId, tasCode, "REJECTED", null, "APPROVED");
        List<String> task = jdbc.query("""
            SELECT t.status FROM quantpf_research_seminar_task t
            JOIN quantpf_research_seminar_ta_batch b ON b.task_id=t.pk_id
            WHERE b.pk_id=?
            """, (r, n) -> r.getString(1), batchId);
        return new LocalState(validation, humanReview, task.isEmpty() ? "UNKNOWN" : task.getFirst());
    }

    private String aggregate(String sql, long batchId, String tasCode, String rejected, String needsReview,
                             String approved) {
        List<String> values = jdbc.query(sql, (r, n) -> r.getString(1), batchId, tasCode);
        if (values.contains(rejected)) {
            return rejected;
        }
        if (needsReview != null && values.contains(needsReview)) {
            return needsReview;
        }
        if (approved != null && values.contains(approved)) {
            return approved;
        }
        if (needsReview == null && values.contains("APPROVED")) {
            return "APPROVED";
        }
        return "PENDING";
    }
}