package com.quantpf.domain.enums;

/**
 * 事实主张类型（《详设_2 落地指导》§1.5-⑤（详设2 §11.2））。
 * <p>对应数据库列 {@code quantpf_research_claim.claim_type}。</p>
 * <p>不同主张类型可配置不同核验等级：公司披露、媒体转述、分析观点与模型推断不得同级核验（详设2 §11.4）。</p>
 */
public enum ClaimType implements QuantDictEnum {

    COMPANY_DISCLOSURE("公司披露"),
    MEDIA_REPORT("媒体报道"),
    ANALYST_OPINION("分析师观点"),
    MODEL_INFERENCE("模型推断"),
    DATA_DERIVED("数据推导");

    private final String desc;

    ClaimType(String desc) {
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
        for (ClaimType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
