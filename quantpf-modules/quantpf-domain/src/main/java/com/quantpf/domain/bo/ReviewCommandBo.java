package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 人工审核/覆盖命令业务对象（《详设_2 落地指导》§2.1.2 命令模式 / §2.3 CardReviewService / 详设2 §18.2）。
 * <p>审核动作+理由必填；target_version 乐观锁比对不一致返回 409；
 * OVERRIDE 仅研究状态/排序/备注/有效期可覆盖，不得突破授权/质量/风控/Paper 门禁。</p>
 */
@Data
public class ReviewCommandBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 审核动作 CONFIRM/REJECT/DEFER/REQUEST_MORE/OVERRIDE/EXPIRE */
    @NotBlank(message = "审核动作不能为空")
    @Size(max = 16, message = "审核动作不能超过{max}个字符")
    private String reviewAction;

    /** 审核理由（V5 §14.6 留痕必填） */
    @NotBlank(message = "审核理由不能为空")
    @Size(max = 1000, message = "审核理由不能超过{max}个字符")
    private String reason;

    /** 审核时对象版本（乐观锁比对，不一致 409） */
    @NotNull(message = "对象版本不能为空")
    private Integer targetVersion;

    /** 暂缓至（DEFER 时填写） */
    private LocalDateTime deferUntil;

    /** 暂缓复核条件（DEFER 时填写） */
    @Size(max = 500, message = "暂缓复核条件不能超过{max}个字符")
    private String deferCondition;

    /** OVERRIDE 时作用字段+前后值（JSON） */
    private String overrideFields;

    /** 覆盖有效期（OVERRIDE 时必填） */
    private LocalDateTime overrideExpiry;
}
