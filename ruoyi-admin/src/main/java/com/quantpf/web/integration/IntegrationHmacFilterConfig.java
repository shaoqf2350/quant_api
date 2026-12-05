package com.quantpf.web.integration;

import com.quantpf.research.integration.security.IntegrationHmacService;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * D0 验签过滤器注册（5C 裁决：复用 IntegrationHmacService，不新写实现）。
 */
@Configuration(proxyBeanMethods = false)
public class IntegrationHmacFilterConfig {

    static final String PATH = AgentDataPaths.BASE + "/*";

    @Bean
    public FilterRegistrationBean<IntegrationHmacFilter> integrationHmacFilterRegistration(
        IntegrationHmacService hmac, IntegrationErrorWriter errors) {
        var registration = new FilterRegistrationBean<>(new IntegrationHmacFilter(hmac, errors));
        registration.addUrlPatterns(PATH);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        registration.setName("integrationHmacFilter");
        return registration;
    }

    /**
     * 方法守卫：排在验签之后（+30），无签名先 401，已鉴权的方法错才 405。
     *
     * @param errors 错误 envelope 写出器
     * @return 注册项
     */
    @Bean
    public FilterRegistrationBean<AgentDataMethodGuardFilter> agentDataMethodGuardRegistration(
        IntegrationErrorWriter errors) {
        var registration = new FilterRegistrationBean<>(new AgentDataMethodGuardFilter(errors));
        registration.addUrlPatterns(PATH);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 30);
        registration.setName("agentDataMethodGuardFilter");
        return registration;
    }
}