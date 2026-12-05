package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 事实主张实体（《详设_2 落地指导》§1.5-⑤，详设2 §11.2；决策 J2：thesis_id 轻量关联）。
 * <p>对应表 {@code quantpf_research_claim}（研究链事实层）。
 * claim 只由 Spring Boot 生成，Dify/TA 无写权限（详设2 §26.5 禁止项）。</p>
 */
@Data
@TableName("quantpf_research_claim")
public class ResearchClaim implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 业务编码（雪花发号） */
    private String claimCode;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 来源 AI 草稿ID（AI 路径） */
    private Long draftId;

    /** 归属解释ID（决策J2 轻量方案 1:N） */
    private Long thesisId;

    /** 主张类型 COMPANY_DISCLOSURE/MEDIA_REPORT/ANALYST_OPINION/MODEL_INFERENCE/DATA_DERIVED */
    private String claimType;

    /** 主张陈述 */
    private String statement;

    /** 主体类型 */
    private String subjectType;

    /** 主体引用（公司/行业/商品/合约） */
    private Long subjectRef;

    /** 模块一材料ID */
    private Long materialId;

    /** 材料版本 */
    private String materialVersion;

    /** 原文引用片段 */
    private String quoteText;

    /** 引用位置 */
    private String quoteLocation;

    /** 结构化数据字段引用（DATA_DERIVED 路径） */
    private String structuredFieldRef;

    /** 发布时间 */
    private LocalDateTime publishedAt;

    /** 系统可见时间 */
    private LocalDateTime availableAt;

    /** 生效起 */
    private LocalDateTime validFrom;

    /** 生效止 */
    private LocalDateTime validTo;

    /** 核验状态（详设2 §11.3 六态） */
    private String verificationStatus;

    /** 核验方式 AUTO_RULE/CROSS_SOURCE/HUMAN */
    private String verificationMethod;

    /** 核验人ID */
    private Long verifierId;

    /** 核验理由 */
    private String reviewReason;

    /** 数据质量状态 */
    private String qualityStatus;

    /** 授权状态 */
    private String authorizationStatus;

    /** 冲突状态 */
    private String conflictStatus;

    /** 确定性标记 EXPLICIT/INFERRED（AI 候选标记，非核验结论） */
    private String certainty;

    /** 点时快照ID */
    private Long snapshotId;

    /** 版本号 */
    private Integer version;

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
