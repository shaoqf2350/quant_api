package com.quantpf.web.integration;

import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.report.ReportForm;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/**
 * 入站验签的**唯一 web 层适配器**（详设 §4.9）。
 *
 * <p>只做三件事：取签名头组装 {@code SignedHeaders}、取 {@code method/requestURI}、转发给
 * {@link IntegrationHmacService}。<b>不</b>拼 canonical、<b>不</b>算 HMAC、<b>不</b>查 key 表、
 * <b>不</b>写 nonce、<b>不</b>把异常改写成自有错误码。</p>
 *
 * <p>PS-1 上传/下载、PS-2 回调、D0–D25 共用同一把 {@code TA_PS} 作用域密钥。</p>
 */
@Component
public class IntegrationInboundVerifier {

    private final IntegrationHmacService hmac;

    public IntegrationInboundVerifier(IntegrationHmacService hmac) {
        this.hmac = hmac;
    }

    /**
     * 校验 JSON 入站请求（PS-2 回调用）。
     *
     * @param request HTTP 请求
     * @param rawBody 原始请求体字节
     * @return 验签结果
     */
    public IntegrationHmacService.Verified verifyJson(HttpServletRequest request, byte[] rawBody) {
        return hmac.verifyJson(IntegrationChannel.TA_PS, request.getMethod(), request.getRequestURI(),
            headers(request), rawBody);
    }

    /**
     * 校验 PS-1 multipart 上传（十二段 canonical）。
     *
     * @param request   HTTP 请求
     * @param fileBytes 文件原始字节（{@code MultipartFile.getBytes()}）
     * @param form      已通过格式校验的表单
     * @return 验签结果
     */
    public IntegrationHmacService.Verified verifyMultipart(HttpServletRequest request, byte[] fileBytes,
                                                           ReportForm form) {
        return hmac.verifyMultipart(IntegrationChannel.TA_PS, headers(request), fileBytes,
            form.pcode(), form.tasCode(), form.externalReportId(), form.externalArtifactKey(),
            form.artifactVersion(), form.symbol(), form.market());
    }

    /**
     * 取签名头组装 {@code SignedHeaders}；缺失即为空串，由 HMAC 服务判定。
     *
     * @param request HTTP 请求
     * @return 签名头
     */
    public IntegrationHmacService.SignedHeaders headers(HttpServletRequest request) {
        return new IntegrationHmacService.SignedHeaders(header(request, "X-Key-Id"),
            header(request, "X-Timestamp"), header(request, "X-Nonce"), header(request, "X-Signature"),
            header(request, "X-Request-Id"));
    }

    private static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value == null ? "" : value;
    }
}