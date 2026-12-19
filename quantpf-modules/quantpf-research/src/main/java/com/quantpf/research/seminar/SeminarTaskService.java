package com.quantpf.research.seminar;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.ta.SeminarTaBatchService;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.satoken.utils.LoginHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.quantpf.research.seminar.SeminarErrors.*;
import static com.quantpf.research.seminar.SeminarInputPolicy.*;
import static com.quantpf.research.seminar.SeminarModels.*;

/** Local persisted lifecycle. Staff permissions do not override resource ownership. */
@Service
public class SeminarTaskService {
    private static final Logger LOG = LoggerFactory.getLogger(SeminarTaskService.class);
    private static final String TASK = "quantpf_research_seminar_task";
    private static final String SCOPE = " AND owner_id=? AND data_scope='PRIVATE' AND team_scope_id IS NULL AND dept_scope_id IS NULL";
    /**
     * PCode 投影：取该任务最近一个 TA 批次的 pcode。
     *
     * <p>契约上 PCode 等于 {@code task_code}（本系统生成），但验收合成批次可能与
     * {@code task_code} 不等，故以批次表的实际值为准；无批次时为 NULL。</p>
     */
    private static final String PCODE_COLUMN = "(SELECT b.pcode FROM quantpf_research_seminar_ta_batch b WHERE b.task_id="
        + TASK + ".pk_id ORDER BY b.create_time DESC,b.pk_id DESC LIMIT 1) AS pcode";
    /** TASCode 投影：该任务下全部标的作用域内的 TASCode 去重合并（TA 生成，本系统只保存）。 */
    private static final String TAS_CODE_COLUMN = "(SELECT GROUP_CONCAT(DISTINCT s.tas_code ORDER BY s.tas_code SEPARATOR ',') "
        + "FROM quantpf_research_seminar_subject s WHERE s.task_id=" + TASK + ".pk_id AND s.tas_code IS NOT NULL) AS tas_codes";
    /** TA 回填统计投影：已推送（落 TASCode）/ 已回写（ta_status='DONE'）/ 失败（ta_status='FAILED'）/ 报告齐全（DONE 且 REPORT 可用+校验通过）标的数。 */
    private static final String TA_PROGRESS_COLUMNS = "(SELECT COUNT(*) FROM quantpf_research_seminar_subject s WHERE s.task_id="
        + TASK + ".pk_id AND s.tas_code IS NOT NULL) AS ta_pushed,"
        + "(SELECT COUNT(*) FROM quantpf_research_seminar_subject s WHERE s.task_id="
        + TASK + ".pk_id AND s.ta_status='DONE') AS ta_written,"
        + "(SELECT COUNT(*) FROM quantpf_research_seminar_subject s WHERE s.task_id="
        + TASK + ".pk_id AND s.ta_status='FAILED') AS ta_failed,"
        + "(SELECT COUNT(DISTINCT s.tas_code) FROM quantpf_research_seminar_subject s WHERE s.task_id="
        + TASK + ".pk_id AND s.tas_code IS NOT NULL AND s.ta_status='DONE' AND EXISTS ("
        + "SELECT 1 FROM quantpf_research_seminar_artifact a WHERE a.task_id=s.task_id AND a.tas_code=s.tas_code "
        + "AND a.kind='REPORT' AND a.state='AVAILABLE' AND a.validation_state='PASSED')) AS ta_report_done";
    private static final String SUMMARY = "pk_id,task_code,owner_id,data_scope,title,status,preparation_status,outcome,research_period,research_profile_code,row_version,del_flag,create_time,update_time,"
        + PCODE_COLUMN + "," + TAS_CODE_COLUMN + "," + TA_PROGRESS_COLUMNS;
    private static final String DETAIL = SUMMARY + ",draft_input,frozen_input_hash,current_snapshot_id,submitted_at,preparation_started_at,preparation_finished_at,finished_at,archived_at,deleted_at,deleted_by,delete_reason,missing_reason,result_summary,status_before_delete,external_research_allowed";
    private static final String EXTERNAL_DISPATCH = "(EXISTS (SELECT 1 FROM quantpf_research_market_capability c WHERE c.market_code='CN_STOCK' " +
        "AND c.asset_class='STOCK' AND c.capability_code='EXTERNAL_RESEARCH' AND c.enabled=1) " +
        "AND EXISTS (SELECT 1 FROM quantpf_research_seminar_snapshot s WHERE s.pk_id=" + TASK + ".current_snapshot_id " +
        "AND s.task_id=" + TASK + ".pk_id AND s.expires_at>UTC_TIMESTAMP(3) " +
        "AND s.external_grant_id IS NOT NULL AND s.grant_expires_at>UTC_TIMESTAMP(3) " +
        "AND s.grant_environment IS NOT NULL AND s.grant_provider IS NOT NULL AND s.grant_principal IS NOT NULL) " +
        "AND " + TASK + ".external_research_allowed=1) AS external_dispatch_grant";
    private static final String DETAIL_COLUMNS = DETAIL + "," + EXTERNAL_DISPATCH;

    /**
     * subject 列表投影列（阶段 2 追加 TA 三列）。
     *
     * <p>列序必须与 {@link SeminarModels.Subject} 的分量顺序一一对应：
     * 前 12 列保持既有顺序不动，TA 三列固定追加在末尾。</p>
     */
    static final String SUBJECT_COLUMNS = "pk_id,market_code,asset_class,venue_code,symbol,instrument_pk_id,"
        + "display_name,resolution_status,resolution_reason,screening_status,screening_reason,freeze_snapshot_id,"
        + "tas_code,ta_status,ta_updated_at";
    private static final String CAS = " WHERE pk_id=?" + SCOPE + " AND del_flag=? AND status=? AND row_version=?";
    private static final DateTimeFormatter BUCKET = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.ROOT)
        .withZone(ZoneId.of("Asia/Shanghai"));
    private static final String TABLE_ATTEMPT = "quantpf_research_seminar_preparation_attempt";
    private static final List<String> DELETABLE = List.of("DRAFT", "FINISHED", "ARCHIVED");
    private static final String VENUES = "'SSE','SH','XSHG','SZSE','SZ','XSHE','BSE','BJ','XBSE'";
    private final JdbcTemplate jdbc;
    private final ResearchMessageServiceReferenceAdapter messageReferences;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final Snowflake snowflake;
    private final ResearchReferenceService reference;
    private final SeminarLocalMarketData marketData;
    private final SeminarFactorEvaluator factors;
    private final SeminarDispatchQueue dispatchQueue;
    private final SeminarTaBatchService taBatch;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public SeminarTaskService(JdbcTemplate jdbc, Snowflake snowflake, ResearchReferenceService reference,
                              PlatformTransactionManager transactionManager, SeminarLocalMarketData marketData, SeminarFactorEvaluator factors,
                              SeminarDispatchQueue dispatchQueue, SeminarTaBatchService taBatch) {
        this.jdbc = jdbc;
        this.messageReferences = new ResearchMessageServiceReferenceAdapter(jdbc);
        this.marketData = marketData;
        this.factors = factors;
        this.dispatchQueue = dispatchQueue;
        this.taBatch = taBatch;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.snowflake = snowflake;
        this.reference = reference;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public PageResult<Summary> page(Integer pageNum, Integer pageSize, String keyword, String status, boolean deleted) {
        return page(pageNum, pageSize, keyword, status, deleted, null);
    }

    @Transactional(readOnly = true)
    public PageResult<Summary> page(Integer pageNum, Integer pageSize, String keyword, String status, boolean deleted,
                                    String taskCode) {
        var page = window(pageNum, pageSize);
        if (deleted) StpUtil.checkPermission("quant:research:seminar:restore");
        long actor = actor();
        String query = text(keyword, 255, false, "keyword");
        String state = text(status, 16, false, "status");
        if (state != null) {
            try { Status.valueOf(state); } catch (IllegalArgumentException ex) { throw unknownEnum("status"); }
        }
        var criteria = new StringBuilder(" WHERE del_flag=?" + SCOPE);
        var params = new ArrayList<Object>(List.of(deleted, actor));
        if (state != null) {
            criteria.append(" AND status=?");
            params.add(state);
        }
        if (query != null) {
            criteria.append(" AND (title LIKE ? ESCAPE '!' OR task_code=?)");
            params.add("%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
            params.add(query);
        }
        String code = text(taskCode, 64, false, "taskCode");
        if (code != null) {
            // 任务编号 / PCode / TASCode 三个编码之间 OR：任一命中即返回。
            criteria.append(" AND (task_code LIKE ? ESCAPE '!'"
                + " OR EXISTS (SELECT 1 FROM quantpf_research_seminar_ta_batch b WHERE b.task_id=" + TASK
                + ".pk_id AND b.pcode LIKE ? ESCAPE '!')"
                + " OR EXISTS (SELECT 1 FROM quantpf_research_seminar_subject s WHERE s.task_id=" + TASK
                + ".pk_id AND s.tas_code LIKE ? ESCAPE '!'))");
            String like = "%" + code.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }
        long total = count("SELECT COUNT(*) FROM " + TASK + criteria, params.toArray());
        params.add(page.size()); params.add(page.offset());
        var rows = jdbc.query("SELECT " + SUMMARY + " FROM " + TASK + criteria
            + " ORDER BY create_time DESC,pk_id DESC LIMIT ? OFFSET ?", (rs, n) -> summary(rs), params.toArray());
        return PageResult.build(rows, total);
    }

    public Detail get(String taskId, boolean deleted) {
        if (deleted) StpUtil.checkPermission("quant:research:seminar:restore");
        return detail(task(id(taskId), actor(), deleted, false));
    }

    @Transactional
    public Detail create(Draft draft) {
        if (draft == null) throw invalid("body");
        if (draft.expectedVersion() != null) throw invalid("expectedVersion");
        String title = text(draft.title(), 255, true, "title");
        Input input = input(draft.input());
        return insert(actor(), title, input, "CREATE", null, null);
    }

    @Transactional
    public Detail update(String taskId, Draft draft) {
        if (draft == null) throw invalid("body");
        long id = id(taskId), actor = actor(), expected = version(draft.expectedVersion());
        String title = text(draft.title(), 255, true, "title");
        Input input = input(draft.input());
        var old = checked(id, actor, false, expected);
        if (!"DRAFT".equals(old.summary().status())) throw state();
        String encoded = encode(input);
        cas(old, actor, "title=?,requirements=?,research_period=?,research_profile_code=?,draft_input=?,max_subject_count=?",
            title, input.researchQuestion(), input.researchPeriod(), input.profile(), encoded, input.options().maxSubjects());
        audit(id, actor, "UPDATE", "SUCCESS", Map.of("titleHashBefore", hash(old.summary().title()), "titleHashAfter", hash(title),
            "inputHashBefore", hash(encode(decode(old.inputJson()))), "inputHashAfter", hash(encoded),
            "expectedVersion", expected, "rowVersion", expected + 1));
        return detail(task(id, actor, false, false));
    }

    @Transactional
    public Detail delete(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, true);
        var old = checked(id, actor, false, expected);
        if (!DELETABLE.contains(old.summary().status())) throw state();
        requireNoOutstandingExecution(id);
        cas(old, actor, "del_flag=1,status_before_delete=status,deleted_by=?,deleted_at=UTC_TIMESTAMP(3),delete_reason=?", actor, reason);
        return recordMutation(id, actor, old, true, "DELETE", reason);
    }

    @Transactional
    public Detail restore(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, true);
        var old = checked(id, actor, true, expected);
        if (!DELETABLE.contains(old.summary().status()) || !Objects.equals(old.summary().status(), old.statusBeforeDelete())) throw state();
        requireNoOutstandingExecution(id);
        cas(old, actor, "del_flag=0,status_before_delete=NULL,deleted_by=NULL,deleted_at=NULL,delete_reason=NULL");
        return recordMutation(id, actor, old, false, "RESTORE", reason);
    }

    @Transactional
    public Detail archive(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, true);
        var old = checked(id, actor, false, expected);
        if ("ARCHIVED".equals(old.summary().status())) return detail(old);
        if (!"FINISHED".equals(old.summary().status())) throw state();
        requireNoOutstandingExecution(id);
        cas(old, actor, "status='ARCHIVED',archived_at=GREATEST(UTC_TIMESTAMP(3),finished_at)");
        return recordMutation(id, actor, old, false, "ARCHIVE", reason);
    }

    @Transactional
    public Detail copy(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, false);
        // Lock and check the source revision. Copy does not alter the source or copy its execution/provenance.
        var source = checked(id, actor, false, expected);
        Input input = input(decode(source.inputJson()));
        return insert(actor, source.summary().title(), input, "COPY", source.summary(), reason);
    }

    /** Local synchronous preparation: commit intent first, evaluate gates outside the write transaction,
     * then persist the real failure behind the captured row-version fence. No async receipt or READY is claimed. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NEVER)
    public Detail prepare(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, false);
        Preparation work = Objects.requireNonNull(transactions.execute(tx -> beginPreparation(id, actor, expected, reason)));
        PreparationResult result;
        try {
            result = evaluate(work);
        } catch (org.springframework.dao.DataAccessException ex) {
            LOG.warn("Seminar preparation data access failed taskId={} attemptId={} error={}", id, work.attemptId(), ex.getClass().getSimpleName());
            result = failed("MARKET_DATA", "LOCAL_DATA_UNAVAILABLE", "本地点时或标的台账不可用");
        }
        PreparationResult outcome = result;
        try {
            return Objects.requireNonNull(transactions.execute(tx -> finishPreparation(id, actor, work, outcome)));
        } catch (org.springframework.dao.DataAccessException ex) {
            LOG.warn("Seminar snapshot persistence failed taskId={} attemptId={} error={}", id, work.attemptId(), ex.getClass().getSimpleName());
            return Objects.requireNonNull(transactions.execute(tx -> finishPreparation(id, actor, work,
                failed("MARKET_DATA", "SNAPSHOT_PERSISTENCE_FAILED", "不能持久化正式准备快照"))));
        }
    }

    private Preparation beginPreparation(long id, long actor, long expected, String reason) {
        var old = checked(id, actor, false, expected);
        boolean first = "DRAFT".equals(old.summary().status());
        if (!first && !("PREPARING".equals(old.summary().status()) && "FAILED".equals(old.summary().preparationStatus()))) {
            throw state();
        }
        Input input = input(decode(old.inputJson()));
        String hash = hash(encode(new FrozenIntent(old.summary().title(), input)));
        if (!first && !Objects.equals(hash, old.frozenHash())) throw state();
        long attemptNumber = count("SELECT COALESCE(MAX(attempt_no),0)+1 FROM " + TABLE_ATTEMPT + " WHERE task_id=?", id);
        if (attemptNumber > Integer.MAX_VALUE) throw state();
        long attemptId = snowflake.nextId();
        LocalDateTime started = jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class);
        cas(old, actor, "status='PREPARING',preparation_status='RUNNING',frozen_input_hash=?,submitted_at=COALESCE(submitted_at,?),"
            + "preparation_started_at=?,preparation_finished_at=NULL,missing_reason=NULL", hash, started, started);
        one(jdbc.update("""
            INSERT INTO quantpf_research_seminar_preparation_attempt
            (pk_id,task_id,attempt_no,status,started_at,create_by,create_time,update_by,update_time,remark)
            VALUES (?,?,?,'RUNNING',?,?,?, ?,UTC_TIMESTAMP(3),'local-sync-v1')
            """, attemptId, id, attemptNumber, started, actor, started, actor));
        var params = new LinkedHashMap<String, Object>();
        params.put("expectedVersion", expected); params.put("rowVersion", expected + 1);
        params.put("inputHash", hash); params.put("attemptId", Long.toString(attemptId)); params.put("attemptNo", attemptNumber);
        params.put("beforeStatus", old.summary().status()); params.put("afterStatus", "PREPARING");
        if (reason != null) params.put("reasonHash", hash(reason));
        audit(id, actor, "PREPARE_START", "SUCCESS", params);
        return new Preparation(id, actor, input, hash, attemptId, attemptNumber, expected + 1, started);
    }

    private Detail finishPreparation(long id, long actor, Preparation work, PreparationResult result) {
        var row = checked(id, actor, false, work.fence());
        if (!"PREPARING".equals(row.summary().status()) || !"RUNNING".equals(row.summary().preparationStatus())
            || !Objects.equals(work.hash(), row.frozenHash())) throw state();
        if (result.failure() == null) {
            for (PreparedSubject subject : result.subjects()) {
                if (!subject.feature().equals(marketData.feature(subject.candidate().instrumentId(), work.asOf(), "RESEARCH_ALLOWED"))) {
                    result = failed("AUTHORIZATION", "EVIDENCE_CHANGED", "正式快照提交前，点时证据或研究授权发生变化");
                    break;
                }
            }
        }
        if (result.failure() == null) {
            var revoked = capability("CN_STOCK", "SNAPSHOT");
            if (revoked == null && "SCREENING".equals(work.input().selectionMode())) revoked = capability("CN_STOCK", "SCREEN");
            if (revoked == null) return saveSnapshot(id, actor, row, work, result.subjects());
            result = new PreparationResult(List.of(), revoked);
        }
        PreparationFailure failure = result.failure();
        String failureSummary = failure.summary().length() > 1000 ? "部分标的未通过解析，请通过标的解析预览确认" : failure.summary();
        one(jdbc.update("""
            UPDATE quantpf_research_seminar_preparation_attempt
            SET status='FAILED',finished_at=GREATEST(UTC_TIMESTAMP(3),started_at),failure_stage=?,failure_code=?,
              failure_summary=?,update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE task_id=? AND pk_id=? AND status='RUNNING'
            """, failure.stage(), failure.code(), failureSummary, actor, id, work.attemptId()));
        cas(row, actor, "preparation_status='FAILED',preparation_finished_at=GREATEST(UTC_TIMESTAMP(3),preparation_started_at),missing_reason=?", failureSummary);
        audit(id, actor, "PREPARE_FINISH", "FAILED", Map.of("expectedVersion", work.fence(), "rowVersion", work.fence()+1,
            "inputHash", work.hash(), "attemptId", Long.toString(work.attemptId()), "attemptNo", work.attemptNumber(),
            "failureStage", failure.stage(), "failureCode", failure.code(), "failureSummaryHash", hash(failure.summary())));
        return detail(task(id, actor, false, false));
    }

    private Detail saveSnapshot(long id, long actor, TaskRow row, Preparation work, List<PreparedSubject> subjects) {
        long snapshotId = snowflake.nextId();
        long number = count("SELECT COALESCE(MAX(snapshot_no),0)+1 FROM quantpf_research_seminar_snapshot WHERE task_id=?", id);
        final String schema = "qpf.seminar-manifest.v1";
        LocalDateTime expires = work.asOf().plusHours(1);
        String manifest = encode(Map.of("schemaVersion", schema, "seminarTaskId", Long.toString(id),
            "snapshotId", Long.toString(snapshotId), "snapshotNo", number, "asOfTime", utc(work.asOf()).toString(),
            "inputHash", work.hash(), "subjects", subjects, "missing", List.of(), "expiresAt", utc(expires).toString()));
        var grant = new LinkedHashMap<String,Object>();
        grant.put("scope", "PRIVATE");
        grant.put("externalResearchAllowed", false);
        grant.put("grants", subjects.stream().map(s -> s.feature().fieldGrantId()).distinct().toList());
        if (capability("CN_STOCK", "EXTERNAL_RESEARCH") == null) {
            String externalGrant = dispatchQueue.externalGrant(json.readTree(manifest), json.valueToTree(grant));
            if (externalGrant != null) {
                grant.put("externalResearchAllowed", true);
                grant.put("externalGrantId", externalGrant);
            }
        }
        String authorization = encode(grant);
        String manifestHash = hash(manifest);
        one(jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot
            (pk_id,task_id,snapshot_no,schema_version,input_manifest,input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items,create_by,update_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,JSON_ARRAY(),?,?)
            """, snapshotId, id, number, schema, manifest, work.hash(), manifestHash, work.asOf(), expires, authorization, actor, actor));
        for (var subject : subjects) {
            var c = subject.candidate();
            boolean screened = "SCREENING".equals(work.input().selectionMode());
            one(jdbc.update("""
                INSERT INTO quantpf_research_seminar_subject
                (pk_id,task_id,subject_key,market_code,asset_class,venue_code,symbol,instrument_pk_id,display_name,resolution_status,
                 screening_status,factor_version,screening_result,freeze_snapshot_id,frozen_subject_hash,create_by,update_by)
                VALUES (?,?,?,?,?,?,?,?,?,'RESOLVED',?,?,?,?,?,?,?)
                """, id(subject.subjectId()), id, c.market()+":"+c.venue()+":"+c.symbol(), c.market(), c.assetClass(), c.venue(), c.symbol(),
                c.instrumentId(), c.displayName(), screened ? "PASS" : "PENDING", screened ? subject.feature().ruleVersion() : null,
                screened ? encode(Map.of("result", "PASS", "featureId", subject.feature().featureId())) : null,
                snapshotId, hash(encode(subject)), actor, actor));
        }
        one(jdbc.update("""
            UPDATE quantpf_research_seminar_preparation_attempt SET status='SUCCEEDED',snapshot_id=?,
              finished_at=GREATEST(UTC_TIMESTAMP(3),started_at),update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE task_id=? AND pk_id=? AND status='RUNNING'
            """, snapshotId, actor, id, work.attemptId()));
        cas(row, actor, "preparation_status='READY',current_snapshot_id=?,preparation_finished_at=GREATEST(UTC_TIMESTAMP(3),preparation_started_at)", snapshotId);
        audit(id, actor, "PREPARE_FINISH", "SUCCESS", Map.of("expectedVersion", work.fence(), "rowVersion", work.fence()+1,
            "inputHash", work.hash(), "attemptNo", work.attemptNumber(), "snapshotId", Long.toString(snapshotId),
            "manifestHash", manifestHash, "subjectCount", subjects.size()));
        return detail(task(id, actor, false, false));
    }

    @Transactional
    public Detail cancel(String taskId, Command command) {
        long id = id(taskId), actor = actor(), expected = expected(command);
        String reason = reason(command, true);
        var old = checked(id, actor, false, expected);
        if ("DISCUSSING".equals(old.summary().status())) throw unsupported("外部执行取消及对账");
        if (!"PREPARING".equals(old.summary().status())) throw state();
        requireNoOutstandingExecution(id);
        long active = count("SELECT COUNT(*) FROM " + TABLE_ATTEMPT + " WHERE task_id=? AND status IN ('PENDING','RUNNING')", id);
        if (active != 0) {
            // This also recovers local RUNNING rows left behind by a process interruption. The version fence
            // prevents a late result from overriding cancellation. Never claim a foreign worker was stopped.
            if (active != 1 || !"RUNNING".equals(old.summary().preparationStatus())) throw state();
            int cancelled = jdbc.update("""
                UPDATE quantpf_research_seminar_preparation_attempt SET status='CANCELLED',
                  finished_at=GREATEST(UTC_TIMESTAMP(3),started_at),update_by=?,update_time=UTC_TIMESTAMP(3)
                WHERE task_id=? AND status='RUNNING' AND remark='local-sync-v1'
                """, actor, id);
            if (cancelled != 1) throw unsupported("未知异步准备取消及对账");
            cas(old, actor, "status='FINISHED',outcome='CANCELLED',finished_at=UTC_TIMESTAMP(3),"
                + "preparation_status='FAILED',preparation_finished_at=GREATEST(UTC_TIMESTAMP(3),preparation_started_at)");
        } else {
            if (!List.of("FAILED", "READY").contains(old.summary().preparationStatus())) throw state();
            cas(old, actor, "status='FINISHED',outcome='CANCELLED',finished_at=UTC_TIMESTAMP(3)");
        }
        return recordMutation(id, actor, old, false, "CANCEL", reason);
    }

    @Transactional
    public Detail dispatch(String taskId, Command command) {
        long taskIdValue = id(taskId), actor = actor(), version = expected(command);
        var old = task(taskIdValue, actor, false, true);
        reason(command, false);
        var summary = old.summary();
        if ("DISCUSSING".equals(summary.status()) && version <= summary.rowVersion()
            && count("SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", taskIdValue) > 0) return detail(old);
        if (summary.rowVersion() != version) throw conflict();
        if (taBatch.isEnabled()) {
            // TA-1 批次链路（阶段 2）：1 PCode 1 批次；幂等、授权一致性与节流由批次服务负责。
            // 既有按 subject 派发分支保持原样，紧随其后。
            var created = taBatch.createBatch(taskIdValue, actor);
            if (created.created()) {
                cas(old, actor, "status='DISCUSSING',discussion_started_at=UTC_TIMESTAMP(3)");
            }
            audit(taskIdValue, actor, "DISPATCH_QUEUE", "SUCCESS", Map.of("rowVersion", version + 1,
                "batchId", Long.toString(created.batchId()), "pcode", created.pcode(),
                "contentHash", created.contentHash()));
            return detail(task(taskIdValue, actor, false, false));
        }
        if (!"PREPARING".equals(summary.status()) || !"READY".equals(summary.preparationStatus()) || old.snapshotId() == null) throw state();
        var frozen = decode(old.inputJson());
        if (capability("CN_STOCK", "EXTERNAL_RESEARCH") != null || !old.externalDispatchGrant()) throw unsupported("市场外发白名单或当前接收方的快照授权不可用");
        var target = dispatchQueue.target();
        int executions = dispatchQueue.enqueue(target, taskIdValue, id(old.snapshotId()), actor, old.frozenHash(), frozen);
        cas(old, actor, "status='DISCUSSING',discussion_started_at=UTC_TIMESTAMP(3),workflow_version=?,prompt_version=?",
            target.workflowVersion(), target.promptVersion());
        audit(taskIdValue, actor, "DISPATCH_QUEUE", "SUCCESS", Map.of("rowVersion", version+1, "executions", executions,
            "snapshotId", old.snapshotId(), "workflowVersion", target.workflowVersion()));
        return detail(task(taskIdValue, actor, false, false));
    }

    @Transactional(readOnly = true)
    public List<ScreeningRow> previewScreening(Draft draft) {
        actor();
        if (draft == null) throw invalid("body");
        Input options = input(draft.input());
        if (!"SCREENING".equals(options.selectionMode())) throw invalid("selectionMode");
        assertScreeningRules(options);
        reference.requireCapability("CN_STOCK", "STOCK", "RESOLVE");
        reference.requireCapability("CN_STOCK", "STOCK", "SCREEN");
        var asOf = jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class);
        return screen(options, Objects.requireNonNull(asOf)).stream().map(match -> new ScreeningRow(
            match.resolution().input(), match.candidate(), match.result().name(), match.feature() == null ? null : match.feature().volumePercentile().toPlainString(),
            match.candidate() == null ? "标的未唯一解析：" + match.resolution().status()
                : match.feature() == null ? "无完整的点时、行情就绪及用途授权证据" : null)).toList();
    }

    private void validateMessageRefs(List<SeminarModels.MessageRef> refs, Preparation work) {
        for (var ref : refs) messageReferences.requireAuthorized(new com.quantpf.domain.research.message.ResearchMessageModels.MessageRef(ref.messageId(),ref.versionNo()),
            work.input().markets(), work.asOf(), work.taskId(), work.actorId());
    }

    private void assertScreeningRules(Input input) {
        if (!input.markets().equals(List.of("CN_STOCK"))) throw unsupported("只有 A 股日线初筛适配器");
        if (!input.patternFilters().isEmpty()) throw unsupported("策略形态筛选仍为预留能力");
        factors.validate(input.filters());
    }

    private List<ScreenMatch> screen(Input input, LocalDateTime asOf) {
        // A bounded initial universe is explicitly chosen by the user; never pretend to have screened the whole market.
        return resolveCnStock(input.symbolInputs()).stream().map(resolution -> {
            if (!"RESOLVED".equals(resolution.status())) return new ScreenMatch(resolution, null, SeminarFactorEvaluator.Result.DEFER, null);
            Candidate candidate = resolution.candidates().getFirst();
            var feature = marketData.feature(candidate.instrumentId(), asOf, "SCREENING_ALLOWED");
            return new ScreenMatch(resolution, candidate, factors.evaluate(input.filters(), feature == null ? null : feature.volumePercentile()), feature);
        }).toList();
    }

    public List<Resolution> resolveSymbols(SymbolRequest request) {
        actor();
        if (request == null) throw invalid("body");
        var markets = markets(request.markets());
        var symbols = symbols(request.symbolInputs(), true);
        if (!markets.equals(List.of(CnStockResolveCapability.MARKET))) {
            return symbols.stream().map(symbol -> new Resolution(symbol, "UNSUPPORTED", "仅支持本地 CN_STOCK 股票台账", List.of())).toList();
        }
        reference.requireCapability(CnStockResolveCapability.MARKET, CnStockResolveCapability.ASSET, CnStockResolveCapability.USE);
        return resolveCnStock(symbols);
    }

    private PreparationResult evaluate(Preparation work) {
        Input input = work.input();
        for (String market : input.markets()) {
            var failure = capability(market, "RESOLVE");
            if (failure != null) return new PreparationResult(List.of(), failure);
        }
        if (!input.markets().equals(List.of("CN_STOCK"))) {
            return failed("SUBJECT_RESOLUTION", "MARKET_ADAPTER_UNSUPPORTED", "仅支持本地 CN_STOCK 股票台账身份解析");
        }
        if (!input.messageRefs().isEmpty()) {
            try { validateMessageRefs(input.messageRefs(), work); }
            catch (ServiceException ex) { return failed("AUTHORIZATION", "MESSAGE_AUTHORIZATION_UNSUPPORTED", ex.getMessage()); }
        }
        var snapshotFailure = capability("CN_STOCK", "SNAPSHOT");
        if (snapshotFailure != null) return new PreparationResult(List.of(), snapshotFailure);
        List<Candidate> candidates;
        if ("SCREENING".equals(input.selectionMode())) {
            var screeningFailure = capability("CN_STOCK", "SCREEN");
            if (screeningFailure != null) return new PreparationResult(List.of(), screeningFailure);
            List<ScreenMatch> matches;
            try {
                assertScreeningRules(input);
                matches = screen(input, work.asOf());
            } catch (ServiceException ex) {
                return failed("SCREENING", "SCREENING_UNAVAILABLE", ex.getMessage());
            }
            if (matches.stream().anyMatch(m -> m.result() == SeminarFactorEvaluator.Result.DEFER)) {
                return failed("SCREENING", "SCREENING_DATA_INCOMPLETE", "部分初筛标的缺少授权或已就绪的点时因子，不隐去缺失标的");
            }
            candidates = matches.stream().filter(m -> m.result() == SeminarFactorEvaluator.Result.PASS).map(ScreenMatch::candidate).toList();
            if (candidates.isEmpty() || candidates.size() > input.options().maxSubjects()) {
                return failed("SCREENING", "SCREENING_SUBJECT_COUNT", "初筛无命中或超过最大标的数；请在新草稿中调整条件");
            }
        } else {
            if (input.symbolInputs().isEmpty()) return failed("SUBJECT_RESOLUTION", "MISSING_SYMBOLS", "准备前至少需要一个研究标的");
            List<Resolution> result = resolveCnStock(input.symbolInputs());
            List<String> unavailable = result.stream().filter(r -> !"RESOLVED".equals(r.status()))
                .map(r -> r.input() + ":" + r.status()).toList();
            if (!unavailable.isEmpty()) return failed("SUBJECT_RESOLUTION", "SYMBOL_RESOLUTION_FAILED", "需确认的标的：" + String.join(", ", unavailable));
            candidates = result.stream().map(r -> r.candidates().getFirst()).toList();
        }
        if (candidates.stream().map(Candidate::instrumentId).distinct().count() != candidates.size()) {
            return failed("SUBJECT_RESOLUTION", "DUPLICATE_IDENTITY", "多个输入对应同一个标的，请去重后复制或重新创建");
        }
        var subjects = new ArrayList<PreparedSubject>();
        for (Candidate candidate : candidates) {
            var feature = marketData.feature(candidate.instrumentId(), work.asOf(), "RESEARCH_ALLOWED");
            if (feature == null) return failed("MARKET_DATA", "AUTHORIZED_CONTEXT_UNAVAILABLE", "缺少可用的授权点时证据：" + candidate.venue() + ":" + candidate.symbol());
            subjects.add(new PreparedSubject(Long.toString(snowflake.nextId()), candidate, feature));
        }
        return new PreparationResult(List.copyOf(subjects), null);
    }

    private static PreparationResult failed(String stage, String code, String summary) {
        return new PreparationResult(List.of(), new PreparationFailure(stage, code, summary));
    }

    private PreparationFailure capability(String market, String action) {
        try {
            reference.requireCapability(market, asset(market), action);
            return null;
        } catch (ServiceException ex) {
            if (Integer.valueOf(503).equals(ex.getCode())) {
                return new PreparationFailure("CAPABILITY_GATE", "REFERENCE_DATA_UNAVAILABLE",
                    capabilityHint(market, action, "REFERENCE_DATA_UNAVAILABLE"));
            }
            // 2026-12-16 WP0：区分“未开通”与“已开通但服务端适配器未就绪”，避免把管理员引到无法修复的提示。
            String message = ex.getMessage() == null ? "" : ex.getMessage();
            String kind = "MARKET_CAPABILITY_DISABLED";
            if (message.contains("ADAPTER_UNSUPPORTED") || message.contains("ADAPTER_SUPPORT_UNAVAILABLE")) {
                kind = "ADAPTER_UNAVAILABLE";
            } else if (message.contains("POLICY_DISABLED")) {
                kind = "POLICY_DISABLED";
            } else if (message.contains("NOT_REGISTERED")) {
                kind = "NOT_REGISTERED";
            }
            return new PreparationFailure("CAPABILITY_GATE", "MARKET_CAPABILITY_DISABLED",
                capabilityHint(market, action, kind));
        }
    }

    private List<Resolution> resolveCnStock(List<String> symbols) {
        var identities = symbols.stream().map(SeminarTaskService::identity).toList();
        var keys = identities.stream().filter(Objects::nonNull).flatMap(i -> i.keys().stream()).distinct().toList();
        List<Candidate> ledger = keys.isEmpty() ? List.of() : namedJdbc.query("""
            SELECT pk_id,instrument_code,exchange_code,instrument_name,currency
            FROM quantpf_instrument WHERE instrument_code IN (:keys) AND product_type='STOCK' AND status='ACTIVE'
              AND exchange_code IN (%s)
            ORDER BY exchange_code,instrument_code,pk_id
            """.formatted(VENUES), Map.of("keys", keys), (r, n) -> new Candidate(num(r, 1), "CN_STOCK", "STOCK",
            venue(r.getString(3)), r.getString(2).toUpperCase(Locale.ROOT), r.getString(4), r.getString(5)));
        List<Resolution> results = new ArrayList<>();
        for (int n = 0; n < symbols.size(); n++) {
            Identity identity = identities.get(n);
            if (identity == null) {
                results.add(new Resolution(symbols.get(n), "UNSUPPORTED", "请输入六位股票代码或 SSE:/SZSE:/BSE: 交易所前缀", List.of()));
                continue;
            }
            var candidates = ledger.stream().filter(c -> c.venue() != null
                && c.symbol().matches(identity.code() + "(?:\\." + suffix(c.venue()) + ")?")
                && (identity.venue() == null || identity.venue().equals(c.venue()))).toList();
            String status = candidates.isEmpty() ? "UNRESOLVED" : candidates.size() > 1 ? "AMBIGUOUS" : "RESOLVED";
            String reason = candidates.isEmpty() ? "台账未找到有效且符合范围的股票" : candidates.size() > 1 ? "标识不唯一，请确认交易所或台账记录" : null;
            results.add(new Resolution(symbols.get(n), status, reason, candidates));
        }
        return List.copyOf(results);
    }

    private static Identity identity(String input) {
        if (!input.matches("(?:[A-Z]{2,4}:)?[0-9]{6}(?:\\.(?:SH|SZ|BJ))?")) return null;
        String code = input;
        String venue = null;
        int colon = code.indexOf(':');
        if (colon >= 0) {
            venue = venue(code.substring(0, colon));
            if (venue == null) return null;
            code = code.substring(colon + 1);
        }
        if (code.length() > 6) {
            String suffixVenue = venue(code.substring(7));
            if (venue != null && !venue.equals(suffixVenue)) return null;
            venue = suffixVenue;
            code = code.substring(0, 6);
        }
        return new Identity(code, venue);
    }

    private static String venue(String code) {
        if (code == null) return null;
        return switch (code.toUpperCase(Locale.ROOT)) {
            case "SSE", "SH", "XSHG" -> "SSE";
            case "SZSE", "SZ", "XSHE" -> "SZSE";
            case "BSE", "BJ", "XBSE" -> "BSE";
            default -> null;
        };
    }

    private static String suffix(String venue) {
        return switch (venue) { case "SSE" -> "SH"; case "SZSE" -> "SZ"; case "BSE" -> "BJ"; default -> throw new IllegalArgumentException(); };
    }

    /** 能力门禁失败提示：按失败码区分“未获许可”与“参考数据不可用”，用业务语言并给出处理指引（替代旧的编码拼接提示）。 */
    private static String capabilityHint(String market, String action, String failure) {
        String marketName = switch (market) {
            case "CN_STOCK" -> "中国内地股票";
            case "US_STOCK" -> "美股";
            case "CN_FUTURES" -> "国内期货";
            case "GLOBAL_FUTURES" -> "海外期货";
            case "FOREX" -> "外汇";
            case "GOLD" -> "黄金";
            case "ETF" -> "ETF";
            default -> market;
        };
        String actionName = switch (action) {
            case "SNAPSHOT" -> "盘口快照";
            case "SCREEN" -> "初筛选股";
            case "RESOLVE" -> "标的解析";
            case "EXTERNAL_RESEARCH" -> "外部研判";
            default -> action;
        };
        if ("REFERENCE_DATA_UNAVAILABLE".equals(failure)) {
            return "所选市场「" + marketName + "」的「" + actionName + "」参考数据暂不可用：请先在 基础配置→市场能力配置 中确认参考数据/数据源配置后重试";
        }
        if ("ADAPTER_UNAVAILABLE".equals(failure)) {
            return "所选市场「" + marketName + "」的「" + actionName + "」数据能力已开通，但服务端适配器尚未配置/未就绪：请联系管理员检查该数据能力的接口配置后重试";
        }
        if ("POLICY_DISABLED".equals(failure)) {
            return "所选市场「" + marketName + "」的「" + actionName + "」数据能力未开通（未获许可）：请在 基础配置→市场能力配置→「研究取数能力（白名单）」中开通该能力后重试";
        }
        if ("NOT_REGISTERED".equals(failure)) {
            return "所选市场「" + marketName + "」的「" + actionName + "」数据能力未登记：请联系管理员";
        }
        return "所选市场「" + marketName + "」尚未开通「" + actionName + "」数据能力（未获许可）：请在 基础配置→市场能力配置→「研究取数能力（白名单）」中开通该能力后重试";
    }

    private static String asset(String market) {
        return switch (Market.valueOf(market)) {
            case CN_STOCK, US_STOCK -> "STOCK";
            case CN_FUTURES, GLOBAL_FUTURES -> "FUTURES";
            case FOREX -> "FOREX";
            case GOLD -> "SPOT";
            case ETF -> "FUND";
        };
    }

    @Transactional(readOnly = true)
    public PageResult<Subject> subjects(String id, Integer page, Integer size) {
        return children(id, page, size, "quantpf_research_seminar_subject", SUBJECT_COLUMNS, "",
            (r, n) -> new Subject(num(r,1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), num(r,6),
                r.getString(7), r.getString(8), r.getString(9), r.getString(10), r.getString(11), num(r,12),
                r.getString(13), r.getString(14), utc(r,15)));
    }

    @Transactional(readOnly = true)
    public PageResult<Snapshot> snapshots(String id, Integer page, Integer size) {
        return children(id, page, size, "quantpf_research_seminar_snapshot",
            "pk_id,snapshot_no,schema_version,input_hash,manifest_hash,as_of,expires_at,create_time", "",
            (r,n) -> new Snapshot(num(r,1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5),utc(r,6),utc(r,7),utc(r,8)));
    }

    @Transactional(readOnly = true)
    public PageResult<Attempt> attempts(String id, Integer page, Integer size) {
        return children(id, page, size, TABLE_ATTEMPT,
            "pk_id,attempt_no,status,snapshot_id,started_at,finished_at,failure_stage,failure_code,failure_summary,create_time", "",
            (r,n) -> new Attempt(num(r,1),r.getInt(2),r.getString(3),num(r,4),utc(r,5),utc(r,6),r.getString(7),r.getString(8),r.getString(9),utc(r,10)));
    }

    @Transactional(readOnly = true)
    public PageResult<Execution> executions(String id, Integer page, Integer size) {
        return children(id, page, size, "quantpf_research_seminar_execution",
            "pk_id,snapshot_id,subject_id,attempt_no,status,deadline_at,accepted_at,started_at,finished_at,error_code", "",
            (r,n) -> new Execution(num(r,1),num(r,2),num(r,3),r.getInt(4),r.getString(5),utc(r,6),utc(r,7),utc(r,8),utc(r,9),r.getString(10)));
    }

    @Transactional(readOnly = true)
    public PageResult<Artifact> artifacts(String id, Integer page, Integer size) {
        return children(id, page, size, "quantpf_research_seminar_artifact",
            "pk_id,execution_id,kind,external_report_id,artifact_version,state,validation_state,brief_message_pk_id,received_at,available_at,human_review_state,tas_code",
            " AND kind IN ('REPORT','BRIEF')",
            (r,n) -> new Artifact(num(r,1),num(r,2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),num(r,8),utc(r,9),utc(r,10),r.getString(11),r.getString(12)));
    }

    private <T> PageResult<T> children(String taskId, Integer pageNum, Integer pageSize,
                                       String table, String columns, String extra, RowMapper<T> mapper) {
        long id = id(taskId);
        task(id, actor(), false, false);
        var page = window(pageNum, pageSize);
        String where = " FROM " + table + " WHERE task_id=?" + extra;
        var rows = jdbc.query("SELECT " + columns + where + " ORDER BY create_time DESC,pk_id DESC LIMIT ? OFFSET ?",
            mapper, id, page.size(), page.offset());
        return PageResult.build(rows, count("SELECT COUNT(*)" + where, id));
    }

    private Detail insert(long actor, String title, Input input, String action, Summary source, String reason) {
        String code = issueCode(actor);
        String payload = encode(input);
        long id = snowflake.nextId();
        one(jdbc.update("""
            INSERT INTO quantpf_research_seminar_task
            (pk_id,task_code,owner_id,data_scope,title,requirements,research_period,research_profile_code,
             research_profile_version,workflow_version,prompt_version,draft_input,max_subject_count,
             status,preparation_status,row_version,del_flag,create_by,create_time,update_by,update_time)
            VALUES (?,?,?,'PRIVATE',?,?,?,?,'local-v1','not-configured','not-configured',?,?,'DRAFT','PENDING',0,0,
             ?,UTC_TIMESTAMP(3),?,UTC_TIMESTAMP(3))
            """, id, code, actor, title, input.researchQuestion(), input.researchPeriod(), input.profile(), payload,
            input.options().maxSubjects(), actor, actor));
        var params = new LinkedHashMap<String, Object>();
        params.put("code", code); params.put("titleHash", hash(title)); params.put("inputHash", hash(payload));
        params.put("afterStatus", "DRAFT"); params.put("rowVersion", 0);
        if (source != null) { params.put("sourceId", source.id()); params.put("expectedSourceVersion", source.rowVersion()); }
        if (reason != null) params.put("reasonHash", hash(reason));
        audit(id, actor, action, "SUCCESS", params);
        return detail(task(id, actor, false, false));
    }

    /** InnoDB locks the minute bucket through insert, select/advance and task/audit commit. */
    private String issueCode(long actor) {
        String minute = BUCKET.format(Instant.now());
        jdbc.update("""
            INSERT INTO quantpf_research_code_sequence (pk_id,business_type,minute_bucket,`last_value`,create_by,update_by)
            VALUES (?,'SEMINAR_TASK',?,LAST_INSERT_ID(1),?,?)
            ON DUPLICATE KEY UPDATE
              `last_value`=IF(`last_value`<9999999,LAST_INSERT_ID(`last_value`+1),`last_value`+LAST_INSERT_ID(0)),
              update_by=?,update_time=UTC_TIMESTAMP(3)
            """, snowflake.nextId(), minute, actor, actor, actor);
        Long next = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if (next == null || next <= 0 || next > 9_999_999) throw new ServiceException("研讨任务分钟编码已用尽", CODE_CAPACITY);
        return minute + String.format(Locale.ROOT, "%07d", next);
    }

    private TaskRow checked(long id, long actor, boolean deleted, long expected) {
        var row = task(id, actor, deleted, true);
        if (row.summary().rowVersion() != expected) throw conflict();
        return row;
    }

    private TaskRow task(long id, long actor, boolean deleted, boolean lock) {
        var list = jdbc.query("SELECT " + DETAIL_COLUMNS + " FROM " + TASK + " WHERE pk_id=? AND del_flag=?" + SCOPE + (lock ? " FOR UPDATE" : ""),
            (rs, n) -> new TaskRow(summary(rs), rs.getString("draft_input"), rs.getString("frozen_input_hash"),
                num(rs,"current_snapshot_id"), utc(rs,"submitted_at"), utc(rs,"preparation_started_at"), utc(rs,"preparation_finished_at"),
                utc(rs,"finished_at"), utc(rs,"archived_at"), utc(rs,"deleted_at"), num(rs,"deleted_by"), rs.getString("delete_reason"),
                rs.getString("missing_reason"), rs.getString("result_summary"), rs.getString("status_before_delete"), rs.getBoolean("external_dispatch_grant")), id, deleted, actor);
        if (list.size() != 1) throw notFound();
        return list.getFirst();
    }

    private void requireNoOutstandingExecution(long id) {
        if (count("""
            SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=? AND status NOT IN
            ('PARTIAL','SUCCEEDED','FAILED','CANCELLED','EXPIRED')
            """, id) != 0) throw state();
    }

    private void cas(TaskRow old, long actor, String setters, Object... values) {
        var params = new ArrayList<Object>(java.util.Arrays.asList(values));
        var row = old.summary();
        params.add(actor); params.add(id(row.id())); params.add(actor); params.add(row.deleted());
        params.add(row.status()); params.add(row.rowVersion());
        if (jdbc.update("UPDATE " + TASK + " SET " + setters + ",row_version=row_version+1,update_by=?,update_time=UTC_TIMESTAMP(3)" + CAS,
            params.toArray()) != 1) throw conflict();
    }

    private Detail recordMutation(long id, long actor, TaskRow old, boolean deleted, String action, String reason) {
        var current = task(id, actor, deleted, false);
        var before = old.summary(); var after = current.summary();
        audit(id, actor, action, "SUCCESS", Map.of("reasonHash", hash(reason), "expectedVersion", before.rowVersion(), "rowVersion", after.rowVersion(),
            "beforeStatus", before.status(), "afterStatus", after.status(), "beforeDeleted", before.deleted(), "afterDeleted", after.deleted()));
        return detail(current);
    }

    private void audit(long id, long actor, String action, String result, Map<String, ?> params) {
        one(jdbc.update("""
            INSERT INTO quantpf_audit_record (request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
            VALUES (?,?,?,'SEMINAR_TASK',?,?,?,UTC_TIMESTAMP(6))
            """, Long.toString(snowflake.nextId()), Long.toString(actor), "seminar." + action.toLowerCase(Locale.ROOT),
            Long.toString(id), result, encode(params)));
    }

    private static Summary summary(ResultSet rs) throws SQLException {
        return new Summary(num(rs,"pk_id"),num(rs,"task_code"),rs.getString("pcode"),rs.getString("tas_codes"),
            num(rs,"owner_id"),rs.getString("data_scope"),rs.getString("title"),
            rs.getString("status"),rs.getString("preparation_status"),rs.getString("outcome"),rs.getString("research_period"),
            rs.getString("research_profile_code"),rs.getLong("row_version"),rs.getBoolean("del_flag"),utc(rs,"create_time"),utc(rs,"update_time"),
            rs.getLong("ta_pushed"),rs.getLong("ta_written"),rs.getLong("ta_failed"),rs.getLong("ta_report_done"));
    }

    private Detail detail(TaskRow row) {
        return new Detail(row.summary(),decode(row.inputJson()),row.frozenHash(),row.snapshotId(),row.submitted(),row.prepStart(),
            row.prepFinish(),row.finished(),row.archived(),row.deletedAt(),row.deletedBy(),row.deleteReason(),row.missingReason(),row.resultSummary(),row.externalDispatchGrant());
    }

    private String encode(Object object) { return json.writeValueAsString(object); }
    private Input decode(String input) { return json.readValue(input, Input.class); }
    private static String hash(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private long count(String sql, Object... args) {
        return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, args));
    }
    private static void one(int rows) {
        if (rows != 1) throw new IllegalStateException("研讨持久化受影响行数异常");
    }
    private static long actor() {
        var user = LoginHelper.getLoginUser();
        if (user == null || user.getUserId() == null || user.getUserId() <= 0) {
            throw new ServiceException("请登录后再访问研讨任务", 401);
        }
        return user.getUserId();
    }
    private static long expected(Command command) { return version(command == null ? null : command.expectedVersion()); }
    private static String reason(Command command, boolean required) { return text(command.reason(), 500, required, "reason"); }
    private static Window window(Integer page, Integer size) {
        int p = page == null ? 1 : page, s = size == null ? 10 : size;
        if (p < 1 || p > 1_000_000 || s < 1 || s > 100) throw invalid("pageNum/pageSize");
        return new Window(s, (p - 1L) * s);
    }
    private static String num(ResultSet r, int index) throws SQLException { return r.getString(index); }
    private static String num(ResultSet r, String name) throws SQLException { return r.getString(name); }
    private static Instant utc(ResultSet r, int index) throws SQLException { return utc(r.getObject(index, LocalDateTime.class)); }
    private static Instant utc(ResultSet r, String name) throws SQLException { return utc(r.getObject(name, LocalDateTime.class)); }
    private static Instant utc(LocalDateTime dt) { return dt == null ? null : dt.toInstant(ZoneOffset.UTC); }

    private record Window(int size, long offset) {}
    private record Identity(String code, String venue) {
        List<String> keys() { return venue == null ? List.of(code, code+".SH", code+".SZ", code+".BJ") : List.of(code, code+"."+suffix(venue)); }
    }
    private record FrozenIntent(String title, Input input) {}
    private record Preparation(long taskId, long actorId, Input input, String hash, long attemptId, long attemptNumber, long fence, LocalDateTime asOf) {}
    private record PreparationFailure(String stage, String code, String summary) {}
    private record PreparationResult(List<PreparedSubject> subjects, PreparationFailure failure) {}
    private record PreparedSubject(String subjectId, Candidate candidate, SeminarLocalMarketData.Feature feature) {}
    private record ScreenMatch(Resolution resolution, Candidate candidate, SeminarFactorEvaluator.Result result, SeminarLocalMarketData.Feature feature) {}
    private record TaskRow(Summary summary, String inputJson, String frozenHash, String snapshotId, Instant submitted,
                           Instant prepStart, Instant prepFinish, Instant finished, Instant archived, Instant deletedAt,
                           String deletedBy, String deleteReason, String missingReason, String resultSummary, String statusBeforeDelete,
                           boolean externalDispatchGrant) {}
}
