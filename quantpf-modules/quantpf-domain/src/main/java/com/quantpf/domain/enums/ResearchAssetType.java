package com.quantpf.domain.enums;

/**
 * 研究资产类型（《详设_2 落地指导》§1.4.1）。
 * <p>对应数据库列 {@code quantpf_research_task.asset_type / quantpf_research_card.asset_type}。</p>
 */
public enum ResearchAssetType implements QuantDictEnum {

    STOCK("股票"),
    FUTURES("期货"),
    SPOT("现货");

    private final String desc;

    ResearchAssetType(String desc) {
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
        for (ResearchAssetType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
