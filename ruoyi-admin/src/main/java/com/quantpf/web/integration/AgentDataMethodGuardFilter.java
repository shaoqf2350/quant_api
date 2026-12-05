package com.quantpf.web.integration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;

/**
 * AGENT-DATA 方法守卫：同一 path 上只允许契约规定的方法，其余一律 405（契约 §5.10.0，**不是 404**）。
 *
 * <p>为什么用过滤器而不是 {@code @RestControllerAdvice}：{@code assignableTypes} 的作用域依赖
 * handler method，而 405 恰恰发生在"没有匹配到方法"的场景（如 {@code PUT /readiness}、
 * {@code POST /health}），此时没有 handler 上下文，advice 不生效、body 退化成框架默认形态。
 * 过滤器不依赖 handler，且天然只作用于 {@code /api/quant/agent/data/v1/*}，不污染其它模块。</p>
 *
 * <p>挂载次序：IP 白名单（+10）→ HMAC 验签（+20）→ 本守卫（+30）→ 控制器。
 * 因此无签名请求先得 401，已鉴权的方法错才得 405——这是安全边界的正常次序。</p>
 *
 * @author QuantPF
 */
public class AgentDataMethodGuardFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(AgentDataMethodGuardFilter.class);

    private final IntegrationErrorWriter errors;
    private final JsonMapper json = JsonMapper.builder().build();

    public AgentDataMethodGuardFilter(IntegrationErrorWriter errors) {
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String path = request.getRequestURI();
        String method = request.getMethod();
        boolean health = AgentDataPaths.HEALTH.equals(path);
        String allowed = health ? "GET" : "POST";
        if (allowed.equalsIgnoreCase(method)) {
            chain.doFilter(request, response);
            return;
        }
        LOG.warn("AGENT-DATA 方法不符：method={}，path={}，允许={}", method, path, allowed);
        var entity = errors.write(405, AgentDataPaths.SCHEMA_VERSION, "METHOD_NOT_ALLOWED",
            health ? "/health 只接受 GET" : "该接口只接受 POST", false, request.getHeader("X-Request-Id"));
        response.setStatus(405);
        response.setHeader("Allow", allowed);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(json.writeValueAsBytes(entity.getBody()));
    }
}
