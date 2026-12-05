package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 多智能体深度分析提交业务对象（《详设_2 落地指导》§2.3 AgentTaskService / §2.7-5）。
 * <p>经 Dify Workflow 触发 TradingAgents（TRADING_AGENTS_DEBATE/RISK_DEBATE），
 * agent_run 记录提交/开始/结束/耗时/token/角色完成度。</p>
 */
@Data
public class AgentTaskSubmitBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 研究材料ID集合（逗号分隔） */
    private String materialIds;

    /** 标的/合约/现货引用 */
    private String subjectRefs;

    /** 研究问题 */
    @NotBlank(message = "研究问题不能为空")
    @Size(max = 500, message = "研究问题不能超过{max}个字符")
    private String researchQuestion;

    /** 研究周期 SHORT/MEDIUM/LONG */
    @NotBlank(message = "研究周期不能为空")
    @Size(max = 16, message = "研究周期不能超过{max}个字符")
    private String researchPeriod;

    /** 研究模式 DEBATE/RISK_DEBATE/DEEP_RESEARCH/EXPLAIN */
    @NotBlank(message = "研究模式不能为空")
    @Size(max = 32, message = "研究模式不能超过{max}个字符")
    private String researchMode;

    /** 通知渠道 SSE,EMAIL（逗号分隔） */
    @Size(max = 64, message = "通知渠道不能超过{max}个字符")
    private String notifyChannels;

    /** 幂等键（不传则自动生成） */
    @Size(max = 128, message = "幂等键不能超过{max}个字符")
    private String idempotencyKey;
}
