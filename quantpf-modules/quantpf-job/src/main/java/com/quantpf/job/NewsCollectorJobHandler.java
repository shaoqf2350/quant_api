package com.quantpf.job;

import com.quantpf.collector.core.CollectorEngine;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 临时多源采集调度入口（阶段 1 框架）。
 *
 * <p>默认不注册/不启用：需先在 XXL-JOB 登记任务（trigger_status=0）并设
 * {@code quantpf.collector.enabled=true}，且源必须通过第 7 条实测清单后才开启。
 * 关闭时调用为空操作。引擎内部已做单源异常隔离，本方法不向调度器抛出源异常。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NewsCollectorJobHandler {

    private final CollectorEngine collectorEngine;

    @XxlJob("newsCollectorDispatchJob")
    public void newsCollectorDispatchJob() {
        CollectorEngine.DispatchSummary summary = collectorEngine.dispatchDueSources();
        log.info("[newsCollectorDispatchJob] processed={} created={} failed={}",
            summary.processed(), summary.created(), summary.failed());
    }
}
