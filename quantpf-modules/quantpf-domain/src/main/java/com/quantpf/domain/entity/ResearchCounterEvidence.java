package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 反方研究实体（《详设_2 落地指导》§1.5-⑨，详设2 §12.3）。
 * <p>对应表 {@code quantpf_research_counter_evidence}。
 * thesis/claim/card 三者至少挂一处（应用层校验）。</p>
 */
@Data
@TableName("quantpf_research_counter_evidence")
public class ResearchCounterEvidence implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 关联解释ID */
    private Long thesisId;

    /** 关联事实主张ID */
    private Long claimId;

    /** 关联研究卡ID（三者至少挂一处，应用层校验） */
    private Long cardId;

    /** 反方类型 COUNTER_EVIDENCE/UNKNOWN_ITEM/ERROR_LINK/FALSIFICATION_CONDITION/ALTERNATIVE_EXPLANATION/ALTERNATIVE_INSTRUMENT */
    private String counterType;

    /** 反方内容 */
    private String content;

    /** 来源引用 */
    private String sourceRef;

    /** 来自哪次辩论（quantpf_agent_run.pk_id） */
    private Long agentRunPk;

    /** 响应状态 UNCHECKED/CHECKED/UNCHECKABLE/COUNTER_ESTABLISHED */
    private String responseStatus;

    /** 响应人ID */
    private Long respondedBy;

    /** 响应时间 */
    private LocalDateTime respondedAt;

    /** 响应说明 */
    private String responseNote;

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
