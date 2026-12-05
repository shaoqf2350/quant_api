package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究解释/假设实体（《详设_2 落地指导》§1.5-⑦，详设2 §12.1，研究链解释层）。
 * <p>对应表 {@code quantpf_research_thesis}。传导链数值全部来自 Spring Boot 确定性计算，
 * AI 只组织逻辑与语言。</p>
 */
@Data
@TableName("quantpf_research_thesis")
public class ResearchThesis implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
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
