package com.quantpf.domain.enums;

/**
 * 每日速递分类（《详设_2 落地指导》§1.5-⑰（字典 quant_research_brief_category））。
 * <p>对应数据库列 {@code quantpf_research_news_brief.category}。</p>
 */
public enum BriefCategory implements QuantDictEnum {

    MACRO("宏观"),
    POLICY("政策"),
    INDUSTRY("行业"),
    COMPANY("公司"),
    COMMODITY("商品"),
    MARKET("市场"),
    OTHER("其他");

    private final String desc;

    BriefCategory(String desc) {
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
        for (BriefCategory item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
