package com.quantpf.web.integration;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 机器接口来源 IP 过滤器注册（详设 §5.7 第 4 条）。
 *
 * <p>顺序 {@code HIGHEST_PRECEDENCE + 10}，<b>先于 Sa-Token 拦截器</b>；路径
 * {@code /api/quant/integration/*}（含更深层路径）。阶段 3 的
 * {@code /api/quant/agent/data/v1/**} 复用同一个过滤器与 {@code quantpf.integration.allowed-ips}，
 * 不得再写第二套。</p>
 *
 * @author QuantPF
 */
@Configuration(proxyBeanMethods = false)
@RequiredArgsConstructor
public class IntegrationIpGuardConfig {

    private static final Logger LOG = LoggerFactory.getLogger(IntegrationIpGuardConfig.class);

    /** 机器接口统一前缀。 */
    static final String PATH = "/api/quant/integration/*";

    private final IntegrationGuardProperties properties;
    private final IntegrationErrorWriter errors;

    /**
     * 注册来源 IP 过滤器。
     *
     * @return 注册 Bean
     */
    @Bean
    public FilterRegistrationBean<IntegrationIpGuardFilter> integrationIpGuardRegistration() {
        var registration = new FilterRegistrationBean<>(
            new IntegrationIpGuardFilter(properties, errors));
        registration.addUrlPatterns(PATH, AgentDataPaths.BASE + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("integrationIpGuardFilter");
        var entries = properties.normalized();
        if (entries.isEmpty()) {
            LOG.warn("quantpf.integration.allowed-ips 为空，机器接口将拒绝所有来源（fail-closed）");
        } else if (properties.loopbackOnly()) {
            LOG.warn("未登记外部来源 IP，联调前必须填写 quantpf.integration.allowed-ips（当前仅回环：{}）",
                entries);
        }
        LOG.info("已注册机器接口来源 IP 过滤器：{}，白名单 {} 条", PATH, entries.size());
        return registration;
    }
}