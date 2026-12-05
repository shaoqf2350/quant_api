package com.quantpf.domain.enums;

/**
 * 价格支持状态（《详设_2 落地指导》§1.5-⑫）。
 * <p>对应数据库列 {@code quantpf_research_card.price_supports_thesis}。</p>
 */
public enum PriceSupportStatus implements QuantDictEnum {

    SUPPORTS("支持"),
    CONFLICTS("冲突"),
    NEUTRAL("中性"),
    INSUFFICIENT("数据不足");

    private final String desc;

    PriceSupportStatus(String desc) {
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
        for (PriceSupportStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
