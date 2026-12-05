package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 研究草稿实体（《详设_1 §10.3》/《详设_2 落地指导》§1.4.2，非事实主表）。
 * <p>对应表 {@code quantpf_ai_research_draft}；模块二升级：草稿种类/调用关联/运行元数据/
 * 校验明细/人工复核字段（详设_2 §9.4 输出保留清单）。</p>
 */
@Data
@TableName("quantpf_ai_research_draft")
public class AiResearchDraft implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 草稿种类 DIFY/TA_DEBATE/TA_RISK/BRIEF */
    private String draftKind;

    /** 运行ID */
    private String runId;

    /** 关联 quantpf_dify_invocation.pk_id */
    private Long invocationId;

    /** TradingAgents runId（按需存在） */
    private String agentRunId;

    /** 模型版本 */
    private String modelVersion;

    /** Workflow 版本 */
    private String workflowVersion;

    /** Prompt 版本 */
    private String promptVersion;

    /** 输出 Schema 版本 */
    private String schemaVersion;

    /** 模型名称 */
    private String modelName;

    /** Token 消耗 */
    private Integer tokensUsed;

    /** 执行耗时（毫秒） */
    private Long durationMs;

    /** 完成时间 */
    private LocalDateTime finishedAt;

    /** 新闻/材料摘要 */
    private String summary;

    /** 事实候选（JSON） */
    private String factCandidates;

    /** 影响范围候选 */
    private String impactScopeCandidate;

    /** 重大程度候选 */
    private String impactLevelCandidate;

    /** 方向候选 */
    private String directionCandidate;

    /** 实体/行业/商品候选（JSON） */
    private String subjectCandidates;

    /** 原文引用（JSON） */
    private String citations;

    /** 反方问题（JSON） */
    private String counterQuestions;

    /** 条件式预测草稿（JSON，详设2 §9.3） */
    private String predictionDraft;

    /** 待补数据（JSON） */
    private String followUpDataRequired;

    /** 警告 */
    private String warnings;

    /** 原始 AI 响应 */
    private String rawResponse;

    /** 校验状态 */
    private String validationStatus;

    /** 六重校验逐项结果（JSON） */
    private String validationResult;

    /** 校验错误码 SCHEMA_INVALID/SOURCE_UNRESOLVED/CLAIM_UNVERIFIED/TIME_VISIBILITY_INVALID/AUTHORIZATION_BLOCKED/SUBJECT_UNRESOLVED/CONFLICTED */
    private String validationErrorCode;

    /** 人工复核状态 NONE/PENDING/APPROVED/REJECTED */
    private String reviewStatus;

    /** 复核人ID */
    private Long reviewerId;

    /** 复核时间 */
    private LocalDateTime reviewedAt;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 创建人ID */
    private Long createBy;

    /** 更新时间 */
    private LocalDateTime updateTime;

    /** 修改人ID */
    private Long updateBy;

    /** 备注 */
    private String remark;
}
