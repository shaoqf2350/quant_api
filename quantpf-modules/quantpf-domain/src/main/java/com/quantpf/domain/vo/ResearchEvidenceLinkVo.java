package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchEvidenceLink;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 主张与证据关联视图对象（《详设_2 落地指导》§1.5-⑥）。
 */
@Data
@AutoMapper(target = ResearchEvidenceLink.class)
public class ResearchEvidenceLinkVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 事实主张ID */
    private Long claimId;

    /** 证据类型 PRIMARY_SOURCE/INDEPENDENT_SECONDARY/DERIVED_DATA/AI_EXTRACTED/USER_ANNOTATION */
    private String evidenceType;

    /** 证据类型中文描述 */
    private String evidenceTypeText;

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

    /** 支持程度中文描述 */
    private String supportLevelText;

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
