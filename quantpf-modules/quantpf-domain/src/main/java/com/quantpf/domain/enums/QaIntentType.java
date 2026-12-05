package com.quantpf.domain.enums;

/**
 * 研究问答意图类型（《详设_2 落地指导》§1.5-⑮（V5 §14.2 五类问答））。
 * <p>对应数据库列 {@code quantpf_research_qa_log.intent_type}。</p>
 */
public enum QaIntentType implements QuantDictEnum {

    DAILY_OPPORTUNITY("今日机会"),
    COMMODITY_NEWS("商品新闻"),
    STOCK_PROBABILITY("个股概率"),
    STOCK_QUALITY("个股质量风险"),
    COMMODITY_DIRECTION("商品多空方向");

    private final String desc;

    QaIntentType(String desc) {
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
        for (QaIntentType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
