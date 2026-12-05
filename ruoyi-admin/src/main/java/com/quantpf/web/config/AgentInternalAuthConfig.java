package com.quantpf.web.config;

import com.quantpf.research.config.ResearchProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Dify(TradingAgents) 内部只读接口鉴权配置（《详设_2 代码落地指导文档》§2.5）。
 *
 * <p>机器态接口 {@code /api/quant/agent/v1/**} 无用户登录会话，不走 Sa-Token 用户鉴权
 * （已在 application.yml security.excludes 中放行），由本过滤器执行多层防护：</p>
 * <ol>
 *     <li>内部服务 Token：请求头 {@code X-Internal-Token} 与配置值恒定时间比较（未配置 Token 时拒绝一切请求，安全默认）；</li>
 *     <li>IP 白名单：仅允许 Dify/TA 宿主内网地址；</li>
 *     <li>只读红线：该路径下拒绝一切非 GET 请求（QPF-AGENT-003），从入口层杜绝写操作；</li>
 *     <li>全量调用审计日志（warn 级记录拒绝原因，info 级 debug 记录放行请求）。</li>
 * </ol>
 *
 * @author QuantPF
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class AgentInternalAuthConfig {

    /** 内部 Token 请求头名称 */
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    /** 统一基础路径（与 ResearchProperties.AgentApi.basePath 保持一致） */
    private static final String AGENT_API_PATH = "/api/quant/agent/v1/";

    private final ResearchProperties researchProperties;

    /**
     * 注册内部接口鉴权过滤器（最高优先级，先于业务处理）。
     *
     * @return 过滤器注册 Bean
     */
    @Bean
    public FilterRegistrationBean<AgentInternalAuthFilter> agentInternalAuthFilterRegistration() {
        FilterRegistrationBean<AgentInternalAuthFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new AgentInternalAuthFilter(researchProperties.getAgentApi()));
        registration.addUrlPatterns(AGENT_API_PATH + "*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("agentInternalAuthFilter");
        log.info("已注册 Dify(TA) 内部接口鉴权过滤器：{}*", AGENT_API_PATH);
        return registration;
    }

    /**
     * 内部接口鉴权过滤器：Token + IP 白名单 + 只读方法校验。
     */
    static class AgentInternalAuthFilter extends OncePerRequestFilter {

        private final ResearchProperties.AgentApi agentApi;

        AgentInternalAuthFilter(ResearchProperties.AgentApi agentApi) {
            this.agentApi = agentApi;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
            // 1) 只读红线：非 GET 一律拒绝（详设2 §26.5：内部路径无任何写接口）
            if (!"GET".equalsIgnoreCase(request.getMethod())) {
                log.warn("内部接口拒绝非只读请求：method={}, uri={}, ip={}（QPF-AGENT-003）",
                    request.getMethod(), request.getRequestURI(), request.getRemoteAddr());
                writeError(response, HttpServletResponse.SC_METHOD_NOT_ALLOWED, "QPF-AGENT-003", "只读接口不接受写请求");
                return;
            }
            // 2) 内部 Token 校验（未配置 Token 视为未开通，拒绝一切请求——安全默认）
            String configuredToken = agentApi.getInternalToken();
            String requestToken = request.getHeader(INTERNAL_TOKEN_HEADER);
            if (configuredToken == null || configuredToken.isBlank()
                || requestToken == null || !constantTimeEquals(configuredToken, requestToken)) {
                log.warn("内部接口 Token 校验失败：uri={}, ip={}（QPF-AGENT-001）", request.getRequestURI(), request.getRemoteAddr());
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "QPF-AGENT-001", "内部服务 Token 校验失败");
                return;
            }
            // 3) IP 白名单校验
            String remoteIp = request.getRemoteAddr();
            if (!isIpAllowed(remoteIp)) {
                log.warn("内部接口 IP 白名单拒绝：uri={}, ip={}（QPF-AGENT-002）", request.getRequestURI(), remoteIp);
                writeError(response, HttpServletResponse.SC_FORBIDDEN, "QPF-AGENT-002", "IP 白名单拒绝");
                return;
            }
            log.debug("内部接口放行：uri={}, ip={}", request.getRequestURI(), remoteIp);
            chain.doFilter(request, response);
        }

        /**
         * 恒定时间字符串比较（防时序侧信道）。
         */
        private static boolean constantTimeEquals(String a, String b) {
            if (a == null || b == null) {
                return false;
            }
            return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
        }

        /**
         * IP 白名单判断（CSV 配置；空配置时仅放行环回地址）。
         */
        private boolean isIpAllowed(String remoteIp) {
            if (remoteIp == null) {
                return false;
            }
            String allowedIps = agentApi.getAllowedIps();
            if (allowedIps == null || allowedIps.isBlank()) {
                return "127.0.0.1".equals(remoteIp) || "0:0:0:0:0:0:0:1".equals(remoteIp);
            }
            for (String allowed : allowedIps.split(",")) {
                if (allowed.trim().equals(remoteIp)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 输出与底座 R 结构一致的错误 JSON（HTTP 状态码同时置为对应错误码）。
         */
        private void writeError(HttpServletResponse response, int httpStatus, String code, String msg) throws IOException {
            response.setStatus(httpStatus);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            // 手工拼接固定结构，避免引入序列化器差异；msg/code 均为受控常量，无注入风险
            response.getWriter().write("{\"code\":" + httpStatus + ",\"msg\":\"" + msg + "（" + code + "）\",\"data\":null}");
        }
    }
}
