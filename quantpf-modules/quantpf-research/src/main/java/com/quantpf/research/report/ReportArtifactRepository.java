package com.quantpf.research.report;

import cn.hutool.core.lang.Snowflake;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * 研讨产物仓储（PS-1 上传/下载、PS-2 占位行、下载审计）。
 *
 * <p>所有 SQL 直接走 {@link JdbcTemplate}：本模块的写路径都是「一次写全」，
 * 不使用 MyBatis-Plus，避免部分列先写后补撞 CHECK。</p>
 */
@Repository
public class ReportArtifactRepository {

    private final JdbcTemplate jdbc;
    private final Snowflake ids;

    public ReportArtifactRepository(JdbcTemplate jdbc, Snowflake ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 按 PCode 定位批次（{@code uk_rstb_pcode}），owner 取任务 create_by。
     *
     * @param pcode PCode
     * @return 批次行
     */
    public Optional<BatchRow> findBatch(String pcode) {
        List<BatchRow> rows = jdbc.query("""
            SELECT b.pk_id,b.task_id,b.market,t.create_by
            FROM quantpf_research_seminar_ta_batch b
            JOIN quantpf_research_seminar_task t ON t.pk_id=b.task_id
            WHERE b.pcode=?
            """, (r, n) -> new BatchRow(r.getLong(1), r.getLong(2), r.getString(3), r.getObject(4, Long.class)), pcode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * 读 TASCode 归属的标的代码（用于防「挂错标的」）。
     *
     * @param taskId  任务主键
     * @param tasCode TA 标的执行编码
     * @return 标的代码
     */
    public Optional<String> findSubjectSymbol(long taskId, String tasCode) {
        List<String> rows = jdbc.query(
            "SELECT symbol FROM quantpf_research_seminar_subject WHERE task_id=? AND tas_code=? LIMIT 1",
            (r, n) -> r.getString(1), taskId, tasCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * 同版本幂等查询（对应 {@code uk_rsa_batch_tas_ver}）。
     *
     * @param batchId 批次主键
     * @param tasCode 标的执行编码
     * @param version 产物版本
     * @return 已存在的产物
     */
    public Optional<ReportVersionPolicy.Existing> findArtifact(long batchId, String tasCode, String version) {
        List<ReportVersionPolicy.Existing> rows = jdbc.query("""
            SELECT pk_id,object_key,sha256,external_report_id,external_artifact_key,available_at
            FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' AND artifact_version=?
            """, (r, n) -> new ReportVersionPolicy.Existing(r.getLong(1), r.getString(2), r.getString(3),
            r.getString(4), r.getString(5), toInstant(r.getObject(6, LocalDateTime.class))), batchId, tasCode,
            version);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * 该 (批次, TASCode) 下 REPORT 的**全部版本**行，供模式 A 逐级判定
     * （详设 §5.8 第 5 条：禁止单行查询，否则丢 403/409 区分）。
     *
     * <p>排序只看 {@code available_at DESC, pk_id DESC}；<b>禁止</b>按 {@code artifact_version}
     * 字符串排（{@code "10" < "9"}）。</p>
     *
     * @param taBatchId 批次主键
     * @param tasCode   标的执行编码
     * @return 候选行（可能为空）
     */
    public List<DownloadCandidate> findDownloadCandidates(long taBatchId, String tasCode) {
        return jdbc.query("""
            SELECT pk_id,oss_id,object_key,sha256,content_bytes,mime_type,state,validation_state,
                   human_review_state,external_system,environment,artifact_version,available_at
            FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT'
            ORDER BY available_at DESC, pk_id DESC
            """, (r, n) -> new DownloadCandidate(r.getLong(1), r.getObject(2, Long.class), r.getString(3),
            r.getString(4), r.getLong(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9),
            r.getString(10), r.getString(11), r.getString(12), toInstant(r.getObject(13, LocalDateTime.class))),
            taBatchId, tasCode);
    }

    /**
     * 4C-2 建的 {@code PENDING_UPLOAD} 占位行（PS-2 reportPending=true）。
     *
     * @param batchId 批次
     * @param tasCode 标的
     * @return 占位行主键（无则空）
     */
    public Optional<Long> findPendingPlaceholder(long batchId, String tasCode) {
        List<Long> rows = jdbc.query("""
            SELECT pk_id FROM quantpf_research_seminar_artifact
            WHERE ta_batch_id=? AND tas_code=? AND kind='REPORT' AND state='PENDING_UPLOAD'
            ORDER BY pk_id DESC LIMIT 1
            """, (r, n) -> r.getLong(1), batchId, tasCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * 把占位行<b>整行覆盖</b>成真实产物（不 INSERT 第二行）。
     *
     * <p>不动的列：{@code human_review_state} 保持 {@code PENDING}、{@code origin_type}、
     * {@code external_system} 与主键。写 {@code validation_state='PASSED'} 必须同时
     * {@code state='AVAILABLE'}（{@code ck_rsa_passed}），并补 {@code validated_by/at}（{@code ck_rsa_review}）；
     * {@code available_at} 用库时钟，保证 {@code >= received_at}（{@code ck_rsa_available}）。</p>
     *
     * @param pk                  占位行主键
     * @param externalReportId    外部报告 ID
     * @param externalArtifactKey 外部产物键
     * @param artifactVersion     真实版本
     * @param ossId               对象主键
     * @param objectKey           对象键
     * @param sha256              内容哈希
     * @param contentBytes        字节数
     * @param mimeType            MIME
     * @param receivedAt          接收时间（回填 review_since）
     * @return 是否命中占位行
     */
    public boolean replacePending(long pk, String externalReportId, String externalArtifactKey,
                                  String artifactVersion, long ossId, String objectKey, String sha256,
                                  long contentBytes, String mimeType, Instant receivedAt) {
        int updated = jdbc.update("""
            UPDATE quantpf_research_seminar_artifact
            SET artifact_version=?,external_report_id=?,external_artifact_key=?,oss_id=?,object_key=?,sha256=?,
                content_bytes=?,mime_type=?,state='AVAILABLE',validation_state='PASSED',available_at=UTC_TIMESTAMP(3),
                pending_since=NULL,review_since=?,validated_by=0,validated_at=UTC_TIMESTAMP(3),update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND state='PENDING_UPLOAD'
            """, artifactVersion, externalReportId, externalArtifactKey, ossId, objectKey, sha256, contentBytes,
            mimeType, utc(receivedAt), pk);
        return updated == 1;
    }

    /**
     * 一次 INSERT 写全（{@code ck_rsa_available}/{@code ck_rsa_passed} 要求同时非空，禁止先插后补）。
     *
     * @param command 落库参数
     * @return artifact 主键
     */
    public long insertAvailable(AvailableRow command) {
        long pk = ids.nextId();
        jdbc.update("""
            INSERT INTO quantpf_research_seminar_artifact(pk_id,task_id,execution_id,ta_batch_id,tas_code,kind,
                external_system,environment,external_report_id,external_artifact_key,artifact_version,oss_id,object_key,
                sha256,content_bytes,mime_type,state,validation_state,human_review_state,origin_type,received_at,
                available_at,pending_since,review_since,validated_by,validated_at,create_by,create_time,update_time)
            VALUES (?,?,NULL,?,?,'REPORT','tradingagents',?,?,?,?,?,?,?,?,?,'AVAILABLE','PASSED','PENDING','AI_DRAFT',
                ?,?,NULL,?,0,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, pk, command.taskId(), command.batchId(), command.tasCode(), command.environment(),
            command.externalReportId(), command.externalArtifactKey(), command.artifactVersion(), command.ossId(),
            command.objectKey(), command.sha256(), command.contentBytes(), command.mimeType(),
            utc(command.receivedAt()), utc(command.availableAt()), utc(command.reviewSince()),
            utc(command.validatedAt()), command.owner());
        return pk;
    }

    /** 成功审计。 */
    public void auditSuccess(String requestId, String aggregateId, String detailJson) {
        audit(requestId, aggregateId, "SUCCESS", detailJson);
    }

    /** 失败审计（只放错误码，不放请求体/文件内容）。 */
    public void auditFailure(String requestId, String aggregateId, String detailJson) {
        audit(requestId, aggregateId, "FAIL", detailJson);
    }

    /**
     * 下载审计（模式 A：机器身份 {@code "0"}）。
     *
     * @param requestId   请求 ID
     * @param aggregateId artifact.pk_id
     * @param result      {@code SUCCESS} / {@code FAIL}
     * @param detailJson  白名单字段 JSON
     */
    public void auditDownload(String requestId, String aggregateId, String result, String detailJson) {
        auditDownload(requestId, "0", aggregateId, result, detailJson);
    }

    /**
     * 下载审计（带操作者；模式 B 传真实 {@code userId}，模式 A 传 {@code "0"}）。
     *
     * @param requestId   请求 ID
     * @param actorId     操作者（{@code sys_user.user_id} 或机器身份 {@code "0"}）
     * @param aggregateId artifact.pk_id
     * @param result      {@code SUCCESS} / {@code FAIL}
     * @param detailJson  白名单字段 JSON
     */
    public void auditDownload(String requestId, String actorId, String aggregateId, String result,
                              String detailJson) {
        jdbc.update("""
            INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,
                occurred_at)
            VALUES (?,?,'seminar.report.download','SEMINAR_ARTIFACT',?,?,?,UTC_TIMESTAMP(6))
            """, requestId, actorId, aggregateId, result, detailJson);
    }

    private void audit(String requestId, String aggregateId, String result, String detailJson) {
        jdbc.update("""
            INSERT INTO quantpf_audit_record (request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
            VALUES (?,?,'seminar.report.upload','SEMINAR_ARTIFACT',?,?,?,UTC_TIMESTAMP(6))
            """, requestId, "0", aggregateId, result, detailJson);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    /**
     * 批次行。
     *
     * @param batchId 批次主键
     * @param taskId  任务主键
     * @param market  市场码
     * @param owner   任务创建者
     */
    /**
     * 查批次对应任务的当前状态（R36：入站回写前的状态闸门）。
     *
     * @param pcode 19 位 PCode
     * @return 任务状态（DRAFT/PREPARING/FINISHED/ARCHIVED/...），无批次时为空
     */
    public Optional<String> findTaskStatus(String pcode) {
        List<String> rows = jdbc.query("""
            SELECT t.status FROM quantpf_research_seminar_ta_batch b
            JOIN quantpf_research_seminar_task t ON t.pk_id=b.task_id
            WHERE b.pcode=?
            """, (rs, n) -> rs.getString(1), pcode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }
    public record BatchRow(long batchId, long taskId, String market, Long owner) {
    }

    /**
     * 模式 A 的候选产物行。
     */
    public record DownloadCandidate(long artifactId, Long ossId, String objectKey, String sha256, long contentBytes,
                                    String mimeType, String state, String validationState,
                                    String humanReviewState, String externalSystem, String environment,
                                    String artifactVersion, Instant availableAt) {
    }

    /**
     * 落库参数（TA-1 批次路径）。
     */
    public record AvailableRow(long taskId, long batchId, String tasCode, String environment,
                               String externalReportId, String externalArtifactKey, String artifactVersion,
                               long ossId, String objectKey, String sha256, long contentBytes, String mimeType,
                               Instant receivedAt, Instant availableAt, Instant reviewSince, Instant validatedAt,
                               long owner) {
    }
}