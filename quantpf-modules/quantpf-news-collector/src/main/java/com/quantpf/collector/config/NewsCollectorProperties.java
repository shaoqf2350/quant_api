package com.quantpf.collector.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 临时多源采集模块配置（默认关闭）。
 *
 * <p>阶段 1 只提供框架：不改动现有巨潮采集和 TA 接口；真实源接入前必须先把
 * {@code enabled} 打开且源记录 enabled=1，并完成实测清单。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.collector")
public class NewsCollectorProperties {

    /** 采集引擎总开关（默认关闭；关闭时 job 不扫描任何源）。 */
    private boolean enabled = false;
    /** 单次调度最多处理的到期源数量。 */
    private int dispatchBatchSize = 20;
    /** 连续失败达到该次数后转入 PAUSED（慢探活）并发布系统消息告警。 */
    private int failureThreshold = 3;
    /** PAUSED 后慢探活间隔（秒）。 */
    private long pauseProbeSeconds = 1800L;
    /** 失败重试基础退避（毫秒，指数递增，无抖动；测试可注入 sleeper）。 */
    private long retryBackoffMs = 500L;
    /** 失败重试最大退避（毫秒）。 */
    private long maxBackoffMs = 30000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getDispatchBatchSize() {
        return dispatchBatchSize;
    }

    public void setDispatchBatchSize(int dispatchBatchSize) {
        this.dispatchBatchSize = Math.max(1, dispatchBatchSize);
    }

    public int getFailureThreshold() {
        return failureThreshold;
    }

    public void setFailureThreshold(int failureThreshold) {
        this.failureThreshold = Math.max(1, failureThreshold);
    }

    public long getPauseProbeSeconds() {
        return pauseProbeSeconds;
    }

    public void setPauseProbeSeconds(long pauseProbeSeconds) {
        this.pauseProbeSeconds = Math.max(60L, pauseProbeSeconds);
    }

    public long getRetryBackoffMs() {
        return retryBackoffMs;
    }

    public void setRetryBackoffMs(long retryBackoffMs) {
        this.retryBackoffMs = Math.max(0L, retryBackoffMs);
    }

    public long getMaxBackoffMs() {
        return maxBackoffMs;
    }

    public void setMaxBackoffMs(long maxBackoffMs) {
        this.maxBackoffMs = Math.max(0L, maxBackoffMs);
    }
}
