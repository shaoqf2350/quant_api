package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchThesis;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究解释/假设视图对象（《详设_2 落地指导》§1.5-⑦，详设2 §12.1）。
 */
@Data
@AutoMapper(target = ResearchThesis.class)
public class ResearchThesisVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 业务编码（雪花发号） */
    private String thesisCode;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 来源 AI 草稿ID */
    private Long draftId;

    /** 影响变量（JSON 数组：name/direction/strength/horizon） */
    private String impactVariables;

    /** 传导链（JSON 有序数组，每环含依据/假设/可验证指标） */
    private String transmissionChain;

    /** 直接受益者（JSON） */
    private String directBeneficiaries;

    /** 潜在受损者（JSON） */
    private String potentialLosers;

    /** 反向传导（JSON） */
    private String reverseTransmission;

    /** 关键未知信息（JSON） */
    private String unknownItems;

    /** 需验证的后续数据（JSON） */
    private String followUpDataRequired;

    /** 状态 DRAFT/ACTIVE/NEEDS_RECALCULATION/INVALIDATED/EXPIRED */
    private String status;

    /** 状态中文描述 */
    private String statusText;

    /** 版本号 */
    private Integer version;

    /** 研究时点 */
    private LocalDateTime asOfTime;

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
