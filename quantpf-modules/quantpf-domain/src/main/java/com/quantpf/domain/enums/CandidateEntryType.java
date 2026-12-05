package com.quantpf.domain.enums;

/**
 * 候选研究入口（《详设_2 落地指导》§1.4.1/§1.5-⑩）。
 * <p>对应数据库列 {@code quantpf_research_task.entry_type / quantpf_screening_run.entry_type}。</p>
 * <p>四入口筛选策略路由键（落地指导 §2.1.2 策略模式，EntryScreeningStrategy 按 entryType 分发）。</p>
 */
public enum CandidateEntryType implements QuantDictEnum {

    EVENT_NEWS("事件新闻入口"),
    STOCK_FUNDAMENTAL("股票基本面入口"),
    COMMODITY_SUPPLY_DEMAND("商品供需入口"),
    PRICE_VOLUME("量价入口");

    private final String desc;

    CandidateEntryType(String desc) {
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
        for (CandidateEntryType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
