package com.quantpf.research.seminar;

import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;

import java.util.List;
import java.util.UUID;

/** One bounded inbox claim per tick. A lost lease cannot complete work or resurrect a cancelled task. */
@Component
final class SeminarInboxWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SeminarInboxWorker.class);
    private final boolean enabled;
    private final String owner = UUID.randomUUID().toString();
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SeminarResultIngestion ingestion;
    private final ObjectProvider<SeminarExternalResultPolicy> policy;

    SeminarInboxWorker(JdbcTemplate jdbc, PlatformTransactionManager manager, SeminarResultIngestion ingestion,
                       ObjectProvider<SeminarExternalResultPolicy> policy,
                       @Value("${quantpf.research.seminar.callback.enabled:false}") boolean enabled) {
        this.jdbc = jdbc; this.tx = new TransactionTemplate(manager); this.ingestion = ingestion; this.policy = policy; this.enabled = enabled;
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 15000)
    void consumeOne() {
        if (!enabled || policy.getIfAvailable() == null) return;
        Claim claim = tx.execute(status -> claim());
        if (claim == null) return;
        try { ingestion.ingest(claim.id(), owner, claim.version()); }
        catch (ServiceException ex) {
            if (Integer.valueOf(503).equals(ex.getCode())) retry(claim);
            else fail(claim, "QUARANTINED", "RESULT_NOT_ADMISSIBLE");
        } catch (JacksonException ex) {
            fail(claim, "QUARANTINED", "INVALID_RESULT_BODY");
        } catch (RuntimeException ex) {
            LOG.warn("Seminar inbox ingestion failed receiptId={} error={}", claim.id(), ex.getClass().getSimpleName());
            retry(claim);
        }
    }

    private Claim claim() {
        List<Claim> rows = jdbc.query("""
            SELECT pk_id,lease_version,attempt_count,max_attempts FROM quantpf_research_integration_inbox
            WHERE event_type='RESULT_READY' AND schema_version='qpf.seminar.event.v1'
             AND ((status IN ('PENDING','RETRY') AND next_retry_at<=UTC_TIMESTAMP(3)) OR (status='PROCESSING' AND lease_until<=UTC_TIMESTAMP(3)))
            ORDER BY pk_id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, (r,n) -> new Claim(r.getLong(1), r.getLong(2) + 1, r.getInt(3) + 1, r.getInt(4)));
        if (rows.isEmpty()) return null;
        Claim next = rows.getFirst();
        if (next.attempt() > next.max()) {
            jdbc.update("""
                UPDATE quantpf_research_integration_inbox SET status='DEAD',dead_at=UTC_TIMESTAMP(3),next_retry_at=NULL,
                    lease_owner=NULL,lease_until=NULL,last_error_code='INBOX_ATTEMPTS_EXHAUSTED',update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=?
                """, next.id());
            return null;
        }
        int count = jdbc.update("""
            UPDATE quantpf_research_integration_inbox SET status='PROCESSING',lease_owner=?,lease_until=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,
                lease_version=?,next_retry_at=NULL,attempt_count=?,last_attempt_at=UTC_TIMESTAMP(3),update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, owner, next.version(), next.attempt(), next.id());
        return count == 1 ? next : null;
    }

    private void retry(Claim claim) {
        if (claim.attempt() >= claim.max()) { fail(claim, "DEAD", "RESULT_PROCESSING_EXHAUSTED"); return; }
        int delay = Math.min(300, 5 << Math.min(claim.attempt() - 1, 6)) + java.util.concurrent.ThreadLocalRandom.current().nextInt(5);
        jdbc.update("""
            UPDATE quantpf_research_integration_inbox SET status='RETRY',lease_owner=NULL,lease_until=NULL,
                next_retry_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(3)),last_error_code='RESULT_TEMPORARY',update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=? AND lease_until>UTC_TIMESTAMP(3)
            """, delay, claim.id(), owner, claim.version());
    }

    private void fail(Claim claim, String state, String code) {
        jdbc.update("""
            UPDATE quantpf_research_integration_inbox SET status=?,lease_owner=NULL,lease_until=NULL,
                dead_at=IF(?='DEAD',UTC_TIMESTAMP(3),NULL),quarantined_at=IF(?='QUARANTINED',UTC_TIMESTAMP(3),NULL),
                last_error_code=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=? AND lease_until>UTC_TIMESTAMP(3)
            """, state, state, state, code, claim.id(), owner, claim.version());
    }

    private record Claim(long id, long version, int attempt, int max) {}
}
