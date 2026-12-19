package com.quantpf.research.report;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * PS-1 报告上传（详设 §5.7、§2.4 时序与事务边界）。
 *
 * <p><b>顺序纪律</b>：本方法只在验签之后被调用。所有 DB 写、{@code stage}、成功审计都在
 * 幂等与归属校验之后；{@code stage} 是网络 I/O，放在事务外，元数据在事务内一次写全。</p>
 *
 * <p>本阶段不做 {@code subject}/{@code ta_batch} 状态推进——那是 4C 的 DONE 事件职责。</p>
 */
@Service
public class ReportUploadService {

    private static final Logger LOG = LoggerFactory.getLogger(ReportUploadService.class);

    /** 单文件上限 20 MiB（契约 §7.1；超限 400 SIZE_EXCEEDED，不是 413）。 */
    static final long MAX_BYTES = 20L * 1024 * 1024;

    private static final Set<String> ALLOWED_MIME =
        Set.of("text/markdown", "text/plain", "application/json");

    private final ReportArtifactRepository repository;
    private final ObjectProvider<SeminarArtifactStorage> storage;
    private final TransactionTemplate transactions;
    private final TaWorkflowProperties properties;
    private final Snowflake ids;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public ReportUploadService(ReportArtifactRepository repository,
                               ObjectProvider<SeminarArtifactStorage> storage,
                               PlatformTransactionManager transactionManager,
                               TaWorkflowProperties properties, Snowflake ids) {
        this.repository = repository;
        this.storage = storage;
        this.transactions = new TransactionTemplate(transactionManager);
        this.properties = properties;
        this.ids = ids;
    }

    /**
     * 执行上传。
     *
     * @param form        表单（已完成格式校验）
     * @param bytes       文件原始字节（{@code MultipartFile.getBytes()}）
     * @param declaredMime 声明的 Content-Type
     * @param requestId   本次 X-Request-Id（审计串联）
     * @return 上传结果
     */
    public ReportUploadResult upload(ReportForm form, byte[] bytes, String declaredMime, String requestId) {
        Instant receivedAt = Instant.now();
        try {
            if (bytes == null) {
                throw ReportUploadException.badRequest("INVALID_PARAM", "缺少 file 部件");
            }
            if (bytes.length > MAX_BYTES) {
                throw ReportUploadException.badRequest("SIZE_EXCEEDED", "单文件不得超过 20 MiB");
            }
            String mime = validateMime(declaredMime, bytes);
            String sha256 = HmacCanonical.sha256Hex(bytes);
            ReportArtifactRepository.BatchRow batch = requireBatch(form.pcode());
            requireMarket(form, batch);
            requireSubject(form, batch);
            if (!sha256.equals(form.sha256())) {
                throw ReportUploadException.badRequest("SHA_MISMATCH", "声明的 sha256 与实际文件不一致");
            }
            Optional<ReportUploadResult> reused = reuseIfExists(form, batch, sha256, mime, bytes.length);
            if (reused.isPresent()) {
                return reused.get();
            }
            return store(form, batch, bytes, mime, sha256, receivedAt, requestId);
        } catch (ReportUploadException ex) {
            auditFailureQuietly(requestId, form.pcode(), ex.code());
            throw ex;
        }
    }

    private ReportUploadResult store(ReportForm form, ReportArtifactRepository.BatchRow batch, byte[] bytes,
                                     String mime, String sha256, Instant receivedAt, String requestId) {
        String environment = ReportObjectKey.environment(properties.getTarget().getEnvironment());
        String objectKey = ReportObjectKey.of(environment, batch.taskId(), form.tasCode(), sha256, mime);
        SeminarArtifactStorage port = storage.getIfAvailable();
        if (port == null) {
            throw ReportUploadException.unavailable("STORAGE_UNAVAILABLE", "对象存储未配置");
        }
        SeminarArtifactStorage.Staged staged;
        try {
            staged = port.stage(objectKey, bytes, mime);
        } catch (ServiceException ex) {
            LOG.warn("PS-1 对象暂存失败：pcode={}，tasCode={}，error={}", form.pcode(), form.tasCode(),
                ex.getMessage());
            throw ReportUploadException.unavailable("STORAGE_UNAVAILABLE", "对象存储暂不可用");
        }
        Instant availableAt = Instant.now();
        long owner = batch.owner() == null ? 0L : batch.owner();
        long ossId = ids.nextId();
        try {
            transactions.executeWithoutResult(status -> {
                port.register(ossId, owner, staged);
                // 4C-2：PS-2 reportPending=true 会先建 PENDING_UPLOAD 占位行，这里整行覆盖，不插第二行
                var placeholder = repository.findPendingPlaceholder(batch.batchId(), form.tasCode());
                boolean replaced = placeholder.isPresent() && repository.replacePending(placeholder.get(),
                    form.externalReportId(), form.externalArtifactKey(), form.artifactVersion(), ossId, objectKey,
                    sha256, bytes.length, mime, receivedAt);
                if (!replaced) {
                    repository.insertAvailable(new ReportArtifactRepository.AvailableRow(batch.taskId(),
                        batch.batchId(), form.tasCode(), environment, form.externalReportId(),
                        form.externalArtifactKey(), form.artifactVersion(), ossId, objectKey, sha256, bytes.length, mime,
                        receivedAt, availableAt, receivedAt, availableAt, owner));
                }
            });
        } catch (DuplicateKeyException ex) {
            // 并发：另一请求已插入同一 (batch,tas,kind,version)。回查判定，不得抛 500。
            Optional<ReportUploadResult> winner = reuseIfExists(form, batch, sha256, mime, bytes.length);
            if (winner.isPresent()) {
                return winner.get();
            }
            throw ReportUploadException.conflict("REPORT_IDENTITY_CONFLICT", "同一版本的报告标识冲突");
        }
        auditSuccessQuietly(requestId, Long.toString(ossId), form, sha256, bytes.length, mime, objectKey);
        LOG.info("PS-1 上传成功：pcode={}，tasCode={}，version={}，sha256={}，bytes={}，objectKey={}",
            form.pcode(), form.tasCode(), form.artifactVersion(), sha256, bytes.length, objectKey);
        return new ReportUploadResult(objectKey, sha256, bytes.length, mime, availableAt, true);
    }

    private Optional<ReportUploadResult> reuseIfExists(ReportForm form, ReportArtifactRepository.BatchRow batch,
                                                       String sha256, String mime, long sizeBytes) {
        Optional<ReportVersionPolicy.Existing> existing =
            repository.findArtifact(batch.batchId(), form.tasCode(), form.artifactVersion());
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        ReportVersionPolicy.Decision decision = ReportVersionPolicy.decide(existing.get(), sha256,
            form.externalReportId(), form.externalArtifactKey());
        if (decision == ReportVersionPolicy.Decision.CONFLICT) {
            throw ReportUploadException.conflict("REPORT_IDENTITY_CONFLICT",
                "同一版本已存在不同内容的报告");
        }
        LOG.info("PS-1 幂等命中：pcode={}，tasCode={}，version={}，objectKey={}", form.pcode(), form.tasCode(),
            form.artifactVersion(), existing.get().objectKey());
        return Optional.of(new ReportUploadResult(existing.get().objectKey(), sha256, sizeBytes, mime,
            existing.get().availableAt(), false));
    }

    private ReportArtifactRepository.BatchRow requireBatch(String pcode) {
        var batch = repository.findBatch(pcode).orElseThrow(() -> ReportUploadException.notFound(
            "PCODE_NOT_FOUND", "PCode 对应的 TA-1 批次不存在"));
        // R36：草稿态任务不得接收 TA 回写（约定：只有已提交/准备中的任务才允许外发与回写）
        String taskStatus = repository.findTaskStatus(pcode).orElse(null);
        if ("DRAFT".equals(taskStatus)) {
            throw ReportUploadException.conflict("TASK_NOT_SUBMITTED",
                "任务仍为草稿态（未提交），不能接收 TA 的报告回写；请先在系统内提交该任务");
        }
        return batch;
    }

    private static void requireMarket(ReportForm form, ReportArtifactRepository.BatchRow batch) {
        if (!batch.market().equals(form.market())) {
            throw ReportUploadException.badRequest("MARKET_MISMATCH", "market 与批次市场不一致");
        }
    }

    private void requireSubject(ReportForm form, ReportArtifactRepository.BatchRow batch) {
        String symbol = repository.findSubjectSymbol(batch.taskId(), form.tasCode())
            .orElseThrow(() -> ReportUploadException.badRequest("INVALID_PARAM", "TASCode 不属于该批次"));
        if (!symbol.equals(form.symbol())) {
            throw ReportUploadException.badRequest("INVALID_PARAM", "symbol 与标的归属不一致");
        }
    }

    /**
     * MIME 判定（定死，不做 magic bytes 嗅探）。
     *
     * <ul>
     *   <li>声明的 Content-Type 必须在 {@code text/markdown/text/plain/application/json} 内；</li>
     *   <li>文本类必须能严格 UTF-8 解码且不含 {@code 0x00}；</li>
     *   <li>JSON 必须能被 Jackson 解析成树。</li>
     * </ul>
     *
     * @param declared 声明的 Content-Type
     * @param bytes    文件字节
     * @return 归一化后的 MIME
     */
    static String validateMime(String declared, byte[] bytes) {
        String mime = normalize(declared);
        if (!ALLOWED_MIME.contains(mime)) {
            throw ReportUploadException.badRequest("MIME_NOT_ALLOWED", "只接受 markdown/plain/json");
        }
        String text = strictUtf8(bytes);
        if (text == null) {
            throw ReportUploadException.badRequest("MIME_NOT_ALLOWED", "文件必须是严格 UTF-8 文本");
        }
        if (hasNul(bytes)) {
            throw ReportUploadException.badRequest("MIME_NOT_ALLOWED", "文本文件不得包含 0x00");
        }
        if ("application/json".equals(mime) && !isJson(text)) {
            throw ReportUploadException.badRequest("MIME_NOT_ALLOWED", "声明的 JSON 无法解析");
        }
        return mime;
    }

    static String normalize(String declared) {
        if (declared == null) {
            return "";
        }
        int semi = declared.indexOf(';');
        String value = semi >= 0 ? declared.substring(0, semi) : declared;
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static String strictUtf8(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private static boolean hasNul(byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isJson(String text) {
        try {
            JsonNode node = JSON.readTree(text);
            return node != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void auditSuccessQuietly(String requestId, String aggregateId, ReportForm form, String sha256,
                                     long sizeBytes, String mime, String objectKey) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pcode", form.pcode());
        detail.put("tasCode", form.tasCode());
        detail.put("artifactVersion", form.artifactVersion());
        detail.put("sha256", sha256);
        detail.put("sizeBytes", sizeBytes);
        detail.put("mime", mime);
        detail.put("objectKey", objectKey);
        writeAudit(() -> repository.auditSuccess(requestId, aggregateId, JSON.writeValueAsString(detail)));
    }

    private void auditFailureQuietly(String requestId, String pcode, String errorCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("errorCode", errorCode);
        writeAudit(() -> repository.auditFailure(requestId, pcode, JSON.writeValueAsString(detail)));
    }

    private void writeAudit(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            LOG.warn("PS-1 审计写入失败（不影响主流程）：{}", ex.getClass().getSimpleName());
        }
    }
}