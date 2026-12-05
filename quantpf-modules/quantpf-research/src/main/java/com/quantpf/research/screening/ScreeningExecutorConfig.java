package com.quantpf.research.screening;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 筛选异步执行线程池配置（《详设_2 落地指导》§2.3：触发接口立即返回 runId，筛选异步执行）。
 *
 * <p>独立于底座 {@code scheduledExecutorService}（其为 CallerRunsPolicy，饱和时会阻塞 HTTP 线程，
 * 违背「触发立即返回」语义）。本池饱和时 AbortPolicy 快速拒绝，由
 * {@link ScreeningServiceImpl#triggerScreening} 捕获并将运行终态化为 FAILED。</p>
 *
 * @author QuantPF
 */
@Configuration
public class ScreeningExecutorConfig {

    /** 筛选执行线程池 Bean 名 */
    public static final String EXECUTOR_BEAN_NAME = "screeningExecutor";

    /**
     * 筛选执行线程池：筛选为低频长任务（周频/日频/手动），小池 + 有界队列即可。
     *
     * @return ThreadPoolTaskExecutor
     */
    @Bean(name = EXECUTOR_BEAN_NAME)
    public Executor screeningExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(10);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("screening-run-");
        // 饱和快速拒绝（AbortPolicy）：由触发方终态化 run=FAILED，不阻塞 HTTP 线程
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.initialize();
        return executor;
    }
}
