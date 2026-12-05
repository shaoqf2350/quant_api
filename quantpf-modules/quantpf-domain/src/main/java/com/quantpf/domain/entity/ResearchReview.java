package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究人工审核/覆盖记录实体（《详设_2 落地指导》§1.5-⑬，详设2 §18.2）。
 * <p>对应表 {@code quantpf_research_review}。理由必填（V5 §14.6 留痕）；
 * target_version 乐观锁比对不一致返回 409；OVERRIDE 不得突破授权/质量/风控/Paper 门禁。</p>
 */
@Data
@TableName("quantpf_research_review")
public class ResearchReview implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 审核对象类型 CARD/CLAIM/THESIS/HANDOFF/CANDIDATE/BRIEF */
    private String targetType;

    /** 审核对象 pk_id */
    private Long targetId;

    /** 审核时对象版本（乐观锁比对，不一致 409） */
    private Integer targetVersion;

    /** 审核动作 CONFIRM/REJECT/DEFER/REQUEST_MORE/OVERRIDE/EXPIRE */
    private String reviewAction;

    /** 理由必填（V5 §14.6 留痕） */
    private String reason;

    /** OVERRIDE 时作用字段+前后值（JSON） */
    private String overrideFields;

    /** 覆盖有效期 */
    private LocalDateTime overrideExpiry;

    /** 暂缓至 */
    private LocalDateTime deferUntil;

    /** 暂缓复核条件 */
    private String deferCondition;

    /** 审核人ID */
    private Long reviewerId;

    /** 审核时间 */
    private LocalDateTime reviewedAt;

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
