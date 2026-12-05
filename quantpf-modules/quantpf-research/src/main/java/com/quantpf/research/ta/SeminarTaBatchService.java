package com.quantpf.research.ta;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.TaContentHashService;
import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * TA-1 批次编排（详设 §5.1 §6.6）。
 *
 * <p><b>一个 PCode 一个批次</b>：{@code ta_batch.uk_rstb_pcode} 唯一。同 PCode 同
 * {@code contentHash} 幂等返回既有批次（{@code action=exists} 语义），异 hash 抛
 * 409 {@code PCODE_CONFLICT}。</p>
 *
 * <p><b>事务边界</b>：本类所有写操作都在调用方事务内完成，<b>绝不在这里发 HTTP</b>；
 * 发送由 {@link SeminarTaOutboxWorker} 在事务外执行。</p>
 *
 * <p><b>外发授权单一来源</b>：以 {@code quantpf_research_seminar_external_grant} 为准，
 * 快照 {@code authorization_snapshot.externalGrantId} 只作冻结时刻证据。两者都存在且
 * 不一致时 fail-closed（{@code 403 CAPABILITY_NOT_ENABLED}），不静默择一。</p>
 */
@Service
public class SeminarTaBatchService {

    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaBatchService.class);

    /** 本期只开放 A 股；其余市场按能力行未开通处理。 */
    private static final Map<String, String> MARKET_TO_TA = Map.of(
        "CN_STOCK", "a_share",
        "CN_FUTURES", "futures_cn",
        "GLOBAL_FUTURES", "futures_global",
        "FOREX", "forex",
        "GOLD", "gold",
        "US_STOCK", "us_stock");

    /** A 股允许的交易所代码（详设 §5.2：symbol 不带后缀，venue 单独给）。 */
    private static final Set<String> CN_VENUES = Set.of("SSE", "SZSE", "BSE");

    /** TA 市场编码 → 平台市场编码，供授权表按平台口径查询。 */
    private static final Map<String, String> TA_TO_MARKET = Map.of(
        "a_share", "CN_STOCK",
        "futures_cn", "CN_FUTURES",
        "futures_global", "GLOBAL_FUTURES",
        "forex", "FOREX",
        "gold", "GOLD",
        "us_stock", "US_STOCK");

    private static final String CAPABILITY_NOT_ENABLED = "CAPABILITY_NOT_ENABLED";

    /** TA-1 事件 ID 前缀（详设 §6.6 第 3 条：{@code event_id='TA1:'+pcode}）。 */
    static final String TA1_EVENT_PREFIX = "TA1:";

    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final TaWorkflowRequestBuilder builder;
    private final TaWorkflowProperties properties;
    private final SeminarTaThrottle throttle;
    private final ObjectProvider<TaWorkflowGateway> gateway;
    private final JsonMapper json = JsonMapper.builder().build();

    public SeminarTaBatchService(JdbcTemplate jdbc, Snowflake ids, TaWorkflowRequestBuilder builder,
                                 TaWorkflowProperties properties, SeminarTaThrottle throttle,
                                 ObjectProvider<TaWorkflowGateway> gateway) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.builder = builder;
        this.properties = properties;
        this.throttle = throttle;
        this.gateway = gateway;
    }

    /** 是否启用 TA-1 批次链路；关闭时 {@code SeminarTaskService.dispatch} 保持原逻辑。 */
    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /**
     * 创建（或幂等返回）批次，并在同一事务内写 outbox。
     *
     * <p>顺序固定：冻结快照 → 幂等判定 → 节流 → 落库。节流在落库之前，
     * 避免“已建批次却发不出去”自锁。</p>
     *
     * @param taskId 研讨任务主键
     * @param actor  操作人
     * @return 批次结果
     */
    public Created createBatch(long taskId, long actor) {
        TaWorkflowGateway transport = gateway.getIfAvailable();
        if (transport == null) {
            throw new ServiceException("UNAVAILABLE：TA-1 网关未装配（集成配置缺失）", 503);
        }
        Frozen frozen = freeze(taskId, transport.target());
        Optional<BatchRow> existing = findBatch(frozen.pcode());
        Decision decision = decide(existing, frozen.contentHash());
        if (decision == Decision.CONFLICT) {
            LOG.warn("TA-1 同 PCode 内容变化：requestId={} pcode={}", requestId(frozen.pcode()), frozen.pcode());
            throw new ServiceException("PCODE_CONFLICT：同一 PCode 的 contentHash 不一致，请新建任务后重新提交", 409);
        }
        if (decision == Decision.EXISTS) {
            BatchRow row = existing.orElseThrow();
            LOG.info("TA-1 批次已存在，幂等返回：requestId={} pcode={} batchId={} status={}",
                requestId(frozen.pcode()), frozen.pcode(), row.batchId(), row.status());
            return new Created(row.batchId(), frozen.pcode(), row.contentHash(), false);
        }
        throttle.requireCapacity();
        var command = new TaSubmitCommand(frozen.taskId(), null, frozen.pcode(), frozen.market(),
            frozen.analysisDate(), frozen.asOf(), frozen.grantId(), frozen.assets());
        String bodyJson = builder.bodyJson(command);
        String bodyHash = HmacCanonical.sha256Hex(bodyJson.getBytes(StandardCharsets.UTF_8));
        long batchId = insertBatch(frozen, actor);
        insertOutbox(frozen, transport.target(), batchId, bodyJson, bodyHash, actor);
        LOG.info("TA-1 批次入队：requestId={} pcode={} batchId={} market={} analysisDate={} assetCount={}",
            requestId(frozen.pcode()), frozen.pcode(), batchId, frozen.market(), frozen.analysisDate(),
            frozen.assets().size());
        return new Created(batchId, frozen.pcode(), frozen.contentHash(), true);
    }

    /**
     * 受理回执落库：批次 CAS + 逐 symbol 写 TASCode。
     *
     * <p>影响行数与 items 数量不等时抛异常，由调用方整事务回滚——不允许只写一半 TASCode。</p>
     *
     * @param batchId 批次主键
     * @param frozen  派发时冻结的标识三元组（任务/快照/市场）
     * @param receipt 已通过校验的回执
     * @param target  接收方身份
     * @param actor   操作人
     * @return 实际更新的 subject 行数
     */
    @Transactional(rollbackFor = Exception.class)
    public int accept(long batchId, FrozenRef frozen, TaWorkflowReceipt receipt, TaWorkflowGateway.Target target,
                      long actor) {
        int accepted = jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch SET status='ACCEPTED',dify_run_id=?,accepted_at=?,raw_status=?,
                error_code=NULL,update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status IN ('PENDING','SUBMITTED')
            """, receipt.difyRunId(), utc(receipt.acceptedAt()), rawStatus(receipt), actor, batchId);
        if (accepted != 1) {
            throw new ServiceException("BATCH_STATE_CONFLICT：批次状态已变化，拒绝写入 TASCode", 409);
        }
        int updated = 0;
        for (TaWorkflowReceipt.Item item : receipt.items()) {
            updated += jdbc.update("""
                UPDATE quantpf_research_seminar_subject SET tas_code=?,ta_provider=?,ta_environment=?,
                    ta_status='QUEUED',ta_updated_at=UTC_TIMESTAMP(3),update_by=?,update_time=UTC_TIMESTAMP(3)
                WHERE task_id=? AND freeze_snapshot_id=? AND symbol=? AND tas_code IS NULL
                """, item.tasCode(), target.provider(), target.environment(), actor,
                frozen.taskId(), frozen.snapshotId(), item.symbol());
        }
        if (updated != receipt.items().size()) {
            throw new ServiceException("TASCODE_APPLY_MISMATCH：TASCode 落库行数与回执不一致，整批回滚", 409);
        }
        LOG.info("TA-1 受理成功：requestId={} batchId={} pcode={} tasCodeCount={} subjectUpdated={} action={}",
            requestId(receipt.pcode()), batchId, receipt.pcode(), receipt.items().size(), updated, receipt.action());
        return updated;
    }

    /**
     * 批次失败收口（仅 PENDING/SUBMITTED 可转 FAILED）。
     *
     * @param batchId   批次主键
     * @param errorCode 稳定错误分类码
     * @param actor     操作人
     * @return 是否发生状态变更
     */
    public boolean fail(long batchId, String errorCode, long actor) {
        return jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch SET status='FAILED',error_code=?,update_by=?,
                update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status IN ('PENDING','SUBMITTED')
            """, errorCode, actor, batchId) == 1;
    }

    /**
     * 发送前置：批次转 SUBMITTED，使其进入非终态计数并被对账看到。
     *
     * @param batchId 批次主键
     * @param actor   操作人
     */
    public void markSubmitted(long batchId, long actor) {
        jdbc.update("""
            UPDATE quantpf_research_seminar_ta_batch SET status='SUBMITTED',update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PENDING'
            """, actor, batchId);
    }

    /**
     * 出队前复验外发授权（TA1-13）：授权表状态/有效期/接收方必须仍然成立。
     *
     * @param taskId     研讨任务
     * @param snapshotId 冻结快照
     * @param market     任务市场
     * @param grantId    批次上的授权 ID
     * @param target     接收方身份
     * @throws ServiceException 授权失效，调用方应置 outbox DEAD 且不发送
     */
    public void requireGrantValid(long taskId, long snapshotId, String market, String grantId,
                                  TaWorkflowGateway.Target target) {
        String marketCode = TA_TO_MARKET.getOrDefault(market, market);
        Optional<GrantRow> row = findGrant(taskId, snapshotId, marketCode, target);
        if (row.isEmpty() || !grantId.equals(row.get().grantId()) || !row.get().usable()) {
            throw new ServiceException("ENTITLEMENT_UNAVAILABLE：外发授权已失效或接收方不一致", 403);
        }
    }

    // ------------------------------------------------------------------
    // 内部步骤（包内可见，便于单测替换）
    // ------------------------------------------------------------------

    /**
     * 冻结并校验派发输入。
     *
     * @param taskId 研讨任务
     * @param target 接收方身份
     * @return 冻结后的不可变输入
     */
    Frozen freeze(long taskId, TaWorkflowGateway.Target target) {
        requireWorkflowConfigured();
        TaskRow task = loadTask(taskId);
        if (!"READY".equals(task.preparationStatus()) || task.snapshotId() == null) {
            throw new ServiceException("当前任务准备状态不允许派发", 409);
        }
        if (!"PREPARING".equals(task.status()) && !"DISCUSSING".equals(task.status())) {
            throw new ServiceException("当前研讨状态不允许派发", 409);
        }
        // 能力门禁：任务级外发白名单（quantpf_research_seminar_task.external_research_allowed）。
        // 与授权表校验是两道独立闸门——授权有效但任务未开通，同样不得外发。
        if (!task.externalResearchAllowed()) {
            throw new ServiceException(CAPABILITY_NOT_ENABLED + "：任务未开通 EXTERNAL_RESEARCH 外发能力", 403);
        }
        SnapshotRow snapshot = loadSnapshot(task.snapshotId(), taskId);
        List<SubjectRow> subjects = loadSubjects(taskId, task.snapshotId());
        if (subjects.isEmpty()) {
            throw new ServiceException("INVALID_PARAM：快照内没有可派发标的", 400);
        }
        if (subjects.size() > 30) {
            throw new ServiceException("SYMBOL_LIMIT_EXCEEDED：一个 PCode 最多 30 个标的", 400);
        }
        String marketCode = subjects.getFirst().marketCode();
        for (SubjectRow subject : subjects) {
            if (!marketCode.equals(subject.marketCode())) {
                throw new ServiceException("MARKET_MISMATCH：单批次只允许一个市场", 400);
            }
        }
        String taMarket = MARKET_TO_TA.get(marketCode);
        if (!"CN_STOCK".equals(marketCode) || taMarket == null) {
            throw new ServiceException(CAPABILITY_NOT_ENABLED + "：本期只开放 a_share/CN_STOCK 外发研究", 403);
        }
        List<TaContentHashService.Asset> assets = new ArrayList<>(subjects.size());
        for (SubjectRow subject : subjects) {
            if (!"STOCK".equals(subject.assetClass()) || !CN_VENUES.contains(subject.venue())) {
                throw new ServiceException("SYMBOL_FORMAT_INVALID：标的 assetClass/venue 不符合 A 股契约", 400);
            }
            if (subject.symbol() == null || subject.symbol().isBlank() || subject.symbol().contains(".")) {
                throw new ServiceException("SYMBOL_FORMAT_INVALID：symbol 不得带交易所后缀", 400);
            }
            if (subject.instrumentRef() == null || !subject.instrumentRef().matches("[0-9]{19}")) {
                throw new ServiceException("INVALID_IDENTIFIER：标的缺少 19 位 instrumentRef", 400);
            }
            assets.add(new TaContentHashService.Asset(subject.symbol(), subject.venue(), subject.assetClass(),
                subject.instrumentRef()));
        }
        String grantId = resolveGrant(taskId, task.snapshotId(), marketCode, snapshot.authorization(), target);
        String pcode = task.taskCode();
        if (pcode == null || !pcode.matches("[0-9]{19}")) {
            throw new ServiceException("INVALID_IDENTIFIER：任务编码不是 19 位 PCode", 400);
        }
        TaSubmitCommand probe = new TaSubmitCommand(taskId, null, pcode, taMarket,
            analysisDate(snapshot.asOfInstant()), snapshot.asOfInstant(), grantId, assets);
        return new Frozen(taskId, task.snapshotId(), pcode, taMarket, analysisDate(snapshot.asOfInstant()),
            snapshot.asOfInstant(), grantId, assets, builder.contentHash(probe));
    }

    /** 查同 PCode 的既有批次。 */
    Optional<BatchRow> findBatch(String pcode) {
        List<BatchRow> rows = jdbc.query("""
            SELECT pk_id,content_hash,status FROM quantpf_research_seminar_ta_batch WHERE pcode=?
            """, (r, n) -> new BatchRow(r.getLong(1), r.getString(2), r.getString(3)), pcode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * 幂等判定。
     *
     * @param existing   既有批次
     * @param newHash    本次计算的 {@code ta_content_hash}
     * @return 判定结果
     */
    static Decision decide(Optional<BatchRow> existing, String newHash) {
        if (existing.isEmpty()) {
            return Decision.CREATE;
        }
        return newHash.equals(existing.get().contentHash()) ? Decision.EXISTS : Decision.CONFLICT;
    }

    private long insertBatch(Frozen frozen, long actor) {
        long batchId = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_ta_batch(pk_id,task_id,pcode,market,analysis_date,as_of,content_hash,
                grant_id,subject_count,status,create_by,update_by)
            VALUES (?,?,?,?,?,?,?,?,?,'PENDING',?,?)
            """, batchId, frozen.taskId(), frozen.pcode(), frozen.market(),
            LocalDate.parse(frozen.analysisDate()), utc(frozen.asOf()), frozen.contentHash(), frozen.grantId(),
            frozen.assets().size(), actor, actor);
        return batchId;
    }

    /**
     * 写 TA-1 投递行（包内可见，供补偿任务复用同一份 SQL）。
     *
     * <p><b>D-20</b>：{@code event_id} 固定为 {@code TA1:{PCode}}（详设 §6.6 第 3 条原文），
     * 正常派发与补偿补录同一口径；{@code idempotency_key} 两处都是 PCode。</p>
     *
     * <p>重复键不抛异常也不双发：{@code ON DUPLICATE KEY UPDATE pk_id=pk_id} 保证落地为 no-op。</p>
     *
     * @param frozen   冻结输入
     * @param target   接收方身份
     * @param batchId  批次主键
     * @param bodyJson 业务体
     * @param bodyHash 业务体哈希
     * @param actor    操作人
     */
    void insertOutbox(Frozen frozen, TaWorkflowGateway.Target target, long batchId, String bodyJson,
                      String bodyHash, long actor) {
        jdbc.update("""
            INSERT INTO quantpf_research_integration_outbox(pk_id,environment,provider,service_principal,event_id,
                event_type,idempotency_key,correlation_id,task_id,execution_id,snapshot_id,schema_version,body,body_hash,
                status,next_retry_at,max_attempts,create_by,update_by)
            VALUES (?,?,?,?,?,'SEMINAR_TA_SUBMIT',?,?,?,NULL,?,?,?,?,'PENDING',UTC_TIMESTAMP(3),4,?,?)
            ON DUPLICATE KEY UPDATE pk_id=quantpf_research_integration_outbox.pk_id
            """, ids.nextId(), target.environment(), target.provider(), target.principal(), ta1EventId(frozen.pcode()),
            frozen.pcode(), frozen.pcode(), frozen.taskId(), frozen.snapshotId(),
            TaWorkflowRequestBuilder.SCHEMA, bodyJson, bodyHash, actor, actor);
    }

    /**
     * TA-1 事件 ID 的唯一构造点（正常派发与补偿共用）。
     *
     * @param pcode 批次 PCode
     * @return {@code TA1:{PCode}}
     */
    static String ta1EventId(String pcode) {
        return TA1_EVENT_PREFIX + pcode;
    }

    private void requireWorkflowConfigured() {
        var workflow = properties.getWorkflow();
        if (workflow.getUrl() == null || workflow.getUrl().isBlank()
            || workflow.getApiKey() == null || workflow.getApiKey().isBlank()) {
            throw new ServiceException("UNAVAILABLE：TA-1 集成配置缺失（DIFY_TA_WORKFLOW_URL / DIFY_TA_WORKFLOW_API_KEY）", 503);
        }
    }

    private TaskRow loadTask(long taskId) {
        List<TaskRow> rows = jdbc.query("""
            SELECT status,preparation_status,current_snapshot_id,task_code,external_research_allowed
            FROM quantpf_research_seminar_task WHERE pk_id=? AND del_flag=0
            """, (r, n) -> new TaskRow(r.getString(1), r.getString(2), r.getObject(3, Long.class), r.getString(4),
            r.getBoolean(5)), taskId);
        if (rows.isEmpty()) {
            throw new ServiceException("NOT_FOUND：研讨任务不存在", 404);
        }
        return rows.getFirst();
    }

    private SnapshotRow loadSnapshot(long snapshotId, long taskId) {
        List<SnapshotRow> rows = jdbc.query("""
            SELECT as_of,expires_at,authorization_snapshot FROM quantpf_research_seminar_snapshot
            WHERE pk_id=? AND task_id=? AND expires_at>UTC_TIMESTAMP(3)
            """, (r, n) -> new SnapshotRow(r.getObject(1, LocalDateTime.class), r.getObject(2, LocalDateTime.class),
            r.getString(3)), snapshotId, taskId);
        if (rows.isEmpty()) {
            throw new ServiceException("当前快照已过期或不存在，请重新准备", 409);
        }
        return rows.getFirst();
    }

    private List<SubjectRow> loadSubjects(long taskId, long snapshotId) {
        return jdbc.query("""
            SELECT symbol,venue_code,market_code,asset_class,instrument_pk_id
            FROM quantpf_research_seminar_subject
            WHERE task_id=? AND freeze_snapshot_id=? AND resolution_status='RESOLVED'
            ORDER BY symbol
            """, (r, n) -> new SubjectRow(r.getString(1), r.getString(2), r.getString(3), r.getString(4),
            r.getString(5)), taskId, snapshotId);
    }

    private Optional<GrantRow> findGrant(long taskId, long snapshotId, String marketCode,
                                         TaWorkflowGateway.Target target) {
        List<GrantRow> rows = jdbc.query("""
            SELECT grant_id,status,expires_at FROM quantpf_research_seminar_external_grant
            WHERE task_id=? AND snapshot_id=? AND market_code=? AND asset_class='STOCK'
              AND recipient_environment=? AND recipient_provider=? AND recipient_principal=?
            """, (r, n) -> new GrantRow(r.getString(1), r.getString(2), r.getObject(3, LocalDateTime.class)),
            taskId, snapshotId, marketCode, target.environment(), target.provider(), target.principal());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** 授权单一来源判定：表为准，快照只作证据；不一致即 fail-closed。 */
    private String resolveGrant(long taskId, long snapshotId, String marketCode, String authorization,
                                TaWorkflowGateway.Target target) {
        String snapshotGrant = snapshotGrantId(authorization);
        Optional<GrantRow> row = findGrant(taskId, snapshotId, marketCode, target);
        if (row.isPresent()) {
            GrantRow grant = row.get();
            if (!grant.usable()) {
                throw new ServiceException(CAPABILITY_NOT_ENABLED + "：外发授权未生效、已撤销或已过期", 403);
            }
            if (!snapshotGrant.isEmpty() && !snapshotGrant.equals(grant.grantId())) {
                LOG.warn("TA-1 外发授权不一致：taskId={} snapshotGrant={} grantTable={}", taskId,
                    maskGrant(snapshotGrant), maskGrant(grant.grantId()));
                throw new ServiceException(CAPABILITY_NOT_ENABLED + "：冻结快照授权与授权表不一致", 403);
            }
            return grant.grantId();
        }
        if (!snapshotGrant.isEmpty()) {
            LOG.warn("TA-1 快照有授权但授权表无记录：taskId={} grant={}", taskId, maskGrant(snapshotGrant));
            throw new ServiceException(CAPABILITY_NOT_ENABLED + "：授权表无有效记录，不能仅凭快照外发", 403);
        }
        throw new ServiceException(CAPABILITY_NOT_ENABLED + "：未取得可外发授权", 403);
    }

    private String snapshotGrantId(String authorization) {
        if (authorization == null || authorization.isBlank()) {
            return "";
        }
        try {
            JsonNode node = json.readTree(authorization);
            return node.path("externalGrantId").asText("");
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String maskGrant(String grant) {
        return grant.length() <= 6 ? "***" : grant.substring(0, 6) + "***";
    }

    private static String analysisDate(Instant asOf) {
        return LocalDate.ofInstant(asOf, ZoneId.of("Asia/Shanghai")).toString();
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static String requestId(String pcode) {
        return "req-ta1-" + pcode;
    }

    private String rawStatus(TaWorkflowReceipt receipt) {
        var summary = new LinkedHashMap<String, Object>();
        summary.put("action", receipt.action());
        summary.put("taskStatus", receipt.taskStatus());
        summary.put("itemCount", receipt.items().size());
        return json.writeValueAsString(summary);
    }

    /** 幂等判定结果。 */
    enum Decision {
        /** 无既有批次，可创建。 */
        CREATE,
        /** 同 PCode 同 hash，返回既有批次。 */
        EXISTS,
        /** 同 PCode 异 hash，409。 */
        CONFLICT
    }

    /** 批次摘要。 */
    record BatchRow(long batchId, String contentHash, String status) {
    }

    /** 冻结后的派发输入。 */
    record Frozen(long taskId, long snapshotId, String pcode, String market, String analysisDate, Instant asOf,
                  String grantId, List<TaContentHashService.Asset> assets, String contentHash) {
    }

    /** 受理回执落库所需的最小标识。 */
    public record FrozenRef(long taskId, long snapshotId) {
    }

    /** 创建结果。 */
    public record Created(long batchId, String pcode, String contentHash, boolean created) {
    }

    private record TaskRow(String status, String preparationStatus, Long snapshotId, String taskCode,
                           boolean externalResearchAllowed) {
    }

    private record SnapshotRow(LocalDateTime asOf, LocalDateTime expires, String authorization) {
        Instant asOfInstant() {
            return asOf.toInstant(ZoneOffset.UTC);
        }
    }

    private record SubjectRow(String symbol, String venue, String marketCode, String assetClass,
                              String instrumentRef) {
    }

    private record GrantRow(String grantId, String status, LocalDateTime expires) {
        boolean usable() {
            return "AUTHORIZED".equals(status) && expires != null
                && expires.isAfter(LocalDateTime.now(ZoneOffset.UTC));
        }
    }
}