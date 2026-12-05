package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 事实主张核验业务对象（《详设_2 落地指导》§2.3 ClaimVerificationService / §2.7-12）。
 * <p>人工核验 VERIFIED 须记录 verifier/method/reason；状态推进唯一写入口在服务层，
 * Dify 回调不得触发状态跳变。</p>
 */
@Data
public class ClaimVerifyBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 目标核验状态（ClaimVerificationStatus 枚举名） */
    @NotBlank(message = "核验状态不能为空")
    @Size(max = 32, message = "核验状态不能超过{max}个字符")
    private String verificationStatus;

    /** 审核所见内容版本，状态变化不改写内容版本。 */
    @jakarta.validation.constraints.NotNull(message = "核验目标版本不能为空")
    private Integer targetVersion;

    /** 核验理由（留痕必填） */
    @NotBlank(message = "核验理由不能为空")
    @Size(max = 500, message = "核验理由不能超过{max}个字符")
    private String reason;
}
