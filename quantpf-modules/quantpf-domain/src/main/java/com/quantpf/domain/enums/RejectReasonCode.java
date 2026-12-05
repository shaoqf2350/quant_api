package com.quantpf.domain.enums;

/**
 * 候选淘汰/暂缓原因码（《详设_2 落地指导》§1.5-⑪（详设2 §16.3，24个字典落地））。
 * <p>对应数据库列 {@code quantpf_candidate_assessment.reason_code}。</p>
 * <p>无合格候选时界面按原因码分组显示原因，而非空白（落地指导 §2.7-16）。</p>
 */
public enum RejectReasonCode implements QuantDictEnum {

    DATA_INSUFFICIENT("数据不足"),
    DATA_STALE("数据过期"),
    AUTHORIZATION_BLOCKED("授权受限"),
    SOURCE_CONFLICT("来源冲突"),
    FACT_UNVERIFIED("事实未核验"),
    SUBJECT_UNRESOLVED("主体未解析"),
    BUSINESS_QUALITY_FAILED("业务质量不达标"),
    SUPPLY_DEMAND_CONFLICT("供需矛盾不成立"),
    EXPECTATION_ALREADY_PRICED("预期已被定价"),
    PRICE_REACTION_TOO_LARGE("价格反应过大"),
    VOLUME_CONFIRMATION_FAILED("量能确认失败"),
    LIQUIDITY_OR_CAPACITY_RISK("流动性/容量风险"),
    CONTRACT_OR_DELIVERY_RISK("合约/交割风险"),
    NO_VALID_EXPRESSION("无有效表达工具"),
    NO_STRATEGY_MATCH("无策略匹配"),
    THESIS_UNSUPPORTED("解释缺乏支撑"),
    THESIS_INVALIDATED("解释已失效"),
    WAITING_FOR_DATA("等待数据"),
    WAITING_FOR_REVIEW("等待复核"),
    WAITING_FOR_PULLBACK("等待回调"),
    WAITING_FOR_BREAKOUT("等待突破"),
    OPPORTUNITY_PASSED("机会已过"),
    EXPIRED("已过期"),
    USER_REJECTED("用户否决");

    private final String desc;

    RejectReasonCode(String desc) {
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
        for (RejectReasonCode item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
