package com.quantpf.research.ta;

import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.TaContentHashService;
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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TA-1 派发补偿（详设 §6.10 派发节流、§6.6）。
 *
 * <p><b>存在的理由</b>：节流路径可能留下「已建 {@code ta_batch}、未写 outbox」的批次。
 * 这类批次自身占 1 个非终态名额，攒到阈值就会把派发通道锁死——补偿任务是唯一解锁出口。</p>
 *
 * <p><b>纪律</b>：</p>
 * <ul>
 *   <li>每个批次一个独立短事务：先 {@code FOR UPDATE} 锁批次，**事务内**查额度，够才 INSERT；</li>
 *   <li>额度不足直接跳过——不写 outbox、不发请求、不置 DEAD（没发过就没失败）；</li>
 *   <li>并发安全靠 {@code uk_rio_scope_idem} + 事务内额度检查，禁止「先查后用」；</li>
 *   <li>超过 30 分钟仍无法派发：WARN + 计数（供看板），**不置 DEAD**；</li>
 *   <li>本任务内**禁止任何 HTTP**，只补账本。</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "quantpf.research.seminar.ta", name = "enabled", havingValue = "true")
public class SeminarTaDispatchCompensator {

    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaDispatchCompensator.class);

    private static final long SYSTEM_ACTOR = 0L;
    private static final long OVERDUE_MINUTES = 30L;

    /** 单次最多补偿批次数，避免一次扫描占满连接。 */
    static final String SCAN_SQL = """
        SELECT b.pk_id
        FROM quantpf_research_seminar_ta_batch b
        JOIN quantpf_research_seminar_task t ON t.pk_id=b.task_id AND t.del_flag=0 AND t.status='DISCUSSING'
        JOIN quantpf_research_seminar_snapshot s ON s.pk_id=t.current_snapshot_id AND s.expires_at>UTC_TIMESTAMP(3)
        WHERE b.status='PENDING'
          AND NOT EXISTS (SELECT 1 FROM quantpf_research_integration_outbox o WHERE o.ta_batch_id=b.pk_id)
        ORDER BY b.pk_id
        LIMIT 20
        """;

    /** 批次锁定 + 台账定位；FOR UPDATE 保证同一批次不会被两个实例同时补录。 */
    static final String LOAD_SQL = """
        SELECT b.pk_id,b.task_id,t.current_snapshot_id,b.pcode,b.market,b.analysis_date,b.as_of,b.grant_id,
               b.content_hash,b.create_time
        FROM quantpf_research_seminar_ta_batch b
        JOIN quantpf_research_seminar_task t ON t.pk_id=b.task_id AND t.del_flag=0 AND t.status='DISCUSSING'
        JOIN quantpf_research_seminar_snapshot s ON s.pk_id=t.current_snapshot_id AND s.expires_at>UTC_TIMESTAMP(3)
        WHERE b.pk_id=? AND b.status='PENDING'
        FOR UPDATE
        """;

    static final String OUTBOX_EXISTS_SQL =
        "SELECT COUNT(*) FROM quantpf_research_integration_outbox WHERE ta_batch_id=?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectProvider<TaWorkflowGateway> gateways;
    private final SeminarTaBatchService batches;
    private final TaWorkflowRequestBuilder builder;
    private final SeminarTaThrottle throttle;
    private final AtomicLong overdueTotal = new AtomicLong();

    public SeminarTaDispatchCompensator(JdbcTemplate jdbc, PlatformTransactionManager manager,
                                        ObjectProvider<TaWorkflowGateway> gateways, SeminarTaBatchService batches,
                                        TaWorkflowRequestBuilder builder, SeminarTaThrottle throttle) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.gateways = gateways;
        this.batches = batches;
        this.builder = builder;
        this.throttle = throttle;
    }

    /** 每 5 分钟补偿一次。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 60_000)
    public void compensate() {
        TaWorkflowGateway transport = gateways.getIfAvailable();
        if (transport == null) {
            return;
        }
        List<Long> batchIds = jdbc.query(SCAN_SQL, (r, n) -> r.getLong(1));
        if (batchIds.isEmpty()) {
            return;
        }
        TaWorkflowGateway.Target target = transport.target();
        for (Long batchId : batchIds) {
            try {
                tx.executeWithoutResult(status -> fill(batchId, target));
            } catch (RuntimeException ex) {
                LOG.warn("TA-1 补偿单批异常：batchId={} error={}", batchId, ex.getClass().getSimpleName());
            }
        }
    }

    /**
     * 单个批次的补录（在调用方事务内执行）。
     *
     * @param batchId 批次主键
     * @param target  接收方身份
     */
    void fill(long batchId, TaWorkflowGateway.Target target) {
        Optional<Pending> loaded = load(batchId);
        if (loaded.isEmpty()) {
            return;
        }
        Pending pending = loaded.get();
        if (outboxExists(batchId)) {
            return;
        }
        try {
            throttle.requireCapacity();
        } catch (ServiceException ex) {
            noteOverdue(pending);
            return;
        }
        List<TaContentHashService.Asset> assets = assets(pending.taskId(), pending.snapshotId());
        if (assets.isEmpty()) {
            noteOverdue(pending);
            return;
        }
        var frozen = new SeminarTaBatchService.Frozen(pending.taskId(), pending.snapshotId(), pending.pcode(),
            pending.market(), pending.analysisDate().toString(), pending.asOf(), pending.grantId(), assets,
            pending.contentHash());
        var command = new TaSubmitCommand(pending.taskId(), batchId, pending.pcode(), pending.market(),
            pending.analysisDate().toString(), pending.asOf(), pending.grantId(), assets);
        String bodyJson = builder.bodyJson(command, pending.contentHash());
        String bodyHash = HmacCanonical.sha256Hex(bodyJson.getBytes(StandardCharsets.UTF_8));
        batches.insertOutbox(frozen, target, batchId, bodyJson, bodyHash, SYSTEM_ACTOR);
        LOG.info("TA-1 补偿补录 outbox：batchId={} pcode={} eventId={}", batchId, pending.pcode(),
            SeminarTaBatchService.ta1EventId(pending.pcode()));
    }

    Optional<Pending> load(long batchId) {
        List<Pending> rows = jdbc.query(LOAD_SQL, (r, n) -> new Pending(r.getLong(1), r.getLong(2), r.getLong(3),
            r.getString(4), r.getString(5), r.getObject(6, LocalDate.class), r.getObject(7, LocalDateTime.class),
            r.getString(8), r.getString(9), r.getObject(10, LocalDateTime.class)), batchId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    boolean outboxExists(long batchId) {
        Integer count = jdbc.queryForObject(OUTBOX_EXISTS_SQL, Integer.class, batchId);
        return count != null && count > 0;
    }

    List<TaContentHashService.Asset> assets(long taskId, long snapshotId) {
        return jdbc.query("""
            SELECT symbol,venue_code,asset_class,instrument_pk_id
            FROM quantpf_research_seminar_subject
            WHERE task_id=? AND freeze_snapshot_id=? AND resolution_status='RESOLVED'
            ORDER BY symbol
            """, (r, n) -> new TaContentHashService.Asset(r.getString(1), r.getString(2), r.getString(3),
            r.getString(4)), taskId, snapshotId);
    }

    /** 超期只告警与计数，绝不置 DEAD。 */
    private void noteOverdue(Pending pending) {
        long age = Duration.between(pending.createTime(), LocalDateTime.now(ZoneOffset.UTC)).toMinutes();
        if (age >= OVERDUE_MINUTES) {
            long total = overdueTotal.incrementAndGet();
            LOG.warn("TA-1 补偿超期未派发：batchId={} pcode={} ageMinutes={} overdueTotal={}（不置 DEAD）",
                pending.batchId(), pending.pcode(), age, total);
        }
    }

    /** 待补偿批次。 */
    record Pending(long batchId, long taskId, long snapshotId, String pcode, String market, LocalDate analysisDate,
                   LocalDateTime asOfRaw, String grantId, String contentHash, LocalDateTime createTime) {

        java.time.Instant asOf() {
            return asOfRaw.toInstant(ZoneOffset.UTC);
        }
    }
}