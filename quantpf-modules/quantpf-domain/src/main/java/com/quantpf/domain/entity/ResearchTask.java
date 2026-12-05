package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究任务实体（《详设_1 §10.2》/《详设_2 落地指导》§1.4.1）。
 * <p>对应表 {@code quantpf_research_task}；模块二升级：研究问题/周期/入口/执行路由/队列/通知等字段，
 * 状态机对齐详设_2 §19.2 十四态。</p>
 */
@Data
@TableName("quantpf_research_task")
public class ResearchTask implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 研究任务业务ID */
    private String taskCode;

    /** 研究材料ID集合（逗号分隔） */
    private String materialIds;

    /** 标的/合约/现货引用 */
    private String subjectRefs;

    /** 标的/合约引用（模块一身份ID，逗号分隔） */
    private String instrumentRefs;

    /** 任务类型 */
    private String taskType;

    /** 研究问题（引导式输入≤3项之一） */
    private String researchQuestion;

    /** 研究周期 SHORT/MEDIUM/LONG（详设2 §4.4） */
    private String researchPeriod;

    /** 候选入口 EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME */
    private String entryType;

    /** 资产类型 STOCK/FUTURES/SPOT */
    private String assetType;

    /** 点时快照ID */
    private Long snapshotId;

    /** 研究时点（点时冻结基准） */
    private LocalDateTime asOfTime;

    /** 行情/量价特征快照ID引用 */
    private String snapshotRefs;

    /** Dify 应用类型 workflow/agent/chatflow */
    private String difyAppType;

    /** Dify Workflow 版本 */
    private String workflowVersion;

    /** Prompt 版本 */
    private String promptVersion;

    /** 输出 Schema 版本 */
    private String schemaVersion;

    /** 是否需要 TradingAgents 深度研究（Dify 判定回写） */
    private Integer agentRequired;

    /** 执行路由 DIFY_STANDARD/DIFY_FALLBACK_DIRECT（详设0 §5.12.1） */
    private String executionRoute;

    /** 队列优先级（小者先） */
    private Integer priority;

    /** 整体超时秒（默认按 Workflow Profile 60~180s） */
    private Integer timeoutSeconds;

    /** 有界重试上限 */
    private Integer maxRetry;

    /** 已重试次数 */
    private Integer retryCount;

    /** 入队时间 */
    private LocalDateTime queuedAt;

    /** 开始执行时间 */
    private LocalDateTime startedAt;

    /** 结束时间（执行耗时=finished-started） */
    private LocalDateTime finishedAt;

    /** 通知渠道 SSE,EMAIL（逗号分隔） */
    private String notifyChannels;

    /** 通知状态 PENDING/SENT/PARTIAL/SKIPPED */
    private String notifyStatus;

    /** 取消原因 */
    private String cancelReason;

    /** 任务状态 */
    private String status;

    /** 幂等键 */
    private String idempotencyKey;

    /** Dify/Agent 运行ID */
    private String runId;

    /** 异常码 */
    private String errorCode;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;

    /** 创建人ID（sys_user.user_id；系统任务为 NULL） */
    private Long createBy;

    /** 修改人ID */
    private Long updateBy;

    /** 备注 */
    private String remark;
}
