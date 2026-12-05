package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 反方研究视图对象（《详设_2 落地指导》§1.5-⑨，详设2 §12.3）。
 */
@Data
@AutoMapper(target = ResearchCounterEvidence.class)
public class ResearchCounterEvidenceVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 关联解释ID */
    private Long thesisId;

    /** 关联事实主张ID */
    private Long claimId;

    /** 关联研究卡ID（三者至少挂一处，应用层校验） */
    private Long cardId;

    /** 反方类型 */
    private String counterType;

    /** 反方类型中文描述 */
    private String counterTypeText;

    /** 反方内容 */
    private String content;

    /** 来源引用 */
    private String sourceRef;

    /** 来自哪次辩论（quantpf_agent_run.pk_id） */
    private Long agentRunPk;

    /** 响应状态 UNCHECKED/CHECKED/UNCHECKABLE/COUNTER_ESTABLISHED */
    private String responseStatus;

    /** 响应状态中文描述 */
    private String responseStatusText;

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
