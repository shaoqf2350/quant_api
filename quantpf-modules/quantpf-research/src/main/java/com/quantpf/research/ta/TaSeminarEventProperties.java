package com.quantpf.research.ta;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * TA PS-2 入口开关（详设 §5.9、IMPL-2.6 第 1 条）。
 *
 * <p>旧 Dify 回调与 TA PS-2 <b>共用同一 path</b>：{@code /api/quant/integration/dify/v1/seminar-events}。
 * 两个开关同时为 true 时 Spring 会因两个 controller 抢同一路由而启动失败（或旧 filter 先吞掉报文），
 * 因此这里 fail-fast，把冲突说清楚。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "quantpf.research.seminar.ta.callback")
public class TaSeminarEventProperties {

    /** TA PS-2 入口开关（默认关闭）。 */
    private boolean enabled;

    /** 旧 Dify 回调开关（只读，用于互斥校验）。 */
    @Value("${quantpf.research.seminar.callback.enabled:false}")
    private boolean legacyEnabled;

    /** 启动即校验两个开关不能同时打开。 */
    @PostConstruct
    public void validate() {
        assertOnlyOneEnabled(enabled, legacyEnabled);
    }

    /**
     * 互斥规则。
     *
     * @param ta     TA PS-2 开关
     * @param legacy 旧 Dify 回调开关
     */
    public static void assertOnlyOneEnabled(boolean ta, boolean legacy) {
        if (ta && legacy) {
            throw new IllegalStateException("旧 Dify 回调与 TA PS-2 共用同一 path，只能开一个：请把 "
                + "quantpf.research.seminar.callback.enabled 或 quantpf.research.seminar.ta.callback.enabled 之一置为 false");
        }
    }
}