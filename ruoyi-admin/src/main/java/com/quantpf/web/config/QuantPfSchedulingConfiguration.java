package com.quantpf.web.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * QuantPF 定时任务调度配置。
 *
 * <p>底座 RuoYi-Vue-Plus 默认未开启 Spring {@code @Scheduled} 调度（作业统一走 XXL-JOB/SnailJob），
 * 模块二任务补偿链（{@code TaskTimeoutCompensator}：RUNNING 超时扫描 / RETRYABLE 重入队扫描）
 * 依赖 {@code @Scheduled}，故按《详设_2 代码落地指导文档》施工要求新增本配置（不改底座既有类）。</p>
 *
 * <p>注：{@code @EnableAsync} 已由底座 {@code org.dromara.common.core.config.ApplicationConfig}
 * 全局开启，此处不重复声明。</p>
 *
 * @author QuantPF
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class QuantPfSchedulingConfiguration {
}
