package com.quantpf.domain.enums;

/**
 * 证据来源类型（《详设_2 落地指导》§1.5-⑥（详设2 §11.5））。
 * <p>对应数据库列 {@code quantpf_research_evidence_link.evidence_type}。</p>
 * <p>一手来源指监管、交易所、公司、政府等；转载不算独立来源（详设2 §10.2 原则4）。</p>
 */
public enum EvidenceSourceType implements QuantDictEnum {

    PRIMARY_SOURCE("一手来源"),
    INDEPENDENT_SECONDARY("独立二手来源"),
    DERIVED_DATA("衍生数据"),
    AI_EXTRACTED("AI抽取"),
    USER_ANNOTATION("用户标注");

    private final String desc;

    EvidenceSourceType(String desc) {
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
        for (EvidenceSourceType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
