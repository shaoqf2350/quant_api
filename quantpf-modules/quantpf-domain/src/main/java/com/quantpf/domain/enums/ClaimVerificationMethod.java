package com.quantpf.domain.enums;

/**
 * 事实核验方式（《详设_2 落地指导》§1.5-⑤）。
 * <p>对应数据库列 {@code quantpf_research_claim.verification_method}。</p>
 */
public enum ClaimVerificationMethod implements QuantDictEnum {

    AUTO_RULE("规则自动核验"),
    CROSS_SOURCE("跨来源交叉核验"),
    HUMAN("人工核验");

    private final String desc;

    ClaimVerificationMethod(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 按编码取描述，未知值返回原始编码（防止空指针）。
     */
    public static String descOf(String code) {
        if (code == null) {
            return null;
        }
        for (ClaimVerificationMethod item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
