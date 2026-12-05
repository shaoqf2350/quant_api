package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchCard;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究决策卡视图对象（《详设_2 落地指导》§1.5-⑫，详设2 §17，版本化只增不改）。
 * <p>三层展示：普通语言结论→专业指标/分项得分→原始引用/版本/计算依据；
 * 结论须可追溯证据并标注「事实/系统计算/研究解释/AI草稿/未知」。</p>
 */
@Data
@AutoMapper(target = ResearchCard.class)
public class ResearchCardVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 卡片编码（雪花发号，版本链共享） */
    private String cardCode;

    /** 卡片版本（只增不改） */
    private Integer cardVersion;

    /** 上一版本 pk_id */
    private Long previousCardId;

    /** 候选评估ID */
    private Long assessmentId;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 解释ID */
    private Long thesisId;

    /** 预测ID */
    private Long predictionId;

    /** 资产类型 STOCK/FUTURES/SPOT */
    private String assetType;

    /** 资产类型中文描述 */
    private String assetTypeText;

    /** 主体引用 */
    private Long subjectRef;

    /** 模块一标的身份ID */
    private Long instrumentRef;

    /** 研究方向 LONG/SHORT/NEUTRAL */
    private String direction;

    /** 研究方向中文描述 */
    private String directionText;

    /** 研究周期 SHORT/MEDIUM/LONG */
    private String researchPeriod;

    /** 研究周期中文描述 */
    private String researchPeriodText;

    /** 普通语言结论（第一层展示） */
    private String researchConclusion;

    /** 研究状态 DRAFT/PENDING_REVIEW/APPROVED/REJECTED/DEFERRED/EXPIRED/INVALIDATED */
    private String researchStatus;

    /** 研究状态中文描述 */
    private String researchStatusText;

    /** 消息有效性（V5 §5.4.1 七态） */
    private String messageValidity;

    /** 消息有效性中文描述 */
    private String messageValidityText;

    /** 价格反应状态 */
    private String priceReactionStatus;

    /** 机会状态（详设2 §17.2 九态） */
    private String opportunityStatus;

    /** 机会状态中文描述 */
    private String opportunityStatusText;

    /** 事实引用（JSON，指向 claim pk） */
    private String factRefs;

    /** 事件引用（JSON） */
    private String eventRefs;

    /** 引用清单（JSON，指向 evidence pk） */
    private String citationRefs;

    /** 市场原有预期 */
    private String marketExpectation;

    /** 新增信息 */
    private String newInformation;

    /** 基本面/供需分析 */
    private String fundamentalOrSupplyDemandAnalysis;

    /** 估值/预期差 或 基差/期限结构分析 */
    private String valuationBasisTermAnalysis;

    /** 支持证据引用（JSON） */
    private String supportEvidenceRefs;

    /** 反方证据引用（JSON） */
    private String counterEvidenceRefs;

    /** 未知项（JSON） */
    private String unknownItems;

    /** 证伪条件（JSON） */
    private String falsificationConditions;

    /** 市场状态 */
    private String marketState;

    /** 价格位置 */
    private String pricePosition;

    /** 量价状态（模块一特征） */
    private String volumeState;

    /** 持仓量状态 */
    private String openInterestState;

    /** 量价特征快照ID */
    private Long quantFeatureSnapshotRef;

    /** 价格是否支持解释 SUPPORTS/CONFLICTS/NEUTRAL/INSUFFICIENT */
    private String priceSupportsThesis;

    /** 价格支持状态中文描述 */
    private String priceSupportsThesisText;

    /** 概率只引用模块四验证域 */
    private Long sampleResultRef;

    /** 概率状态 INSUFFICIENT_SAMPLE/PENDING_VALIDATION/VALIDATED */
    private String probabilityStatus;

    /** 概率状态中文描述 */
    private String probabilityStatusText;

    /** 已满足条件（JSON） */
    private String satisfiedConditions;

    /** 未满足条件（JSON） */
    private String unsatisfiedConditions;

    /** 下一步检查条件（JSON） */
    private String nextCheckConditions;

    /** 给模块三的策略评估提示（非策略结论） */
    private String strategyEvaluationHints;

    /** 短期（约2周）条件式预期 */
    private String shortTermExpectation;

    /** 中期（约3个月~1年）条件式预期 */
    private String mediumTermExpectation;

    /** 长期（约半年~3年）条件式预期 */
    private String longTermExpectation;

    /** 交接状态冗余（权威在 handoff 表） */
    private String handoffStatus;

    /** 交接状态中文描述 */
    private String handoffStatusText;

    /** 研究时点 */
    private LocalDateTime asOfTime;

    /** 有效期 */
    private LocalDateTime validUntil;

    /** 到期动作 EXPIRE/RECHECK */
    private String expiryAction;

    /** 数据快照ID */
    private Long dataSnapshotId;

    /** 规则版本 */
    private String ruleVersion;

    /** Workflow 版本 */
    private String workflowVersion;

    /** Prompt 版本 */
    private String promptVersion;

    /** Dify/TA 生成的说明草稿（展示层，标注 AI草稿） */
    private String aiExplanationDraft;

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
