package com.quantpf.domain.enums;

/**
 * 消息有效性（《详设_2 落地指导》§1.5-⑫（V5 §5.4.1 七态））。
 * <p>对应数据库列 {@code quantpf_research_card.message_validity}。</p>
 */
public enum MessageValidity implements QuantDictEnum {

    FACT_VALID_ACTIONABLE("事实有效可行动"),
    FACT_VALID_OPPORTUNITY_PASSED("事实有效机会已过"),
    FACT_VALID_WAIT_PULLBACK("事实有效等待回调"),
    FACT_VALID_WAIT_BREAKOUT("事实有效等待突破"),
    FACT_WEAKENED("事实弱化"),
    FACT_INVALIDATED("事实失效"),
    DATA_INSUFFICIENT("数据不足");

    private final String desc;

    MessageValidity(String desc) {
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
        for (MessageValidity item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
