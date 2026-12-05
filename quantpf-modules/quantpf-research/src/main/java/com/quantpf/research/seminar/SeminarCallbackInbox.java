package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import static com.quantpf.research.seminar.SeminarInputPolicy.id;
import static com.quantpf.research.seminar.SeminarResultPayload.*;

/** Durable callback receipt. No result is applied or uploaded on the request thread. */
@Service
public class SeminarCallbackInbox {
    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public SeminarCallbackInbox(JdbcTemplate jdbc, Snowflake ids) { this.jdbc = jdbc; this.ids = ids; }

    public record Caller(String environment, String provider, String principal, String keyId, Instant signedAt,
                         String requestId, String nonce, String rawHash, String signatureHash, String headersHash) {}

    @Transactional
    public Map<String, String> receive(Caller caller, byte[] raw) {
        final SeminarResultIngestion.Event event;
        final String normalized;
        try {
            if (raw.length > MAX_EVENT_BYTES || !hash(raw).equals(caller.rawHash())) throw new IllegalArgumentException();
            event = json.readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString(), SeminarResultIngestion.Event.class);
            if (!"qpf.seminar.event.v1".equals(event.contractVersion()) || !"RESULT_READY".equals(event.eventType())
                || !"SUCCEEDED".equals(event.status()) || event.eventSequence() == null || event.eventSequence() < 1
                || event.occurredAt() == null || event.completedAt() == null || event.completedAt().isAfter(event.occurredAt())
                || event.occurredAt().isAfter(Instant.now().plusSeconds(300)) || event.partialFailures() == null || !event.partialFailures().isEmpty()
                || event.inputHash() == null || !event.inputHash().matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
            token(event.eventId(), 128, "eventId"); token(event.difyRunId(), 128, "difyRunId"); token(event.agentRunId(), 128, "agentRunId");
            id(event.seminarTaskId()); id(event.executionId()); id(event.snapshotId());
            validate(event.reports(), event.briefs());
            normalized = json.writeValueAsString(event);
        } catch (Exception e) {
            throw new ServiceException("研讨回调正文不符合受理契约", 400);
        }
        var bodyHash = hash(normalized.getBytes(StandardCharsets.UTF_8));
        String externalId = event.eventId();
        // Tie a nonce to the exact signed bytes. Repeating the same signed message may read its original receipt only.
        jdbc.update("""
            INSERT INTO quantpf_research_integration_nonce(environment,provider,service_principal,nonce,event_id,raw_body_hash,signed_at)
            VALUES (?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE nonce=quantpf_research_integration_nonce.nonce
            """, caller.environment(), caller.provider(), caller.principal(), caller.nonce(), externalId, caller.rawHash(), utc(caller.signedAt()));
        var bound = jdbc.queryForMap("""
            SELECT event_id,raw_body_hash FROM quantpf_research_integration_nonce WHERE environment=? AND provider=? AND service_principal=? AND nonce=? FOR UPDATE
            """, caller.environment(), caller.provider(), caller.principal(), caller.nonce());
        if (!externalId.equals(bound.get("event_id")) || !caller.rawHash().equals(bound.get("raw_body_hash"))) throw new ServiceException("回调 nonce 已用于另一请求", 409);
        var previous = previous(caller, externalId);
        if (!previous.isEmpty()) return receipt(previous.getFirst(), bodyHash);
        long receiptId = ids.nextId(), task = id(event.seminarTaskId()), execution = id(event.executionId()), snapshot = id(event.snapshotId());
        var now = jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class);
        Long correlated = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_execution e
            JOIN quantpf_research_seminar_snapshot s ON s.pk_id=e.snapshot_id AND s.task_id=e.task_id
            JOIN quantpf_research_seminar_task t ON t.pk_id=e.task_id AND t.current_snapshot_id=e.snapshot_id
            WHERE e.pk_id=? AND e.task_id=? AND e.snapshot_id=? AND e.environment=? AND e.provider=? AND e.service_principal=?
              AND s.input_hash=? AND t.del_flag=0 AND t.status='DISCUSSING' AND e.status IN ('ACCEPTED','RUNNING')
              AND e.accepted_at IS NOT NULL AND e.dify_run_id=? AND e.ta_run_id=?
            """, Long.class, execution, task, snapshot, caller.environment(), caller.provider(), caller.principal(), event.inputHash(), event.difyRunId(), event.agentRunId());
        boolean pending = correlated != null && correlated == 1;
        Map<String, String> response = Map.of("receiptId", Long.toString(receiptId), "status", pending ? "PENDING" : "QUARANTINED");
        jdbc.update("""
            INSERT INTO quantpf_research_integration_inbox(pk_id,environment,provider,service_principal,event_id,event_type,idempotency_key,
                request_id,task_id,execution_id,snapshot_id,external_run_id,event_sequence,occurred_at,received_at,schema_version,
                body,body_hash,raw_body_hash,signature_key_id,signature_algorithm,signed_at,nonce,signature_digest,signed_header_digest,
                verified_at,status,next_retry_at,receipt_body,quarantined_at,last_error_code)
            VALUES (?,?,?,?,?,'RESULT_READY',?,?,?,?,?,?,?,?,?,'qpf.seminar.event.v1',?,?,?,?,'HMAC-SHA256',?,?,?,?,?,?,?,?,?,?)
            ON DUPLICATE KEY UPDATE event_id=quantpf_research_integration_inbox.event_id
            """, receiptId, caller.environment(), caller.provider(), caller.principal(), externalId, externalId, caller.requestId(),
            pending ? task : null, pending ? execution : null, pending ? snapshot : null, event.difyRunId(), event.eventSequence(), utc(event.occurredAt()), now,
            normalized, bodyHash, caller.rawHash(), caller.keyId(), utc(caller.signedAt()), caller.nonce(), caller.signatureHash(), caller.headersHash(),
            now, response.get("status"), pending ? now : null, json.writeValueAsString(response), pending ? null : now, pending ? null : "UNMATCHED_EXECUTION");
        return receipt(previous(caller, externalId).getFirst(), bodyHash);
    }

    private java.util.List<Map<String, Object>> previous(Caller caller, String eventId) {
        return jdbc.queryForList("""
            SELECT body_hash,receipt_body FROM quantpf_research_integration_inbox
            WHERE environment=? AND provider=? AND service_principal=? AND event_id=? FOR UPDATE
            """, caller.environment(), caller.provider(), caller.principal(), eventId);
    }

    private Map<String, String> receipt(Map<String, Object> row, String hash) {
        if (!hash.equals(row.get("body_hash"))) throw new ServiceException("同一回调事件的内容哈希冲突", 409);
        var saved = json.readTree((String) row.get("receipt_body"));
        return Map.of("receiptId", saved.path("receiptId").asText(), "status", saved.path("status").asText());
    }

    private static LocalDateTime utc(Instant time) { return LocalDateTime.ofInstant(time, ZoneOffset.UTC); }
}
