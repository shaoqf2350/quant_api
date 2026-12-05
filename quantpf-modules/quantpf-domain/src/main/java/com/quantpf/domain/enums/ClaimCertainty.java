package com.quantpf.domain.enums;

/**
 * 事实主张确定性标记（《详设_2 落地指导》§1.5-⑤）。
 * <p>对应数据库列 {@code quantpf_research_claim.certainty}。</p>
 * <p>AI 候选标记，非核验结论。</p>
 */
public enum ClaimCertainty implements QuantDictEnum {

    EXPLICIT("原文明确"),
    INFERRED("推断得出");

    private final String desc;

    ClaimCertainty(String desc) {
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
        for (ClaimCertainty item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
