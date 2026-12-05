package com.quantpf.research.report;

import com.quantpf.research.integration.security.HmacCanonical;
import com.quantpf.research.seminar.SeminarArtifactStorage;
import com.quantpf.research.ta.TaWorkflowProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * PS-1 报告下载·模式 A（TA 拉取；详设 §5.8、IMPL-2.4「模式 A 落地口径」）。
 *
 * <p><b>判定优先级不得合并</b>（决定 TA 收到 404 还是 409，直接影响它是否重传）：
 * 无批次 404 → TASCode 不属该任务 403 → 有行但外部来源不符 403 → 过滤
 * {@code AVAILABLE+PASSED} 后为空 409 → 取 {@code available_at} 最大。</p>
 *
 * <p><b>不做</b>：不检查 {@code human_review_state}（这是模式 A 的全部意义）；不写
 * {@code integration_outbox}（那只承载出站投递）；不插 {@code sys_menu} 权限行。</p>
 */
@Service
public class ReportDownloadService {

    private static final Logger LOG = LoggerFactory.getLogger(ReportDownloadService.class);

    /** TA-1 路径写入的外部系统值（与 V1_50_0/PS-1 一致，不是 tradesignals）。 */
    static final String EXTERNAL_SYSTEM_TA = "tradingagents";

    private final ReportArtifactRepository repository;
    private final ObjectProvider<SeminarArtifactStorage> storage;
    private final TaWorkflowProperties properties;
    private final JsonMapper json = JsonMapper.builder().build();

    public ReportDownloadService(ReportArtifactRepository repository,
                                 ObjectProvider<SeminarArtifactStorage> storage,
                                 TaWorkflowProperties properties) {
        this.repository = repository;
        this.storage = storage;
        this.properties = properties;
    }

    /**
     * 下载报告字节。
     *
     * @param pcode     PCode（已过格式校验）
     * @param tasCode   TASCode（已过格式校验）
     * @param requestId 请求 ID（审计串联）
     * @param keyId     调用方 keyId（审计 actor）
     * @return 下载结果
     */
    public ReportDownloadResult download(String pcode, String tasCode, String requestId, String keyId) {
        String aggregateId = pcode + ":" + tasCode;
        try {
            String environment = ReportObjectKey.environment(properties.getTarget().getEnvironment());

            ReportArtifactRepository.BatchRow batch = repository.findBatch(pcode)
                .orElseThrow(() -> ReportDownloadException.notFound("PCode 对应的 TA-1 批次不存在"));

            if (repository.findSubjectSymbol(batch.taskId(), tasCode).isEmpty()) {
                throw ReportDownloadException.forbidden("TASCode 不属于该批次");
            }

            List<ReportArtifactRepository.DownloadCandidate> candidates =
                repository.findDownloadCandidates(batch.batchId(), tasCode);
            if (candidates.isEmpty()) {
                throw ReportDownloadException.notFound("该标的暂无报告产物");
            }

            List<ReportArtifactRepository.DownloadCandidate> owned = candidates.stream()
                .filter(c -> EXTERNAL_SYSTEM_TA.equals(c.externalSystem())
                    && environment.equals(normalizeEnvironment(c.environment())))
                .toList();
            if (owned.isEmpty()) {
                ReportArtifactRepository.DownloadCandidate sample = candidates.getFirst();
                LOG.warn("PS-1 下载归属不符：pcode={}，tasCode={}，期望 env={}，实际 env={}，实际 system={}",
                    pcode, tasCode, environment, sample.environment(), sample.externalSystem());
                throw ReportDownloadException.forbidden("产物来源与本系统登记不一致");
            }

            List<ReportArtifactRepository.DownloadCandidate> ready = owned.stream()
                .filter(c -> "AVAILABLE".equals(c.state()) && "PASSED".equals(c.validationState()))
                .toList();
            if (ready.isEmpty()) {
                ReportArtifactRepository.DownloadCandidate sample = owned.getFirst();
                throw ReportDownloadException.notReady(
                    "产物未就绪：state=" + sample.state() + "，validation_state=" + sample.validationState());
            }

            ReportArtifactRepository.DownloadCandidate chosen = ready.stream()
                .max(Comparator.comparing(ReportArtifactRepository.DownloadCandidate::availableAt,
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparingLong(ReportArtifactRepository.DownloadCandidate::artifactId))
                .orElseThrow(() -> ReportDownloadException.notReady("产物未就绪"));
            aggregateId = Long.toString(chosen.artifactId());
            LOG.info("PS-1 下载选版：artifactId={}，artifactVersion={}，humanReviewState={}，availableAt={}，"
                    + "candidateCount={}", chosen.artifactId(), chosen.artifactVersion(),
                chosen.humanReviewState(), chosen.availableAt(), candidates.size());

            if (chosen.ossId() == null || chosen.objectKey() == null || chosen.objectKey().isBlank()) {
                throw ReportDownloadException.storageUnavailable("产物缺少对象引用");
            }

            SeminarArtifactStorage port = storage.getIfAvailable();
            if (port == null) {
                throw ReportDownloadException.storageUnavailable("对象存储未配置");
            }
            long readStart = System.nanoTime();
            byte[] bytes;
            try {
                bytes = port.read(chosen.ossId(), chosen.objectKey(), Math.toIntExact(chosen.contentBytes()));
            } catch (RuntimeException ex) {
                LOG.warn("PS-1 下载读取失败：artifactId={}，ossId={}，error={}", chosen.artifactId(),
                    chosen.ossId(), ex.getClass().getSimpleName());
                throw ReportDownloadException.storageUnavailable("对象存储暂不可用");
            }
            long costMs = (System.nanoTime() - readStart) / 1_000_000;
            LOG.info("PS-1 下载读取：ossId={}，bytes={}，sha256={}，costMs={}", chosen.ossId(),
                bytes == null ? 0 : bytes.length, head(chosen.sha256()), costMs);

            if (bytes == null || bytes.length != chosen.contentBytes()
                || !chosen.sha256().equals(HmacCanonical.sha256Hex(bytes))) {
                LOG.error("PS-1 下载完整性失败：artifactId={}，期望 sha={}，实际 sha={}，期望字节={}，实际字节={}",
                    chosen.artifactId(), chosen.sha256(), bytes == null ? "null" : HmacCanonical.sha256Hex(bytes),
                    chosen.contentBytes(), bytes == null ? -1 : bytes.length);
                throw ReportDownloadException.storageUnavailable("对象完整性校验失败");
            }

            String mime = chosen.mimeType();
            String fileName = "report-" + pcode + "-" + tasCode + ext(mime);
            auditQuietly(requestId, aggregateId, "SUCCESS", pcode, tasCode, chosen, keyId, bytes.length, null);
            return new ReportDownloadResult(bytes, chosen.sha256(), mime, fileName, chosen.artifactId(),
                chosen.artifactVersion(), chosen.humanReviewState(), chosen.contentBytes());
        } catch (ReportDownloadException ex) {
            auditQuietly(requestId, aggregateId, "FAIL", pcode, tasCode, null, keyId, 0, ex.code());
            throw ex;
        }
    }

    /**
     * 扩展名按 mime 推（详设 §5.8 响应头口径），未知类型落 {@code .bin}。
     *
     * @param mime 库内 MIME
     * @return 扩展名
     */
    static String ext(String mime) {
        return switch (mime == null ? "" : mime.toLowerCase(Locale.ROOT)) {
            case "text/markdown" -> ".md";
            case "text/plain" -> ".txt";
            case "application/json" -> ".json";
            default -> ".bin";
        };
    }

    private static String normalizeEnvironment(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String head(String sha256) {
        return sha256 == null ? "null" : sha256.substring(0, Math.min(16, sha256.length()));
    }

    private void auditQuietly(String requestId, String aggregateId, String result, String pcode, String tasCode,
                              ReportArtifactRepository.DownloadCandidate chosen, String keyId, long sizeBytes,
                              String errorCode) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("mode", "TA");
        detail.put("actor", keyId);
        detail.put("pcode", pcode);
        detail.put("tasCode", tasCode);
        detail.put("result", result);
        if (chosen == null) {
            detail.put("errorCode", errorCode);
        } else {
            detail.put("artifactId", Long.toString(chosen.artifactId()));
            detail.put("artifactVersion", chosen.artifactVersion());
            detail.put("sha256", chosen.sha256());
            detail.put("humanReviewState", chosen.humanReviewState());
            detail.put("sizeBytes", sizeBytes);
        }
        try {
            repository.auditDownload(requestId, aggregateId, result, json.writeValueAsString(detail));
        } catch (RuntimeException ex) {
            LOG.warn("PS-1 下载审计写入失败（best-effort）：{}", ex.getClass().getSimpleName());
        }
    }
}