package com.quantpf.domain.enums;

/**
 * 证据支持程度（《详设_2 落地指导》§1.5-⑥）。
 * <p>对应数据库列 {@code quantpf_research_evidence_link.support_level}。</p>
 */
public enum SupportLevel implements QuantDictEnum {

    SUPPORTS("支持"),
    CONTRADICTS("反驳"),
    PARTIAL("部分支持");

    private final String desc;

    SupportLevel(String desc) {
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
        for (SupportLevel item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
