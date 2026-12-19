package com.quantpf.research.ta.ops;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * TA-4 修复服务：门禁 → client → 结果落地 → 审计。
 *
 * <p>本地只允许三处写：{@code subject.ta_status}、{@code ta_batch.status/error_code/accepted_at}、
 * {@code ta_anomaly.status='REPAIRING'}（仅由异常列表发起且行存在时）。
 * <b>不删改 artifact</b>、<b>不重置 last_event_sequence</b>、<b>不建 execution 行</b>。</p>
 *
 * <p>边界说明（详设《TA回写状态自愈与回填口径》§5.1）：任务状态推进由
 * {@code TaSeminarIngestion.promoteTaskState} 在 PS-2 事件 APPLIED 事务内受控执行
 * （补直回调快照 → PREPARING→DISCUSSING → 全覆盖收口 DISCUSSING→PENDING），修复服务不承担状态推进。</p>
 */
@Service
public class TaRepairService {

    private static final Logger LOG = LoggerFactory.getLogger(TaRepairService.class);

    private final JdbcTemplate jdbc;
    private final TaRepairClient client;
    private final TaOpsProperties properties;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaRepairService(JdbcTemplate jdbc, TaRepairClient client, TaOpsProperties properties) {
        this.jdbc = jdbc;
        this.client = client;
        this.properties = properties;
    }

    /**
     * 修复结果。
     *
     * @param action   动作
     * @param status   TA 返回状态
     * @param message  说明
     * @param taStatus 落地后的 subject.ta_status
     */
    public record Outcome(String action, String status, String message, String taStatus) {
    }

    /** 拒绝异常（门禁失败，零写入）。 */
    public static class RepairRejected extends RuntimeException {
        private final String reason;

        public RepairRejected(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /**
     * 执行修复。
     *
     * @param batchId    批次
     * @param tasCode    标的
     * @param symbol     标的代码
     * @param action     动作
     * @param anomalyId  来源异常（可空）
     * @return 结果
     */
    public Outcome repair(long batchId, String tasCode, String symbol, String action, Long anomalyId) {
        if (!TaRepairPolicy.validAction(action)) {
            throw new RepairRejected("INVALID_PARAM");
        }
        if (!properties.usable()) {
            throw TaOpsException.unavailable("TA 出站未配置");
        }
        List<Map<String, Object>> batches = jdbc.queryForList("""
            SELECT pk_id,task_id,pcode,status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?
            """, batchId);
        if (batches.isEmpty()) {
            throw TaOpsException.pcodeNotFound();
        }
        Map<String, Object> batch = batches.getFirst();
        Long taskId = ((Number) batch.get("task_id")).longValue();
        String pcode = String.valueOf(batch.get("pcode"));

        List<Map<String, Object>> subjects = jdbc.queryForList("""
            SELECT ta_status,symbol FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?
            """, taskId, tasCode);
        if (subjects.isEmpty()) {
            throw TaOpsException.symbolNotInTask();
        }
        Map<String, Object> subject = subjects.getFirst();
        String taStatus = (String) subject.get("ta_status");
        String localSymbol = (String) subject.get("symbol");
        if (symbol == null || !symbol.equals(localSymbol)) {
            throw TaOpsException.symbolNotInTask();
        }
        String taskStatus = jdbc.queryForObject(
            "SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, taskId);
        String artifactState = artifactState(batchId, tasCode);

        TaRepairPolicy.Decision decision = switch (action) {
            case "recallback" -> TaRepairPolicy.recallback(taStatus);
            case "reupload" -> TaRepairPolicy.reupload(artifactState, taskStatus);
            default -> TaRepairPolicy.reanalyze(taStatus, taskStatus);
        };
        if (!decision.allowed()) {
            LOG.info("TA-4 门禁拒绝：batchId={}，tasCode={}，action={}，reason={}", batchId, tasCode, action,
                decision.reason());
            audit(batchId, "FAILED", action, decision.reason(), taStatus);
            throw new RepairRejected(decision.reason());
        }

        TaRepairResponse response;
        try {
            response = client.repair(new TaRepairCommand(pcode, tasCode, symbol, action));
        } catch (TaOpsException ex) {
            audit(batchId, "FAILED", action, ex.code(), taStatus);
            throw ex;
        }
        // 契约 status 只有 4 值：ok=false / status 缺失 / 未知取值 一律按未受理处理，
        // 绝不能因为"不是字符串 REJECTED"就继续写本地（否则 TA 没受理也会把批次打成 SUBMITTED）
        String taStatusResult = response.status();
        boolean accepted = response.ok() && ("ACCEPTED".equals(taStatusResult) || "QUEUED".equals(taStatusResult)
            || "IGNORED".equals(taStatusResult));
        if (!accepted) {
            String reason = "REJECTED".equals(taStatusResult) ? "ACTION_NOT_ALLOWED" : "TA_NOT_ACCEPTED";
            audit(batchId, "FAILED", action, reason, taStatus);
            LOG.warn("TA-4 未受理：batchId={}，action={}，ok={}，status={}", batchId, action, response.ok(),
                taStatusResult);
            return new Outcome(action, taStatusResult == null ? "REJECTED" : taStatusResult, response.message(),
                taStatus);
        }
        String applied = taStatus;
        switch (action) {
            case "reanalyze" -> applied = applyReanalyze(batchId, taskId, taskStatus, tasCode);
            case "reupload" -> { /* 不新建 artifact，不回退 task 终态 */ }
            default -> { /* recallback：不改 ta_status，只审计 */ }
        }
        markRepairing(anomalyId);
        audit(batchId, "OK", action, "status=" + response.status(), applied);
        LOG.info("TA-4 完成：batchId={}，tasCode={}，action={}，status={}，taStatus={}", batchId, tasCode, action,
            response.status(), applied);
        return new Outcome(action, response.status(), response.message(), applied);
    }

    private String artifactState(long batchId, String tasCode) {
        List<String> states = jdbc.query("""
            SELECT state FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' ORDER BY pk_id DESC LIMIT 1
            """, (r, n) -> r.getString(1), batchId, tasCode);
        return states.isEmpty() ? null : states.getFirst();
    }

    private String applyReanalyze(long batchId, long taskId, String taskStatus, String tasCode) {
        Long subjectId = jdbc.queryForObject("""
            SELECT pk_id FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?
            """, Long.class, taskId, tasCode);
        jdbc.update("""
            UPDATE quantpf_research_seminar_subject SET ta_status='QUEUED',ta_updated_at=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, subjectId);
        jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch
            SET status='SUBMITTED',error_code=NULL,accepted_at=NULL,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, batchId);
        if ("FINISHED".equals(taskStatus)) {
            // ck_rst_terminal：DISCUSSING 要求 outcome/finished_at/archived_at 全为 NULL，
            // 只改 status 会直接撞约束（FINISHED→DISCUSSING 必须同时清终态字段）
            jdbc.update("""
                UPDATE quantpf_research_seminar_task
                SET status='DISCUSSING',outcome=NULL,finished_at=NULL,archived_at=NULL,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=?
                """, taskId);
        }
        return "QUEUED";
    }

    private void markRepairing(Long anomalyId) {
        if (anomalyId == null) {
            return;
        }
        jdbc.update("""
            UPDATE quantpf_research_ta_anomaly SET status='REPAIRING'
            WHERE pk_id=? AND status IN ('OPEN','REPAIRING')
            """, anomalyId);
    }

    private void audit(long batchId, String result, String action, String reason, String taStatus) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("action", action);
        detail.put("reason", reason);
        detail.put("taStatus", taStatus);
        try {
            jdbc.update("""
                INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,
                    occurred_at)
                VALUES (?, '0','seminar.ta.repair','SEMINAR_TA_BATCH',?,?,?,UTC_TIMESTAMP(6))
                """, UUID.randomUUID().toString(), Long.toString(batchId), result,
                json.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("TA-4 审计写入失败（best-effort）：{}", ex.getClass().getSimpleName());
        }
    }
}