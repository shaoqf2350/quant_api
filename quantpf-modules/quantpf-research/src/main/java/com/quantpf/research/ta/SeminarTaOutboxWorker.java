package com.quantpf.research.ta;

import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * TA-1 独立 outbox worker（详设 §5.1 服务端要点 2–8、§6.6）。
 *
 * <p>与既有 {@code SeminarOutboxWorker}（按 subject 派发旧 schema）<b>互不影响</b>：
 * 本类只领取 {@code event_type='SEMINAR_TA_SUBMIT'} + {@code schema_version='qpf.ta.task.v1'}
 * + {@code ta_batch_id IS NOT NULL} + {@code execution_id IS NULL} 的事件。</p>
 *
 * <p><b>重试纪律</b>：最多 4 次（首次 + 3 次），退避 1/5/15 分钟；结果未知也必须复用同一
 * PCode 行重投 —— 禁止新建 PCode、禁止 INSERT 第二行 outbox。</p>
 *
 * <p><b>网络在事务外</b>：领取与回写各是一个短事务，HTTP 期间不持有任何数据库锁。</p>
 */
@Component
@ConditionalOnProperty(prefix = "quantpf.research.seminar.ta", name = "enabled", havingValue = "true")
public class SeminarTaOutboxWorker {

    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaOutboxWorker.class);

    /** 系统操作人：worker 没有登录态。 */
    private static final long SYSTEM_ACTOR = 0L;

    /** 领取：只取 TA-1 批次事件，租约过期可恢复。 */
    static final String CLAIM_SQL = """
        SELECT o.pk_id,o.task_id,o.ta_batch_id,o.snapshot_id,o.body,o.body_hash,o.attempt_count,o.max_attempts,
               o.lease_version,b.pcode,b.market,b.analysis_date,b.grant_id,b.content_hash
        FROM quantpf_research_integration_outbox o
        JOIN quantpf_research_seminar_ta_batch b ON b.pk_id=o.ta_batch_id
        WHERE o.event_type='SEMINAR_TA_SUBMIT' AND o.schema_version='qpf.ta.task.v1'
          AND o.ta_batch_id IS NOT NULL AND o.execution_id IS NULL
          AND b.status IN ('PENDING','SUBMITTED')
          AND ((o.status IN ('PENDING','RETRY') AND o.next_retry_at<=UTC_TIMESTAMP(3))
            OR (o.status='PROCESSING' AND o.lease_until<=UTC_TIMESTAMP(3)))
        ORDER BY o.pk_id LIMIT 1 FOR UPDATE SKIP LOCKED
        """;

    /** 领取即租约：attempt_count 在此原子递增，绝不新增行。 */
    static final String MARK_SQL = """
        UPDATE quantpf_research_integration_outbox
        SET status='PROCESSING',lease_owner=?,lease_until=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,lease_version=?,
            attempt_count=attempt_count+1,last_attempt_at=UTC_TIMESTAMP(3),next_retry_at=NULL,update_time=UTC_TIMESTAMP(3)
        WHERE pk_id=? AND ((status IN ('PENDING','RETRY') AND next_retry_at<=UTC_TIMESTAMP(3))
            OR (status='PROCESSING' AND lease_until<=UTC_TIMESTAMP(3)))
        """;

    private final String owner = UUID.randomUUID().toString();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectProvider<TaWorkflowGateway> gateways;
    private final SeminarTaBatchService batches;
    private final TaWorkflowRequestBuilder builder;
    private final TaWorkflowReceiptParser parser;
    private final TaInvocationAuditService audit;
    private final TaBatchFailureCloser closer;
    private final JsonMapper json = JsonMapper.builder().build();

    public SeminarTaOutboxWorker(JdbcTemplate jdbc, PlatformTransactionManager manager,
                                 ObjectProvider<TaWorkflowGateway> gateways, SeminarTaBatchService batches,
                                 TaWorkflowRequestBuilder builder, TaWorkflowReceiptParser parser,
                                 TaInvocationAuditService audit, TaBatchFailureCloser closer) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.gateways = gateways;
        this.batches = batches;
        this.builder = builder;
        this.parser = parser;
        this.audit = audit;
        this.closer = closer;
    }

    /** 单次调度只处理一条，避免长任务拖住调度线程。 */
    @Scheduled(fixedDelay = 5000, initialDelay = 20000)
    public void sendOne() {
        TaWorkflowGateway transport = gateways.getIfAvailable();
        if (transport == null) {
            return;
        }
        Claim claim = tx.execute(status -> claimAndMark());
        if (claim == null) {
            return;
        }
        TaWorkflowGateway.Target target = transport.target();
        LOG.info("TA-1 派发开始：requestId={} pcode={} batchId={} market={} analysisDate={} assetCount={} attempt={} outboxId={}",
            requestId(claim.pcode()), claim.pcode(), claim.batchId(), claim.market(), claim.analysisDateText(),
            claim.symbols().size(), claim.attempt(), claim.outboxId());
        try {
            batches.requireGrantValid(claim.taskId(), claim.snapshotId(), claim.market(), claim.grantId(), target);
        } catch (ServiceException ex) {
            LOG.warn("TA-1 出队前授权失效：requestId={} pcode={} batchId={} errorCode={}",
                requestId(claim.pcode()), claim.pcode(), claim.batchId(), "ENTITLEMENT_UNAVAILABLE");
            closeDead(claim, "ENTITLEMENT_UNAVAILABLE", null, ex.getMessage());
            return;
        }
        audit.begin(new TaInvocationAuditService.Submission(claim.taskId(), claim.batchId(), claim.pcode(),
            claim.market(), claim.analysisDateText(), claim.symbols().size(), claim.contentHash(), claim.grantId(),
            claim.bodyHash()), SYSTEM_ACTOR);
        TaWorkflowGateway.Result result;
        try {
            result = transport.submit(builder.envelopeJson(json.readTree(claim.body()), claim.pcode()), claim.pcode());
        } catch (RuntimeException ex) {
            result = new TaWorkflowGateway.Result(TaWorkflowGateway.Outcome.RETRYABLE, 0, "", 0L, "DIFY_CLIENT_UNAVAILABLE");
        }
        handle(claim, result, target);
    }

    private void handle(Claim claim, TaWorkflowGateway.Result result, TaWorkflowGateway.Target target) {
        switch (result.outcome()) {
            case SUCCESS -> accepted(claim, result, target);
            case NON_RETRYABLE -> {
                audit.failed(claim.pcode(), "ERROR", result.httpStatus(),
                    result.errorCode(), result.durationMs(), SYSTEM_ACTOR);
                closeDead(claim, result.errorCode(), result.httpStatus(), "Dify 明确拒绝");
            }
            default -> {
                Verdict verdict = decide(result.outcome(), claim.attempt(), claim.maxAttempts());
                if (result.outcome() == TaWorkflowGateway.Outcome.UNKNOWN) {
                    audit.failed(claim.pcode(), "TIMEOUT", result.httpStatus(),
                        result.errorCode(), result.durationMs(), SYSTEM_ACTOR);
                }
                if (verdict.dead()) {
                    closeDead(claim, result.errorCode() == null ? verdict.errorCode() : result.errorCode(),
                        result.httpStatus(), "重试耗尽");
                } else {
                    retryLater(claim, verdict.retryDelaySeconds(), result.errorCode(), result.httpStatus());
                }
            }
        }
    }

    private void accepted(Claim claim, TaWorkflowGateway.Result result, TaWorkflowGateway.Target target) {
        TaWorkflowReceipt receipt;
        try {
            receipt = parser.parse(json.readTree(result.body()), claim.pcode(), claim.symbols());
        } catch (TaWorkflowReceiptParser.Rejected ex) {
            LOG.warn("TA-1 回执不可受理：requestId={} pcode={} batchId={} reason={}",
                requestId(claim.pcode()), claim.pcode(), claim.batchId(), ex.reasonCode());
            audit.failed(claim.pcode(), "ERROR", result.httpStatus(), "INVALID_RECEIPT_" + ex.reasonCode(),
                result.durationMs(), SYSTEM_ACTOR);
            closeDead(claim, "INVALID_RECEIPT_" + ex.reasonCode(), result.httpStatus(), ex.getMessage());
            return;
        }
        try {
            tx.executeWithoutResult(status -> {
                markSent(claim, receipt.difyRunId(), result.httpStatus());
                batches.accept(claim.batchId(), new SeminarTaBatchService.FrozenRef(claim.taskId(), claim.snapshotId()),
                    receipt, target, SYSTEM_ACTOR);
            });
        } catch (RuntimeException ex) {
            LOG.warn("TA-1 回执落库失败，稍后重试：requestId={} pcode={} batchId={} error={}",
                requestId(claim.pcode()), claim.pcode(), claim.batchId(), ex.getClass().getSimpleName());
            retryLater(claim, retryDelaySeconds(claim.attempt()), "ACCEPT_APPLY_FAILED", result.httpStatus());
            return;
        }
        audit.accepted(claim.pcode(), receipt, result.httpStatus(), result.durationMs(), SYSTEM_ACTOR);
        LOG.info("TA-1 派发成功：requestId={} pcode={} difyRunId={} action={} itemCount={} durationMs={} acceptedAt={}",
            requestId(claim.pcode()), claim.pcode(), receipt.difyRunId(), receipt.action(), receipt.items().size(),
            result.durationMs(), receipt.acceptedAt());
    }

    private Claim claimAndMark() {
        List<Claim> rows = jdbc.query(CLAIM_SQL, (r, n) -> new Claim(r.getLong(1), r.getLong(2), r.getLong(3),
            r.getLong(4), r.getString(5), r.getString(6), r.getInt(7), r.getInt(8), r.getLong(9),
            r.getString(10), r.getString(11), r.getObject(12, LocalDate.class), r.getString(13), r.getString(14),
            symbols(r.getString(5))));
        if (rows.isEmpty()) {
            return null;
        }
        Claim raw = rows.getFirst();
        if (raw.attempt() >= raw.maxAttempts()) {
            deadUnclaimed(raw.outboxId(), "ATTEMPTS_EXHAUSTED");
            tx.executeWithoutResult(status -> closer.close(raw.batchId(), raw.taskId(), raw.snapshotId(),
                "OUTBOX_DEAD", "ATTEMPTS_EXHAUSTED", SYSTEM_ACTOR));
            return null;
        }
        long lease = raw.lease() + 1;
        if (jdbc.update(MARK_SQL, owner, lease, raw.outboxId()) != 1) {
            return null;
        }
        batches.markSubmitted(raw.batchId(), SYSTEM_ACTOR);
        return raw.with(lease, raw.attempt() + 1);
    }

    private void markSent(Claim claim, String difyRunId, int httpStatus) {
        int updated = jdbc.update("""
            UPDATE quantpf_research_integration_outbox SET status='SENT',sent_at=UTC_TIMESTAMP(3),
                provider_receipt_id=?,lease_owner=NULL,lease_until=NULL,next_retry_at=NULL,
                last_http_status=?,last_error_code=NULL,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=?
            """, difyRunId, httpStatus, claim.outboxId(), owner, claim.lease());
        if (updated != 1) {
            throw new ServiceException("OUTBOX_LEASE_LOST：投递回执无法回写", 409);
        }
    }

    private void retryLater(Claim claim, long delaySeconds, String errorCode, Integer httpStatus) {
        tx.executeWithoutResult(status -> jdbc.update("""
            UPDATE quantpf_research_integration_outbox SET status='RETRY',
                next_retry_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(3)),lease_owner=NULL,lease_until=NULL,
                last_http_status=?,last_error_code=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=?
            """, delaySeconds, httpStatus, errorCode, claim.outboxId(), owner, claim.lease()));
        LOG.warn("TA-1 派发失败待重试：requestId={} pcode={} batchId={} httpStatus={} errorCode={} retryable={} "
                + "nextRetryAt=+{}s attempt={}",
            requestId(claim.pcode()), claim.pcode(), claim.batchId(), httpStatus, errorCode, true,
            delaySeconds, claim.attempt());
    }

    private void closeDead(Claim claim, String errorCode, Integer httpStatus, String error) {
        tx.executeWithoutResult(status -> {
            int updated = jdbc.update("""
                UPDATE quantpf_research_integration_outbox SET status='DEAD',dead_at=UTC_TIMESTAMP(3),
                    next_retry_at=NULL,lease_owner=NULL,lease_until=NULL,last_http_status=?,last_error_code=?,
                    last_error=?,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=?
                """, httpStatus, errorCode, trim(error), claim.outboxId(), owner, claim.lease());
            if (updated == 1) {
                closer.close(claim.batchId(), claim.taskId(), claim.snapshotId(), "OUTBOX_DEAD", errorCode,
                    SYSTEM_ACTOR);
            }
        });
        LOG.warn("TA-1 派发失败定死：requestId={} pcode={} batchId={} httpStatus={} errorCode={} retryable={} attempt={}",
            requestId(claim.pcode()), claim.pcode(), claim.batchId(), httpStatus, errorCode, false, claim.attempt());
    }

    private void deadUnclaimed(long outboxId, String errorCode) {
        jdbc.update("""
            UPDATE quantpf_research_integration_outbox SET status='DEAD',dead_at=UTC_TIMESTAMP(3),
                next_retry_at=NULL,lease_owner=NULL,lease_until=NULL,last_error_code=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status IN ('PENDING','RETRY')
            """, errorCode, outboxId);
    }

    /**
     * 可重试性判定。
     *
     * @param outcome     发送结果分类
     * @param attempt     本次尝试序号（从 1 开始）
     * @param maxAttempts 最大尝试次数
     * @return 结论
     */
    static Verdict decide(TaWorkflowGateway.Outcome outcome, int attempt, int maxAttempts) {
        if (outcome == TaWorkflowGateway.Outcome.NON_RETRYABLE) {
            return new Verdict(true, "DIFY_REJECTED", null);
        }
        String code = outcome == TaWorkflowGateway.Outcome.UNKNOWN ? "ACCEPTANCE_UNKNOWN" : "DIFY_RETRYABLE";
        boolean exhausted = attempt >= maxAttempts;
        return new Verdict(exhausted, code, exhausted ? null : retryDelaySeconds(attempt));
    }

    /**
     * 退避秒数：1 分钟 → 5 分钟 → 15 分钟（详设 §6.6，与 spec §10 一致）。
     *
     * @param attempt 本次尝试序号
     * @return 秒
     */
    static long retryDelaySeconds(int attempt) {
        if (attempt <= 1) {
            return 60L;
        }
        return attempt == 2 ? 300L : 900L;
    }

    private List<String> symbols(String body) {
        var result = new ArrayList<String>();
        try {
            JsonNode assets = json.readTree(body).path("assets");
            if (assets.isArray()) {
                for (JsonNode asset : assets) {
                    String symbol = asset.path("symbol").asText("");
                    if (!symbol.isBlank()) {
                        result.add(symbol);
                    }
                }
            }
        } catch (RuntimeException ex) {
            LOG.warn("TA-1 outbox body 不可解析，跳过本次领取");
        }
        return List.copyOf(result);
    }

    private static String requestId(String pcode) {
        return "req-ta1-" + pcode;
    }

    private static String trim(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= 500 ? error : error.substring(0, 500);
    }

    /**
     * 判定结论。
     *
     * @param dead             是否转入 DEAD
     * @param errorCode        兜底错误码
     * @param retryDelaySeconds 重试延迟（DEAD 时为 null）
     */
    record Verdict(boolean dead, String errorCode, Long retryDelaySeconds) {
    }

    /** 已领取的事件快照。 */
    record Claim(long outboxId, long taskId, long batchId, long snapshotId, String body, String bodyHash,
                 int attempt, int maxAttempts, long lease, String pcode, String market, LocalDate analysisDate,
                 String grantId, String contentHash, List<String> symbols) {

        Claim with(long newLease, int newAttempt) {
            return new Claim(outboxId, taskId, batchId, snapshotId, body, bodyHash, newAttempt, maxAttempts,
                newLease, pcode, market, analysisDate, grantId, contentHash, symbols);
        }

        /** 市场本地分析日的字符串形式，供日志与留痕使用。 */
        String analysisDateText() {
            return analysisDate.toString();
        }
    }
}