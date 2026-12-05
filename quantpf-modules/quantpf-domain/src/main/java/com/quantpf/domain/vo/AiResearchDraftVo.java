package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.AiResearchDraft;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI 研究草稿视图对象（《详设_1 §10.3》/《详设_2 落地指导》§1.4.2）。
 * <p>不含 rawResponse 大字段（详情需要时单独取）。</p>
 */
@Data
@AutoMapper(target = AiResearchDraft.class)
public class AiResearchDraftVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 草稿种类 DIFY/TA_DEBATE/TA_RISK/BRIEF */
    private String draftKind;

    /** 草稿种类中文描述 */
    private String draftKindText;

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

    /** 摘要 */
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

    /** 校验状态 */
    private String validationStatus;

    /** 校验状态中文描述 */
    private String validationStatusText;

    /** 六重校验逐项结果（JSON） */
    private String validationResult;

    /** 校验错误码 */
    private String validationErrorCode;

    /** 人工复核状态 NONE/PENDING/APPROVED/REJECTED */
    private String reviewStatus;

    /** 人工复核状态中文描述 */
    private String reviewStatusText;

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
