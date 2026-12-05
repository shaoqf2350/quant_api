package com.quantpf.web.config;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * QuantPF 统一雪花主键生成器配置。
 *
 * <p>背景：底座 {@code MybatisPlusConfig#idGenerator()} 使用 {@code DefaultIdentifierGenerator(NetUtil.getLocalhost())}
 * 按本机 IP 推导 workerId，与 QuantPF 业务侧手动发号（{@code quantpf.snowflake.worker-id/datacenter-id}）不同源，
 * 多实例部署时存在撞号风险。</p>
 *
 * <p>本配置以 {@code @Primary} 覆盖底座发号器，使 MP 主键（@TableId ASSIGN_ID）与业务手动发号
 * （task_code/event_code/card_code/news_code 后缀等）共用同一套 workerId/datacenterId
 * （《详设_2 代码落地指导文档》§1.1.1）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class QuantPfIdentifierGeneratorConfiguration {

    /**
     * MP 主键发号器：委托共享的 Hutool {@link Snowflake} Bean（quantpfSnowflake）。
     *
     * <p>注册为 {@code @Primary}，按类型注入时优先于底座 {@code idGenerator}。</p>
     *
     * @param snowflake 共享雪花生成器（workerId/datacenterId 由 quantpf.snowflake.* 配置）
     * @return MP 主键生成器
     */
    @Bean
    @Primary
    public IdentifierGenerator quantPfIdentifierGenerator(Snowflake snowflake) {
        log.info("QuantPF 统一雪花发号器已启用：MP 主键与业务发号共用同一 workerId/datacenterId");
        return new QuantPfIdentifierGenerator(snowflake);
    }

    /**
     * IdentifierGenerator 实现：nextId 委托共享 Snowflake，保证双发号器同源。
     */
    @RequiredArgsConstructor
    static class QuantPfIdentifierGenerator implements IdentifierGenerator {

        /** 共享雪花生成器（与业务侧手动发号同一实例） */
        private final Snowflake snowflake;

        @Override
        public Number nextId(Object entity) {
            return snowflake.nextId();
        }
    }
}
