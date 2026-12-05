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
        if (terminal && event.eventSequence() <= lastSequence) {
            LOG.info("PS-2 迟到事件：batchId={}，tasCode={}，seq={} <= last={}", batchId, tasCode,
                event.eventSequence(), lastSequence);
            finalizeApplied(inboxId, "IGNORED_STALE");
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
        if ("DONE".equals(event.status())) {
            if (Boolean.TRUE.equals(event.reportPending())) {
                artifactId = ensurePlaceholder(batch, tasCode, (LocalDateTime) row.get("received_at"));
            } else {
                requireReport(batchId, tasCode, event.report());
            }
        } else {
            String category = event.failureReason() == null ? "UNKNOWN" : event.failureReason().category();
            jdbc.update("UPDATE quantpf_research_seminar_ta_batch SET error_code=?,update_time=UTC_TIMESTAMP(3) "
                + "WHERE pk_id=?", category, batchId);
        }

        boolean wrote = rollupBatch(batchId, batch.taskId());
        long newSequence = event.eventSequence() > lastSequence ? event.eventSequence() : lastSequence;
        finalizeApplied(inboxId, "APPLIED");
        LOG.info("PS-2 摄取完成：inboxId={}，batchId={}，tasCode={}，seq={}，outcome=APPLIED，artifactId={}，"
                + "lastSequence={}，batchStatusWrite={}", inboxId, batchId, tasCode, event.eventSequence(), artifactId,
            newSequence, wrote);
        return new Outcome("APPLIED", artifactId, newSequence, wrote);
    }

    private void finalizeApplied(long inboxId, String processingResult) {
        jdbc.update("""
            UPDATE quantpf_research_integration_inbox SET status='SENT',processed_at=UTC_TIMESTAMP(3),
                processing_result=?,lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, processingResult, inboxId);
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
            maybePromoteTask(batchId, taskId);
        }
        return true;
    }

    /**
     * DISCUSSING→PENDING：按 subject 全覆盖判定（不是「所有 artifact 都 PASSED」）。
     *
     * <p>改 status 前已核对 {@code ck_rst_pending}/{@code ck_rst_discussing}：
     * 只需 {@code preparation_status='READY'}、{@code discussion_started_at} 非空，
     * 且 {@code outcome/finished_at/archived_at} 为空 —— 本更新不触碰这些列。</p>
     */
    private void maybePromoteTask(long batchId, long taskId) {
        Long unsatisfied = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_subject s
            WHERE s.task_id=?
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