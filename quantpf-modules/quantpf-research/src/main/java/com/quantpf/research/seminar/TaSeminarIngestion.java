package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.report.ReportObjectKey;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PS-2 单条事件的业务推进（4C-2；详设 §5.9 IMPL-2.8）。
 *
 * <p><b>TA 链路没有 execution 行</b>：标的状态落 {@code seminar_subject.ta_status}（6 值，
 * {@code PARTIAL_FAILED} 只属于 {@code ta_batch.status}），批次状态落 {@code ta_batch.status}。
 * 严禁建 execution 占位行。</p>
 *
 * <p>任何关联失败都抛 {@link Failure}，由 worker 在<b>事务外</b>把 inbox 置 QUARANTINED；
 * 抛异常同时让本条事件的 subject/artifact/batch 变更整体回滚。</p>
 */
@Service
public class TaSeminarIngestion {

    private static final Logger LOG = LoggerFactory.getLogger(TaSeminarIngestion.class);

    private final JdbcTemplate jdbc;
    private final TaWorkflowProperties properties;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public TaSeminarIngestion(JdbcTemplate jdbc, TaWorkflowProperties properties, Snowflake ids) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.ids = ids;
    }

    /**
     * 摄取结果（供 worker 决定收口方式）。
     *
     * @param outcome         APPLIED / IGNORED_STALE / SKIPPED
     * @param artifactId      新建或命中的产物（可为空）
     * @param lastSequence    新的 last_event_sequence
     * @param batchStatusWrite 本次是否写了批次终态
     */
    public record Outcome(String outcome, Long artifactId, Long lastSequence, boolean batchStatusWrite) {
    }

    /** 关联失败（隔离用，非重试）。 */
    public static final class Failure extends RuntimeException {
        private final String code;

        Failure(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /**
     * 处理一条已领取的事件。
     *
     * @param inboxId inbox 主键
     * @param owner   租约持有者
     * @param version 领取时递增后的 lease_version
     * @return 处理结果
     */
    @Transactional
    public Outcome ingest(long inboxId, String owner, long version) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT status,lease_owner,lease_version,body,ta_batch_id,tas_code,received_at
            FROM quantpf_research_integration_inbox WHERE pk_id=? FOR UPDATE
            """, inboxId);
        if (rows.isEmpty()) {
            return new Outcome("SKIPPED", null, null, false);
        }
        Map<String, Object> row = rows.getFirst();
        String status = String.valueOf(row.get("status"));
        if ("SENT".equals(status) || "QUARANTINED".equals(status) || "DEAD".equals(status)) {
            LOG.info("PS-2 摄取跳过：inboxId={}，status={}", inboxId, status);
            return new Outcome("SKIPPED", null, null, false);
        }
        if (!owner.equals(row.get("lease_owner")) || ((Number) row.get("lease_version")).longValue() != version) {
            LOG.warn("PS-2 租约已失效，放弃处理：inboxId={}，owner={}，version={}", inboxId, owner, version);
            return new Outcome("SKIPPED", null, null, false);
        }
        TaSeminarEvent event;
        try {
            event = TaSeminarEvent.parse(String.valueOf(row.get("body")).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                json);
        } catch (TaSeminarEvent.Invalid ex) {
            throw new Failure("INVALID_RESULT_BODY", ex.getMessage());
        }
        long batchId = ((Number) row.get("ta_batch_id")).longValue();
        String tasCode = String.valueOf(row.get("tas_code"));
        Batch batch = batch(batchId);
        Subject subject = subject(batch.taskId(), tasCode);
        if (subject == null) {
            throw new Failure("UNKNOWN_SUBJECT", "标的不在任务内");
        }
        boolean terminal = List.of("DONE", "PARTIAL_FAILED", "FAILED", "CANCELLED", "TIMED_OUT")
            .contains(batch.status());
        long lastSequence = subject.lastEventSequence() == null ? 0L : subject.lastEventSequence();
        // 闸门 1（批次内作用域）：与 TA 的 (PCode,TASCode) 作用域对齐。
        // 注意不能只用 subject.last_event_sequence —— 它挂在 (task_id,tas_code) 上、跨批次不重置，
        // 会把"新批次（新 PCode）复用同一 TASCode、seq 从 1 起"的合法首事件误判为过期。
        long batchLast = maxAppliedSequence(batchId, tasCode);
        if (event.eventSequence() <= batchLast) {
            LOG.info("PS-2 批次内序号过期：batchId={}，tasCode={}，seq={} <= batchLast={}", batchId, tasCode,
                event.eventSequence(), batchLast);
            finalizeApplied(inboxId, "IGNORED_STALE", null);
            return new Outcome("IGNORED_STALE", null, lastSequence, false);
        }
        // 闸门 2（终态严格水位）：批次已终态时，用跨 attempt 的 subject 水位再兜一层。
        if (terminal && event.eventSequence() <= lastSequence) {
            LOG.info("PS-2 迟到事件（终态水位）：batchId={}，tasCode={}，seq={} <= last={}", batchId, tasCode,
                event.eventSequence(), lastSequence);
            finalizeApplied(inboxId, "IGNORED_STALE", null);
            return new Outcome("IGNORED_STALE", null, lastSequence, false);
        }

        String taStatus = "DONE".equals(event.status()) ? "DONE" : "FAILED";
        jdbc.update("""
            UPDATE quantpf_research_seminar_subject
            SET tas_code=COALESCE(tas_code,?),ta_provider=COALESCE(ta_provider,?),ta_environment=COALESCE(ta_environment,?),
                ta_status=?,ta_updated_at=UTC_TIMESTAMP(3),
                last_event_sequence=GREATEST(COALESCE(last_event_sequence,0),?),update_time=UTC_TIMESTAMP(3)
            WHERE task_id=? AND tas_code=?
            """, tasCode, subject.provider(), subject.environment(), taStatus, event.eventSequence(),
            batch.taskId(), tasCode);

        Long artifactId = null;
        String failureRemark = null;
        if ("DONE".equals(event.status())) {
            if (Boolean.TRUE.equals(event.reportPending())) {
                artifactId = ensurePlaceholder(batch, tasCode, (LocalDateTime) row.get("received_at"));
            } else {
                requireReport(batchId, tasCode, event.report());
            }
        } else {
            TaSeminarEvent.Failure failure = event.failureReason();
            String category = failure == null ? "UNKNOWN" : failure.category();
            jdbc.update("UPDATE quantpf_research_seminar_ta_batch SET error_code=?,update_time=UTC_TIMESTAMP(3) "
                + "WHERE pk_id=?", category, batchId);
            // FAILED 的可读原因此前只存在于 inbox.body 原始 JSON 里，页面/对账看不到。
            // 落到该事件自己的 inbox 行 remark（该列无其它写入方），不污染业务列、不需要 DDL。
            failureRemark = "TA_FAILURE " + category + " | " + (failure == null ? "" : failure.message());
        }

        boolean wrote = rollupBatch(batchId, batch.taskId());
        // 状态兜底（详设《TA回写状态自愈与回填口径》§5.1）：直回调/回调先行场景自动推进任务状态
        // （补直回调快照 → PREPARING→DISCUSSING → 全覆盖收口 DISCUSSING→PENDING），全部 CAS 幂等、不回退终态。
        promoteTaskState(batchId, batch.taskId());
        long newSequence = event.eventSequence() > lastSequence ? event.eventSequence() : lastSequence;
        finalizeApplied(inboxId, "APPLIED", failureRemark);
        LOG.info("PS-2 摄取完成：inboxId={}，batchId={}，tasCode={}，seq={}，outcome=APPLIED，artifactId={}，"
                + "lastSequence={}，batchStatusWrite={}", inboxId, batchId, tasCode, event.eventSequence(), artifactId,
            newSequence, wrote);
        return new Outcome("APPLIED", artifactId, newSequence, wrote);
    }

    private void finalizeApplied(long inboxId, String processingResult) {
        finalizeApplied(inboxId, processingResult, null);
    }

    /**
     * 收口一条 inbox 事件。
     *
     * @param remark 可选的业务备注（当前仅用于 FAILED 原因）；为 null 时保留原值，绝不覆盖已有备注。
     */
    private void finalizeApplied(long inboxId, String processingResult, String remark) {
        jdbc.update("""
            UPDATE quantpf_research_integration_inbox SET status='SENT',processed_at=UTC_TIMESTAMP(3),
                processing_result=?,remark=COALESCE(?,remark),
                lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, processingResult, truncate(remark, 500), inboxId);
    }

    /** 同一批次 + 标的已处理事件的最大序号（与 TA 的 (PCode,TASCode) 作用域对齐）。 */
    private long maxAppliedSequence(long batchId, String tasCode) {
        Long max = jdbc.queryForObject("""
            SELECT COALESCE(MAX(event_sequence),0) FROM quantpf_research_integration_inbox
            WHERE ta_batch_id=? AND tas_code=? AND status='SENT' AND processing_result='APPLIED'
            """, Long.class, batchId, tasCode);
        return max == null ? 0L : max;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    /** 建 PENDING_UPLOAD 占位行（已有任意 REPORT 行则跳过）。 */
    private Long ensurePlaceholder(Batch batch, String tasCode, LocalDateTime receivedAt) {
        Long existing = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'
            """, Long.class, batch.batchId(), tasCode);
        if (existing != null && existing > 0) {
            LOG.info("PS-2 占位行跳过（已有 REPORT 行）：batchId={}，tasCode={}", batch.batchId(), tasCode);
            return null;
        }
        String environment = ReportObjectKey.environment(properties.getTarget().getEnvironment());
        long pk = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents',?,NULL,'PENDING','PENDING',NULL,NULL,NULL,NULL,NULL,
                'PENDING_UPLOAD','PENDING','PENDING','AI_DRAFT',UTC_TIMESTAMP(3),NULL,?,NULL,NULL,NULL,0,UTC_TIMESTAMP(3),
                UTC_TIMESTAMP(3))
            """, pk, batch.taskId(), batch.batchId(), tasCode, environment, receivedAt);
        return pk;
    }

    /** DONE+report：逐字节比对 objectKey，sha256 必须一致，缺行即隔离。 */
    private void requireReport(long batchId, String tasCode, TaSeminarEvent.Report report) {
        if (report == null) {
            throw new Failure("ARTIFACT_MISMATCH", "DONE 缺 report");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT pk_id,sha256,object_key FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' AND artifact_version=?
            """, batchId, tasCode, report.artifactVersion());
        if (rows.isEmpty()) {
            throw new Failure("ARTIFACT_MISMATCH", "找不到对应版本产物");
        }
        Map<String, Object> artifact = rows.getFirst();
        if (!report.sha256().equals(artifact.get("sha256"))) {
            throw new Failure("HASH_MISMATCH", "sha256 与产物不一致");
        }
        if (!report.objectKey().equals(artifact.get("object_key"))) {
            throw new Failure("ARTIFACT_MISMATCH", "objectKey 与产物不一致");
        }
    }

    /** 批次收口：全 DONE → DONE；全 FAILED → FAILED；混合 → PARTIAL_FAILED；否则不动。 */
    private boolean rollupBatch(long batchId, long taskId) {
        List<Map<String, Object>> counts = jdbc.queryForList("""
            SELECT ta_status,COUNT(*) AS n FROM quantpf_research_seminar_subject
            WHERE task_id=? GROUP BY ta_status
            """, taskId);
        long done = 0;
        long failed = 0;
        long other = 0;
        for (Map<String, Object> row : counts) {
            String status = row.get("ta_status") == null ? "NULL" : String.valueOf(row.get("ta_status"));
            long n = ((Number) row.get("n")).longValue();
            if ("DONE".equals(status)) {
                done += n;
            } else if ("FAILED".equals(status) || "TIMED_OUT".equals(status)) {
                failed += n;
            } else {
                other += n;
            }
        }
        if (other > 0 || done + failed == 0) {
            return false;
        }
        String target = done > 0 && failed > 0 ? "PARTIAL_FAILED" : done > 0 ? "DONE" : "FAILED";
        jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch SET status=?,accepted_at=COALESCE(accepted_at,UTC_TIMESTAMP(3)),
                update_time=UTC_TIMESTAMP(3) WHERE pk_id=?
            """, target, batchId);
        if ("DONE".equals(target)) {
            // 失败事件写入的 error_code 不能在批次恢复为 DONE 后残留（否则出现"成功批次带错误码"）。
            // PARTIAL_FAILED / FAILED 保留错误码，供对账查看。
            jdbc.update("""
                UPDATE quantpf_research_seminar_ta_batch SET error_code=NULL,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND error_code IS NOT NULL
                """, batchId);
            // 任务状态推进统一收口到 promoteTaskState（ingest 的 APPLIED 末尾），此处不再单独调用
        }
        return true;
    }

    /**
     * DISCUSSING→PENDING：按「需回写标的」全覆盖判定（不是「所有 artifact 都 PASSED」）。
     *
     * <p>口径（详设 §4-2/§4-3）：需回写 = {@code tas_code} 非空且未作废；完成 = {@code ta_status='DONE'}
     * 且存在 REPORT+AVAILABLE+PASSED 产物；作废 = {@code ta_status IN ('FAILED','TIMED_OUT')}（与
     * {@code rollupBatch} 失败分类一致）不阻塞收口。改 status 前已核对 {@code ck_rst_pending}：
     * 自愈步骤已保证 {@code preparation_status='READY'}、{@code discussion_started_at} 非空，
     * 且 {@code outcome/finished_at/archived_at} 为空 —— 本更新不触碰这些列。</p>
     */
    private void maybePromoteTask(long batchId, long taskId) {
        Long unsatisfied = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_subject s
            WHERE s.task_id=? AND s.tas_code IS NOT NULL
              AND s.ta_status NOT IN ('FAILED','TIMED_OUT')
              AND NOT (s.ta_status='DONE' AND EXISTS (
                  SELECT 1 FROM quantpf_research_seminar_artifact a
                  WHERE a.ta_batch_id=? AND a.tas_code=s.tas_code AND a.kind='REPORT'
                    AND a.state='AVAILABLE' AND a.validation_state='PASSED'))
            """, Long.class, taskId, batchId);
        if (unsatisfied != null && unsatisfied == 0) {
            jdbc.update("""
                UPDATE quantpf_research_seminar_task SET status='PENDING',update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status='DISCUSSING' AND del_flag=0
                """, taskId);
        }
    }

    /**
     * 状态兜底入口（详设 §5.1）：补直回调快照 → PREPARING→DISCUSSING → 全覆盖收口 DISCUSSING→PENDING。
     * <p>三步全部 CAS 幂等：自愈仅作用于 PREPARING、收口仅作用于 DISCUSSING，已 FINISHED/ARCHIVED 不回退。</p>
     */
    private void promoteTaskState(long batchId, long taskId) {
        ensureDirectSnapshot(taskId);
        jdbc.update("""
            UPDATE quantpf_research_seminar_task SET status='DISCUSSING',preparation_status='READY',
                preparation_started_at=COALESCE(preparation_started_at,UTC_TIMESTAMP(3)),
                preparation_finished_at=COALESCE(preparation_finished_at,UTC_TIMESTAMP(3)),
                discussion_started_at=COALESCE(discussion_started_at,UTC_TIMESTAMP(3)),
                row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PREPARING' AND del_flag=0 AND current_snapshot_id IS NOT NULL
            """, taskId);
        maybePromoteTask(batchId, taskId);
    }

    /**
     * 直回调快照补录（详设 §5.1-1）：TA 直回调任务缺执行快照时，以任务冻结输入如实补录一条快照
     * （{@code remark='ta-direct-callback-snapshot'}，可审计可清理），使状态推进满足 {@code ck_rst_ready}。
     */
    private void ensureDirectSnapshot(long taskId) {
        Long snapshotId = jdbc.queryForObject("""
            SELECT current_snapshot_id FROM quantpf_research_seminar_task WHERE pk_id=?
            """, Long.class, taskId);
        if (snapshotId != null) {
            return;
        }
        long newSnapshotId = ids.nextId();
        long snapshotNo = jdbc.queryForObject("""
            SELECT COALESCE(MAX(snapshot_no),0)+1 FROM quantpf_research_seminar_snapshot WHERE task_id=?
            """, Long.class, taskId);
        int inserted = jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot
                (pk_id,task_id,snapshot_no,schema_version,input_manifest,input_hash,manifest_hash,as_of,expires_at,
                 authorization_snapshot,missing_items,create_time,update_time,remark)
            SELECT ?,t.pk_id,?,'ta-direct-callback-v1',t.draft_input,t.frozen_input_hash,t.frozen_input_hash,
                UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)+INTERVAL 30 DAY,
                CAST('{}' AS JSON),CAST('[]' AS JSON),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),'ta-direct-callback-snapshot'
            FROM quantpf_research_seminar_task t
            WHERE t.pk_id=? AND t.frozen_input_hash IS NOT NULL
            """, newSnapshotId, snapshotNo, taskId);
        if (inserted == 0) {
            LOG.warn("任务缺执行快照且无冻结输入哈希，无法补录直回调快照：taskId={}", taskId);
            return;
        }
        jdbc.update("""
            UPDATE quantpf_research_seminar_task SET current_snapshot_id=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND current_snapshot_id IS NULL
            """, newSnapshotId, taskId);
        LOG.warn("直回调补录执行快照（详设 §5.1-1）：taskId={}，snapshotId={}，snapshotNo={}", taskId, newSnapshotId, snapshotNo);
    }

    private Batch batch(long batchId) {
        List<Batch> rows = jdbc.query("""
            SELECT pk_id,task_id,status FROM quantpf_research_seminar_ta_batch WHERE pk_id=?
            """, (r, n) -> new Batch(r.getLong(1), r.getLong(2), r.getString(3)), batchId);
        if (rows.isEmpty()) {
            throw new Failure("UNKNOWN_SUBJECT", "批次不存在");
        }
        return rows.getFirst();
    }

    private Subject subject(long taskId, String tasCode) {
        List<Subject> rows = jdbc.query("""
            SELECT ta_status,last_event_sequence,ta_provider,ta_environment
            FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=?
            """, (r, n) -> new Subject(r.getString(1), r.getObject(2, Long.class), r.getString(3), r.getString(4)),
            taskId, tasCode);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private record Batch(long batchId, long taskId, String status) {
    }

    private record Subject(String taStatus, Long lastEventSequence, String provider, String environment) {
    }
}