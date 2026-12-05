package com.quantpf.research.seminar;

import com.quantpf.research.reference.ResearchReferenceService;
import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static com.quantpf.research.seminar.SeminarErrors.conflict;
import static com.quantpf.research.seminar.SeminarErrors.state;
import static com.quantpf.research.seminar.SeminarResultPayload.token;

/** Network is outside the short claim and acknowledgement transactions. Uncertain delivery is never blindly retried. */
@Component
public class SeminarOutboxWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SeminarOutboxWorker.class);
    private final String owner = UUID.randomUUID().toString();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ResearchReferenceService capabilities;
    private final SeminarDispatchQueue dispatch;
    private final ObjectProvider<SeminarDifyGateway> gateways;
    private final JsonMapper json = JsonMapper.builder().build();

    public SeminarOutboxWorker(JdbcTemplate jdbc, PlatformTransactionManager manager, ResearchReferenceService capabilities,
                               SeminarDispatchQueue dispatch, ObjectProvider<SeminarDifyGateway> gateways) {
        this.jdbc = jdbc; this.tx = new TransactionTemplate(manager); this.capabilities = capabilities; this.dispatch = dispatch; this.gateways = gateways;
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 15000)
    public void sendOne() {
        var gateway = gateways.getIfAvailable();
        if (gateway == null) return;
        var claim = tx.execute(status -> claim());
        if (claim == null) return;
        try {
            var target = dispatch.target();
            if (!claim.environment().equals(target.environment()) || !claim.provider().equals(target.provider()) || !claim.principal().equals(target.principal())) throw state();
            capabilities.requireCapability("CN_STOCK", "STOCK", "EXTERNAL_RESEARCH");
            dispatch.recheck(target, dispatch.evidence(claim.task(), claim.snapshot(), claim.inputHash()));
            if (!target.workflowVersion().equals(json.readTree(claim.body()).path("workflowVersion").asText())) throw state();
        } catch (ServiceException ex) {
            finishUnsent(claim, "ENTITLEMENT_UNAVAILABLE");
            return;
        } catch (RuntimeException ex) {
            finishUnsent(claim, "LOCAL_DELIVERY_ERROR");
            return;
        }
        try {
            Map<String, Object> body = json.readValue(claim.body(), new TypeReference<>() {});
            var receipt = gateway.submit(claim.key(), body);
            if (receipt == null || receipt.acceptedAt() == null || receipt.acceptedAt().isAfter(Instant.now().plusSeconds(60))) throw state();
            token(receipt.difyRunId(), 128, "difyRunId"); token(receipt.agentRunId(), 128, "agentRunId");
            tx.executeWithoutResult(status -> accepted(claim, receipt));
        } catch (RuntimeException ex) {
            LOG.warn("Seminar dispatch acceptance unknown outboxId={} executionId={} error={}", claim.id(), claim.execution(), ex.getClass().getSimpleName());
            finishUnsent(claim, "ACCEPTANCE_UNKNOWN");
        }
    }

    private Claim claim() {
        var rows = jdbc.query("""
            SELECT o.pk_id,o.task_id,o.execution_id,o.snapshot_id,o.environment,o.provider,o.service_principal,
              o.idempotency_key,o.body,o.lease_version,s.input_hash,o.status
            FROM quantpf_research_integration_outbox o
            JOIN quantpf_research_seminar_snapshot s ON s.pk_id=o.snapshot_id AND s.task_id=o.task_id
            WHERE o.event_type='SEMINAR_SUBMIT' AND o.schema_version='qpf.seminar.request.v1'
              AND ((o.status='PENDING' AND o.next_retry_at<=UTC_TIMESTAMP(3)) OR (o.status='PROCESSING' AND o.lease_until<=UTC_TIMESTAMP(3)))
            ORDER BY o.pk_id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, (r,n) -> new Claim(r.getLong(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getString(5),r.getString(6),r.getString(7),
            r.getString(8),r.getString(9),r.getLong(10),r.getString(11),r.getString(12)));
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        if ("PROCESSING".equals(row.status())) {
            changed(jdbc.update("""
                UPDATE quantpf_research_integration_outbox SET status='QUARANTINED',lease_owner=NULL,lease_until=NULL,
                    quarantined_at=UTC_TIMESTAMP(3),last_error_code='LEASE_EXPIRED_ACCEPTANCE_UNKNOWN',update_time=UTC_TIMESTAMP(3) WHERE pk_id=?
                """, row.id()));
            // An earlier process may already have sent the request. Leave execution for operator reconciliation.
            return null;
        }
        var eligible = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_seminar_execution e JOIN quantpf_research_seminar_task t ON t.pk_id=e.task_id
            WHERE e.pk_id=? AND e.task_id=? AND e.snapshot_id=? AND e.status='DISPATCH_PENDING' AND e.deadline_at>UTC_TIMESTAMP(3)
              AND t.status='DISCUSSING' AND t.del_flag=0 AND t.current_snapshot_id=e.snapshot_id AND t.frozen_input_hash=?
            """, Long.class, row.execution(), row.task(), row.snapshot(), row.inputHash());
        if (eligible == null || eligible != 1) {
            changed(jdbc.update("""
                UPDATE quantpf_research_integration_outbox SET status='DEAD',next_retry_at=NULL,dead_at=UTC_TIMESTAMP(3),
                    last_error_code='EXECUTION_NOT_SENDABLE',update_time=UTC_TIMESTAMP(3) WHERE pk_id=?
                """, row.id()));
            return null;
        }
        changed(jdbc.update("""
            UPDATE quantpf_research_integration_outbox SET status='PROCESSING',lease_owner=?,lease_until=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,
                lease_version=lease_version+1,next_retry_at=NULL,attempt_count=attempt_count+1,last_attempt_at=UTC_TIMESTAMP(3),update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PENDING' AND attempt_count=0
            """, owner, row.id()));
        changed(jdbc.update("""
            UPDATE quantpf_research_seminar_execution SET status='DISPATCHING',row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='DISPATCH_PENDING'
            """, row.execution()));
        return row.withLease();
    }

    private void accepted(Claim row, SeminarDifyGateway.Acknowledgement receipt) {
        changed(jdbc.update("""
            UPDATE quantpf_research_integration_outbox SET status='SENT',sent_at=UTC_TIMESTAMP(3),provider_receipt_id=?,
                lease_owner=NULL,lease_until=NULL,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=? AND lease_until>UTC_TIMESTAMP(3)
            """, receipt.difyRunId(), row.id(), owner, row.lease()));
        changed(jdbc.update("""
            UPDATE quantpf_research_seminar_execution SET status='ACCEPTED',dify_run_id=?,ta_run_id=?,accepted_at=?,
                row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='DISPATCHING'
            """, receipt.difyRunId(), receipt.agentRunId(), LocalDateTime.ofInstant(receipt.acceptedAt(), ZoneOffset.UTC), row.execution()));
    }

    private void finishUnsent(Claim row, String code) {
        tx.executeWithoutResult(status -> {
            int updated = jdbc.update("""
                UPDATE quantpf_research_integration_outbox SET status='QUARANTINED',lease_owner=NULL,lease_until=NULL,
                    quarantined_at=UTC_TIMESTAMP(3),last_error_code=?,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=? AND lease_until>UTC_TIMESTAMP(3)
                """, code, row.id(), owner, row.lease());
            if (updated == 1) jdbc.update("""
                UPDATE quantpf_research_seminar_execution SET error_code=?,row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status='DISPATCHING'
                """, code, row.execution());
        });
    }

    private static void changed(int rows) { if (rows != 1) throw conflict(); }
    private record Claim(long id,long task,long execution,long snapshot,String environment,String provider,String principal,
                         String key,String body,long lease,String inputHash,String status) {
        Claim withLease() { return new Claim(id,task,execution,snapshot,environment,provider,principal,key,body,lease+1,inputHash,"PROCESSING"); }
    }
}
