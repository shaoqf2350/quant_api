package com.quantpf.domain.enums;

/**
 * 研究卡机会状态（《详设_2 落地指导》§1.5-⑫（详设2 §17.2 九态））。
 * <p>对应数据库列 {@code quantpf_research_card.opportunity_status}。</p>
 * <p>ACTIONABLE_FOR_RESEARCH 表示研究侧允许继续评估，不等同于策略触发或获准交易。</p>
 */
public enum OpportunityStatus implements QuantDictEnum {

    ACTIONABLE_FOR_RESEARCH("研究侧可行动"),
    WAIT_PULLBACK("等待回调"),
    WAIT_BREAKOUT("等待突破"),
    OPPORTUNITY_PASSED("机会已过"),
    OBSERVE_ONLY("仅观察"),
    BLOCKED("门禁阻断"),
    DATA_INSUFFICIENT("数据不足"),
    INVALIDATED("已失效"),
    NO_OPPORTUNITY("无机会");

    private final String desc;

    OpportunityStatus(String desc) {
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
        for (OpportunityStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
