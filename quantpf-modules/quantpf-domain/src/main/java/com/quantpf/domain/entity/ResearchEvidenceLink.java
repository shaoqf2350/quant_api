package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 主张与证据关联实体（《详设_2 落地指导》§1.5-⑥）。
 * <p>对应表 {@code quantpf_research_evidence_link}。转载不算独立来源（详设2 §10.2 原则4）。</p>
 */
@Data
@TableName("quantpf_research_evidence_link")
public class ResearchEvidenceLink implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 事实主张ID（quantpf_research_claim.pk_id） */
    private Long claimId;

    /** 证据类型 PRIMARY_SOURCE/INDEPENDENT_SECONDARY/DERIVED_DATA/AI_EXTRACTED/USER_ANNOTATION */
    private String evidenceType;

    /** 引用研究事件证据表 pk_id */
    private Long eventEvidenceId;

    /** 模块一材料ID */
    private Long materialId;

    /** 材料版本 */
    private String materialVersion;

    /** 来源引用 */
    private String sourceRef;

    /** 支持程度 SUPPORTS/CONTRADICTS/PARTIAL */
    private String supportLevel;

    /** 是否独立来源（转载不算独立） */
    private Integer independenceFlag;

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
