package com.quantpf.web.controller;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** Bound the raw callback body before a general JSON filter has a chance to buffer or rewrite it. */
@ConditionalOnProperty(prefix = "quantpf.research.seminar.callback", name = "enabled", havingValue = "true")
@Configuration(proxyBeanMethods = false)
class SeminarCallbackFilterConfig {
    static final String RAW_BYTES = SeminarCallbackFilterConfig.class.getName() + ".raw";
    static final String JSON_TYPE = SeminarCallbackFilterConfig.class.getName() + ".type";

    @ConditionalOnProperty(prefix = "quantpf.research.seminar.callback", name = "enabled", havingValue = "true")
    @Bean
    FilterRegistrationBean<Filter> seminarCallbackBodyFilter() {
        Filter filter = (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            var out = (HttpServletResponse) response;
            int limit = com.quantpf.research.seminar.SeminarResultPayload.MAX_EVENT_BYTES;
            if (!"POST".equals(http.getMethod())) { out.setStatus(405); return; }
            if (http.getContentLengthLong() > limit) { out.setStatus(413); return; }
            var bytes = http.getInputStream().readNBytes(limit + 1);
            if (bytes.length > limit) { out.setStatus(413); return; }
            http.setAttribute(RAW_BYTES, bytes);
            http.setAttribute(JSON_TYPE, http.getContentType());
            // Below this boundary the controller uses the saved raw bytes, not downstream JSON/XSS wrappers.
            chain.doFilter(new HttpServletRequestWrapper(http) {
                @Override public String getContentType() { return "application/octet-stream"; }
            }, response);
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(SeminarCallbackSignature.PATH);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        return registration;
    }
}
