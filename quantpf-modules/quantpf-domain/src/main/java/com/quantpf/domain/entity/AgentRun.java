package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * TradingAgents 多智能体运行记录实体（《详设_2 落地指导》§1.5-③，智能体分析页数据源）。
 * <p>对应表 {@code quantpf_agent_run}。PARTIAL 必须列明缺失角色，不得冒充完整辩论。</p>
 */
@Data
@TableName("quantpf_agent_run")
public class AgentRun implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** TA Adapter 返回 runId */
    private String agentRunId;

    /** 经哪次 Dify 调用发起（quantpf_dify_invocation.pk_id） */
    private Long invocationId;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 研究模式 DEBATE/RISK_DEBATE/DEEP_RESEARCH/EXPLAIN */
    private String researchMode;

    /** 一期辩论轮次上限=2（详设0 §5.10.3） */
    private Integer maxRounds;

    /** 实际辩论轮次 */
    private Integer actualRounds;

    /** 运行状态 QUEUED/RUNNING/PARTIAL/SUCCEEDED/FAILED/CANCELLED */
    private String status;

    /** 期望角色清单（逗号分隔） */
    private String rolesExpected;

    /** 已完成角色清单 */
    private String rolesCompleted;

    /** 缺失角色清单（PARTIAL 必填） */
    private String rolesMissing;

    /** 各角色模型/版本（JSON） */
    private String modelMetadata;

    /** Token 消耗 */
    private Integer tokensUsed;

    /** 耗时（毫秒） */
    private Long durationMs;

    /** 提交时刻（界面展示） */
    private LocalDateTime submittedAt;

    /** 开始时间 */
    private LocalDateTime startedAt;

    /** 完成时间 */
    private LocalDateTime finishedAt;

    /** 共识/争议/未知项/最强反方/证伪条件汇总（JSON） */
    private String resultSummary;

    /** 警告 */
    private String warnings;

    /** 创建人ID */
    private Long createBy;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 修改人ID */
    private Long updateBy;

    /** 修改时间 */
    private LocalDateTime updateTime;

    /** 备注 */
    private String remark;
}
