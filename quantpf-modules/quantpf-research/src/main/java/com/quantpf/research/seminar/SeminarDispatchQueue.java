package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.reference.ResearchMarketCapabilitySupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.springframework.jdbc.core.JdbcTemplate;

import static com.quantpf.research.seminar.SeminarErrors.*;
import static com.quantpf.research.seminar.SeminarResultPayload.*;

/** Writes technical execution and outbox rows in the caller's task/CAS transaction, with no HTTP side effects. */
@Service
public class SeminarDispatchQueue implements ResearchMarketCapabilitySupport {
    static final String CONTRACT = "qpf.seminar.request.v1";
    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final ObjectProvider<SeminarDifyGateway> gateway;
    private final ObjectProvider<SeminarExternalResultPolicy> policy;
    private final JsonMapper json = JsonMapper.builder().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public SeminarDispatchQueue(JdbcTemplate jdbc, Snowflake ids, ObjectProvider<SeminarDifyGateway> gateway,
                                ObjectProvider<SeminarExternalResultPolicy> policy) {
        this.jdbc = jdbc; this.ids = ids; this.gateway = gateway; this.policy = policy;
    }

    @Override
    public boolean supports(String market, String asset, String capability) {
        return "CN_STOCK".equals(market) && "STOCK".equals(asset) && "EXTERNAL_RESEARCH".equals(capability)
            && gateway.getIfAvailable() != null && policy.getIfAvailable() != null;
    }

    SeminarDifyGateway.Target target() {
        var transport = gateway.getIfAvailable();
        if (transport == null || policy.getIfAvailable() == null) throw unsupported("未登记 Dify Workflow 和外发授权适配器");
        var target = transport.target();
        token(target.environment(), 32, "environment"); token(target.provider(), 64, "provider"); token(target.principal(), 128, "principal");
        token(target.workflowVersion(), 32, "workflowVersion"); token(target.promptVersion(), 32, "promptVersion");
        return target;
    }

    /** Local preparation remains useful even if external research is not approved. */
    String externalGrant(JsonNode manifest, JsonNode authorization) {
        var transport = gateway.getIfAvailable();
        var authority = policy.getIfAvailable();
        if (transport == null || authority == null) return null;
        return authority.externalGrant(target(), manifest, authorization).map(id -> token(id, 128, "externalGrantId")).orElse(null);
    }

    int enqueue(SeminarDifyGateway.Target target, long task, long snapshot, long actor, String expectedHash, SeminarModels.Input input) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Dispatch requires task transaction");
        var evidence = evidence(task, snapshot, expectedHash);
        var authorization = json.readTree(evidence.authorization());
        recheck(target, evidence);
        String grantId = token(authorization.path("externalGrantId").asText(null), 128, "externalGrantId");
        if (!target.environment().equals(authorization.path("recipientEnvironment").asText())
            || !target.provider().equals(authorization.path("recipientProvider").asText())
            || !target.principal().equals(authorization.path("recipientPrincipal").asText())
            || !Instant.now().isBefore(Instant.parse(authorization.path("grantExpiresAt").asText()))) throw state();
        var manifest = json.readTree(evidence.manifest());
        if (!manifest.path("subjects").isArray()) throw state();
        var subjects = jdbc.query("""
            SELECT pk_id FROM quantpf_research_seminar_subject WHERE task_id=? AND freeze_snapshot_id=? AND resolution_status='RESOLVED' ORDER BY pk_id
            """, (r,n) -> r.getLong(1), task, snapshot);
        if (subjects.isEmpty() || subjects.size() > input.options().maxSubjects() || subjects.size() != manifest.path("subjects").size()) throw state();
        for (long subject : subjects) {
            String subjectId = Long.toString(subject); boolean found=false;
            for (var item : manifest.path("subjects")) if (subjectId.equals(item.path("subjectId").asText())) { found=true; break; }
            if (!found) throw state();
            long execution=ids.nextId(), technical=ids.nextId(), outbox=ids.nextId();
            String logicalKey="seminar-"+task+"-"+snapshot+"-"+subjectId;
            LocalDateTime now=Objects.requireNonNull(jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)",LocalDateTime.class));
            LocalDateTime deadline=evidence.expires().isBefore(now.plusMinutes(30))?evidence.expires():now.plusMinutes(30);
            var body=new TreeMap<String,Object>(); body.put("contractVersion",CONTRACT); body.put("requestId",logicalKey);
            body.put("correlationId",Long.toString(task)); body.put("seminarTaskId",Long.toString(task)); body.put("executionId",Long.toString(execution));
            body.put("researchTaskId",Long.toString(technical)); body.put("idempotencyKey",logicalKey); body.put("workflowKey","SEMINAR_RESEARCH");
            body.put("workflowVersion",target.workflowVersion()); body.put("profile",input.profile()); body.put("profileVersion","1");
            body.put("subjectRefs",List.of(subjectId)); body.put("inputSnapshot",Map.of("snapshotId",Long.toString(snapshot),"inputHash",expectedHash));
            body.put("agentPlan",Map.of("roles",List.of("FUNDAMENTAL","BULL","BEAR","RISK"),"maxRounds",input.options().maxRounds()));
            body.put("deadlineAt",deadline.toInstant(ZoneOffset.UTC).toString()); body.put("locale","zh-CN"); body.put("externalGrantId",grantId);
            String encoded=json.writeValueAsString(body), bodyHash=hash(encoded.getBytes(StandardCharsets.UTF_8));
            changed(jdbc.update("""
                INSERT INTO quantpf_research_task(pk_id,task_code,task_type,status,idempotency_key,as_of_time,create_by,update_by,max_retry)
                VALUES (?,?,'DEEP_RESEARCH','RUNNING',?,?,?, ?,0)
                """,technical,"seminar-"+technical,logicalKey,evidence.asOf(),actor,actor));
            changed(jdbc.update("""
                INSERT INTO quantpf_research_seminar_execution(pk_id,task_id,snapshot_id,subject_id,execution_key,logical_idempotency_key,
                    request_body_hash,request_body,environment,provider,service_principal,research_task_id,status,deadline_at,create_by,update_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'DISPATCH_PENDING',?,?,?)
                """,execution,task,snapshot,subject,logicalKey,logicalKey,bodyHash,encoded,target.environment(),target.provider(),target.principal(),technical,deadline,actor,actor));
            changed(jdbc.update("""
                INSERT INTO quantpf_research_integration_outbox(pk_id,environment,provider,service_principal,event_id,event_type,idempotency_key,correlation_id,
                    task_id,execution_id,snapshot_id,schema_version,body,body_hash,next_retry_at,max_attempts,create_by,update_by)
                VALUES (?,?,?,?,?,'SEMINAR_SUBMIT',?,?,?,?,?,?,?, ?,UTC_TIMESTAMP(3),8,?,?)
                """,outbox,target.environment(),target.provider(),target.principal(),logicalKey,logicalKey,Long.toString(task),task,execution,snapshot,
                CONTRACT,encoded,bodyHash,actor,actor));
        }
        return subjects.size();
    }

    Evidence evidence(long task, long snapshot, String expectedHash) {
        var options = jdbc.query("""
            SELECT input_manifest,authorization_snapshot,as_of,expires_at,input_hash FROM quantpf_research_seminar_snapshot
            WHERE pk_id=? AND task_id=? AND input_hash=? AND expires_at>UTC_TIMESTAMP(3)
            """, (r,n) -> new Evidence(r.getString(1), r.getString(2), r.getObject(3,LocalDateTime.class), r.getObject(4,LocalDateTime.class),r.getString(5)),
            snapshot, task, expectedHash);
        if (options.size() != 1) throw state();
        return options.getFirst();
    }

    void recheck(SeminarDifyGateway.Target target, Evidence evidence) {
        var authorization = json.readTree(evidence.authorization());
        if (!authorization.path("externalResearchAllowed").asBoolean(false)) throw state();
        var entitlement = policy.getIfAvailable();
        if (entitlement == null) throw unsupported("外发授权适配器不可用");
        entitlement.requireOutbound(target, json.readTree(evidence.manifest()), authorization);
    }

    private static void changed(int count) { if (count != 1) throw conflict(); }
    record Evidence(String manifest, String authorization, LocalDateTime asOf, LocalDateTime expires, String hash) {}
}
