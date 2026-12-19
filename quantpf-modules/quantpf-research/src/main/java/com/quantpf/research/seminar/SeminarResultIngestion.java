package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.DeserializationFeature;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.quantpf.research.seminar.SeminarErrors.*;
import static com.quantpf.research.seminar.SeminarResultPayload.*;

/** The storage/validation step for an already authenticated, leased RESULT_READY inbox row. No HTTP trust originates here. */
@Service
public class SeminarResultIngestion {
    private static final DateTimeFormatter BUCKET = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.ROOT).withZone(ZoneId.of("Asia/Shanghai"));
    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final ObjectProvider<SeminarArtifactStorage> storage;
    private final ObjectProvider<SeminarExternalResultPolicy> externalPolicy;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    public SeminarResultIngestion(JdbcTemplate jdbc, Snowflake ids, ObjectProvider<SeminarArtifactStorage> storage,
                                  ObjectProvider<SeminarExternalResultPolicy> externalPolicy, PlatformTransactionManager manager) {
        this.jdbc = jdbc; this.ids = ids; this.storage = storage; this.externalPolicy = externalPolicy;
        this.tx = new TransactionTemplate(manager);
    }

    public record Event(String contractVersion, String eventId, String eventType, Instant occurredAt, Long eventSequence,
                        String seminarTaskId, String executionId, String snapshotId, String inputHash, String difyRunId,
                        String agentRunId, String status, Instant completedAt, List<Report> reports, List<Brief> briefs,
                        List<String> partialFailures, Map<String, String> versions, List<String> warnings) {}

    @Transactional(propagation = Propagation.NEVER)
    public void ingest(long inboxId, String worker, long leaseVersion) {
        var policy = externalPolicy.getIfAvailable();
        var objects = storage.getIfAvailable();
        if (policy == null || objects == null) throw unsupported("研讨回写所需的当前外发授权适配器及私有存储");
        Scope scope = load(inboxId, worker, leaseVersion, false);
        if (scope.body().getBytes(StandardCharsets.UTF_8).length > MAX_EVENT_BYTES) throw invalid("回写事件大小");
        var event = json.readValue(scope.body(), Event.class);
        if (!"qpf.seminar.event.v1".equals(event.contractVersion()) || !"RESULT_READY".equals(event.eventType()) || !"SUCCEEDED".equals(event.status())
            || event.partialFailures() == null || !event.partialFailures().isEmpty() || event.eventSequence() == null
            || event.completedAt() == null || event.occurredAt() == null || event.completedAt().isAfter(event.occurredAt())
            || event.occurredAt().isAfter(Instant.now().plusSeconds(300))) throw invalid("不受支持的回写事件");
        validate(event.reports(), event.briefs());
        authorize(scope, event, policy);
        var staged = new ArrayList<StagedResult>();
        for (Report report : event.reports()) {
            byte[] content = report.content().getBytes(StandardCharsets.UTF_8);
            staged.add(stage(scope, objects, "REPORT", report.externalArtifactKey(), report.externalReportVersion(), report.externalReportId(), "text/markdown", content, null));
        }
        for (Brief brief : event.briefs()) {
            byte[] content = json.writeValueAsBytes(brief);
            staged.add(stage(scope, objects, "BRIEF", brief.externalArtifactKey(), "1", null, "application/json", content, brief));
        }
        tx.executeWithoutResult(status -> {
            var current = load(inboxId, worker, leaseVersion, true);
            long validator = authorize(current, event, policy);
            for (var item : staged) persist(current, objects, item, validator);
            one(jdbc.update("""
                UPDATE quantpf_research_seminar_execution SET status='SUCCEEDED',last_event_sequence=?,finished_at=UTC_TIMESTAMP(3),row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status IN ('ACCEPTED','RUNNING')
                """, current.sequence(), current.execution()));
            one(jdbc.update("""
                UPDATE quantpf_research_task SET status='COMPLETED',finished_at=UTC_TIMESTAMP(),update_time=UTC_TIMESTAMP()
                WHERE pk_id=? AND status='RUNNING'
                """, current.researchTask()));
            int executionCount = jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Integer.class, current.task());
            var remaining = jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=? AND status<>'SUCCEEDED'", Integer.class, current.task());
            int expectedReports = json.readTree(current.manifest()).path("subjects").size();
            int reportCoverage = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT e.subject_id) FROM quantpf_research_seminar_execution e
                JOIN quantpf_research_seminar_artifact a ON a.execution_id=e.pk_id AND a.task_id=e.task_id
                WHERE e.task_id=? AND a.kind='REPORT' AND a.state='AVAILABLE' AND a.validation_state='PASSED'
                """, Integer.class, current.task());
            if (remaining != null && remaining == 0 && expectedReports == executionCount && reportCoverage == expectedReports) one(jdbc.update("""
                UPDATE quantpf_research_seminar_task SET status='FINISHED',outcome='SUCCESS',finished_at=UTC_TIMESTAMP(3),row_version=row_version+1,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status IN ('DISCUSSING','PENDING') AND del_flag=0
                """, current.task()));
            one(jdbc.update("""
                UPDATE quantpf_research_integration_inbox SET status='SENT',processed_at=UTC_TIMESTAMP(3),processing_result='APPLIED',
                    lease_owner=NULL,lease_until=NULL,update_time=UTC_TIMESTAMP(3)
                WHERE pk_id=? AND status='PROCESSING' AND lease_owner=? AND lease_version=? AND lease_until>UTC_TIMESTAMP(3)
                """, inboxId, worker, leaseVersion));
            one(jdbc.update("""
                INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
                VALUES (?,?,'seminar.result.ingest','SEMINAR_TASK',?,'SUCCESS',JSON_OBJECT('eventId',?,'executionId',?,'count',?),UTC_TIMESTAMP(6))
                """, Long.toString(ids.nextId()), current.principal(), Long.toString(current.task()), current.eventId(), Long.toString(current.execution()), staged.size()));
        });
    }

    private Scope load(long inbox, String worker, long leaseVersion, boolean lock) {
        var rows = jdbc.query("""
            SELECT i.environment,i.provider,i.service_principal,i.event_id,i.event_sequence,i.body,t.pk_id,t.owner_id,
                    e.pk_id,e.subject_id,e.dify_run_id,e.ta_run_id,e.last_event_sequence,s.pk_id,s.input_hash,s.input_manifest,s.authorization_snapshot,e.research_task_id
              FROM quantpf_research_integration_inbox i
              JOIN quantpf_research_seminar_execution e ON e.pk_id=i.execution_id AND e.task_id=i.task_id AND e.snapshot_id=i.snapshot_id
              JOIN quantpf_research_seminar_task t ON t.pk_id=e.task_id AND t.current_snapshot_id=e.snapshot_id
              JOIN quantpf_research_seminar_snapshot s ON s.pk_id=e.snapshot_id AND s.task_id=t.pk_id AND s.input_hash=t.frozen_input_hash
             WHERE i.pk_id=? AND i.status='PROCESSING' AND i.lease_owner=? AND i.lease_version=? AND i.lease_until>UTC_TIMESTAMP(3)
               AND i.event_sequence IS NOT NULL AND i.event_type='RESULT_READY' AND i.schema_version='qpf.seminar.event.v1'
               AND e.environment=i.environment AND e.provider=i.provider AND e.service_principal=i.service_principal
               AND e.status IN ('ACCEPTED','RUNNING') AND e.accepted_at IS NOT NULL AND e.deadline_at>UTC_TIMESTAMP(3)
               AND s.expires_at>UTC_TIMESTAMP(3) AND t.status='DISCUSSING' AND t.del_flag=0 AND t.data_scope='PRIVATE'
            """ + (lock ? " FOR UPDATE" : ""), (r, n) -> new Scope(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getLong(5),
            r.getString(6), r.getLong(7), r.getLong(8), r.getLong(9), r.getString(10), r.getString(11), r.getString(12), r.getObject(13, Long.class),
            r.getLong(14), r.getString(15), r.getString(16), r.getString(17), r.getLong(18)), inbox, worker, leaseVersion);
        if (rows.size() != 1) throw state();
        return rows.getFirst();
    }

    private long authorize(Scope scope, Event event, SeminarExternalResultPolicy policy) {
        var authorization = json.readTree(scope.authorization());
        var manifest = json.readTree(scope.manifest());
        if (!authorization.path("externalResearchAllowed").asBoolean(false)
            || !Objects.equals(event.eventId(), scope.eventId()) || event.eventSequence() != scope.sequence()
            || scope.lastSequence() != null && scope.sequence() <= scope.lastSequence()
            || !Long.toString(scope.task()).equals(event.seminarTaskId()) || !Long.toString(scope.execution()).equals(event.executionId())
            || !Long.toString(scope.snapshot()).equals(event.snapshotId()) || !scope.inputHash().equals(event.inputHash())
            || scope.subject() == null || scope.difyRun() == null || scope.agentRun() == null
            || !scope.difyRun().equals(event.difyRunId()) || !scope.agentRun().equals(event.agentRunId())) throw state();
        boolean inManifest = false;
        var subjects = manifest.path("subjects");
        if (!subjects.isArray()) throw state();
        for (var item : subjects) if (scope.subject().equals(item.path("subjectId").asText())) inManifest = true;
        if (!inManifest) throw state();
        var citations = new ArrayList<Citation>();
        for (var report : event.reports()) {
            if (!report.subjectRefs().equals(List.of(scope.subject()))) throw state();
            citations.addAll(report.citations());
        }
        for (var brief : event.briefs()) citations.addAll(brief.citations());
        long validationActor = policy.requireAllowed(scope.environment(), scope.provider(), scope.principal(), manifest, authorization, List.copyOf(citations));
        if (validationActor <= 0) throw state();
        return validationActor;
    }

    private StagedResult stage(Scope scope, SeminarArtifactStorage storage, String kind, String artifactKey, String version,
                               String reportId, String mime, byte[] content, Brief brief) {
        String digest = hash(content);
        String env = token(scope.environment(), 32, "environment");
        String key = "quant/research/" + env + "/seminars/" + scope.task() + "/" + scope.execution() + "/"
            + kind.toLowerCase(Locale.ROOT) + "/" + digest + (brief == null ? ".md" : ".json");
        var staged = storage.stage(key, content, mime);
        if (!key.equals(staged.key()) || !mime.equals(staged.mime()) || content.length != staged.size()) throw state();
        return new StagedResult(kind, artifactKey, version, reportId, digest, staged, brief);
    }

    private void persist(Scope scope, SeminarArtifactStorage storage, StagedResult item, long validator) {
        long artifact = ids.nextId(), oss = ids.nextId();
        storage.register(oss, scope.owner(), item.object());
        Long message = item.brief() == null ? null : insertDraft(scope, artifact, item.brief());
        one(jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,kind,external_system,environment,
                external_report_id,external_artifact_key,artifact_version,oss_id,object_key,sha256,content_bytes,mime_type,
                state,validation_state,brief_message_pk_id,received_at,available_at,validated_by,validated_at,create_by,update_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,'AVAILABLE','PASSED',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),?,UTC_TIMESTAMP(3),?,?)
            """, artifact, scope.task(), scope.execution(), item.kind(), scope.provider(), scope.environment(), item.reportId(), item.artifactKey(),
            item.version(), oss, item.object().key(), item.hash(), item.object().size(), item.object().mime(), message,
            validator, scope.owner(), scope.owner()));
    }

    private long insertDraft(Scope scope, long artifact, Brief brief) {
        LocalDateTime dbNow = jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class);
        String minute = BUCKET.format(Objects.requireNonNull(dbNow).toInstant(java.time.ZoneOffset.UTC));
        jdbc.update("""
            INSERT INTO quantpf_research_code_sequence(pk_id,business_type,minute_bucket,`last_value`,create_by,update_by)
            VALUES (?,'MESSAGE',?,LAST_INSERT_ID(1),?,?)
            ON DUPLICATE KEY UPDATE `last_value`=IF(`last_value`<9999999,LAST_INSERT_ID(`last_value`+1),`last_value`+LAST_INSERT_ID(0)),
                update_by=?,update_time=UTC_TIMESTAMP(3)
            """, ids.nextId(), minute, scope.owner(), scope.owner(), scope.owner());
        Long counter = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if (counter == null || counter < 1 || counter > 9_999_999) throw new ServiceException("消息编码已用尽", CODE_CAPACITY);
        long id = ids.nextId();
        one(jdbc.update("""
            INSERT INTO quantpf_research_message(pk_id,msg_code,msg_type,title,region_scope,country_code,msg_time,available_at,origin_type,create_by,update_by)
            VALUES (?,?,?,?,'INTERNATIONAL',NULL,?,?,'AI',?,?)
            """, id, minute + String.format(Locale.ROOT, "%07d", counter), brief.msgType(), brief.title().strip(), dbNow, dbNow, scope.owner(), scope.owner()));
        one(jdbc.update("""
            INSERT INTO quantpf_research_message_detail(message_pk_id,content,draft_refs_json,create_by,update_by)
            VALUES (?,?,?, ?,?)
            """, id, brief.content(), json.writeValueAsString(List.of(Map.of("kind", "SEMINAR_ARTIFACT", "artifactId", Long.toString(artifact),
                "citations", brief.citations()))), scope.owner(), scope.owner()));
        return id;
    }

    private static void one(int count) { if (count != 1) throw conflict(); }
    private record Scope(String environment, String provider, String principal, String eventId, long sequence, String body,
                         long task, long owner, long execution, String subject, String difyRun, String agentRun, Long lastSequence,
                         long snapshot, String inputHash, String manifest, String authorization, long researchTask) {}
    private record StagedResult(String kind, String artifactKey, String version, String reportId, String hash,
                                SeminarArtifactStorage.Staged object, Brief brief) {}
}
