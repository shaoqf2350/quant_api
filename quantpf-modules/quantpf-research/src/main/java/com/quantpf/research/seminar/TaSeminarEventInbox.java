package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PS-2 入站回执（4C-1：只写 {@code integration_inbox}，不推进任何业务表）。
 *
 * <p>幂等键 {@code (environment, provider, service_principal, event_id)}，取自<b>已验签的 caller</b>，
 * 不信 body 自报值。内容比对用规范化 JSON 的 SHA-256（TA 重投时字段顺序可能变），
 * 不用 {@code raw_body_hash}（那只用于验签与 nonce 绑定）。</p>
 *
 * <p>202 三态与 inbox.status 是两套枚举，映射固定：
 * {@code ACCEPTED→PENDING}（+{@code next_retry_at}）、
 * {@code IGNORED_STALE→SENT}+{@code processing_result='IGNORED_STALE'}（+{@code processed_at}）、
 * {@code QUARANTINED→QUARANTINED}（+{@code quarantined_at}/{@code last_error_code}）。</p>
 */
@Service
public class TaSeminarEventInbox {

    private static final Logger LOG = LoggerFactory.getLogger(TaSeminarEventInbox.class);

    /** 契约三态。 */
    public static final String ACCEPTED = "ACCEPTED";
    public static final String IGNORED_STALE = "IGNORED_STALE";
    public static final String QUARANTINED = "QUARANTINED";

    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public TaSeminarEventInbox(JdbcTemplate jdbc, Snowflake ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 已验签的调用方身份（全部来自 key 材料，不来自 body）。
     *
     * @param environment   环境
     * @param provider      提供方
     * @param principal     服务主体
     * @param keyId         密钥标识
     * @param signedAt      签名时间
     * @param nonce         nonce
     * @param requestId     请求 ID
     * @param rawHash       原始字节 SHA-256
     * @param signatureHash 签名头 SHA-256（不存原始签名）
     * @param headersHash   参与签名的头摘要
     */
    public record Caller(String environment, String provider, String principal, String keyId, Instant signedAt,
                         String nonce, String requestId, String rawHash, String signatureHash, String headersHash) {
    }

    /**
     * 落库并返回首次回执。
     *
     * @param caller 已验签身份
     * @param event  已校验事件
     * @return 回执（{@code receiptId}、契约三态 {@code status}）
     */
    @Transactional
    public Map<String, String> receive(Caller caller, TaSeminarEvent event) {
        String bodyHash = HmacCanonical.sha256Hex(event.normalized().getBytes(StandardCharsets.UTF_8));
        List<Map<String, Object>> previous = jdbc.queryForList("""
            SELECT body_hash,receipt_body FROM quantpf_research_integration_inbox
            WHERE environment=? AND provider=? AND service_principal=? AND event_id=? FOR UPDATE
            """, caller.environment(), caller.provider(), caller.principal(), event.eventId());
        if (!previous.isEmpty()) {
            return receipt(previous.getFirst(), bodyHash);
        }

        Scope scope = scope(caller, event);
        String outcome;
        String errorCode = null;
        if (scope == null || scope.subjectId() == null) {
            outcome = QUARANTINED;
            errorCode = "UNKNOWN_SUBJECT";
        } else if (scope.deleted()) {
            outcome = QUARANTINED;
            errorCode = "TASK_DELETED";
        } else if ("DRAFT".equals(scope.taskStatus())) {
            // R36：草稿态任务尚未提交，不得接收 TA 的结果回调（约定：只有已提交/准备中的任务才允许外发与回写）
            outcome = QUARANTINED;
            errorCode = "TASK_NOT_SUBMITTED";
        } else if ("ARCHIVED".equals(scope.taskStatus())) {
            outcome = QUARANTINED;
            errorCode = "TASK_ARCHIVED";
        } else if (scope.lastEventSequence() != null && event.eventSequence() <= scope.lastEventSequence()) {
            outcome = IGNORED_STALE;
            LOG.info("PS-2 判定过期：eventSequence={} <= last={}，eventId={}", event.eventSequence(),
                scope.lastEventSequence(), event.eventId());
        } else {
            outcome = ACCEPTED;
        }
        String inboxStatus = switch (outcome) {
            case ACCEPTED -> "PENDING";
            case IGNORED_STALE -> "SENT";
            default -> "QUARANTINED";
        };
        String receiptId = Long.toString(ids.nextId());
        Map<String, String> response = new java.util.LinkedHashMap<>();
        response.put("receiptId", receiptId);
        response.put("status", outcome);
        if (errorCode != null) {
            // R36：隔离时必须给出具体原因（TASK_NOT_SUBMITTED 等），TA 侧据此停止重试并转人工
            response.put("reason", errorCode);
        }
        String receiptJson = json.writeValueAsString(response);
        LocalDateTime now = jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class);
        Long taskId = scope == null ? null : scope.taskId();
        Long batchId = scope == null ? null : scope.batchId();
        String tasCode = scope == null ? null : event.tasCode();
        try {
            insert(caller, event, bodyHash, taskId, batchId, tasCode, inboxStatus, errorCode, receiptJson, now);
        } catch (DuplicateKeyException ex) {
            // 并发双写或同一 (batch,tas,seq) 已存在：按已存在行处理，绝不写两条
            List<Map<String, Object>> raced = jdbc.queryForList("""
                SELECT body_hash,receipt_body FROM quantpf_research_integration_inbox
                WHERE environment=? AND provider=? AND service_principal=? AND event_id=?
                """, caller.environment(), caller.provider(), caller.principal(), event.eventId());
            if (!raced.isEmpty()) {
                return receipt(raced.getFirst(), bodyHash);
            }
            LOG.warn("PS-2 事件序列已被占用，按过期处理：batchId={}，tasCode={}，seq={}", batchId, tasCode,
                event.eventSequence());
            Map<String, String> stale = new java.util.LinkedHashMap<>();
            stale.put("receiptId", receiptId);
            stale.put("status", IGNORED_STALE);
            return stale;
        }
        LOG.info("PS-2 回执：eventId={}，status={}，inboxStatus={}，receiptId={}，reason={}", event.eventId(),
            outcome, inboxStatus, receiptId, errorCode);
        return response;
    }

    private void insert(Caller caller, TaSeminarEvent event, String bodyHash, Long taskId, Long batchId,
                        String tasCode, String inboxStatus, String errorCode, String receiptJson,
                        LocalDateTime now) {
        jdbc.update("""
            INSERT INTO quantpf_research_integration_inbox(pk_id,environment,provider,service_principal,event_id,
                event_type,idempotency_key,request_id,correlation_id,task_id,execution_id,snapshot_id,ta_batch_id,
                tas_code,external_run_id,event_sequence,occurred_at,received_at,schema_version,body,body_hash,
                raw_body_hash,signature_key_id,signature_algorithm,signed_at,nonce,signature_digest,
                signed_header_digest,verified_at,status,next_retry_at,processed_at,processing_result,
                receipt_http_status,receipt_body,quarantined_at,last_error_code)
            VALUES (?,?,?,?,?, 'TA_RESULT', ?,?,NULL,?,NULL,NULL,?,?,NULL,?,?,?,?,?,?,?,?, 'HMAC-SHA256', ?,?,?,?,
                ?,?,?,?,?, 202, ?,?,?)
            """, ids.nextId(), caller.environment(), caller.provider(), caller.principal(), event.eventId(),
            event.eventId(), caller.requestId(), taskId, batchId, tasCode, event.eventSequence(),
            utc(event.completedAt()), now, TaSeminarEvent.SCHEMA, event.normalized(), bodyHash, caller.rawHash(),
            caller.keyId(), utc(caller.signedAt()), caller.nonce(), caller.signatureHash(), caller.headersHash(),
            now, inboxStatus, "PENDING".equals(inboxStatus) ? now : null,
            "SENT".equals(inboxStatus) ? now : null,
            "SENT".equals(inboxStatus) ? IGNORED_STALE : null, receiptJson,
            "QUARANTINED".equals(inboxStatus) ? now : null, errorCode);
    }

    private Scope scope(Caller caller, TaSeminarEvent event) {
        List<Scope> rows = jdbc.query("""
            SELECT b.pk_id,b.task_id,t.del_flag,t.status,s.pk_id,s.last_event_sequence,s.ta_provider,s.ta_environment
            FROM quantpf_research_seminar_ta_batch b
            JOIN quantpf_research_seminar_task t ON t.pk_id=b.task_id
            LEFT JOIN quantpf_research_seminar_subject s ON s.task_id=b.task_id AND s.tas_code=?
            WHERE b.pcode=?
            """, (r, n) -> new Scope(r.getLong(1), r.getLong(2), r.getBoolean(3), r.getString(4),
            r.getObject(5, Long.class), r.getObject(6, Long.class), r.getString(7), r.getString(8)),
            event.tasCode(), event.pcode());
        if (rows.isEmpty()) {
            LOG.warn("PS-2 隔离：未知批次 pcode={}，tasCode={}", event.pcode(), event.tasCode());
            return null;
        }
        Scope scope = rows.getFirst();
        if (scope.subjectId() == null || !same(scope.taProvider(), caller.provider())
            || !same(scope.taEnvironment(), caller.environment())) {
            LOG.warn("PS-2 隔离：标的归属不符 pcode={}，tasCode={}，期望 provider={}/env={}，实际 provider={}/env={}",
                event.pcode(), event.tasCode(), caller.provider(), caller.environment(), scope.taProvider(),
                scope.taEnvironment());
            return new Scope(scope.batchId(), scope.taskId(), scope.deleted(), scope.taskStatus(), null, null,
                scope.taProvider(), scope.taEnvironment());
        }
        return scope;
    }

    private static boolean same(String left, String right) {
        return left != null && right != null
            && left.trim().toLowerCase(Locale.ROOT).equals(right.trim().toLowerCase(Locale.ROOT));
    }

    private Map<String, String> receipt(Map<String, Object> row, String bodyHash) {
        if (!bodyHash.equals(row.get("body_hash"))) {
            throw new ServiceException("同一回调事件的内容哈希冲突", 409);
        }
        var saved = json.readTree(String.valueOf(row.get("receipt_body")));
        return Map.of("receiptId", saved.path("receiptId").asString(), "status", saved.path("status").asString());
    }

    private static LocalDateTime utc(Instant time) {
        return time == null ? null : LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    /** 批次/标的/任务作用域快照（只读）。 */
    private record Scope(long batchId, long taskId, boolean deleted, String taskStatus, Long subjectId,
                         Long lastEventSequence, String taProvider, String taEnvironment) {
    }
}