package com.quantpf.research.data.release;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 过渡期数据联调放行配置（《过渡期免费数据源接入方案_详细设计》§3.7 的落地补充）。
 *
 * <p>背景：过渡期免费源入库的数据在 {@code quantpf_data_raw_snapshot.authorization_status}
 * 上如实记为 {@code PENDING}（不篡改原始事实），但联调阶段需要让 TradingAgents 读到这些数据。
 * 本配置提供**显式、可审计、可一键关闭**的放行开关，而不是靠"漏过滤"让数据流出去：</p>
 * <ul>
 *   <li>{@code enabled=true}：放行名单内的来源，同时在该数据集响应的 {@code warnings} 里
 *       追加 {@code TRANSITIONAL_SOURCE:<dataset>=<source>(TEST/UNVERIFIED)} 标签，
 *       让 TA 侧知道这批数据是过渡源、未经授权审核、不得作为最终结论依据。</li>
 *   <li>{@code enabled=false}（默认）：行为与放行前一致，名单内来源的数据不额外放行。</li>
 * </ul>
 *
 * <p>放行只影响"是否可用 + 是否告警"，**不修改**任何数据行、快照状态或质量标记；
 * 关闭开关后无需回滚数据。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.agent-data.transitional-release")
public class TransitionalReleaseProperties {

    /** 是否放行过渡源数据给 TA（默认关闭，需显式开启）。 */
    private boolean enabled = false;

    /** 放行的来源编码（对应 quantpf_market_bar.source，如 SINA）；空则不放行任何来源。 */
    private List<String> allowedSources = new ArrayList<>();

    /** 是否在响应 warnings 中追加过渡源标签（默认 true；关闭仅用于极端降噪，不建议）。 */
    private boolean appendWarning = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getAllowedSources() {
        return allowedSources;
    }

    public void setAllowedSources(List<String> allowedSources) {
        this.allowedSources = allowedSources == null ? new ArrayList<>() : allowedSources;
    }

    public boolean isAppendWarning() {
        return appendWarning;
    }

    public void setAppendWarning(boolean appendWarning) {
        this.appendWarning = appendWarning;
    }
}
