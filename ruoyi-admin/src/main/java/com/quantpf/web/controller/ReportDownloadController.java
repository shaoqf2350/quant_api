package com.quantpf.web.controller;

import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.report.ReportDownloadException;
import com.quantpf.research.report.ReportDownloadResult;
import com.quantpf.research.report.ReportDownloadService;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.regex.Pattern;

/**
 * PS-1 报告下载·模式 A（TA 拉取；详设 §5.8、IMPL-2.4）。
 *
 * <p><b>顺序固定</b>：① TA_PS HMAC（空 body，第五段自动落空体 SHA-256）→
 * ② 生成/沿用请求 ID → ③ 路径格式 400 → ④ 批次 404 → ⑤ 归属 403 → ⑥ 无产物 404 →
 * ⑦ 来源 403 → ⑧ 未就绪 409 → ⑨ 选版 → ⑩ 读对象 503 → ⑪ 审计 + 200。</p>
 *
 * <p>IP 白名单已由 {@code IntegrationIpGuardFilter} 前置（403 {@code AUTH_IP_DENIED}），此处不重复。</p>
 */
@RestController
public class ReportDownloadController {

    static final String PATH = "/api/quant/integration/dify/v1/reports/{pcode}/{tasCode}";

    private static final Logger LOG = LoggerFactory.getLogger(ReportDownloadController.class);

    private static final Pattern PCODE = Pattern.compile("[0-9]{19}");
    private static final Pattern TAS_CODE = Pattern.compile("[A-Za-z0-9_-]{1,24}");

    private final IntegrationInboundVerifier verifier;
    private final IntegrationErrorWriter errors;
    private final ReportDownloadService service;

    public ReportDownloadController(IntegrationInboundVerifier verifier, IntegrationErrorWriter errors,
                                    ReportDownloadService service) {
        this.verifier = verifier;
        this.errors = errors;
        this.service = service;
    }

    /**
     * 下载报告。
     *
     * @param pcode   PCode
     * @param tasCode TASCode
     * @param request HTTP 请求（仅取头）
     * @return 成功为字节流，失败为契约 envelope
     */
    @GetMapping(PATH)
    public ResponseEntity<?> download(@PathVariable("pcode") String pcode,
                                      @PathVariable("tasCode") String tasCode,
                                      HttpServletRequest request) {
        long start = System.nanoTime();
        String requestId = request.getHeader("X-Request-Id");
        String status = "200";
        try {
            // ① 验签：GET 无 body，HmacCanonical 自动使用 EMPTY_BODY_SHA256
            IntegrationHmacService.Verified verified = verifier.verifyJson(request, new byte[0]);
            // ② 请求 ID
            requestId = ReportUploadController.ensureRequestId(requestId);
            LOG.info("PS-1 下载入口：requestId={}，pcode={}，tasCode={}，keyId={}，remoteAddr={}", requestId,
                pcode, tasCode, verified.key().keyId(), request.getRemoteAddr());

            // ③ 路径格式（验签之后才校验，顺序不得前移）
            if (!PCODE.matcher(pcode).matches()) {
                throw ReportDownloadException.invalidIdentifier("PCode 必须为 19 位数字");
            }
            if (!TAS_CODE.matcher(tasCode).matches()) {
                throw ReportDownloadException.invalidIdentifier("TASCode 格式不合法");
            }

            ReportDownloadResult result = service.download(pcode, tasCode, requestId, verified.key().keyId());
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.CONTENT_TYPE, "application/octet-stream");
            headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + result.fileName() + "\"");
            headers.set("X-Content-SHA256", result.sha256());
            headers.set("X-Content-Type-Options", "nosniff");
            headers.setCacheControl("no-store");
            headers.setContentLength(result.bytes().length);
            return new ResponseEntity<>(result.bytes(), headers, HttpStatus.OK);
        } catch (IntegrationAuthException ex) {
            status = Integer.toString(ex.status());
            LOG.warn("PS-1 下载验签失败：code={}，requestId={}，pcode={}，tasCode={}", ex.code(), requestId,
                pcode, tasCode);
            return errors.write(ex.status(), ex.code(), ex.getMessage(), false, requestId);
        } catch (ReportDownloadException ex) {
            status = Integer.toString(ex.status());
            LOG.warn("PS-1 下载被拒：code={}，requestId={}，pcode={}，tasCode={}，reason={}", ex.code(), requestId,
                pcode, tasCode, ex.getMessage());
            return errors.write(ex.status(), ex.code(), ex.getMessage(), ex.retryable(), requestId);
        } catch (RuntimeException ex) {
            status = "500";
            LOG.error("PS-1 下载未受控异常：pcode={}，tasCode={}，requestId={}", pcode, tasCode, requestId, ex);
            throw ex;
        } finally {
            LOG.info("PS-1 下载出口：status={}，pcode={}，tasCode={}，requestId={}，durationMs={}", status,
                pcode, tasCode, requestId, (System.nanoTime() - start) / 1_000_000);
        }
    }
}