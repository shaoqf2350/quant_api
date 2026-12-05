package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究问答审计实体（《详设_2 落地指导》§1.5-⑮，详设2 §20.1）。
 * <p>对应表 {@code quantpf_research_qa_log}。高频日志表不建 FK；
 * citation_check_status=FAILED 的回答降级为"待补充"，不作为有效回答展示历史。</p>
 */
@Data
@TableName("quantpf_research_qa_log")
public class ResearchQaLog implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 会话ID（多轮追问） */
    private String conversationId;

    /** 用户问题 */
    private String question;

    /** 意图类型（V5 §14.2 五类问答） */
    private String intentType;

    /** 资产类型 */
    private String assetType;

    /** 主体引用 */
    private Long subjectRef;

    /** 研究周期 */
    private String researchPeriod;

    /** Spring Boot 实际执行的结构化查询与结果引用（JSON） */
    private String queryRefs;

    /** 关联 Dify 调用 pk_id */
    private Long invocationId;

    /** Dify 组织的回答草稿（含证据引用） */
    private String answerDraft;

    /** 引用校验通过后的最终展示内容 */
    private String answerFinal;

    /** 引用校验状态 PENDING/PASSED/FAILED（FAILED 降级为待补充） */
    private String citationCheckStatus;

    /** 回答时间 */
    private LocalDateTime answeredAt;

    /** 提问用户ID */
    private Long userId;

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
