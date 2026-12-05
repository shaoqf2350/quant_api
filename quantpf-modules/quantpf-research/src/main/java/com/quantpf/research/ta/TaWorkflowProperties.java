package com.quantpf.research.ta;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * TA-1 派发配置（前缀 {@code quantpf.research.seminar.ta}）。
 *
 * <p>只承载配置，不含业务逻辑。默认 {@code enabled=false}，未启用时不装配
 * {@link DifyTaWorkflowClient}、不调度 {@link SeminarTaOutboxWorker}，
 * {@code SeminarTaskService.dispatch} 继续走既有按 subject 派发分支。</p>
 *
 * <p><b>secret 红线</b>：{@code workflow.apiKey} 只允许来自环境变量/Secret，
 * 不得写入仓库、不得入库明文、不得出现在日志。日志只允许出现 pcode 与 requestId。</p>
 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "quantpf.research.seminar.ta")
public class TaWorkflowProperties {

    /** 总开关；false 时本阶段新增的派发链路完全不参与。 */
    private boolean enabled = false;

    /** 派发节流（详设 §6.10）。 */
    private Throttle throttle = new Throttle();

    /** Dify Workflow 入口（§5.1 TA-1a）。 */
    private Workflow workflow = new Workflow();

    /** 我方投递账本的目标身份（非 TA 契约字段）。 */
    private Target target = new Target();

    /**
     * 派发节流阈值。
     *
     * <p>TA 实际容量为 1 RUNNING + 10 QUEUED = 11 个非终态；我方默认取 10 留 1 个余量，
     * 可配到 11，<b>不得大于 11</b>（启动即校验失败，避免配错后被动承受 TA 503）。</p>
     */
    @Data
    public static class Throttle {
        /** 允许的非终态批次上限，取值 1–11。 */
        @Min(1)
        @Max(11)
        private int maxNonTerminal = 10;
    }

    /**
     * 我方投递账本的目标身份，写入 {@code integration_outbox} 的
     * {@code environment/provider/service_principal} 三列，并参与
     * {@code uk_rio_scope_event} / {@code uk_rio_scope_idem} 唯一键。
     *
     * <p><b>上线后不得更改</b>：改了同一 PCode 会生成第二行 outbox。
     * 三值均非空，且 provider 与旧 Dify 派发链路（{@code dify}）刻意区分，避免唯一键互撞。</p>
     */
    @Data
    public static class Target {
        /** 接收方环境，与 {@code quantpf.research.seminar.gateway.environment} 同源，缺省 {@code TEST}。 */
        private String environment = "TEST";

        /** 接收方提供方；固定 {@code tradingagents}。 */
        private String provider = "tradingagents";

        /** 接收方服务主体；固定 {@code dify-ta-workflow}。 */
        private String principal = "dify-ta-workflow";
    }

    /**
     * Dify Workflow 端点。
     *
     * <p>接收方身份不在此处，见 {@link Target}。</p>
     */
    @Data
    public static class Workflow {
        /** 工作流运行端点，含 {@code /v1/workflows/run}；空值表示未配置（fail-closed）。 */
        private String url = "";

        /** Dify 应用凭据；只允许 Secret 注入。 */
        private String apiKey = "";

        /** 建立连接超时。 */
        private Duration connectTimeout = Duration.ofSeconds(5);

        /** 同步读超时（blocking 20 秒预算）。 */
        private Duration readTimeout = Duration.ofSeconds(20);
    }
}