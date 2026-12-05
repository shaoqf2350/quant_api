package com.quantpf.domain.enums;

/**
 * 每日速递生成方式（《详设_2 落地指导》§1.5-⑰）。
 * <p>对应数据库列 {@code quantpf_research_news_brief.generation_type}。</p>
 */
public enum BriefGenerationType implements QuantDictEnum {

    AI("AI生成"),
    RULE("规则生成"),
    MANUAL("人工录入");

    private final String desc;

    BriefGenerationType(String desc) {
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
        for (BriefGenerationType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
