package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchQaLog;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究问答审计视图对象（《详设_2 落地指导》§1.5-⑮，详设2 §20.1）。
 * <p>citation_check_status=FAILED 的回答降级为「待补充」，不作为有效回答展示历史。</p>
 */
@Data
@AutoMapper(target = ResearchQaLog.class)
public class ResearchQaLogVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 会话ID（多轮追问） */
    private String conversationId;

    /** 用户问题 */
    private String question;

    /** 意图类型（V5 §14.2 五类问答） */
    private String intentType;

    /** 意图类型中文描述 */
    private String intentTypeText;

    /** 资产类型 */
    private String assetType;

    /** 资产类型中文描述 */
    private String assetTypeText;

    /** 主体引用 */
    private Long subjectRef;

    /** 研究周期 */
    private String researchPeriod;

    /** 研究周期中文描述 */
    private String researchPeriodText;

    /** Spring Boot 实际执行的结构化查询与结果引用（JSON） */
    private String queryRefs;

    /** 关联 Dify 调用 pk_id */
    private Long invocationId;

    /** Dify 组织的回答草稿（含证据引用） */
    private String answerDraft;

    /** 引用校验通过后的最终展示内容 */
    private String answerFinal;

    /** 引用校验状态 PENDING/PASSED/FAILED */
    private String citationCheckStatus;

    /** 引用校验状态中文描述 */
    private String citationCheckStatusText;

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
