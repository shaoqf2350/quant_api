package com.quantpf.web.controller;

import com.quantpf.web.integration.IntegrationErrorWriter;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Map;

/**
 * TA PS-2 入口的报文边界（详设 §5.9、IMPL-2.6）。
 *
 * <p>与旧 {@link SeminarCallbackFilterConfig} 同 path、不同开关：旧链路默认关闭，本链路由
 * {@code quantpf.research.seminar.ta.callback.enabled} 控制。405/413 必须返回<b>契约 envelope</b>
 * （旧 filter 返回空 body，TA 侧无法区分错误），且把 {@code Content-Type} 改写为
 * {@code application/octet-stream}，防止下游 JSON/XSS 包装器重写报文导致验签失败。</p>
 */
@ConditionalOnProperty(prefix = "quantpf.research.seminar.ta.callback", name = "enabled", havingValue = "true")
@Configuration(proxyBeanMethods = false)
public class TaSeminarEventFilterConfig {

    private static final Logger LOG = LoggerFactory.getLogger(TaSeminarEventFilterConfig.class);

    /** 原始报文字节属性名。 */
    public static final String RAW_BYTES = TaSeminarEventFilterConfig.class.getName() + ".raw";
    /** 原始 Content-Type 属性名（仅用于日志/排障）。 */
    public static final String JSON_TYPE = TaSeminarEventFilterConfig.class.getName() + ".type";

    /** 契约上限 2 MiB。 */
    static final int MAX_EVENT_BYTES = 2 * 1024 * 1024;

    private final IntegrationErrorWriter errors;

    public TaSeminarEventFilterConfig(IntegrationErrorWriter errors) {
        this.errors = errors;
    }

    /**
     * 注册报文边界过滤器。
     *
     * @return 注册 Bean
     */
    @Bean
    public FilterRegistrationBean<Filter> taSeminarEventBodyFilter() {
        JsonMapper json = JsonMapper.builder().build();
        Filter filter = (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            var out = (HttpServletResponse) response;
            if (!"POST".equals(http.getMethod())) {
                write(out, json, errors.write(405, "METHOD_NOT_ALLOWED", "只接受 POST", false,
                    http.getHeader("X-Request-Id")));
                return;
            }
            if (http.getContentLengthLong() > MAX_EVENT_BYTES) {
                write(out, json, errors.write(413, "PAYLOAD_TOO_LARGE", "报文超过 2 MiB", false,
                    http.getHeader("X-Request-Id")));
                return;
            }
            byte[] bytes = http.getInputStream().readNBytes(MAX_EVENT_BYTES + 1);
            if (bytes.length > MAX_EVENT_BYTES) {
                write(out, json, errors.write(413, "PAYLOAD_TOO_LARGE", "报文超过 2 MiB", false,
                    http.getHeader("X-Request-Id")));
                return;
            }
            http.setAttribute(RAW_BYTES, bytes);
            http.setAttribute(JSON_TYPE, http.getContentType());
            chain.doFilter(new HttpServletRequestWrapper(http) {
                @Override
                public String getContentType() {
                    return "application/octet-stream";
                }
            }, response);
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(SeminarCallbackSignature.PATH);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("taSeminarEventBodyFilter");
        return registration;
    }

    private static void write(HttpServletResponse response, JsonMapper json,
                              ResponseEntity<Map<String, Object>> entity) throws IOException {
        LOG.warn("PS-2 入口被过滤器拒绝：status={}", entity.getStatusCode().value());
        response.setStatus(entity.getStatusCode().value());
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(json.writeValueAsBytes(entity.getBody()));
    }
}