package com.quantpf.web.controller;

import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.report.ReportForm;
import com.quantpf.research.report.ReportUploadException;
import com.quantpf.research.report.ReportUploadResult;
import com.quantpf.research.report.ReportUploadService;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PS-1 报告上传（详设 §5.7）。
 *
 * <p><b>执行顺序（不得调整）</b>：</p>
 * <ol>
 *   <li>取签名头（不验签、不查库）；</li>
 *   <li>纯内存格式校验 → 400 {@code INVALID_PARAM/INVALID_SCHEMA}；</li>
 *   <li>读文件字节（纯内存，验签入参必需）→ 验签；</li>
 *   <li>业务：MIME → 批次 → 归属 → sha → 幂等 → stage → 落库。</li>
 * </ol>
 *
 * <p>验签不通过时：不查业务库、不 stage、不写 {@code sys_oss}、不写 artifact、不写成功审计。</p>
 */
@RestController
public class ReportUploadController {

    static final String PATH = "/api/quant/integration/dify/v1/reports";

    private static final Logger LOG = LoggerFactory.getLogger(ReportUploadController.class);

    private final IntegrationInboundVerifier verifier;
    private final IntegrationErrorWriter errors;
    private final ReportUploadService service;

    public ReportUploadController(IntegrationInboundVerifier verifier, IntegrationErrorWriter errors,
                                  ReportUploadService service) {
        this.verifier = verifier;
        this.errors = errors;
        this.service = service;
    }

    /**
     * 上传报告。
     *
     * @param request multipart 请求
     * @return 200 或契约错误
     */
    @PostMapping(path = PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> upload(HttpServletRequest request) {
        String requestId = request.getHeader("X-Request-Id");
        try {
            if (!(request instanceof MultipartHttpServletRequest multipart)) {
                throw ReportUploadException.badRequest("INVALID_PARAM", "必须是 multipart/form-data");
            }
            ReportForm form = form(multipart);
            form.validateFormat();
            MultipartFile file = multipart.getFile("file");
            if (file == null) {
                throw ReportUploadException.badRequest("INVALID_PARAM", "缺少 file 部件");
            }
            byte[] bytes = file.getBytes();
            verifier.verifyMultipart(multipart, bytes, form);
            // 验签通过后若未带 X-Request-Id，生成一个并贯穿审计与错误体（验签失败不生成）
            requestId = ensureRequestId(requestId);
            ReportUploadResult result = service.upload(form, bytes, file.getContentType(), requestId);
            Map<String, Object> payload = new LinkedHashMap<>();
            // 成功体透出 requestId，便于 TA 侧与审计日志串联（追加字段，向后兼容）
            payload.put("requestId", requestId);
            payload.put("objectKey", result.objectKey());
            payload.put("sha256", result.sha256());
            payload.put("sizeBytes", result.sizeBytes());
            payload.put("mime", result.mime());
            payload.put("uploadedAt", result.uploadedAt().toString());
            return errors.ok(payload);
        } catch (IntegrationAuthException ex) {
            LOG.warn("PS-1 验签失败：code={}，requestId={}", ex.code(), requestId);
            return errors.write(ex.status(), ex.code(), ex.getMessage(), false, requestId);
        } catch (ReportUploadException ex) {
            LOG.warn("PS-1 上传被拒：code={}，requestId={}", ex.code(), requestId);
            return errors.write(ex.status(), ex.code(), ex.getMessage(), ex.status() == 503, requestId);
        } catch (IOException ex) {
            LOG.warn("PS-1 读取上传文件失败：requestId={}，error={}", requestId, ex.getClass().getSimpleName());
            return errors.write(400, "INVALID_PARAM", "读取上传文件失败", false, requestId);
        }
    }

    private static ReportForm form(MultipartHttpServletRequest request) {
        return new ReportForm(request.getParameter("PCode"), request.getParameter("TASCode"),
            request.getParameter("symbol"), request.getParameter("market"),
            request.getParameter("externalReportId"), request.getParameter("externalArtifactKey"),
            request.getParameter("artifactVersion"), request.getParameter("sha256"),
            request.getParameter("schemaVersion"));
    }

    /**
     * 缺失 {@code X-Request-Id} 时生成 {@code ps1-} + 16 位 hex，保证审计可串联。
     *
     * @param requestId 请求头原值
     * @return 非空请求 ID
     */
    static String ensureRequestId(String requestId) {
        if (requestId != null && !requestId.isBlank()) {
            return requestId;
        }
        return "ps1-" + String.format("%016x", java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }
}