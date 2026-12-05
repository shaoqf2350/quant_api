package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 研究问答提问业务对象（《详设_2 落地指导》§2.3 ResearchQaService / §2.7-21）。
 * <p>意图识别→权限过滤结构化查询→Dify 组织回答→引用一致性校验→落 qa_log；
 * 迁移目标 /api/quant/research/qa/ask（SSE），无候选时明确返回原因，不虚构机会。</p>
 */
@Data
public class QaAskBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 会话ID（多轮追问；不传则由服务层生成新会话） */
    @Size(max = 64, message = "会话ID不能超过{max}个字符")
    private String conversationId;

    /** 用户问题 */
    @NotBlank(message = "问题不能为空")
    private String question;
}
