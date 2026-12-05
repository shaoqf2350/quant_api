package com.quantpf.research.task;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.ExecutionRoute;
import com.quantpf.domain.enums.ResearchTaskStatus;
import com.quantpf.domain.enums.ResearchTaskType;
import com.quantpf.research.config.ResearchProperties;
import com.quantpf.research.support.AuditUsers;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 研究任务工厂（《详设_2 代码落地指导文档》§2.1.2 工厂方法：类型扩展集中一处）。
 *
 * <p>按 taskType 组装任务实体：雪花 pkId、taskCode="RT-"+雪花、默认值
 * （执行路由 DIFY_STANDARD、优先级 5、有界重试 max_retry、超时按 Workflow Profile）、
 * 点时冻结 as_of_time、审计字段 createBy={@link AuditUsers#currentUserOrNull()}。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchTaskFactory {

    /** 默认队列优先级（小者先） */
    private static final int DEFAULT_PRIORITY = 5;

    /** 默认有界重试上限（配置缺失时兜底） */
    private static final int DEFAULT_MAX_RETRY = 2;

    /** 默认整体超时秒（配置缺失时兜底，详设_2 §2.4：60~180s） */
    private static final int DEFAULT_TIMEOUT_SECONDS = 180;

    private final Snowflake snowflake;
    private final ResearchProperties researchProperties;

    /**
     * 组装研究任务实体（不含幂等/校验逻辑，纯工厂）。
     *
     * @param bo            创建表单（taskType 已由服务层校验合法）
     * @param agentRequired 是否需要 TradingAgents 深度研究（辩论类任务强制为 true）
     * @return 待落库实体（status=CREATED，as_of_time 已冻结）
     */
    public ResearchTask create(ResearchTaskBo bo, boolean agentRequired) {
        ResearchTask task = new ResearchTask();
        BeanUtils.copyProperties(bo, task);
        if (task.getAssetType() == null) {
            task.setAssetType(switch (bo.getTaskType()) {
                case "STOCK_FUNDAMENTAL_RESEARCH" -> "STOCK";
                case "COMMODITY_SUPPLY_DEMAND" -> "FUTURES";
                case "SPOT_BASIS_TERM_STRUCTURE" -> "SPOT";
                default -> null;
            });
        }
        task.setPkId(snowflake.nextId());
        task.setTaskCode("RT-" + snowflake.nextId());
        task.setIdempotencyKey(StrUtil.blankToDefault(bo.getIdempotencyKey(), task.getTaskCode()));
        task.setStatus(ResearchTaskStatus.CREATED.name());
        // 辩论类任务强制 agent_required=1（详设_2 §2.7-5）
        boolean debateType = ResearchTaskType.TRADING_AGENTS_DEBATE.name().equals(bo.getTaskType())
            || ResearchTaskType.RISK_DEBATE.name().equals(bo.getTaskType());
        task.setAgentRequired(agentRequired || debateType ? 1 : 0);
        // 一期唯一合法路由：DIFY_STANDARD（DIFY_FALLBACK_DIRECT 须审批后显式登记，详设0 §5.12.1）
        task.setExecutionRoute(ExecutionRoute.DIFY_STANDARD.name());
        task.setDifyAppType("workflow");
        task.setPriority(bo.getPriority() != null ? bo.getPriority() : DEFAULT_PRIORITY);
        task.setMaxRetry(resolveMaxRetry());
        task.setRetryCount(0);
        task.setTimeoutSeconds(resolveTimeoutSeconds());
        // 点时冻结基准（回测/时间可见性校验用，详设_2 §1.4.1）
        task.setAsOfTime(LocalDateTime.now());
        task.setNotifyChannels(StrUtil.blankToDefault(bo.getNotifyChannels(),
            researchProperties.getNotify().getChannels()));
        task.setCreateBy(AuditUsers.currentUserOrNull());
        return task;
    }

    private int resolveMaxRetry() {
        int configured = researchProperties.getQueue().getRetryMax();
        return configured > 0 ? configured : DEFAULT_MAX_RETRY;
    }

    private int resolveTimeoutSeconds() {
        int configured = researchProperties.getDify().getDefaultTaskTimeoutSeconds();
        return configured > 0 ? configured : DEFAULT_TIMEOUT_SECONDS;
    }
}
