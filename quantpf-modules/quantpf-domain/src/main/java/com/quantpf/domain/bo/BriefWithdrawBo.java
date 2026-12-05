package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 每日速递撤回业务对象（《详设_2 落地指导》§1.5-⑰ / §2.3 NewsBriefService）。
 * <p>已发布速递撤回置 publish_status=WITHDRAWN，撤回理由留痕（审计要求）。</p>
 */
@Data
public class BriefWithdrawBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 撤回理由（留痕必填） */
    @NotBlank(message = "撤回理由不能为空")
    @Size(max = 500, message = "撤回理由不能超过{max}个字符")
    private String reason;
}
