package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.seminar.SeminarArtifactReader;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.seminar.SeminarBriefReviewService;
import com.quantpf.research.seminar.SeminarCallbackInbox;
import com.quantpf.research.seminar.SeminarModels.ArtifactReview;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.seminar.SeminarDifyGateway;
import com.quantpf.research.seminar.SeminarDispatchQueue;
import com.quantpf.research.seminar.SeminarExternalResultPolicy;
import com.quantpf.research.seminar.SeminarOutboxWorker;
import com.quantpf.research.seminar.SeminarResultIngestion;
import com.quantpf.research.seminar.SeminarResultPayload;
import com.quantpf.research.seminar.SeminarTaskService;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.oss.client.DefaultOssClientImpl;
import org.dromara.common.oss.config.OssClientConfig;
import org.dromara.common.oss.properties.OssProperties;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

class SeminarMinioArtifactTest {
    @Test
    void previewsAndDownloadsRealBytesAndRevokesRejectedBrief() throws Exception {
        var jdbc = new JdbcTemplate(ResearchSandbox.dataSource());
        String password = System.getenv("QPF_TEST_MINIO_PASSWORD");
        assumeTrue(password != null, "Opt-in private MinIO bucket");
        String config = "qpf-private";
        var properties = new OssProperties();
        properties.setAccessKey("ruoyi"); properties.setSecretKey(password); properties.setBucketName("qpf-acceptance");
        properties.setEndpoint("127.0.0.1:9000"); properties.setIsHttps("N"); properties.setAccessPolicy("0");
        try (var bucket = new DefaultOssClientImpl(config, OssClientConfig.formProperties(properties))) {
            exerciseResultFlow(jdbc, new PrivateSeminarArtifactStorage(jdbc, key -> { assertEquals(config, key); return bucket; }, config));
        }
    }

    @Test
    void checksIngestionAndReviewWithInMemoryObjectBytes() throws Exception {
        var jdbc = new JdbcTemplate(ResearchSandbox.dataSource());
        Map<String, byte[]> objects = new java.util.HashMap<>();
        exerciseResultFlow(jdbc, new SeminarArtifactStorage() {
            @Override public Staged stage(String key, byte[] bytes, String mime) {
                objects.put(key, bytes.clone());
                return new Staged("sandbox", key, "http://127.0.0.1/fixture", mime, bytes.length);
            }

            @Override public void register(long ossId, long owner, Staged object) {
                jdbc.update("""
                    INSERT INTO sys_oss(oss_id,file_name,original_name,file_suffix,url,service,create_by,create_time)
                    VALUES (?,?,?,?,?,?,?,UTC_TIMESTAMP(3))
                    """, ossId, object.key(), "fixture", ".txt", object.url(), object.service(), owner);
            }

            @Override public byte[] read(long ossId, String key, int expectedBytes) {
                byte[] bytes = objects.get(key);
                return bytes == null ? null : bytes.clone();
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void exerciseResultFlow(JdbcTemplate jdbc, SeminarArtifactStorage storage) throws Exception {
        var ds = java.util.Objects.requireNonNull(jdbc.getDataSource());
        var ids = new Snowflake(25, 19);
        long owner = ids.nextId(), task = ids.nextId(), snapshot = ids.nextId(), subject = ids.nextId();
        String hash = "a".repeat(64);
        byte[] reportBytes = "# Sandbox report\nA real Markdown document, synthetic research input.\n".getBytes(StandardCharsets.UTF_8);
        String briefText = "Synthetic summary";
        String reportDigest = sha(reportBytes);
        var created = Instant.now().minusSeconds(1);
        try (var login = mockStatic(LoginHelper.class)) {
            var ports = (ObjectProvider<SeminarArtifactStorage>) mock(ObjectProvider.class);
            when(ports.getIfAvailable()).thenReturn(storage);
            var reader = new SeminarArtifactReader(jdbc, ports);
            var reviews = new SeminarBriefReviewService(jdbc, ids);
            var controller = new QuantResearchSeminarController(mock(SeminarTaskService.class), reader, reviews, mock(com.quantpf.research.report.ReportArtifactRepository.class));
            var user = new LoginUser(); user.setUserId(owner);
            login.when(LoginHelper::getLoginUser).thenReturn(user);
            var policies = (ObjectProvider<SeminarExternalResultPolicy>) mock(ObjectProvider.class);
            var txManager = new DataSourceTransactionManager(ds);
            var ingestion = new SeminarResultIngestion(jdbc, ids, ports, policies, txManager);
            assertThrows(ServiceException.class, () -> ingestion.ingest(123L, "test-worker", 1L));
            var callback = new SeminarCallbackInbox(jdbc, ids);
            var permit = mock(SeminarExternalResultPolicy.class);
            long validationActor = ids.nextId();
            when(permit.requireAllowed(eq("test"), eq("integration-fixture"), eq("fixture"), any(), any(), eq(List.of()))).thenReturn(validationActor);
            doNothing().when(permit).requireOutbound(any(), any(), any());
            when(policies.getIfAvailable()).thenReturn(permit);
            when(permit.externalGrant(any(), any(), any())).thenReturn(java.util.Optional.of("sandbox-grant"));
            var transports = (ObjectProvider<SeminarDifyGateway>) mock(ObjectProvider.class);
            var gateway = mock(SeminarDifyGateway.class);
            when(transports.getIfAvailable()).thenReturn(gateway);
            when(gateway.target()).thenReturn(new SeminarDifyGateway.Target("test", "integration-fixture", "fixture", "test", "test"));
            when(gateway.submit(anyString(), any())).thenReturn(new SeminarDifyGateway.Acknowledgement("dify-test", "ta-test", Instant.now()));
            var capabilities = mock(ResearchReferenceService.class);
            var queue = new SeminarDispatchQueue(jdbc, ids, transports, policies);
            var worker = new SeminarOutboxWorker(jdbc, txManager, capabilities, queue, transports);
            var marketData = mock(com.quantpf.research.seminar.SeminarLocalMarketData.class);
            var taskService = new SeminarTaskService(jdbc, ids, capabilities, txManager, marketData, new com.quantpf.research.seminar.SeminarFactorEvaluator(), queue, mock(com.quantpf.research.ta.SeminarTaBatchService.class));
            new TransactionTemplate(txManager).executeWithoutResult(status -> {
                status.setRollbackOnly();
                seed(jdbc, task, owner, snapshot, subject, hash);
                jdbc.update("""
                    UPDATE quantpf_research_seminar_snapshot SET authorization_snapshot=JSON_OBJECT(
                        'externalResearchAllowed',CAST('true' AS JSON),'externalGrantId','sandbox-grant',
                        'recipientEnvironment','test','recipientProvider','integration-fixture','recipientPrincipal','fixture',
                        'grantExpiresAt',DATE_FORMAT(UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,'%Y-%m-%dT%H:%i:%s.%fZ')) WHERE pk_id=?
                    """, snapshot);
                // 该用例验证“能力关闭时外部派发被拒”；验收库可能已开启该能力，
                // 在事务内临时置 0（rollback 恢复），保证断言针对本用例前提。
                jdbc.update("UPDATE quantpf_research_market_capability SET enabled=0 "
                    + "WHERE capability_code='EXTERNAL_RESEARCH'");
                assertFalse(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM quantpf_research_market_capability WHERE capability_code='EXTERNAL_RESEARCH' AND enabled=1)", Boolean.class));
                assertThrows(ServiceException.class, () -> taskService.dispatch(Long.toString(task),
                    new com.quantpf.research.seminar.SeminarModels.Command(0L, null)));
                var detail = taskService.get(Long.toString(task), false);
                assertFalse(detail.externalDispatchGrant());
                assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_seminar_execution WHERE task_id=?", Long.class, task));
                // Exercise the mocked delivery/ingestion subsystem separately. The real task entry point remains denied.
                long execution = ids.nextId();
                String logicalKey = "seminar-" + task + "-" + snapshot + "-" + subject;
                seedQueuedDispatch(jdbc, task, snapshot, subject, owner, execution, ids.nextId(), ids.nextId(), logicalKey);
                worker.sendOne();
                worker.sendOne();
                verify(gateway, times(1)).submit(eq(logicalKey), any());
                assertEquals("ACCEPTED", jdbc.queryForObject("SELECT status FROM quantpf_research_seminar_execution WHERE pk_id=?", String.class, execution));
                var event = new SeminarResultIngestion.Event("qpf.seminar.event.v1", "evt-"+task, "RESULT_READY", created, 2L,
                    Long.toString(task), Long.toString(execution), Long.toString(snapshot), hash, "dify-test", "ta-test", "SUCCEEDED", created,
                    List.of(new SeminarResultPayload.Report("ta-test-report-1", "1", "main", "markdown", new String(reportBytes, StandardCharsets.UTF_8),
                        reportDigest, List.of(Long.toString(subject)), List.of())),
                    List.of(new SeminarResultPayload.Brief("brief", "research", "Sandbox brief", briefText, List.of())), List.of(), Map.of("schema", "qpf.seminar-result.v1"), List.of());
                byte[] payload = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(event);
                var caller = new SeminarCallbackInbox.Caller("test", "integration-fixture", "fixture", "fixture", Instant.now(),
                    "request-1", "test-nonce-0123456789abcde", SeminarResultPayload.hash(payload), hash, hash);
                var receipt = callback.receive(caller, payload);
                assertEquals("PENDING", receipt.get("status"));
                assertEquals(receipt, callback.receive(caller, payload));
                var changedEvent = tools.jackson.databind.json.JsonMapper.builder().build().readTree(payload);
                ((tools.jackson.databind.node.ObjectNode) changedEvent).put("eventSequence", 3);
                byte[] changedBytes = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(changedEvent);
                for (String nonce : List.of(caller.nonce(), "second-nonce-123456789abcdef")) {
                    var changed = new SeminarCallbackInbox.Caller(caller.environment(), caller.provider(), caller.principal(), caller.keyId(), caller.signedAt(),
                        "request-2", nonce, SeminarResultPayload.hash(changedBytes), hash, hash);
                    assertEquals(409, assertThrows(ServiceException.class, () -> callback.receive(changed, changedBytes)).getCode());
                }
                long inbox = Long.parseLong(receipt.get("receiptId"));
                jdbc.update("""
                    UPDATE quantpf_research_integration_inbox SET status='PROCESSING',next_retry_at=NULL,lease_owner='test-worker',
                        lease_until=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,lease_version=1 WHERE pk_id=?
                    """, inbox);
                assertThrows(ServiceException.class, () -> ingestion.ingest(inbox, "wrong-worker", 1L));
                ingestion.ingest(inbox, "test-worker", 1L);
                assertThrows(ServiceException.class, () -> ingestion.ingest(inbox, "test-worker", 1L));
                assertEquals("SENT", jdbc.queryForObject("SELECT status FROM quantpf_research_integration_inbox WHERE pk_id=?", String.class, inbox));
                assertEquals("FINISHED", jdbc.queryForObject("SELECT status FROM quantpf_research_seminar_task WHERE pk_id=?", String.class, task));
                assertEquals(2L, jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_seminar_artifact WHERE task_id=?", Long.class, task));
                long report = jdbc.queryForObject("SELECT pk_id FROM quantpf_research_seminar_artifact WHERE task_id=? AND kind='REPORT' AND external_report_id='ta-test-report-1'", Long.class, task);
                long brief = jdbc.queryForObject("SELECT pk_id FROM quantpf_research_seminar_artifact WHERE task_id=? AND kind='BRIEF'", Long.class, task);
                assertEquals(1L, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM quantpf_research_message m JOIN quantpf_research_seminar_artifact a ON a.brief_message_pk_id=m.pk_id
                    WHERE a.pk_id=? AND m.origin_type='AI' AND m.status='DRAFT' AND m.published_version_no IS NULL
                    """, Long.class, brief));
                var text = controller.preview(Long.toString(report));
                assertEquals("no-store", text.getHeaders().getCacheControl());
                assertEquals(new String(reportBytes, StandardCharsets.UTF_8), text.getBody().getData());
                var file = controller.download(Long.toString(report));
                assertEquals("report-" + report + ".md", file.getHeaders().getContentDisposition().getFilename());
                assertArrayEquals(reportBytes, file.getBody());
                assertTrue(new String(controller.download(Long.toString(brief)).getBody(), StandardCharsets.UTF_8).contains(briefText));
                user.setUserId(owner + 1);
                assertThrows(ServiceException.class, () -> controller.preview(Long.toString(report)));
                user.setUserId(owner);
                // 2026-12-17 语义：BRIEF 与 REPORT 均可人工审；旧“报告不可审”断言已失效。
                controller.review(Long.toString(report), new ArtifactReview("APPROVE", "Report review"));
                assertEquals("APPROVED", jdbc.queryForObject(
                    "SELECT human_review_state FROM quantpf_research_seminar_artifact WHERE pk_id=?",
                    String.class, report));
                controller.review(Long.toString(brief), new ArtifactReview("REJECT", "Synthetic test rejection"));
                assertThrows(ServiceException.class, () -> controller.download(Long.toString(brief)));
                assertEquals("REJECTED", jdbc.queryForObject("SELECT human_review_state FROM quantpf_research_seminar_artifact WHERE pk_id=?", String.class, brief));
                assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_audit_record WHERE aggregate_id=? AND action='seminar.brief.review'", Long.class, Long.toString(brief)));
                jdbc.update("UPDATE quantpf_research_seminar_artifact SET sha256=? WHERE pk_id=?", hash, report);
                assertThrows(ServiceException.class, () -> controller.download(Long.toString(report)));
            });
        }
    }

    private static void seed(JdbcTemplate jdbc, long task, long owner, long snapshot, long subject, String hash) {
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_task(pk_id,task_code,owner_id,title,requirements,research_period,research_profile_code,research_profile_version,workflow_version,prompt_version,draft_input,max_subject_count)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,20)
            """, task, String.format(java.util.Locale.ROOT,"%019d",task), owner, "Sandbox only", "Sandbox study", "MEDIUM", "stock-research-v1", "1", "test", "test",
            """
            {"schemaVersion":"qpf.seminar-input.v1","markets":["CN_STOCK"],"selectionMode":"SYMBOLS","symbolInputs":["SSE:600000"],
             "filters":{"logic":"AND","conditions":[]},"patternFilters":[],"messageRefs":[],"researchQuestion":"Isolated test",
             "researchPeriod":"MEDIUM","profile":"stock-research-v1","options":{"maxSubjects":20,"maxRounds":2}}
            """);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_snapshot(pk_id,task_id,snapshot_no,schema_version,input_manifest,input_hash,manifest_hash,as_of,expires_at,authorization_snapshot,missing_items)
            VALUES (?,?,1,'qpf.seminar-manifest.v1',JSON_OBJECT('schemaVersion','qpf.seminar-manifest.v1','seminarTaskId',?, 'snapshotId',?, 'inputHash',?,
                'subjects',JSON_ARRAY(JSON_OBJECT('subjectId',?))),?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)+INTERVAL 1 HOUR,
                JSON_OBJECT('externalResearchAllowed',CAST('true' AS JSON),'scope','PRIVATE','recipientEnvironment','test','recipientProvider','integration-fixture','recipientPrincipal','fixture','externalGrantId','synthetic-only','grants',JSON_ARRAY()),JSON_ARRAY())
            """, snapshot, task, Long.toString(task), Long.toString(snapshot), hash, Long.toString(subject), hash, hash);
        jdbc.update("""
            UPDATE quantpf_research_seminar_task SET status='PREPARING',preparation_status='READY',frozen_input_hash=?,current_snapshot_id=?,
                submitted_at=UTC_TIMESTAMP(3),preparation_started_at=UTC_TIMESTAMP(3),preparation_finished_at=UTC_TIMESTAMP(3)
            WHERE pk_id=?
            """, hash, snapshot, task);
        long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE instrument_code='600000' AND exchange_code='SSE'", Long.class);
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_subject(pk_id,task_id,subject_key,market_code,asset_class,symbol,instrument_pk_id,
                resolution_status,freeze_snapshot_id,frozen_subject_hash)
            VALUES (?,?,'test','CN_STOCK','STOCK','600000',?,'RESOLVED',?,?)
            """, subject, task, instrument, snapshot, hash);
    }

    private static void seedQueuedDispatch(JdbcTemplate jdbc, long task, long snapshot, long subject, long owner,
                                           long execution, long technical, long outbox, String key) {
        jdbc.update("""
            UPDATE quantpf_research_seminar_task SET status='DISCUSSING',discussion_started_at=UTC_TIMESTAMP(3) WHERE pk_id=?
            """, task);
        jdbc.update("""
            INSERT INTO quantpf_research_task(pk_id,task_code,task_type,status,idempotency_key,as_of_time,create_by,update_by,max_retry)
            VALUES (?,?,'DEEP_RESEARCH','RUNNING',?,UTC_TIMESTAMP(3),?,?,0)
            """, technical, "seminar-" + technical, key, owner, owner);
        String body = "{\"workflowVersion\":\"test\"}";
        String bodyHash = SeminarResultPayload.hash(body.getBytes(StandardCharsets.UTF_8));
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_execution(pk_id,task_id,snapshot_id,subject_id,execution_key,logical_idempotency_key,
                request_body_hash,request_body,environment,provider,service_principal,research_task_id,status,deadline_at,create_by,update_by)
            VALUES (?,?,?,?,?,?,?,?,'test','integration-fixture','fixture',?,'DISPATCH_PENDING',UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE,?,?)
            """, execution, task, snapshot, subject, key, key, bodyHash, body, technical, owner, owner);
        jdbc.update("""
            INSERT INTO quantpf_research_integration_outbox(pk_id,environment,provider,service_principal,event_id,event_type,idempotency_key,
                correlation_id,task_id,execution_id,snapshot_id,schema_version,body,body_hash,next_retry_at,max_attempts,create_by,update_by)
            VALUES (?,'test','integration-fixture','fixture',?,'SEMINAR_SUBMIT',?,?,?,?,?,'qpf.seminar.request.v1',?,?,UTC_TIMESTAMP(3),8,?,?)
            """, outbox, key, key, Long.toString(task), task, execution, snapshot, body, bodyHash, owner, owner);
    }

    private static String sha(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
}
