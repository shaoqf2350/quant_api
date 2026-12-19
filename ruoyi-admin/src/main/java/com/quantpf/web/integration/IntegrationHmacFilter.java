package com.quantpf.web.integration;

import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 阶段 3 D0 的 HMAC 验签过滤器（复用 {@link IntegrationHmacService#verifyJson}，不新写签名实现）。
 *
 * <p>只挂在 {@code /api/quant/agent/data/v1/*}；{@code /health} 只走 IP 白名单、不强制签名。
 * 成功后把 {@code Verified} 放进 {@code qpf.integration.verified}，供控制器读取。</p>
 */
public class IntegrationHmacFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(IntegrationHmacFilter.class);
    public static final String VERIFIED_ATTRIBUTE = AgentDataPaths.VERIFIED_ATTRIBUTE;

    private final IntegrationHmacService hmac;
    private final IntegrationErrorWriter errors;
    private final JsonMapper json = JsonMapper.builder().build();

    public IntegrationHmacFilter(IntegrationHmacService hmac, IntegrationErrorWriter errors) {
        this.hmac = hmac;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String path = request.getRequestURI();
        if (AgentDataPaths.HEALTH.equals(path)) {
            chain.doFilter(request, response);
            return;
        }
        byte[] rawBody = "GET".equalsIgnoreCase(request.getMethod()) ? new byte[0]
            : request.getInputStream().readAllBytes();
        var headers = new IntegrationHmacService.SignedHeaders(request.getHeader("X-Key-Id"),
            request.getHeader("X-Timestamp"), request.getHeader("X-Nonce"), request.getHeader("X-Signature"),
            request.getHeader("X-Request-Id"));
        try {
            var verified = hmac.verifyJson(IntegrationChannel.TA_PS, request.getMethod(), path, headers, rawBody);
            request.setAttribute(VERIFIED_ATTRIBUTE, verified);
        } catch (IntegrationAuthException ex) {
            LOG.warn("D0 验签失败：{}，path={}，requestId={}", ex.code(), path, headers.requestId());
            writeError(response, ex, headers.requestId());
            return;
        } catch (RuntimeException ex) {
            // 兜底（R28）：secret 解析、密钥表查询等环节可能抛出非 IntegrationAuthException 的运行时异常。
            // 这类异常若穿出过滤器，容器会直接掐断连接（客户端看到空回复），违反"任何鉴权失败都是 401 契约信封"。
            // 这里统一降级为 AUTH_KEY_UNKNOWN（401，retryable=false），日志只记异常类名，不记 secret。
            LOG.warn("D0 验签异常（已降级为 401 契约信封）：{}，path={}，requestId={}",
                ex.getClass().getSimpleName(), path, headers.requestId());
            writeError(response, new IntegrationAuthException("AUTH_SECRET_UNAVAILABLE", 401,
                "密钥不可用（" + ex.getClass().getSimpleName() + "），请检查 secret 注入"), headers.requestId());
            return;
        }
        chain.doFilter(new CachedBodyRequest(request, rawBody), response);
    }

    /**
     * 失败体与成功体同形：{@code {schemaVersion, ok:false, error:{code,message,retryable,requestId}}}。
     * 401 一律 {@code retryable=false}（重放同一签名无意义，需重新签名）。
     */
    private void writeError(HttpServletResponse response, IntegrationAuthException ex, String requestId)
        throws IOException {
        var entity = errors.write(ex.status(), AgentDataPaths.SCHEMA_VERSION, ex.code(), messageOf(ex.code()),
            false, requestId);
        response.setStatus(ex.status());
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(json.writeValueAsBytes(entity.getBody()));
    }

    /** 契约文案：只说事实，不回显 secret / 签名 / 期望值。 */
    private static String messageOf(String code) {
        return switch (code) {
            case "AUTH_TIMESTAMP_INVALID" -> "签名时间戳缺失或超出 ±5 分钟";
            case "AUTH_SIGNATURE_INVALID" -> "签名不匹配";
            case "AUTH_KEY_UNKNOWN" -> "X-Key-Id 未注册或不属于本作用域";
            case "AUTH_NONCE_REPLAY" -> "nonce 重放";
            default -> "未通过集成鉴权";
        };
    }

    /** 缓存 body，保证 @RequestBody 仍能读取。 */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                }

                @Override
                public int read() {
                    return input.read();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}