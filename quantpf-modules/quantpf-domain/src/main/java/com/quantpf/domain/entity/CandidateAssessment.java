package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 候选评估实体（《详设_2 落地指导》§1.5-⑪，详设2 §15/16）。
 * <p>对应表 {@code quantpf_candidate_assessment}。research_score ≤ 70
 * （模块二研究分四维合计，不得当总分）；缺失维度不得默认满分/中性。</p>
 */
@Data
@TableName("quantpf_candidate_assessment")
public class CandidateAssessment implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 筛选运行ID（quantpf_screening_run.pk_id） */
    private Long screeningRunId;

    /** 主体类型 */
    private String subjectType;

    /** 主体引用 */
    private Long subjectRef;

    /** 模块一标的身份ID；未解析时 NULL 且 reason_code=SUBJECT_UNRESOLVED */
    private Long instrumentId;

    /** 候选阶段 RESEARCH_LEAD/RESEARCH_CANDIDATE/VERIFIED_RESEARCH_CANDIDATE/RESEARCH_CARD_READY/RESEARCH_READY */
    private String stage;

    /** 结果类型 PASS/REJECT/DEFER/OPPORTUNITY_PASSED/NO_MATCH/INVALIDATED/EXPIRED */
    private String resultType;

    /** 淘汰/暂缓原因码（详设2 §16.3 字典） */
    private String reasonCode;

    /** 9 项硬门禁逐项结果（JSON：gate/passed/evidenceRef） */
    private String hardGateResults;

    /** 模块二研究分（四维合计满分70） */
    private BigDecimal researchScore;

    /** 四维分项 JSON（事件15/传导20/质量20/估值15） */
    private String dimensionScores;

    /** 分项证据引用（JSON） */
    private String dimensionEvidenceRefs;

    /** 扣分项（JSON） */
    private String penalties;

    /** 缺失维度（不得默认满分/中性） */
    private String unknownOrMissingDimensions;

    /** 本次运行内排名 */
    private Integer rankWithinRun;

    /** 评分解释 */
    private String scoreExplanation;

    /** 数据快照ID */
    private Long snapshotId;

    /** 量价特征快照ID */
    private Long quantFeatureSnapshotId;

    /** 规则版本 */
    private String ruleVersion;

    /** 有效期 */
    private LocalDateTime validUntil;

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
